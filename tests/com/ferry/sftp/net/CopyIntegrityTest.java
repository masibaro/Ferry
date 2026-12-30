package com.ferry.sftp.net;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class CopyIntegrityTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void checksumFailureDoesNotPublishOrRemoveOriginal() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.write(root.resolve("source"), new byte[]{1, 2, 3});
        Path target = Files.write(root.resolve("target"), new byte[]{9});
        LocalClient src = new LocalClient(root.toString());
        LocalClient dst = corruptingClient(root);
        IOException error = assertThrows(IOException.class, () -> RemoteClient.pasteEntry(src,
                src.stat(source.toString()), dst, target.toString(), false, dst.stat(target.toString()),
                bytes -> true, path -> {}, () -> {}, true));
        assertTrue(error.getMessage().contains("내용 검증"));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target));
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(source));
        assertEquals(2, dst.list(root.toString()).size());
    }

    private static LocalClient corruptingClient(Path root) {
        return new LocalClient(root.toString()) {
            @Override public void upload(InputStream in, String path, Progress progress) throws IOException {
                byte[] bytes = new byte[3];
                int offset = 0;
                while (offset < bytes.length) {
                    int n = in.read(bytes, offset, bytes.length - offset);
                    if (n < 0) break;
                    offset += n;
                }
                bytes[0] ^= 1;
                super.upload(new ByteArrayInputStream(bytes), path, progress);
            }
        };
    }

    @Test public void verifiedUploadRejectsCorruptionBeforeReplacingOriginal() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path target = Files.write(root.resolve("target"), new byte[]{9});
        LocalClient client = corruptingClient(root);
        IOException error = assertThrows(IOException.class, () -> RemoteClient.uploadEntry(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), client, target.toString(),
                client.stat(target.toString()), bytes -> true, true));
        assertTrue(error.getMessage().contains("내용 검증"));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target));
        assertEquals(1, client.list(root.toString()).size());
    }

    @Test public void incompleteUploadCannotPublishAValidLookingPrefix() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path target = Files.write(root.resolve("target"), new byte[]{9});
        LocalClient client = new LocalClient(root.toString()) {
            @Override public void upload(InputStream input, String path, Progress progress) throws IOException {
                super.upload(new ByteArrayInputStream(new byte[]{(byte) input.read()}), path, progress);
            }
        };
        IOException error = assertThrows(IOException.class, () -> RemoteClient.uploadEntry(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), client, target.toString(),
                client.stat(target.toString()), bytes -> true));
        assertTrue(error.getMessage().contains("끝까지"));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target));
        assertEquals(1, client.list(root.toString()).size());
    }

    @Test public void verifiedReplacementAllowsAnAbsentProgressCallback() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path target = Files.write(root.resolve("target"), new byte[]{9});
        LocalClient client = new LocalClient(root.toString());
        RemoteClient.uploadEntry(new ByteArrayInputStream(new byte[]{1, 2, 3}), client,
                target.toString(), client.stat(target.toString()), null, true);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(target));
        assertEquals(1, client.list(root.toString()).size());
    }

    @Test public void verifiedCopyPreservesModificationTime() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path source = Files.write(root.resolve("source"), new byte[]{1, 2, 3});
        long modified = 1700000000000L;
        Files.setLastModifiedTime(source, java.nio.file.attribute.FileTime.fromMillis(modified));
        LocalClient client = new LocalClient(root.toString());
        Path target = root.resolve("target");
        RemoteClient.pasteEntry(client, client.stat(source.toString()), client, target.toString(),
                false, null, bytes -> true, path -> {}, () -> {}, true);
        assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(target));
        assertEquals(modified, Files.getLastModifiedTime(target).toMillis());
    }

    @Test public void cancellationAfterBackingUpTargetRestoresOriginal() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path target = Files.write(root.resolve("target"), new byte[]{9});
        AtomicBoolean cancelled = new AtomicBoolean();
        LocalClient client = new LocalClient(root.toString()) {
            @Override public void rename(String from, String to) throws IOException {
                super.rename(from, to);
                if (target.toString().equals(from)) cancelled.set(true);
            }
        };
        assertThrows(RemoteClient.Cancelled.class, () -> RemoteClient.uploadEntry(
                new ByteArrayInputStream(new byte[]{1, 2, 3}), client, target.toString(),
                client.stat(target.toString()), bytes -> !cancelled.get()));
        assertArrayEquals(new byte[]{9}, Files.readAllBytes(target));
        assertEquals(1, client.list(root.toString()).size());
    }

    @Test public void recursiveDeletionChecksCancellationBetweenEntries() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path folder = Files.createDirectory(root.resolve("folder"));
        Files.write(folder.resolve("a"), new byte[]{1});
        Files.write(folder.resolve("b"), new byte[]{2});
        LocalClient client = new LocalClient(root.toString());
        AtomicInteger checkpoints = new AtomicInteger();
        assertThrows(RemoteClient.Cancelled.class, () -> client.delete(client.stat(folder.toString()),
                bytes -> checkpoints.incrementAndGet() < 3));
        assertTrue(Files.isDirectory(folder));
        assertEquals(1, client.list(folder.toString()).size());
    }
}
