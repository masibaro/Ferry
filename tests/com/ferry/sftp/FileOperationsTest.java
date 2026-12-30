package com.ferry.sftp;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public class FileOperationsTest {
    @Test public void naturalSortHandlesPagesLargeNumbersAndDirectories() {
        List<RemoteEntry> pages = new ArrayList<>();
        for (String name : new String[]{"page10.jpg", "page2.jpg", "page1.jpg", "page0002.jpg",
                "page9999999999999999999999.jpg", "page10000000000000000000000.jpg"}) {
            pages.add(new RemoteEntry(name, "/" + name, false));
        }
        pages.add(new RemoteEntry("z-folder", "/z-folder", true));
        FileOperations.sort(pages, 0);
        List<String> names = new ArrayList<>();
        for (RemoteEntry page : pages) names.add(page.name);
        assertEquals(Arrays.asList("z-folder", "page1.jpg", "page2.jpg", "page0002.jpg", "page10.jpg",
                "page9999999999999999999999.jpg", "page10000000000000000000000.jpg"), names);
        pages.get(2).mtime = 100;
        FileOperations.sort(pages, 1);
        assertEquals("z-folder", pages.get(0).name);
        assertEquals("page2.jpg", pages.get(1).name);
    }

    @Test public void advancedSearchUsesInclusiveDatesAndRejectsInvalidBounds() throws Exception {
        FileOperations.Search filter = new FileOperations.Search("", ".JPG, png", "1 KB", "2 KB",
                "2026-12-01", "2026-12-31");
        RemoteEntry image = new RemoteEntry("Page2.JPG", "/Page2.JPG", false);
        image.size = 1024;
        image.mtime = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").parse("2026-12-31 23:59:59").getTime();
        assertTrue(filter.matches(image, "page"));
        image.size = 2049;
        assertFalse(filter.matches(image, "page"));
        image.size = 1024;
        image.dir = true;
        assertFalse(filter.matches(image, ""));
        image.dir = false;
        image.mtime = 0;
        assertFalse(filter.matches(image, ""));
        assertThrows(IOException.class, () -> new FileOperations.Search("", "", "", "", "2026-02-30", ""));
        assertThrows(IOException.class, () -> new FileOperations.Search("", "", "2 MB", "1 MB", "", ""));
    }

    @Test public void renamePreviewPreservesExtensionAndRejectsDuplicateOrOverlappingPlans() throws Exception {
        RemoteEntry one = new RemoteEntry("page1.jpg", "/books/page1.jpg", false);
        RemoteEntry two = new RemoteEntry("page2.jpg", "/books/page2.jpg", false);
        List<FileOperations.Rename> plan = FileOperations.renamePlan(Arrays.asList(one, two), "page", "scan",
                "new-", "-", 3, 3);
        assertEquals("/books/new-scan1-003.jpg", plan.get(0).target);
        assertEquals("/books/new-scan2-004.jpg", plan.get(1).target);
        assertEquals(one.path, FileOperations.renamePlan(Arrays.asList(one), "jpg", "png", "", "", 1, 0).get(0).target);
        assertThrows(IOException.class, () -> FileOperations.renamePlan(Arrays.asList(one, two), "1", "2", "", "", 1, 0));
        assertThrows(IOException.class, () -> FileOperations.renamePlan(Arrays.asList(one), "", "", "../", "", 1, 0));
        RemoteEntry parent = new RemoteEntry("books", "/books", true);
        assertThrows(IOException.class, () -> FileOperations.renamePlan(Arrays.asList(parent, one), "", "", "new-", "", 1, 0));
    }

    @Test public void mergeSkipKeepsConflictingMoveSourcesAndExistingDestination() throws Exception {
        File root = root(), from = new File(root, "from"), to = new File(root, "to");
        try {
            File source = new File(from, "folder"), target = new File(to, "folder");
            assertTrue(source.mkdirs());
            assertTrue(target.mkdirs());
            Files.write(new File(source, "same.txt").toPath(), new byte[]{1});
            Files.write(new File(source, "new.txt").toPath(), new byte[]{2});
            Files.write(new File(target, "same.txt").toPath(), new byte[]{3});
            LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
            List<String> published = new ArrayList<>();
            FileOperations.merge(src, src.stat(source.getPath()), dst, target.getPath(), true, false,
                    FileOperations.Conflict.MERGE_SKIP, () -> {}, bytes -> true, published::add);
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(target, "same.txt").toPath()));
            assertArrayEquals(new byte[]{2}, Files.readAllBytes(new File(target, "new.txt").toPath()));
            assertTrue(new File(source, "same.txt").isFile());
            assertFalse(new File(source, "new.txt").exists());
            assertEquals(1, published.size());
        } finally { remove(root); }
    }

    @Test public void cancelAfterCopyPublicationDoesNotDeleteMoveSource() throws Exception {
        File root = root(), from = new File(root, "from"), to = new File(root, "to");
        try {
            assertTrue(from.mkdirs());
            assertTrue(to.mkdirs());
            File source = new File(from, "data.txt"), target = new File(to, "data.txt");
            Files.write(source.toPath(), new byte[]{1, 2, 3});
            LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
            boolean[] canceled = {false};
            assertThrows(RemoteClient.Cancelled.class, () -> FileOperations.merge(src, src.stat(source.getPath()), dst,
                    target.getPath(), true, false, FileOperations.Conflict.MERGE_KEEP_BOTH,
                    () -> { if (canceled[0]) throw new RemoteClient.Cancelled(); }, bytes -> true, path -> canceled[0] = true));
            assertTrue(source.isFile());
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(target.toPath()));
        } finally { remove(root); }
    }

    @Test public void mergeKeepBothPreservesExistingLeavesAndChangedMoveSources() throws Exception {
        File root = root(), from = new File(root, "from"), to = new File(root, "to");
        try {
            File source = new File(from, "folder"), target = new File(to, "folder");
            assertTrue(source.mkdirs());
            assertTrue(target.mkdirs());
            File input = new File(source, "same.txt");
            Files.write(input.toPath(), new byte[]{1, 2});
            Files.write(new File(target, "same.txt").toPath(), new byte[]{3});
            LocalClient src = new LocalClient(from.getPath()), dst = new LocalClient(to.getPath());
            assertThrows(IOException.class, () -> FileOperations.merge(src, src.stat(source.getPath()), dst,
                    target.getPath(), true, false, FileOperations.Conflict.MERGE_KEEP_BOTH, () -> {}, bytes -> true,
                    path -> {
                        try { Files.write(input.toPath(), new byte[]{4, 5, 6}); }
                        catch (IOException error) { throw new RuntimeException(error); }
                    }));
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(new File(target, "same.txt").toPath()));
            assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(new File(target, "same (1).txt").toPath()));
            assertArrayEquals(new byte[]{4, 5, 6}, Files.readAllBytes(input.toPath()));
        } finally { remove(root); }
    }

    @Test public void recursiveDeleteChecksCancellationBetweenChildren() throws Exception {
        File root = root(), folder = new File(root, "folder");
        try {
            assertTrue(folder.mkdirs());
            Files.write(new File(folder, "a").toPath(), new byte[]{1});
            Files.write(new File(folder, "b").toPath(), new byte[]{2});
            LocalClient client = new LocalClient(root.getPath());
            boolean[] canceled = {false};
            assertThrows(RemoteClient.Cancelled.class, () -> FileOperations.delete(client, client.stat(folder.getPath()),
                    () -> { if (canceled[0]) throw new RemoteClient.Cancelled(); }, path -> canceled[0] = true));
            assertTrue(folder.isDirectory());
            assertEquals(1, folder.list().length);
        } finally { remove(root); }
    }

    static File root() throws IOException {
        File base = new File("build/file-operation-tests").getAbsoluteFile();
        if (!base.isDirectory() && !base.mkdirs()) throw new IOException("Cannot create test workspace");
        File root = new File(base, UUID.randomUUID().toString());
        if (!root.mkdir()) throw new IOException("Cannot create test workspace");
        return root;
    }

    static void remove(File file) throws IOException {
        if (file.isDirectory() && !Files.isSymbolicLink(file.toPath())) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) remove(child);
        }
        Files.deleteIfExists(file.toPath());
    }
}
