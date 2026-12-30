package com.ferry.sftp;

import static org.junit.Assert.*;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteClient;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

import org.junit.Test;

public class TextDocumentTest {
    @Test public void saveAsPreservesEncodingAndRefusesExistingOrStaleOriginal() throws Exception {
        File root = new File("build/tests/text-save-as-" + UUID.randomUUID()).getAbsoluteFile();
        assertTrue(root.mkdirs());
        LocalClient client = new LocalClient(root.getPath());
        File source = new File(root, "source.txt"), copy = new File(root, "copy.txt"), rejected = new File(root, "rejected.txt");
        byte[] original = "\ufeffhello\r\nworld".getBytes(StandardCharsets.UTF_16LE);
        try {
            Files.write(source.toPath(), original);
            TextDocument document = TextDocument.decode(original).editable;
            assertNotNull(document);
            assertNotNull(document.save(client, source.getPath(), "changed\nworld", copy.getPath(), n -> true, () -> false));
            assertArrayEquals(original, Files.readAllBytes(source.toPath()));
            assertArrayEquals("\ufeffchanged\r\nworld".getBytes(StandardCharsets.UTF_16LE), Files.readAllBytes(copy.toPath()));
            assertThrows(IOException.class, () -> document.save(client, source.getPath(), "overwrite", copy.getPath(), n -> true, () -> false));
            Files.writeString(source.toPath(), "externally changed");
            assertThrows(IOException.class, () -> document.save(client, source.getPath(), "unsafe", rejected.getPath(), n -> true, () -> false));
            assertFalse(rejected.exists());
        } finally {
            for (File file : root.listFiles()) Files.delete(file.toPath());
            Files.delete(root.toPath());
        }
    }

    @Test public void cancelledStagingLeavesOriginalAndNoTemporaryRemoteFile() throws Exception {
        File root = new File("build/tests/text-cancel-" + UUID.randomUUID()).getAbsoluteFile();
        assertTrue(root.mkdirs());
        LocalClient client = new LocalClient(root.getPath());
        File source = new File(root, "source.txt");
        byte[] original = "original".getBytes(StandardCharsets.UTF_8);
        try {
            Files.write(source.toPath(), original);
            TextDocument document = TextDocument.decode(original).editable;
            assertThrows(RemoteClient.Cancelled.class, () -> document.save(client, source.getPath(), "changed", null,
                    n -> n == 0, () -> false));
            assertArrayEquals(original, Files.readAllBytes(source.toPath()));
            assertArrayEquals(new String[]{"source.txt"}, root.list());
            assertThrows(IOException.class, () -> document.encode("가".repeat(TextDocument.EDIT_LIMIT / 3 + 1)));
        } finally {
            for (File file : root.listFiles()) Files.delete(file.toPath());
            Files.delete(root.toPath());
        }
    }
}
