package com.ferry.sftp.net;

import java.io.IOException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class CloudMutationTest {
    @Test public void driveDoesNotMutateAnObjectInTheFormerParentOrAReplacementAtTheSamePath() throws Exception {
        FakeDrive drive = new FakeDrive();
        drive.item("a", "root", "folder", true);
        drive.item("original", "a", "file", false);
        RemoteEntry approved = drive.list("/folder").get(0);
        drive.item("a", "root", "moved-folder", true);
        drive.item("b", "root", "folder", true);
        assertNull(drive.stat("/folder/file"));
        assertThrows(IOException.class, () -> drive.rename("/folder/file", "/folder/renamed"));

        drive.item("replacement", "b", "file", false);
        assertEquals("replacement", drive.stat("/folder/file").identity);
        assertThrows(IOException.class, () -> drive.deleteFile(approved));
        assertThrows(IOException.class, () -> drive.renameToAbsent("/folder/file", "/folder/renamed", approved));
        assertTrue(drive.mutations.isEmpty());
        drive.deleteFile("/folder/file");
        assertEquals(1, drive.mutations.size());
        assertTrue(drive.mutations.get(0).endsWith("/replacement"));
    }

    @Test public void unsupportedEmptyOnlyDeleteDoesNotMakeARecursiveRequest() {
        FakeDrive drive = new FakeDrive();
        DropboxClient dropbox = new DropboxClient("", "") {
            @Override JSONObject rpc(String endpoint, JSONObject arg) {
                throw new AssertionError("Empty-only deletion must not make a Dropbox request");
            }
        };
        assertThrows(IOException.class, () -> drive.deleteEmptyDir("/folder"));
        assertThrows(IOException.class, () -> dropbox.deleteEmptyDir("/folder"));
        assertTrue(drive.mutations.isEmpty());
    }

    @Test public void cloudCloseDoesNotWaitForARefreshOrAllowTheRefreshToReconnect() throws Exception {
        CountDownLatch refreshing = new CountDownLatch(1), release = new CountDownLatch(1);
        DropboxClient client = new DropboxClient("", "") {
            @Override JSONObject refresh() throws IOException {
                refreshing.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("fixture timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                return Http.json("{\"access_token\":\"fixture\"}");
            }
        };
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> connect = threads.submit(() -> { client.connect(); return null; });
            assertTrue(refreshing.await(5, TimeUnit.SECONDS));
            threads.submit(client::close).get(1, TimeUnit.SECONDS);
            release.countDown();
            ExecutionException failed = assertThrows(ExecutionException.class, () -> connect.get(5, TimeUnit.SECONDS));
            assertTrue(failed.getCause() instanceof IOException);
            assertFalse(client.isConnected());
        } finally {
            release.countDown();
            threads.shutdownNow();
        }
    }

    private static final class FakeDrive extends DriveClient {
        final Map<String, JSONObject> items = new LinkedHashMap<>();
        final List<String> mutations = new ArrayList<>();

        FakeDrive() { super("", "", ""); }

        void item(String id, String parent, String name, boolean dir) throws JSONException {
            items.put(id, new JSONObject().put("id", id).put("parent", parent).put("name", name)
                    .put("mimeType", dir ? FOLDER : "text/plain").put("size", dir ? 0 : 1)
                    .put("version", "1").put("modifiedTime", "2026-01-01T00:00:00Z"));
        }

        @Override JSONObject call(String method, String url, JSONObject body) throws IOException {
            if ("GET".equals(method)) {
                String query = URLDecoder.decode(url, "UTF-8");
                JSONArray matches = new JSONArray();
                for (JSONObject item : items.values()) {
                    if (query.contains("'" + item.optString("parent") + "' in parents")) matches.put(item);
                }
                try {
                    return new JSONObject().put("files", matches);
                } catch (JSONException error) {
                    throw new IOException(error);
                }
            }
            mutations.add(url.substring(0, url.indexOf('?')));
            return new JSONObject();
        }
    }
}
