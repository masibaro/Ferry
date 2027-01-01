package com.ferry.sftp;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteEntry;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.*;

public class DownloadPlanTest {
    @Test public void persistedPartialContinuesOnlyAfterPrefixAndMetadataValidation() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "file.bin");
            byte[] data = {1, 2, 3, 4, 5, 6};
            Files.write(source.toPath(), data);
            LocalClient client = new LocalClient(root.getPath());
            DownloadPlan plan = DownloadPlan.create(new File(root, "private"), "server",
                    client.stat(source.getPath()), "media:Download/Ferry/server");
            Files.write(plan.partial.toPath(), new byte[]{1, 2, 3});
            DownloadPlan recovered = DownloadPlan.load(plan.metadata.getParentFile(), DownloadPlan.recoveryId(plan.historyDestination()));
            recovered.read(client, () -> {}, bytes -> {});
            assertArrayEquals(data, Files.readAllBytes(recovered.partial.toPath()));
            recovered.publishing();
            assertThrows(IOException.class, () -> DownloadPlan.load(plan.metadata.getParentFile(), plan.id));
            recovered.discard();
            assertFalse(plan.metadata.exists());
            assertFalse(plan.partial.exists());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void sameSizeSameTimestampReplacementCannotMixPartialData() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "file.bin");
            Files.write(source.toPath(), new byte[]{1, 2, 3, 4});
            LocalClient client = new LocalClient(root.getPath());
            RemoteEntry original = client.stat(source.getPath());
            DownloadPlan plan = DownloadPlan.create(new File(root, "private"), "server", original, "media:Download/Ferry/server");
            Files.write(plan.partial.toPath(), new byte[]{1, 2});
            Files.write(source.toPath(), new byte[]{5, 6, 7, 8});
            Files.setLastModifiedTime(source.toPath(), FileTime.fromMillis(original.mtime));
            assertThrows(IOException.class, () -> plan.read(client, () -> {}, bytes -> {}));
            assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(plan.partial.toPath()));
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void interruptedStreamRetainsPrivateBytesButDoesNotPublish() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "file.bin");
            byte[] data = {1, 2, 3, 4};
            Files.write(source.toPath(), data);
            LocalClient normal = new LocalClient(root.getPath());
            DownloadPlan plan = DownloadPlan.create(new File(root, "private"), "server",
                    normal.stat(source.getPath()), "media:Download/Ferry/server");
            LocalClient broken = new LocalClient(root.getPath()) {
                @Override public InputStream open(String path, long offset) {
                    return new InputStream() {
                        boolean first = true;
                        @Override public int read() throws IOException { throw new IOException("connection lost"); }
                        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                            if (!first) throw new IOException("connection lost");
                            first = false;
                            buffer[offset] = 1;
                            buffer[offset + 1] = 2;
                            return 2;
                        }
                    };
                }
            };
            assertThrows(IOException.class, () -> plan.read(broken, () -> {}, bytes -> {}));
            assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(plan.partial.toPath()));
            DownloadPlan.load(plan.metadata.getParentFile(), plan.id).read(normal, () -> {}, bytes -> {});
            assertArrayEquals(data, Files.readAllBytes(plan.partial.toPath()));
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void changedMetadataIsRejectedBeforeOpeningAndExpiredPartialsAreBounded() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "file.bin");
            Files.write(source.toPath(), new byte[]{1, 2});
            LocalClient client = new LocalClient(root.getPath());
            DownloadPlan plan = DownloadPlan.create(new File(root, "private"), "server",
                    client.stat(source.getPath()), "media:Download/Ferry/server");
            Files.write(source.toPath(), new byte[]{1, 2, 3});
            assertThrows(IOException.class, () -> plan.read(new LocalClient(root.getPath()) {
                @Override public InputStream open(String path, long offset) { throw new AssertionError("Must validate metadata first"); }
            }, () -> {}, bytes -> {}));
            Files.write(plan.partial.toPath(), new byte[]{1});
            FileTime expired = FileTime.fromMillis(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000);
            Files.setLastModifiedTime(plan.partial.toPath(), expired);
            Files.setLastModifiedTime(plan.metadata.toPath(), expired);
            DownloadPlan.sweep(plan.partial.getParentFile());
            assertFalse(plan.partial.exists());
            assertFalse(plan.metadata.exists());
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void independentlyDiscoversOnlyValidReadingPartials() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "source");
            Files.write(source.toPath(), new byte[]{1, 2});
            File base = new File(root, "private");
            LocalClient client = new LocalClient(root.getPath());
            RemoteEntry entry = client.stat(source.getPath());
            DownloadPlan reading = DownloadPlan.create(base, "server", entry, "media:Download/Ferry/server");
            DownloadPlan publishing = DownloadPlan.create(base, "server", entry, "media:Download/Ferry/server");
            DownloadPlan expired = DownloadPlan.create(base, "server", entry, "media:Download/Ferry/server");
            DownloadPlan.create(base, "server", entry, "media:Download/Ferry/server"); // no saved bytes
            for (DownloadPlan plan : new DownloadPlan[]{reading, publishing, expired}) {
                Files.write(plan.partial.toPath(), new byte[]{1});
            }
            publishing.publishing();
            FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1000);
            Files.setLastModifiedTime(expired.partial.toPath(), old);
            Files.setLastModifiedTime(expired.metadata.toPath(), old);
            Files.write(new File(base, java.util.UUID.randomUUID() + ".properties").toPath(), new byte[]{0});
            assertEquals(java.util.Collections.singletonList(reading.id),
                    DownloadPlan.resumable(base).stream().map(p -> p.id).collect(java.util.stream.Collectors.toList()));
        } finally { FileOperationsTest.remove(root); }
    }
}
