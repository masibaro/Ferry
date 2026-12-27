package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Context;
import android.content.Intent;
import com.ferry.sftp.net.Server;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="/root/ferry/AndroidManifest.xml", resourceDir="/root/ferry/res")
public class SettingsTest {
    @Before public void resetStore() throws Exception {
        java.lang.reflect.Field instance = Store.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
    }

    @Test public void serverBackupRestoresProfilesWithoutCredentialsOrOverwriting() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = Store.get(context);
        Server sftp = new Server();
        sftp.name = "문서 서버";
        sftp.host = "example.test";
        sftp.port = 2222;
        sftp.user = "reader";
        sftp.useKey = true;
        sftp.startPath = "/문서";
        Server drive = new Server();
        drive.protocol = Server.GDRIVE;
        drive.host = "client-id";
        drive.port = 0;
        store.saveServer(sftp);
        store.saveServer(drive);
        // Legacy credential fields are still excluded even if device encryption is unavailable.
        JSONArray saved = new JSONArray(context.getSharedPreferences("ferry", 0).getString("servers", "[]"));
        saved.getJSONObject(0).put("password", "test-password").put("key", "test-private-key");
        saved.getJSONObject(1).put("password", "test-refresh-token").put("passphrase", "test-client-secret");
        context.getSharedPreferences("ferry", 0).edit().putString("servers", saved.toString()).commit();
        byte[] backup = store.exportServers();
        JSONArray profiles = new JSONObject(new String(backup, StandardCharsets.UTF_8)).getJSONArray("servers");
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.getJSONObject(i);
            assertFalse(profile.has("password"));
            assertFalse(profile.has("key"));
            assertFalse(profile.has("passphrase"));
        }

        store.deleteServer(sftp.id);
        store.deleteServer(drive.id);
        assertEquals(2, store.importServers(new ByteArrayInputStream(backup)));
        Server restored = store.server(sftp.id);
        assertEquals(sftp.name, restored.name);
        assertEquals(sftp.host, restored.host);
        assertEquals(sftp.port, restored.port);
        assertEquals(sftp.user, restored.user);
        assertEquals(sftp.startPath, restored.startPath);
        assertTrue(restored.useKey);
        assertEquals("", restored.keyText);
        assertEquals(Server.GDRIVE, store.server(drive.id).protocol);
        assertEquals("", store.server(drive.id).password);

        restored.name = "이 휴대폰에서 편집";
        store.saveServer(restored);
        assertEquals(0, store.importServers(new ByteArrayInputStream(backup)));
        assertEquals(restored.name, store.server(sftp.id).name);
    }

    @Test public void invalidServerBackupDoesNotPartiallyImport() throws Exception {
        Store store = Store.get(RuntimeEnvironment.getApplication());
        Server server = new Server();
        server.host = "example.test";
        store.saveServer(server);
        JSONObject backup = new JSONObject(new String(store.exportServers(), StandardCharsets.UTF_8));
        JSONArray profiles = backup.getJSONArray("servers");
        profiles.put(new JSONObject(profiles.getJSONObject(0).toString()).put("protocol", Server.LOCAL));
        store.deleteServer(server.id);
        assertThrows(IOException.class, () -> store.importServers(
                new ByteArrayInputStream(backup.toString().getBytes(StandardCharsets.UTF_8))));
        assertNull(store.server(server.id));
    }

    @Test public void serverBackupUsesAndroidDocumentPicker() {
        SettingsActivity activity = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        Server server = new Server();
        server.host = "example.test";
        Store.get(activity).saveServer(server);
        click(activity, "서버 목록 내보내기");
        Intent export = org.robolectric.Shadows.shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, export.getAction());
        assertEquals("Ferry-servers.json", export.getStringExtra(Intent.EXTRA_TITLE));
        click(activity, "서버 목록 불러오기");
        Intent restore = org.robolectric.Shadows.shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, restore.getAction());
        assertTrue(restore.hasCategory(Intent.CATEGORY_OPENABLE));
    }

    private void click(SettingsActivity activity, String title) {
        ArrayList<android.view.View> matches = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, title, android.view.View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1, matches.size());
        assertTrue(((android.view.View) matches.get(0).getParent().getParent()).performClick());
    }

    @Test public void cacheCleanupPreservesActiveAndRecentlySharedFiles() throws Exception {
        SettingsActivity a = Robolectric.buildActivity(SettingsActivity.class).setup().get();
        File active = CacheFiles.temp(a, "test-", ".tmp");
        File share = ShareProvider.root(a);
        File old = new File(share, "old");
        File recent = new File(share, "recent");
        Files.write(active.toPath(), new byte[100]);
        Files.write(old.toPath(), new byte[200]);
        Files.write(recent.toPath(), new byte[300]);
        assertTrue(old.setLastModified(System.currentTimeMillis() - 172800000L));
        try {
            assertEquals(200, a.clearCache());
            assertFalse(old.exists());
            assertTrue(active.exists());
            assertTrue(recent.exists());
        } finally {
            CacheFiles.remove(active);
        }
    }

    @Test public void cacheIsMeasuredAndCleared() throws Exception {
        var c = Robolectric.buildActivity(SettingsActivity.class).setup();
        SettingsActivity a = c.get();
        File d = new File(a.getCacheDir(), "sub");
        assertTrue(d.mkdirs());
        Files.write(new File(d, "x").toPath(), new byte[1000]);
        assertTrue(a.cacheSize() >= 1000);
        a.getSharedPreferences("ferry_reader", 0).edit().putInt("pdfpos:a:b", 3).putInt("text_fs", 20).commit();
        a.clearReadingPositions();
        assertFalse(a.getSharedPreferences("ferry_reader", 0).contains("pdfpos:a:b"));
        assertTrue(a.getSharedPreferences("ferry_reader", 0).contains("text_fs"));
        a.clearCache();
        assertEquals(0, a.cacheSize());
    }
}
