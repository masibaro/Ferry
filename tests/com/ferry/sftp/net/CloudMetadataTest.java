package com.ferry.sftp.net;

import com.sun.net.httpserver.HttpServer;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class CloudMetadataTest {
    @Test public void providersUseEpochMillisecondsIncludingFractionalSeconds() throws Exception {
        String date = "2026-12-30T10:00:00.123Z";
        long expected = Instant.parse(date).toEpochMilli();
        JSONObject metadata = new JSONObject().put("id", "fixture").put("name", "fixture.txt")
                .put("mimeType", "text/plain").put("modifiedTime", date)
                .put("server_modified", date).put("path_display", "/fixture.txt");
        Method drive = DriveClient.class.getDeclaredMethod("entry", JSONObject.class, String.class);
        drive.setAccessible(true);
        RemoteEntry d = (RemoteEntry) drive.invoke(new DriveClient("", "", ""), metadata, "/");
        Method dropbox = DropboxClient.class.getDeclaredMethod("entry", JSONObject.class);
        dropbox.setAccessible(true);
        RemoteEntry b = (RemoteEntry) dropbox.invoke(null, metadata);
        assertEquals(expected, d.mtime);
        assertEquals(expected, b.mtime);
        assertThrows(java.io.IOException.class, () -> CloudDates.millis("not-a-date"));
    }

    @Test public void duplicateDriveNamesRemainDistinctAcrossClients() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        AtomicInteger refreshes = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String body;
            int status = 200;
            if (path.equals("/token")) {
                refreshes.incrementAndGet();
                body = "{\"access_token\":\"fixture\",\"expires_in\":3600}";
            } else if (path.equals("/drive/v3/files")) {
                body = "{\"files\":[{\"id\":\"a\",\"name\":\"same.txt\",\"size\":\"1\"},"
                        + "{\"id\":\"b\",\"name\":\"same.txt\",\"size\":\"2\"}]}";
            } else if (path.equals("/drive/v3/files/a")) {
                body = "{\"id\":\"a\",\"name\":\"same.txt\",\"size\":\"1\"}";
            } else if (path.equals("/drive/v3/files/b")) {
                body = "{\"id\":\"b\",\"name\":\"same.txt\",\"size\":\"2\"}";
            } else { status = 404; body = "{}"; }
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, data.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(data); }
            exchange.close();
        });
        server.start();
        try {
            DriveClient first = new DriveClient(base, base + "/token", "", "", "fixture");
            List<RemoteEntry> files = first.list("/");
            assertEquals(2, files.size());
            assertNotEquals(files.get(0).path, files.get(1).path);
            DriveClient restored = new DriveClient(base, base + "/token", "", "", "fixture");
            assertEquals(1, restored.stat(files.get(0).path).size);
            assertEquals(2, restored.stat(files.get(1).path).size);
            assertThrows(java.io.IOException.class, () -> restored.stat("/same.txt"));
            assertEquals(2, refreshes.get());
        } finally { server.stop(0); }
    }

    @Test public void retriesSafeMetadataButNeverReplaysMutations() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        AtomicInteger refreshes = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = 200;
            String body = "{}";
            if (path.equals("/token")) {
                refreshes.incrementAndGet();
                body = "{\"access_token\":\"fixture\",\"expires_in\":3600}";
            } else if (path.equals("/metadata")) {
                int attempt = reads.incrementAndGet();
                status = attempt == 1 ? 401 : attempt == 2 ? 503 : 200;
                body = status == 200 ? "{\"ok\":true}" : "{}";
            } else {
                writes.incrementAndGet();
                status = 503;
            }
            byte[] data = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, data.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(data); }
            exchange.close();
        });
        server.start();
        try {
            DriveClient client = new DriveClient(base, base + "/token", "", "", "fixture");
            assertEquals("{\"ok\":true}", client.request(base + "/metadata", "GET", null, null, true));
            assertEquals(3, reads.get());
            assertEquals(2, refreshes.get());
            assertThrows(Http.StatusException.class,
                    () -> client.request(base + "/mutation", "POST", Http.bytes("{}"), "application/json", false));
            assertEquals(1, writes.get());
        } finally { server.stop(0); }
    }

    @Test public void partialResponsesRequireTheExactContentRange() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            if (exchange.getRequestURI().getPath().equals("/wrong")) {
                exchange.getResponseHeaders().add("Content-Range", "bytes 2-4/5");
            }
            byte[] data = new byte[]{3, 4, 5};
            exchange.sendResponseHeaders(206, data.length);
            try (java.io.OutputStream output = exchange.getResponseBody()) { output.write(data); }
            exchange.close();
        });
        server.start();
        try {
            assertThrows(java.io.IOException.class,
                    () -> CloudClient.responseStream(Http.open(base + "/missing", "GET"), 3));
            assertThrows(java.io.IOException.class,
                    () -> CloudClient.responseStream(Http.open(base + "/wrong", "GET"), 3));
        } finally { server.stop(0); }
    }

    @Test public void openingFailedDownloadDisconnectsTheHttpConnection() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean disconnected = new java.util.concurrent.atomic.AtomicBoolean();
        java.net.HttpURLConnection connection = new java.net.HttpURLConnection(new java.net.URL("http://127.0.0.1")) {
            @Override public void disconnect() { disconnected.set(true); }
            @Override public boolean usingProxy() { return false; }
            @Override public void connect() {}
            @Override public int getResponseCode() { return 200; }
            @Override public String getHeaderField(String name) { return null; }
            @Override public java.io.InputStream getInputStream() throws java.io.IOException {
                throw new java.io.IOException("fixture");
            }
        };
        assertThrows(java.io.IOException.class, () -> CloudClient.responseStream(connection, 0));
        assertTrue(disconnected.get());
    }
}
