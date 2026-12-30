package com.ferry.sftp.net;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class StreamFailureTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void unreadableRemoteFileReturnsFailureInsteadOfSuccessHeaders() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path file = Files.write(root.resolve("file"), new byte[]{1});
        LocalClient client = new LocalClient(root.toString()) {
            @Override public InputStream open(String path, long offset) throws IOException {
                throw new IOException("fixture unavailable");
            }
        };
        StreamServer server = new StreamServer();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(server.register(client, client.stat(file.toString()))).openConnection();
            connection.setReadTimeout(2000);
            assertEquals(502, connection.getResponseCode());
        } finally {
            if (connection != null) connection.disconnect();
            server.stop();
        }
    }

    @Test public void seekingStillReturnsOnlyRequestedBytes() throws Exception {
        Path root = temporary.newFolder().toPath();
        Path file = Files.write(root.resolve("file"), new byte[]{1, 2, 3, 4});
        LocalClient client = new LocalClient(root.toString());
        StreamServer server = new StreamServer();
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(server.register(client, client.stat(file.toString()))).openConnection();
            connection.setReadTimeout(2000);
            connection.setRequestProperty("Range", "bytes=1-2");
            assertEquals(206, connection.getResponseCode());
            try (InputStream input = connection.getInputStream()) {
                assertEquals(2, input.read());
                assertEquals(3, input.read());
                assertEquals(-1, input.read());
            }
        } finally {
            if (connection != null) connection.disconnect();
            server.stop();
        }
    }
}
