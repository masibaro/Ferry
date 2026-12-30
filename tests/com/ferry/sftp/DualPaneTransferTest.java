package com.ferry.sftp;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class DualPaneTransferTest {
    private static final DualPaneTransfer.Events NONE = events(new ArrayList<>());

    @Test public void inspectionRejectsSelfMovesDescendantsAndStaleSelections() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "folder"), child = new File(source, "child");
            assertTrue(child.mkdirs());
            LocalClient client = new LocalClient(root.getPath());
            RemoteEntry entry = client.stat(source.getPath());
            assertThrows(IOException.class, () -> DualPaneTransfer.inspect(client, client, Collections.singletonList(entry),
                    root.getPath(), root.getPath(), true, true, () -> {}));
            assertThrows(IOException.class, () -> DualPaneTransfer.inspect(client, client, Collections.singletonList(entry),
                    root.getPath(), child.getPath(), true, false, () -> {}));
            entry.mtime = 1;
            assertThrows(IOException.class, () -> DualPaneTransfer.inspect(client, client, Collections.singletonList(entry),
                    root.getPath(), child.getPath(), true, false, () -> {}));
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void keepBothPublishesVerifiedCopyAndRecordsFullDestination() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File from = new File(root, "from"), to = new File(root, "to");
            assertTrue(from.mkdir());
            assertTrue(to.mkdir());
            File input = new File(from, "page2.txt"), original = new File(to, "page2.txt");
            Files.write(input.toPath(), new byte[]{1, 2, 3});
            Files.write(original.toPath(), new byte[]{9});
            LocalClient client = new LocalClient(root.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(client, client,
                    Collections.singletonList(client.stat(input.getPath())), from.getPath(), to.getPath(), true, false, () -> {});
            List<String> published = new ArrayList<>();
            DualPaneTransfer.Result result = DualPaneTransfer.execute(client, client, plan, FileOperations.Conflict.KEEP_BOTH,
                    () -> {}, bytes -> true, events(published), true);
            File copied = new File(to, "page2 (1).txt");
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(copied.toPath()));
            assertArrayEquals(new byte[]{9}, Files.readAllBytes(original.toPath()));
            assertTrue(input.exists());
            assertEquals(Collections.singletonList(copied.getPath()), published);
            assertEquals(1, result.transferred);
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void mergeSkipMovesNonconflictsButLeavesSkippedSources() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File from = new File(root, "from"), to = new File(root, "to");
            File input = new File(from, "folder"), target = new File(to, "folder");
            assertTrue(input.mkdirs());
            assertTrue(target.mkdirs());
            Files.write(new File(input, "same.txt").toPath(), new byte[]{1});
            Files.write(new File(input, "new.txt").toPath(), new byte[]{2});
            Files.write(new File(target, "same.txt").toPath(), new byte[]{3});
            LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(src, dst, Collections.singletonList(src.stat(input.getPath())),
                    from.getPath(), to.getPath(), false, true, () -> {});
            List<String> published = new ArrayList<>();
            DualPaneTransfer.Result result = DualPaneTransfer.execute(src, dst, plan, FileOperations.Conflict.MERGE_SKIP,
                    () -> {}, bytes -> true, events(published), true);
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(target, "same.txt").toPath()));
            assertTrue(new File(input, "same.txt").exists());
            assertFalse(new File(input, "new.txt").exists());
            assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(target, "new.txt").toPath()));
            assertTrue(result.sourceRemainders);
            assertEquals(Collections.singletonList(new File(target, "new.txt").getPath()), published);
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void cancellationOrChangedSourceAfterPublicationCannotDeleteTheOriginal() throws Exception {
        for (boolean cancel : new boolean[]{true, false}) {
            File root = FileOperationsTest.root();
            try {
                File from = new File(root, "from"), to = new File(root, "to");
                assertTrue(from.mkdir());
                assertTrue(to.mkdir());
                File input = new File(from, "data.txt"), copied = new File(to, "data.txt");
                Files.write(input.toPath(), new byte[]{1, 2});
                LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
                DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(src, dst, Collections.singletonList(src.stat(input.getPath())),
                        from.getPath(), to.getPath(), false, true, () -> {});
                boolean[] published = {false};
                assertThrows(IOException.class, () -> DualPaneTransfer.execute(src, dst, plan, FileOperations.Conflict.KEEP_BOTH,
                        () -> { if (cancel && published[0]) throw new RemoteClient.Cancelled(); }, bytes -> true,
                        new DualPaneTransfer.Events() {
                            @Override public void starting(RemoteEntry entry, int index) {}
                            @Override public void writing(String path) {}
                            @Override public void published(String path) {
                                published[0] = true;
                                if (!cancel) {
                                    try { Files.write(input.toPath(), new byte[]{4, 5, 6}); }
                                    catch (IOException error) { throw new RuntimeException(error); }
                                }
                            }
                        }, true));
                assertTrue(input.exists());
                assertTrue(published[0]);
                assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(copied.toPath()));
                if (!cancel) assertArrayEquals(new byte[]{4, 5, 6}, Files.readAllBytes(input.toPath()));
            } finally { FileOperationsTest.remove(root); }
        }
    }

    @Test public void replacementConsentCannotOverwriteALaterChangedDestination() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File from = new File(root, "from"), to = new File(root, "to");
            assertTrue(from.mkdir());
            assertTrue(to.mkdir());
            File input = new File(from, "data.txt"), target = new File(to, "data.txt");
            Files.write(input.toPath(), new byte[]{1});
            Files.write(target.toPath(), new byte[]{2});
            LocalClient client = new LocalClient(root.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(client, client,
                    Collections.singletonList(client.stat(input.getPath())), from.getPath(), to.getPath(), true, false, () -> {});
            Files.write(target.toPath(), new byte[]{3, 4});
            assertThrows(IOException.class, () -> DualPaneTransfer.execute(client, client, plan, FileOperations.Conflict.REPLACE,
                    () -> {}, bytes -> true, NONE, true));
            assertArrayEquals(new byte[]{3, 4}, Files.readAllBytes(target.toPath()));
            DualPaneTransfer.Result skipped = DualPaneTransfer.execute(client, client, plan, FileOperations.Conflict.SKIP,
                    () -> {}, bytes -> true, NONE, false);
            assertEquals(1, skipped.skipped);
            assertTrue(input.exists());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void aliasProfileMoveCannotDeleteTheOnlyPublishedObject() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File file = new File(root, "data.txt");
            Files.write(file.toPath(), new byte[]{1, 2, 3});
            LocalClient source = new LocalClient(root.getPath()), alias = new LocalClient(root.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(source, alias,
                    Collections.singletonList(source.stat(file.getPath())), root.getPath(), root.getPath(), false, true, () -> {});
            List<String> published = new ArrayList<>();
            assertThrows(IOException.class, () -> DualPaneTransfer.execute(source, alias, plan, FileOperations.Conflict.REPLACE,
                    () -> {}, bytes -> true, events(published), true));
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(file.toPath()));
            assertEquals(Collections.singletonList(file.getPath()), published);
            assertArrayEquals(new String[]{"data.txt"}, root.list());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void aliasDestinationInsideSourceCannotRecursivelyCopyItsOwnStagingFolder() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File folder = new File(root, "folder"), nested = new File(folder, "nested");
            assertTrue(nested.mkdirs());
            File data = new File(folder, "data.txt");
            Files.write(data.toPath(), new byte[]{1, 2, 3});
            LocalClient source = new LocalClient(root.getPath()), alias = new LocalClient(root.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(source, alias,
                    Collections.singletonList(source.stat(folder.getPath())), root.getPath(), nested.getPath(), false, false, () -> {});
            assertThrows(IOException.class, () -> DualPaneTransfer.execute(source, alias, plan, FileOperations.Conflict.KEEP_BOTH,
                    () -> {}, bytes -> true, NONE, true));
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(data.toPath()));
            assertArrayEquals(new String[0], nested.list());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void filesAddedToNestedSourceAfterPublicationAreNotDeletedByTheMove() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File from = new File(root, "from"), to = new File(root, "to");
            File folder = new File(from, "folder"), nested = new File(folder, "nested");
            assertTrue(nested.mkdirs());
            assertTrue(to.mkdir());
            Files.write(new File(nested, "data.txt").toPath(), new byte[]{1});
            LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(src, dst, Collections.singletonList(src.stat(folder.getPath())),
                    from.getPath(), to.getPath(), false, true, () -> {});
            assertThrows(IOException.class, () -> DualPaneTransfer.execute(src, dst, plan, FileOperations.Conflict.KEEP_BOTH,
                    () -> {}, bytes -> true, new DualPaneTransfer.Events() {
                        @Override public void starting(RemoteEntry entry, int index) {}
                        @Override public void writing(String path) {}
                        @Override public void published(String path) {
                            try { Files.write(new File(nested, "new.txt").toPath(), new byte[]{2, 3}); }
                            catch (IOException error) { throw new RuntimeException(error); }
                        }
                    }, true));
            assertArrayEquals(new byte[]{2, 3}, Files.readAllBytes(new File(nested, "new.txt").toPath()));
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(new File(to, "folder/nested/data.txt").toPath()));
            assertTrue(folder.isDirectory());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void destinationIdentityCacheIsRefreshedAfterStagingAnAliasedSource() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File file = new File(root, "data.txt");
            Files.write(file.toPath(), new byte[]{1, 2, 3});
            LocalClient source = new LocalClient(root.getPath());
            LocalClient alias = new LocalClient(root.getPath()) {
                RemoteEntry cached;
                @Override public RemoteEntry stat(String path) throws IOException {
                    RemoteEntry entry = super.stat(path);
                    if (path.equals(file.getPath())) {
                        if (entry != null) cached = DualPaneTransfer.snapshot(entry);
                        else return cached;
                    }
                    return entry;
                }
                @Override public List<RemoteEntry> list(String path) throws IOException {
                    cached = null;
                    return super.list(path);
                }
                @Override public InputStream open(String path, long offset) throws IOException {
                    if (path.equals(file.getPath()) && !file.exists() && cached != null) {
                        for (File candidate : root.listFiles()) if (candidate.getName().startsWith("Ferry-move-")) {
                            return super.open(candidate.getPath(), offset);
                        }
                    }
                    return super.open(path, offset);
                }
            };
            DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(source, alias,
                    Collections.singletonList(source.stat(file.getPath())), root.getPath(), root.getPath(), false, true, () -> {});
            boolean[] refreshed = {false};
            assertThrows(IOException.class, () -> DualPaneTransfer.execute(source, alias, plan, FileOperations.Conflict.REPLACE,
                    () -> {}, bytes -> true, new DualPaneTransfer.Events() {
                        @Override public void starting(RemoteEntry entry, int index) {}
                        @Override public void writing(String path) {}
                        @Override public void published(String path) {}
                        @Override public void refreshDestination(RemoteClient client, String path, FileOperations.Check check) throws IOException {
                            assertFalse(file.exists());
                            refreshed[0] = true;
                            client.list(root.getPath());
                        }
                    }, true));
            assertTrue(refreshed[0]);
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(file.toPath()));
        } finally { FileOperationsTest.remove(root); }
    }

    private static DualPaneTransfer.Events events(List<String> published) {
        return new DualPaneTransfer.Events() {
            @Override public void starting(RemoteEntry entry, int index) {}
            @Override public void writing(String path) {}
            @Override public void published(String path) { published.add(path); }
        };
    }
}
