package com.ferry.sftp;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.graphics.Insets;
import android.view.View;
import android.view.WindowInsets;

import com.ferry.sftp.net.Server;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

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
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class SettingsUpgradeTest {
    private static final String NOTES = "notes:" + "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
    private Context context;
    private Store store;

    @Before public void reset() throws Exception {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("ferry", 0).edit().clear().commit();
        context.getSharedPreferences("ferry_reader", 0).edit().clear().commit();
        java.lang.reflect.Field instance = Store.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
        store = Store.get(context);
    }

    @Test public void completeBackupRestoresFavoritesNotesAndTypedPreferencesWithoutSecrets() throws Exception {
        Server server = new Server();
        server.host = "host.test";
        server.group = "Books";
        server.connectTimeoutSeconds = 42;
        server.readTimeoutSeconds = 90;
        server.ftpEncoding = "EUC-KR";
        server.ftpPassive = false;
        store.saveServer(server);
        store.toggleFavorite(server.id, "/book", "책");
        store.setPref("theme", 2);
        store.setPref("server_order", 2);
        context.getSharedPreferences("ferry_reader", 0).edit()
                .putInt("pdfpos:" + server.id + ":/book", 9).putFloat("text_size", 21.5f)
                .putString(NOTES, "[{\"location\":\"9\",\"label\":\"p10\",\"text\":\"note\"}]").commit();
        JSONArray saved = new JSONArray(context.getSharedPreferences("ferry", 0).getString("servers", "[]"));
        saved.getJSONObject(0).put("password", "secret-pass").put("key", "secret-key").put("passphrase", "secret-token");
        context.getSharedPreferences("ferry", 0).edit().putString("servers", saved.toString())
                .putString("hk:host.test:22", "trusted-pin").putBoolean("app_lock", true).commit();
        byte[] backup = store.exportSettings();
        String text = new String(backup, StandardCharsets.UTF_8);
        assertFalse(text.contains("secret-"));
        assertFalse(text.contains("trusted-pin"));
        assertFalse(text.contains("app_lock"));
        context.getSharedPreferences("ferry", 0).edit().clear().commit();
        context.getSharedPreferences("ferry_reader", 0).edit().clear().commit();
        assertEquals(1, store.importServers(new ByteArrayInputStream(backup)));
        Server restored = store.server(server.id);
        assertEquals("", restored.password);
        assertEquals("Books", restored.group);
        assertEquals(42, restored.connectTimeoutSeconds);
        assertFalse(restored.legacySshRsa);
        assertFalse(restored.ftpPassive);
        assertEquals("EUC-KR", restored.ftpEncoding);
        assertEquals("/book", store.favorites().get(0).path);
        assertEquals(2, store.pref("theme", 0));
        assertEquals(2, store.pref("server_order", 0));
        assertEquals(21.5f, context.getSharedPreferences("ferry_reader", 0).getFloat("text_size", 0), 0);
        assertTrue(context.getSharedPreferences("ferry_reader", 0).getString(NOTES, "").contains("note"));
        assertNull(store.get("host.test:22"));
        assertFalse(Privacy.enabled(context));
    }

    @Test public void malformedBackupCannotImportAValidServerBeforeInvalidSettings() throws Exception {
        Server server = new Server();
        server.host = "new.test";
        store.saveServer(server);
        JSONObject backup = new JSONObject(new String(store.exportSettings(), StandardCharsets.UTF_8));
        store.deleteServer(server.id);
        backup.getJSONObject("reader").put("text_fs", new JSONObject().put("type", "string").put("value", "bad"));
        assertThrows(IOException.class, () -> store.importServers(new ByteArrayInputStream(
                backup.toString().getBytes(StandardCharsets.UTF_8))));
        assertNull(store.server(server.id));
        assertEquals(0, context.getSharedPreferences("ferry_reader", 0).getAll().size());
        backup.put("version", 3);
        assertThrows(IOException.class, () -> store.importServers(new ByteArrayInputStream(
                backup.toString().getBytes(StandardCharsets.UTF_8))));
        var prefs = context.getSharedPreferences("ferry", 0);
        prefs.edit().putString("favs", "{broken").commit();
        try {
            assertThrows(org.json.JSONException.class, () -> store.exportSettings());
        } finally {
            prefs.edit().remove("favs").commit();
        }
    }

    @Test public void oldProfilesPreserveLegacyRsaButNewProfilesDisableIt() throws Exception {
        Server server = new Server();
        server.host = "old.test";
        store.saveServer(server);
        JSONArray profiles = new JSONArray(context.getSharedPreferences("ferry", 0).getString("servers", "[]"));
        profiles.getJSONObject(0).remove("legacySshRsa");
        context.getSharedPreferences("ferry", 0).edit().putString("servers", profiles.toString()).commit();
        assertTrue(store.server(server.id).legacySshRsa);
        assertTrue(new JSONArray(context.getSharedPreferences("ferry", 0).getString("servers", "[]"))
                .getJSONObject(0).getBoolean("legacySshRsa"));
        assertFalse(new Server().legacySshRsa);
    }

    @Test public void recoveryDescriptorAndAtomicRetryClaimSurviveProcessRestart() throws Exception {
        Store.Rec interrupted = new Store.Rec();
        interrupted.id = UUID.randomUUID().toString();
        interrupted.kind = "download";
        interrupted.serverId = UUID.randomUUID().toString();
        interrupted.path = "/source";
        interrupted.destination = "content://documents/tree/target";
        interrupted.status = Store.Rec.RUNNING;
        assertTrue(store.saveTransfer(interrupted));
        java.lang.reflect.Field instance = Store.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
        store = Store.get(context);
        Store.Rec recovered = store.history().get(0);
        assertEquals(Store.Rec.INTERRUPTED, recovered.status);
        assertEquals("/source", recovered.path);
        Store.Rec replacement = new Store.Rec();
        replacement.id = UUID.randomUUID().toString();
        replacement.kind = recovered.kind;
        replacement.serverId = recovered.serverId;
        replacement.path = recovered.path;
        replacement.destination = recovered.destination;
        replacement.status = Store.Rec.QUEUED;
        assertTrue(store.claimTransferRetry(recovered.id, replacement));
        assertFalse(store.claimTransferRetry(recovered.id, replacement));
        assertEquals("", store.history().get(0).kind);
        instance.set(null, null);
        store = Store.get(context);
        Store.Rec retry = store.history().get(0);
        assertEquals(replacement.id, retry.id);
        assertEquals("download", retry.kind);
        assertEquals(recovered.destination, retry.destination);
        assertEquals("", store.history().get(1).kind);
    }

    @Test public void interruptedSettingsRestoreFinishesBeforeReadersStart() throws Exception {
        JSONObject reader = new JSONObject().put("text_fs", new JSONObject().put("type", "int").put("value", 22));
        context.getSharedPreferences("ferry", 0).edit().putString("settings_reader_restore", reader.toString()).commit();
        java.lang.reflect.Field instance = Store.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, null);
        Store.get(context);
        assertEquals(22, context.getSharedPreferences("ferry_reader", 0).getInt("text_fs", 0));
        assertFalse(context.getSharedPreferences("ferry", 0).contains("settings_reader_restore"));
    }

    @Test public void privacySkipsNewCompletedRecordsAndDiagnosticsOmitExceptionMessages() {
        store.setPref("privacy_history", 0);
        Store.Rec record = new Store.Rec();
        record.id = UUID.randomUUID().toString();
        record.name = "private-book";
        assertTrue(store.finishTransfer(record));
        assertTrue(store.history().isEmpty());
        String report = Diagnostics.describe(new IOException("password=secret /private/path token=abcd"));
        assertFalse(report.contains("password"));
        assertFalse(report.contains("/private"));
        assertFalse(report.contains("abcd"));
        assertTrue(report.contains(IOException.class.getName()));
        assertFalse(SecurityPrompts.confirmHost("host.test:22", "SHA256:test"));
    }

    @Test public void universalInsetsPreservePaddingAndDoNotAccumulateAcrossResume() {
        int originalTarget = context.getApplicationInfo().targetSdkVersion;
        context.getApplicationInfo().targetSdkVersion = 34;
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        try {
            activity.getApplicationInfo().targetSdkVersion = 35;
            View root = activity.findViewById(android.R.id.content);
            root.setPadding(2, 3, 4, 5);
            WindowInsetsSafety.apply(activity);
            WindowInsets first = new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 24, 0, 20))
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.of(7, 0, 0, 0)).build();
            root.dispatchApplyWindowInsets(first);
            assertEquals(9, root.getPaddingLeft());
            assertEquals(27, root.getPaddingTop());
            assertEquals(25, root.getPaddingBottom());
            WindowInsetsSafety.apply(activity);
            root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.systemBars(), Insets.of(0, 10, 0, 8)).build());
            assertEquals(2, root.getPaddingLeft());
            assertEquals(13, root.getPaddingTop());
            assertEquals(13, root.getPaddingBottom());
        } finally {
            activity.getApplicationInfo().targetSdkVersion = originalTarget;
            activity.finish();
        }
    }
}
