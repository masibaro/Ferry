package com.ferry.sftp;

import android.content.Intent;
import android.media.MediaPlayer;
import android.view.View;
import android.widget.VideoView;
import com.ferry.sftp.net.Server;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowVideoView;
import java.lang.reflect.Field;
import java.util.ArrayList;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class PlaybackHistoryTest {
    @Test public void resumeSeeksAndCompletionClearsPosition() throws Exception {
        PlaybackHistory history = new PlaybackHistory(RuntimeEnvironment.getApplication());
        history.clear();
        history.start("one", "/movie.mp4", 42000);
        history.start("two", "/movie.mp4", 12000);
        Intent intent = new Intent().putExtra(InAppStream.SERVER, "one").putExtra(InAppStream.PATH, "/movie.mp4")
                .putExtra("url", "http://127.0.0.1:1/movie.mp4");
        org.robolectric.android.controller.ActivityController<PlayerActivity> controller =
                Robolectric.buildActivity(PlayerActivity.class, intent).setup();
        PlayerActivity player = controller.get();
        Field field = PlayerActivity.class.getDeclaredField("video");
        field.setAccessible(true);
        VideoView video = (VideoView) field.get(player);
        ShadowVideoView shadow = Shadows.shadowOf(video);
        shadow.setDuration(90000);
        MediaPlayer mp = new MediaPlayer();
        org.robolectric.shadows.util.DataSource source = org.robolectric.shadows.util.DataSource.toDataSource("test.mp4");
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(source,
                new org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(90000, 0));
        mp.setDataSource("test.mp4");
        mp.prepare();
        shadow.getOnPreparedListener().onPrepared(mp);
        assertEquals(42000, video.getCurrentPosition());
        assertEquals("one", history.entries().get(0).serverId);
        Shadows.shadowOf(mp).invokeSeekCompleteListener();
        video.seekTo(50000);
        controller.pause();
        assertEquals(50000, new PlaybackHistory(player).position("one", "/movie.mp4"));
        shadow.getOnCompletionListener().onCompletion(mp);
        assertEquals(0, history.position("one", "/movie.mp4"));
        assertEquals(12000, history.position("two", "/movie.mp4"));
        assertEquals(2, history.entries().size());
        mp.release();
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
