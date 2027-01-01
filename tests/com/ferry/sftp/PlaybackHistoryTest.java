package com.ferry.sftp;

import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.VideoView;
import com.ferry.sftp.net.LocalClient;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowVideoView;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class PlaybackHistoryTest {
    @Test public void videoIsConfiguredWhileSubtitleDirectoryIsStillLoading() throws Exception {
        checkFolderSubtitles(true);
    }

    @Test public void differentlyNamedSubtitlesAreSelectableWithoutBeingAutoSelected() throws Exception {
        checkFolderSubtitles(false);
    }

    private void checkFolderSubtitles(boolean hasMatch) throws Exception {
        Store store = Store.get(RuntimeEnvironment.getApplication());
        Server profile = new Server();
        profile.host = "fixture.invalid";
        store.saveServer(profile);
        CountDownLatch listing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        byte[] caption = "1\n00:00:00,000 --> 00:00:02,000\nFixture\n".getBytes(StandardCharsets.UTF_8);
        cacheMediaClient(profile.id, new LocalClient(".") {
            @Override public RemoteEntry stat(String path) {
                return new RemoteEntry("movie.mp4", path, false);
            }

            @Override public List<RemoteEntry> list(String path) throws IOException {
                listing.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IOException(error);
                }
                assertEquals("/videos", path);
                List<RemoteEntry> entries = new ArrayList<>();
                for (int i = 0; i < 32; i++) {
                    entries.add(new RemoteEntry("episode-" + i + ".kor.srt", "/videos/episode-" + i + ".kor.srt", false));
                }
                RemoteEntry manual = new RemoteEntry("extra-captions.SRT", "/videos/extra-captions.SRT", false);
                manual.size = caption.length;
                entries.add(manual);
                entries.add(new RemoteEntry("directory.srt", "/videos/directory.srt", true));
                entries.add(new RemoteEntry("notes.txt", "/videos/notes.txt", false));
                if (hasMatch) {
                    RemoteEntry subtitle = new RemoteEntry("movie.en.srt", "/videos/movie.en.srt", false);
                    subtitle.size = caption.length;
                    entries.add(subtitle);
                }
                return entries;
            }

            @Override public InputStream open(String path, long offset) throws IOException {
                if (offset != 0 || !List.of("/videos/movie.en.srt", "/videos/extra-captions.SRT").contains(path)) {
                    throw new IOException("Unexpected fixture read: " + path);
                }
                return new ByteArrayInputStream(caption);
            }
        });
        Intent intent = new Intent().putExtra(InAppStream.SERVER, profile.id).putExtra(InAppStream.PATH, "/videos/movie.mp4");
        boolean streamsLeaked;
        try (var controller = Robolectric.buildActivity(PlayerActivity.class, intent).setup()) {
            PlayerActivity activity = controller.get();
            awaitStream(activity, null);
            assertTrue(listing.await(3, TimeUnit.SECONDS));
            VideoView video = (VideoView) playerField(activity, "video");
            assertNotNull(Shadows.shadowOf(video).getOnPreparedListener());
            View subtitles = (View) playerField(activity, "subtitleButton");
            assertEquals(View.GONE, subtitles.getVisibility());
            release.countDown();
            for (int i = 0; i < 150 && subtitles.getVisibility() != View.VISIBLE; i++) {
                ShadowLooper.idleMainLooper();
                if (subtitles.getVisibility() != View.VISIBLE) Thread.sleep(20);
            }
            assertEquals(View.VISIBLE, subtitles.getVisibility());
            String[] names = (String[]) playerField(activity, "subNames");
            assertEquals(hasMatch ? 34 : 33, names.length);
            assertEquals(hasMatch ? 0 : -1, playerField(activity, "subIndex"));
            if (hasMatch) assertEquals("movie.en.srt", names[0]);
            assertTrue(subtitles.performClick());
            assertTrue(subtitleDialogLabel(hasMatch ? "movie.en.srt" : "자막 끔").performClick());
            View manual = subtitleDialogLabel("extra-captions.SRT");
            assertTrue(((View) manual.getParent()).performClick());
            assertEquals("extra-captions.SRT", playerField(activity, "subtitleChoice"));
            assertEquals("extra-captions.SRT", names[(int) playerField(activity, "subIndex")]);
        } finally {
            release.countDown();
            streamsLeaked = App.STREAMS.hasItems();
            App.STREAMS.stop();
            App.drop(profile.id);
            store.deleteServer(profile.id);
        }
        assertFalse("Playback leaked stream registrations", streamsLeaked);
    }

    private static View subtitleDialogLabel(String label) {
        View dialog = ShadowDialog.getLatestDialog().getWindow().getDecorView();
        ArrayList<View> matches = new ArrayList<>();
        dialog.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1, matches.size());
        return matches.get(0);
    }

    @Test public void expiredAndRestoredPlaybackResolveFreshStreamsAndKeepTheResumePosition() throws Exception {
        PlaybackHistory history = new PlaybackHistory(RuntimeEnvironment.getApplication());
        Store store = Store.get(RuntimeEnvironment.getApplication());
        history.clear();
        Server profile = new Server();
        profile.host = "fixture.invalid";
        store.saveServer(profile);
        cacheMediaClient(profile.id);
        history.start(profile.id, "/movie.mp4", 42000);
        history.start("two", "/movie.mp4", 12000);
        Intent intent = new Intent().putExtra(InAppStream.SERVER, profile.id).putExtra(InAppStream.PATH, "/movie.mp4");
        Bundle saved = new Bundle();
        try {
            var before = Robolectric.buildActivity(PlayerActivity.class, intent).setup();
            InAppStream.Source renewed;
            try {
                var original = awaitStream(before.get(), null);
                App.STREAMS.stop();
                VideoView video = (VideoView) playerField(before.get(), "video");
                Shadows.shadowOf(video).getOnErrorListener().onError(null, MediaPlayer.MEDIA_ERROR_UNKNOWN,
                        MediaPlayer.MEDIA_ERROR_IO);
                assertTrue(((View) playerField(before.get(), "retryButton")).performClick());
                renewed = awaitStream(before.get(), original);
                assertNotEquals(original.url, renewed.url);
                before.saveInstanceState(saved);
            } finally {
                before.pause().stop().destroy();
            }
            assertFalse(App.STREAMS.hasItems());
            App.STREAMS.stop();
            App.drop(profile.id);
            cacheMediaClient(profile.id);

            var after = Robolectric.buildActivity(PlayerActivity.class, intent).setup(saved);
            MediaPlayer mp = new MediaPlayer();
            try {
                assertNotEquals(renewed.url, awaitStream(after.get(), null).url);
                VideoView video = (VideoView) playerField(after.get(), "video");
                ShadowVideoView shadow = Shadows.shadowOf(video);
                shadow.setDuration(90000);
                org.robolectric.shadows.util.DataSource source = org.robolectric.shadows.util.DataSource.toDataSource("test.mp4");
                org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(source,
                        new org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(90000, 0));
                mp.setDataSource("test.mp4");
                mp.prepare();
                shadow.getOnPreparedListener().onPrepared(mp);
                assertEquals(42000, video.getCurrentPosition());
                assertEquals(profile.id, history.entries().get(0).serverId);
                Shadows.shadowOf(mp).invokeSeekCompleteListener();
                video.seekTo(50000);
                after.pause();
                assertEquals(50000, history.position(profile.id, "/movie.mp4"));
                shadow.getOnCompletionListener().onCompletion(mp);
                assertEquals(0, history.position(profile.id, "/movie.mp4"));
                assertEquals(12000, history.position("two", "/movie.mp4"));
            } finally {
                after.stop().destroy();
                mp.release();
            }
        } finally {
            App.STREAMS.stop();
            App.drop(profile.id);
            store.deleteServer(profile.id);
        }
    }

    private static void cacheMediaClient(String id) throws Exception {
        cacheMediaClient(id, new LocalClient(".") {
            @Override public RemoteEntry stat(String path) {
                return "/movie.mp4".equals(path) ? new RemoteEntry("movie.mp4", path, false) : null;
            }

            @Override public List<RemoteEntry> list(String path) { return List.of(); }
        });
    }

    @SuppressWarnings("unchecked")
    private static void cacheMediaClient(String id, RemoteClient client) throws Exception {
        Field field = App.class.getDeclaredField("CLIENTS");
        field.setAccessible(true);
        synchronized (App.class) {
            ((Map<String, RemoteClient>) field.get(null)).put(id, client);
        }
    }

    private static Object playerField(PlayerActivity player, String name) throws Exception {
        Field field = PlayerActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(player);
    }

    private static InAppStream.Source awaitStream(PlayerActivity activity, InAppStream.Source previous) throws Exception {
        for (int i = 0; i < 150; i++) {
            ShadowLooper.idleMainLooper();
            InAppStream.Source source = (InAppStream.Source) playerField(activity, "stream");
            if (source != null && source != previous) return source;
            Thread.sleep(20);
        }
        throw new AssertionError("The player did not resolve a fresh stream");
    }

    @Test public void historyScreenShowsPathAndResumeTime() {
        PlaybackHistory history = new PlaybackHistory(RuntimeEnvironment.getApplication());
        history.clear();
        history.start(Server.LOCAL_ID, "/Movies/example.mp4", 65000);
        PlaybackHistoryActivity activity = Robolectric.buildActivity(PlaybackHistoryActivity.class).setup().get();
        View root = activity.getWindow().getDecorView();
        for (String text : new String[]{"example.mp4", "/Movies", "1:05부터 이어보기"}) {
            ArrayList<View> views = new ArrayList<>();
            root.findViewsWithText(views, text, View.FIND_VIEWS_WITH_TEXT);
            assertEquals(text, 1, views.size());
        }
    }

    @Test public void clearingReadingHistoryDisclosesThatTheReadingPositionStays() {
        android.content.Context context = RuntimeEnvironment.getApplication();
        PlaybackHistory reading = new PlaybackHistory(context, PlaybackHistory.READ);
        reading.startReading(Server.LOCAL_ID, "/fixture.txt", 42, "text");
        var positions = context.getSharedPreferences("ferry_reader", 0);
        String offset = "off:" + Server.LOCAL_ID + ":/fixture.txt";
        positions.edit().putInt(offset, 450).apply();
        Bundle state = new Bundle();
        state.putInt("tab", 1);
        var controller = Robolectric.buildActivity(PlaybackHistoryActivity.class).setup(state);
        try {
            View remove = labelled(controller.get().getWindow().getDecorView(), "독서 기록 지우기");
            assertNotNull(remove);
            assertTrue(remove.performClick());
            View dialog = ShadowDialog.getLatestDialog().getWindow().getDecorView();
            var messages = new ArrayList<View>();
            dialog.findViewsWithText(messages, "읽던 위치는 남으며 설정에서 따로 지울 수 있어요", View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, messages.size());
            View confirm = labelled(dialog, "삭제");
            assertNotNull(confirm);
            assertTrue(confirm.performClick());
            assertTrue(reading.entries().isEmpty());
            assertEquals(450, positions.getInt(offset, 0));
        } finally {
            controller.pause().stop().destroy();
        }
    }

    private static View labelled(View view, String label) {
        if (label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())
                || view instanceof TextView && label.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = labelled(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void readerOverrideAndMangaHalfSurviveProgressUpdates() {
        android.content.Context context = RuntimeEnvironment.getApplication();
        PlaybackHistory reading = new PlaybackHistory(context, PlaybackHistory.READ);
        reading.startReading("one", "/manual.epub", 0, "text");
        reading.checkpoint("one", "/manual.epub", 45);
        assertEquals("text", reading.entries().get(0).reader);
        assertEquals(45, reading.entries().get(0).position);
        PlaybackHistory manga = new PlaybackHistory(context, PlaybackHistory.MANGA);
        manga.startFolder("one", "/book/01.png", 1, 0);
        manga.startFolder("one", "/book/02.png", 2, 1, 2);
        assertEquals(1, manga.entries().size());
        assertEquals("/book/02.png", manga.entries().get(0).path);
        assertEquals(1, manga.entries().get(0).half);
        assertEquals(2, manga.entries().get(0).split);
    }

    @Test public void disablingHistoryStopsNewEntriesAndCheckpointsButAllowsClearing() {
        android.content.Context context = RuntimeEnvironment.getApplication();
        Store settings = Store.get(context);
        PlaybackHistory history = new PlaybackHistory(context);
        history.clear();
        settings.setPref("privacy_history", 1);
        history.start("one", "/movie.mp4", 12000);
        settings.setPref("privacy_history", 0);
        try {
            history.checkpoint("one", "/movie.mp4", 24000);
            history.start("one", "/other.mp4", 1000);
            new PlaybackHistory(context, PlaybackHistory.READ).startReading("one", "/private.txt", 5, "text");
            new PlaybackHistory(context, PlaybackHistory.MANGA).startFolder("one", "/private/01.jpg", 1);
            assertEquals(12000, history.position("one", "/movie.mp4"));
            assertEquals(1, history.entries().size());
            assertFalse(new PlaybackHistory(context, PlaybackHistory.READ).entries().stream()
                    .anyMatch(entry -> entry.path.equals("/private.txt")));
            assertFalse(new PlaybackHistory(context, PlaybackHistory.MANGA).entries().stream()
                    .anyMatch(entry -> entry.path.equals("/private/01.jpg")));
            history.clear();
            assertTrue(history.entries().isEmpty());
        } finally {
            settings.setPref("privacy_history", 1);
        }
    }
}
