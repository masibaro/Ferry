package com.ferry.sftp;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import android.content.Context;
import android.content.ContextWrapper;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class TrashFilesTest {
    @Test public void trashRestoresWithoutOverwritingARecreatedOriginal() throws Exception {
        File root = FileOperationsTest.root();
        TrashFiles.Item item = null;
        try {
            File source = new File(root, "data.txt");
            Files.write(source.toPath(), new byte[]{1, 2});
            LocalClient client = new LocalClient(root.getPath());
            Server server = Server.local(root.getPath());
            item = TrashFiles.move(context(root), server, client, client.stat(source.getPath()), () -> {});
            assertFalse(source.exists());
            assertTrue(new File(item.stored).isFile());
            Files.write(source.toPath(), new byte[]{3});
            TrashFiles.Item trashed = item;
            assertThrows(IOException.class, () -> TrashFiles.restore(client, trashed, false, () -> {}));
            String restored = TrashFiles.restore(client, item, true, () -> {});
            assertArrayEquals(new byte[]{3}, Files.readAllBytes(source.toPath()));
            assertArrayEquals(new byte[]{1, 2}, Files.readAllBytes(new File(restored).toPath()));
            assertFalse(item.index.exists());
        } finally {
            if (item != null) Files.deleteIfExists(item.index.toPath());
            FileOperationsTest.remove(root);
        }
    }

    @Test public void deniedRenameNeverFallsBackToPermanentDeletion() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "data.txt");
            Files.write(source.toPath(), new byte[]{1});
            LocalClient client = new LocalClient(root.getPath()) {
                @Override public void rename(String from, String to) throws IOException { throw new IOException("permission denied"); }
            };
            RemoteEntry original = client.stat(source.getPath());
            assertThrows(IOException.class, () -> TrashFiles.move(context(root), Server.local(root.getPath()),
                    client, original, () -> {}));
            assertArrayEquals(new byte[]{1}, Files.readAllBytes(source.toPath()));
        } finally { FileOperationsTest.remove(root); }
    }

    private Context context(File root) {
        return new ContextWrapper(null) {
            @Override public File getFilesDir() { return new File(root, "private"); }
        };
    }
}
