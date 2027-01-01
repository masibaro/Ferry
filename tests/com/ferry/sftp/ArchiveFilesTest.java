package com.ferry.sftp;

import com.ferry.sftp.net.LocalClient;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class ArchiveFilesTest {
    @Test public void earlyEofDoesNotProduceAReportOfSuccessfulZipCreation() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File source = new File(root, "source.txt");
            Files.write(source.toPath(), new byte[]{1, 2, 3});
            LocalClient shortRead = new LocalClient(root.getPath()) {
                @Override public InputStream open(String path, long offset) {
                    return new ByteArrayInputStream(new byte[]{1});
                }
            };
            assertThrows(IOException.class, () -> ArchiveFiles.writeZip(new File(root, "archive.zip"), shortRead,
                    Arrays.asList(shortRead.stat(source.getPath())), bytes -> true, path -> {}));
        } finally { FileOperationsTest.remove(root); }
    }

    @Test public void cbzUsesValidatedZipExtractionAndConsumesImageContent() throws Exception {
        File root = FileOperationsTest.root();
        try {
            File archive = new File(root, "book.cbz");
            try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(archive))) {
                output.putNextEntry(new ZipEntry("chapter/page2.png"));
                output.write(new byte[]{1, 2, 3});
                output.closeEntry();
            }
            List<String> paths = new ArrayList<>();
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            ArchiveFiles.read(archive, "book.cbz", bytes -> true, (path, dir, data) -> {
                paths.add(String.join("/", path));
                byte[] buffer = new byte[16];
                for (int n; (n = data.read(buffer)) != -1;) received.write(buffer, 0, n);
            });
            assertEquals(Arrays.asList("chapter/page2.png"), paths);
            assertArrayEquals(new byte[]{1, 2, 3}, received.toByteArray());
        } finally { FileOperationsTest.remove(root); }
    }
}
