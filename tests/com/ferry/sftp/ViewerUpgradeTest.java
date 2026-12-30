package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.SharedPreferences;
import android.graphics.Matrix;
import android.graphics.RectF;

import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class ViewerUpgradeTest {
    @Test public void originalCacheReusesValidatedBytesAndNeverDeletesLeases() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        Server server = Store.get(context).server(Server.LOCAL_ID);
        App.drop(server.id);
        File root = new File(server.startPath);
        assertTrue(root.isDirectory() || root.mkdirs());
        File image = new File(root, "original-cache-test.png");
        Files.write(image.toPath(), new byte[]{1, 2, 3, 4});
        assertTrue(image.setLastModified(System.currentTimeMillis() - 5000));
        RemoteEntry entry = App.connected(context, server).stat(image.getPath());
        try (OriginalImageCache.Lease first = OriginalImageCache.acquire(context, server, entry, () -> false);
             OriginalImageCache.Lease second = OriginalImageCache.acquire(context, server, entry, () -> false)) {
            assertEquals(first.file, second.file);
            OriginalImageCache.trim();
            assertTrue(first.file.isFile());
            CacheFiles.clear(context.getCacheDir());
            assertTrue(first.file.isFile());
            Files.write(image.toPath(), new byte[]{9, 8, 7, 6, 5});
            assertThrows(IOException.class, () -> OriginalImageCache.acquire(context, server, entry, () -> false));
        } finally {
            OriginalImageCache.trim();
            Files.deleteIfExists(image.toPath());
        }
    }

    @Test public void rotatedOriginalCoordinatesStayInsideOrientedImage() {
        Matrix rotate = new Matrix();
        rotate.setValues(ZoomImageTiles.orientation(6, 400, 200));
        RectF bounds = new RectF(0, 0, 400, 200);
        rotate.mapRect(bounds);
        assertEquals(new RectF(0, 0, 200, 400), bounds);
        float[] topLeft = {0, 0};
        rotate.mapPoints(topLeft);
        assertArrayEquals(new float[]{200, 0}, topLeft, .001f);
        Matrix inverse = new Matrix();
        assertTrue(rotate.invert(inverse));
        inverse.mapPoints(topLeft);
        assertArrayEquals(new float[]{0, 0}, topLeft, .001f);
    }

    @Test public void notesRoundTripAreContentKeyedAndRejectCorruptOrOversizeRecords() throws Exception {
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("ferry_reader", 0);
        String key = ReaderNotes.key("epub", "server", "/book", "original-hash");
        assertNotEquals(key, ReaderNotes.key("epub", "server", "/book", "changed-hash"));
        ReaderNotes.write(prefs, key, Arrays.asList(new ReaderNotes.Note("2:0.5:3:7", "3장", "First\nsecond")));
        assertEquals("2:0.5:3:7", ReaderNotes.read(prefs, key).get(0).location);
        assertEquals("First\nsecond", ReaderNotes.read(prefs, key).get(0).text);
        assertThrows(IOException.class, () -> ReaderNotes.write(prefs, key,
                Arrays.asList(new ReaderNotes.Note("0", "1쪽", "x".repeat(ReaderNotes.TEXT_LIMIT + 1)))));
        var many = new ArrayList<ReaderNotes.Note>();
        for (int i = 0; i <= ReaderNotes.COUNT_LIMIT; i++) many.add(new ReaderNotes.Note("0", "", "note"));
        assertThrows(IOException.class, () -> ReaderNotes.write(prefs, key, many));
        prefs.edit().putString(key, "broken").commit();
        assertThrows(IOException.class, () -> ReaderNotes.read(prefs, key));
        prefs.edit().remove(key).commit();
    }

    @Test public void playerErrorsDistinguishTransportFromUnsupportedCodec() {
        assertTrue(PlayerActivity.playbackError(1, -1004).contains("연결"));
        assertTrue(PlayerActivity.playbackError(1, -1010).contains("코덱"));
        assertTrue(PlayerActivity.playbackError(100, 0).contains("미디어 서비스"));
    }

    @Test public void cbzConsumesIgnoredFilesAndRejectsTraversalAndEntryOverflow() throws Exception {
        File cache = RuntimeEnvironment.getApplication().getCacheDir();
        File zip = new File(cache, "cbz-test.zip"), root = new File(cache, "cbz-test-root");
        assertTrue(root.isDirectory() || root.mkdirs());
        try {
            try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
                output.putNextEntry(new ZipEntry("chapter/page01.png"));
                output.write(new byte[]{1, 2, 3}); output.closeEntry();
                output.putNextEntry(new ZipEntry("readme.txt"));
                output.write("ignored but CRC checked".getBytes(StandardCharsets.UTF_8)); output.closeEntry();
            }
            var images = ArchivePreview.extract(zip, root, () -> false);
            assertEquals(1, images.size());
            assertEquals("chapter/page01.png", images.get(0).name);
            assertEquals(1, ArchivePreview.rebuild(root).size());
            assertFalse(new File(root, "readme.txt").exists());
            try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
                output.putNextEntry(new ZipEntry("../escape.png"));
                output.write(1); output.closeEntry();
            }
            assertThrows(IOException.class, () -> ArchivePreview.extract(zip, root, () -> false));
            assertFalse(new File(cache, "escape.png").exists());
            try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
                for (int i = 0; i < 2001; i++) {
                    output.putNextEntry(new ZipEntry("ignored" + i + ".txt")); output.closeEntry();
                }
            }
            assertThrows(IOException.class, () -> ArchivePreview.extract(zip, root, () -> false));
        } finally {
            CacheFiles.remove(root); Files.deleteIfExists(zip.toPath());
        }
    }

    @Test public void epubChapterResponseBlocksInlineScriptsWithoutChangingBookMarkup() throws Exception {
        File chapter = new File(RuntimeEnvironment.getApplication().getCacheDir(), "csp-chapter.xhtml");
        String markup = "<html><body onload=\"alert(1)\"><script>alert(2)</script><p>Book text</p></body></html>";
        Files.writeString(chapter.toPath(), markup);
        try {
            var response = EpubActivity.chapterResponse(chapter);
            String policy = response.getResponseHeaders().get("Content-Security-Policy");
            assertTrue(policy.contains("script-src 'none'"));
            assertTrue(policy.contains("connect-src 'none'"));
            assertTrue(policy.contains("object-src 'none'"));
            try (var input = response.getData()) {
                assertEquals(markup, new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        } finally { Files.deleteIfExists(chapter.toPath()); }
    }

    @Test public void restoredArchiveIsRepinnedAgainstCacheClearingAndReleasedOnClose() throws Exception {
        File cache = RuntimeEnvironment.getApplication().getCacheDir();
        File restored = new File(cache, "cbz-restored-fixture");
        assertTrue(restored.mkdir());
        Files.write(new File(restored, "page.png").toPath(), new byte[]{1, 2, 3});
        File owned = ArchivePreview.retain(restored);
        try {
            assertFalse(restored.exists());
            assertEquals(owned, ArchivePreview.retain(owned));
            CacheFiles.clear(cache);
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(new File(owned, "page.png").toPath()));
        } finally { ArchivePreview.release(owned); }
        assertFalse(owned.exists());
    }

    @Test public void privateStreamingNotificationIsSecretAndNeverUsesFilename() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("ferry", 0);
        boolean existed = prefs.contains("p:private_notifications");
        int previous = prefs.getInt("p:private_notifications", 0);
        prefs.edit().putInt("p:private_notifications", 1).commit();
        Store.get(RuntimeEnvironment.getApplication()).setPref("private_notifications", 1);
        var service = org.robolectric.Robolectric.buildService(KeepAliveService.class).create().startCommand(0, 1);
        try {
            var notification = org.robolectric.Shadows.shadowOf(service.get()).getLastForegroundNotification();
            assertEquals(android.app.Notification.VISIBILITY_SECRET, notification.visibility);
            assertEquals("Ferry", notification.extras.getString(android.app.Notification.EXTRA_TITLE));
            assertEquals("미디어 재생 중", notification.extras.getString(android.app.Notification.EXTRA_TEXT));
            prefs.edit().putInt("p:private_notifications", 0).commit();
            Store.get(RuntimeEnvironment.getApplication()).setPref("private_notifications", 0);
            service.startCommand(0, 2);
            notification = org.robolectric.Shadows.shadowOf(service.get()).getLastForegroundNotification();
            assertEquals(android.app.Notification.VISIBILITY_PRIVATE, notification.visibility);
        } finally {
            service.destroy();
            if (existed) Store.get(RuntimeEnvironment.getApplication()).setPref("private_notifications", previous);
            else prefs.edit().remove("p:private_notifications").commit();
        }
    }
}
