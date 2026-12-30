package com.ferry.sftp;

import static org.junit.Assert.*;

import java.io.IOException;

import org.json.JSONObject;
import org.junit.Test;

/** Pure validation tests also run without a device/Robolectric dependency download. */
public class SettingsBackupValidationTest {
    private static final String NOTES = "notes:" + "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";
    private JSONObject value(String type, Object value) throws Exception {
        return new JSONObject().put("type", type).put("value", value);
    }

    @Test public void readerTypeConfusionAndNumericOverflowAreRejected() throws Exception {
        JSONObject reader = new JSONObject().put("pdfpos:server:/book", value("string", "9"));
        assertThrows(IOException.class, () -> SettingsBackup.validate(reader, false));
        reader.put("pdfpos:server:/book", value("int", 9));
        reader.put("text_size", value("float", 21.5));
        reader.put(NOTES, value("string", "[]"));
        SettingsBackup.validate(reader, false);
        reader.put(NOTES, value("string", "[{\"location\":\"2:0.45:64:180\",\"label\":\"chapter\",\"text\":\"note\"}]"));
        reader.put("epub:server:/book.epub", value("string", "2:0.45:64:180"));
        SettingsBackup.validate(reader, false);
        reader.put("pdfpos:server:/book", value("int", Long.MAX_VALUE));
        assertThrows(IOException.class, () -> SettingsBackup.validate(reader, false));
        reader.put("pdfpos:server:/book", value("int", 9));
        reader.put(NOTES, value("boolean", true));
        assertThrows(IOException.class, () -> SettingsBackup.validate(reader, false));
    }

    @Test public void unsafeViewerIndexesMarginsAndUnknownKeysAreRejected() throws Exception {
        for (String key : new String[]{"text_theme", "gallery_enhancement", "gallery_split", "epub_theme"}) {
            assertThrows(IOException.class, () -> SettingsBackup.validate(
                    new JSONObject().put(key, value("int", 3)), false));
        }
        assertThrows(IOException.class, () -> SettingsBackup.validate(
                new JSONObject().put("text_side", value("int", 10000)), false));
        assertThrows(IOException.class, () -> SettingsBackup.validate(
                new JSONObject().put("text_size", value("float", 0.01)), false));
        assertThrows(IOException.class, () -> SettingsBackup.validate(
                new JSONObject().put("p:player_view_mode", value("int", 4)), true));
        assertThrows(IOException.class, () -> SettingsBackup.validate(
                new JSONObject().put("password", value("string", "secret")), false));
        assertThrows(IOException.class, () -> SettingsBackup.validate(
                new JSONObject().put(NOTES, value("string", "[{\"location\":\"bad\",\"label\":\"l\",\"text\":\"n\"}]")), false));
    }

    @Test public void viewBackupCannotRestoreCredentialsPinsOrEnableDeviceLock() throws Exception {
        for (String key : new String[]{"servers", "hk:host:22", "app_lock", "password"}) {
            JSONObject views = new JSONObject().put(key, value("string", "forbidden"));
            assertThrows(IOException.class, () -> SettingsBackup.validate(views, true));
        }
        JSONObject views = new JSONObject().put("p:theme", value("int", 2));
        SettingsBackup.validate(views, true);
        views.put("p:theme", value("int", 3));
        assertThrows(IOException.class, () -> SettingsBackup.validate(views, true));
    }

    @Test public void diagnosticsNeverIncludeExceptionMessagesOrPrivatePaths() {
        Throwable error = new IOException("password=secret /private/document token=abcdef",
                new IllegalArgumentException("private-host refresh-token"));
        String report = Diagnostics.describe(error);
        assertTrue(report.contains(IOException.class.getName()));
        assertTrue(report.contains(IllegalArgumentException.class.getName()));
        assertFalse(report.contains("secret"));
        assertFalse(report.contains("/private"));
        assertFalse(report.contains("token"));
        assertFalse(report.contains("private-host"));
    }
}
