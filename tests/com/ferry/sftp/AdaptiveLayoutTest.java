package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Insets;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.VideoView;

import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class AdaptiveLayoutTest {
    @Test public void browserMenuCopiesFullFolderPathToAndroidClipboard() throws Exception {
        var controller = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).create();
        BrowserActivity activity = controller.get();
        Field cwd = BrowserActivity.class.getDeclaredField("cwd");
        cwd.setAccessible(true);
        String path = "/문서/작업 폴더/#자료";
        cwd.set(activity, path);

        ArrayList<View> matches = new ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(matches, "파일 화면 메뉴",
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertEquals(1, matches.size());
        assertTrue(matches.get(0).performClick());
        View dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog().getWindow().getDecorView();
        matches.clear();
        dialog.findViewsWithText(matches, "현재 경로 복사", View.FIND_VIEWS_WITH_TEXT);
        assertEquals(1, matches.size());
        assertTrue(((View) matches.get(0).getParent()).performClick());

        ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
        assertEquals(path, clipboard.getPrimaryClip().getItemAt(0).getText().toString());
        controller.destroy();
    }

    @Test public void resizingBrowserKeepsItsFileListAndActiveSearch() throws Exception {
        var controller = Robolectric.buildActivity(BrowserActivity.class, new Intent().putExtra("id", "local")).create();
        BrowserActivity activity = controller.get();
        View panes = (View) ((View) value(activity, "navigationPane")).getParent();
        View navigation = (View) value(activity, "navigationPane");
        AbsListView files = (AbsListView) value(activity, "listView");
        EditText search = (EditText) value(activity, "searchField");
        search.setVisibility(View.VISIBLE);
        search.setText("notes");
        @SuppressWarnings("unchecked") Set<String> selected = (Set<String>) value(activity, "selected");
        selected.add("/notes.txt");

        resize(panes, 599);
        assertEquals(View.GONE, navigation.getVisibility());
        resize(panes, 600);
        assertEquals(View.VISIBLE, navigation.getVisibility());
        resize(panes, 390);
        assertEquals(View.GONE, navigation.getVisibility());
        assertSame(files, value(activity, "listView"));
        assertSame(search, value(activity, "searchField"));
        assertEquals("notes", search.getText().toString());
        assertTrue(selected.contains("/notes.txt"));
        controller.destroy();
    }

    @Test public void readerMovesActionsBelowTitleOnNarrowWindows() {
        android.app.Activity activity = Robolectric.buildActivity(android.app.Activity.class).create().get();
        LinearLayout heading = new LinearLayout(activity);
        View back = new View(activity), title = new View(activity), action = new View(activity);
        heading.addView(back);
        heading.addView(title);
        heading.addView(action);
        LinearLayout bar = AdaptiveLayout.readerBar(heading);
        resize(bar, 320);
        assertEquals(LinearLayout.VERTICAL, bar.getOrientation());
        assertSame(title, heading.getChildAt(1));
        assertTrue(action.getParent() != heading);
        resize(bar, 840);
        assertEquals(LinearLayout.HORIZONTAL, bar.getOrientation());
        assertSame(title, heading.getChildAt(1));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void galleryKeepsFilenameAboveActionsOnFoldCoverAndRestoresWideLayout() throws Exception {
        try (ActivityController<GalleryActivity> controller = gallery()) {
            GalleryActivity activity = controller.get();
            LinearLayout bar = (LinearLayout) value(activity, "bar");
            LinearLayout heading = (LinearLayout) bar.getChildAt(0);
            View actions = bar.getChildAt(1);
            TextView title = (TextView) value(activity, "title");
            View root = (View) bar.getParent();
            assertTrue(title.getText().toString().startsWith("long-comic-filename-page-01.png"));
            for (int width : new int[]{360, 432, 599}) {
                resize(root, width);
                assertEquals(LinearLayout.VERTICAL, bar.getOrientation());
                assertTrue(actions.getTop() >= heading.getBottom());
                assertEquals(bar.getWidth(), heading.getWidth());
                assertTrue(title.getWidth() >= AdaptiveLayout.pixels(activity, width - 60));
            }
            resize(root, 840);
            assertEquals(LinearLayout.HORIZONTAL, bar.getOrientation());
            assertEquals(heading.getTop(), actions.getTop());
            assertTrue(title.getWidth() > 0);
            resize(root, 432);
            assertEquals(LinearLayout.VERTICAL, bar.getOrientation());
            assertTrue(actions.getTop() >= heading.getBottom());
            assertSame(title, heading.getChildAt(1));
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void mangaHidesRedundantButtonsButKeepsPagingAndCenterTap() throws Exception {
        try (ActivityController<GalleryActivity> controller = gallery()) {
            GalleryActivity activity = controller.get();
            View previous = (View) value(activity, "previous");
            View next = (View) value(activity, "next");
            View fullscreen = (View) value(activity, "fullscreenButton");
            assertEquals(View.GONE, previous.getVisibility());
            assertEquals(View.GONE, next.getVisibility());
            assertEquals(View.GONE, fullscreen.getVisibility());
            LinearLayout controls = (LinearLayout) value(activity, "controls");
            ArrayList<View> matches = new ArrayList<>();
            controls.findViewsWithText(matches, "썸네일과 번호로 페이지 이동", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
            assertEquals(1, matches.size());
            assertEquals(View.VISIBLE, matches.get(0).getVisibility());

            View bar = (View) value(activity, "bar");
            resize((View) bar.getParent(), 432);
            View page = (View) value(activity, "page");
            touch(page, MotionEvent.ACTION_DOWN, .8f);
            touch(page, MotionEvent.ACTION_MOVE, .2f);
            touch(page, MotionEvent.ACTION_UP, .2f);
            assertEquals(1, value(activity, "index"));
            touch(page, MotionEvent.ACTION_DOWN, .2f);
            touch(page, MotionEvent.ACTION_MOVE, .8f);
            touch(page, MotionEvent.ACTION_UP, .8f);
            assertEquals(0, value(activity, "index"));
            touch(page, MotionEvent.ACTION_DOWN, .5f);
            touch(page, MotionEvent.ACTION_UP, .5f);
            assertEquals(View.GONE, bar.getVisibility());
            assertEquals(View.GONE, controls.getVisibility());
            touch(page, MotionEvent.ACTION_DOWN, .5f);
            touch(page, MotionEvent.ACTION_UP, .5f);
            assertEquals(View.VISIBLE, bar.getVisibility());
            assertEquals(View.VISIBLE, controls.getVisibility());

            assertTrue(((View) value(activity, "mangaButton")).performClick());
            assertEquals(View.VISIBLE, previous.getVisibility());
            assertEquals(View.VISIBLE, next.getVisibility());
            assertEquals(View.VISIBLE, fullscreen.getVisibility());
        }
    }

    @Test public void videoVerticalSwipesAdjustOnlyTheLevelOnTheStartingSide() throws Exception {
        Intent intent = new Intent().putExtra(InAppStream.SERVER, Server.LOCAL_ID)
                .putExtra(InAppStream.PATH, "/movie.mp4");
        try (var controller = Robolectric.buildActivity(PlayerActivity.class, intent).create()) {
            PlayerActivity activity = controller.get();
            View root = (View) value(activity, "root");
            TextView preview = (TextView) value(activity, "swipePreview");
            VideoView video = (VideoView) value(activity, "video");
            AudioManager audio = activity.getSystemService(AudioManager.class);
            int stream = AudioManager.STREAM_MUSIC;
            int middle = (audio.getStreamMinVolume(stream) + audio.getStreamMaxVolume(stream)) / 2;
            audio.setStreamVolume(stream, middle, 0);
            ReaderBrightness.apply(activity, .5f);
            field(activity, "prepared").setBoolean(activity, true);
            field(activity, "videoW").setInt(activity, 600);
            field(activity, "videoH").setInt(activity, 800);
            org.robolectric.Shadows.shadowOf(video).setDuration(30000);
            video.seekTo(10000);
            layout(root, 600, 800);

            touch(root, MotionEvent.ACTION_DOWN, .4f, .7f);
            touch(root, MotionEvent.ACTION_MOVE, .55f, .45f);
            assertEquals("밝기 75%", preview.getText().toString());
            assertEquals(.75f, activity.getWindow().getAttributes().screenBrightness, .001f);
            assertEquals(middle, audio.getStreamVolume(stream));
            touch(root, MotionEvent.ACTION_UP, .55f, .45f);
            assertEquals(View.GONE, preview.getVisibility());
            touch(root, MotionEvent.ACTION_DOWN, .25f, .2f);
            touch(root, MotionEvent.ACTION_MOVE, .25f, .45f);
            touch(root, MotionEvent.ACTION_UP, .25f, .45f);
            assertEquals(.5f, activity.getWindow().getAttributes().screenBrightness, .001f);

            touch(root, MotionEvent.ACTION_DOWN, .75f, .75f);
            touch(root, MotionEvent.ACTION_MOVE, .75f, .25f);
            assertTrue(preview.getText().toString().startsWith("볼륨 "));
            assertTrue(audio.getStreamVolume(stream) > middle);
            touch(root, MotionEvent.ACTION_UP, .75f, .25f);
            touch(root, MotionEvent.ACTION_DOWN, .75f, .2f);
            touch(root, MotionEvent.ACTION_MOVE, .75f, .95f);
            touch(root, MotionEvent.ACTION_UP, .75f, .95f);
            assertTrue(audio.getStreamVolume(stream) < middle);
            assertEquals(.5f, activity.getWindow().getAttributes().screenBrightness, .001f);
            assertEquals(10000, video.getCurrentPosition());

            MediaGestures gestures = (MediaGestures) value(activity, "gestures");
            Field zoom = MediaGestures.class.getDeclaredField("zoom");
            zoom.setAccessible(true);
            zoom.setFloat(gestures, 2f);
            touch(root, MotionEvent.ACTION_DOWN, .25f, .6f);
            touch(root, MotionEvent.ACTION_MOVE, .25f, .4f);
            touch(root, MotionEvent.ACTION_UP, .25f, .4f);
            assertTrue(video.getTranslationY() < 0);
            assertEquals(.5f, activity.getWindow().getAttributes().screenBrightness, .001f);
            assertEquals(View.GONE, preview.getVisibility());
        }
    }

    @Test public void videoSwipesSeekWithinTheCurrentFile() throws Exception {
        Intent intent = new Intent().putExtra(InAppStream.SERVER, Server.LOCAL_ID)
                .putExtra(InAppStream.PATH, "/movie.mp4");
        try (var controller = Robolectric.buildActivity(PlayerActivity.class, intent).create()) {
            PlayerActivity activity = controller.get();
            View root = (View) value(activity, "root");
            VideoView video = (VideoView) value(activity, "video");
            org.robolectric.Shadows.shadowOf(video).setDuration(3800000);
            layout(root, 60 * Ui.dp(10), 800);
            video.seekTo(3720000);
            swipe(root, .2f, .8f);
            assertEquals(3720000, video.getCurrentPosition());

            field(activity, "prepared").setBoolean(activity, true);
            TextView preview = (TextView) value(activity, "swipePreview");
            touch(root, MotionEvent.ACTION_DOWN, .2f);
            touch(root, MotionEvent.ACTION_MOVE, .4f);
            assertEquals(View.VISIBLE, preview.getVisibility());
            assertEquals("01:02:12 (+12초)", preview.getText().toString());
            touch(root, MotionEvent.ACTION_MOVE, .8f);
            assertEquals("01:02:36 (+36초)", preview.getText().toString());
            assertEquals(3720000, video.getCurrentPosition());
            touch(root, MotionEvent.ACTION_UP, .8f);
            assertEquals(3756000, video.getCurrentPosition());
            assertEquals(View.GONE, preview.getVisibility());
            assertEquals(View.VISIBLE, ((View) value(activity, "controls")).getVisibility());
            touch(root, MotionEvent.ACTION_DOWN, .8f);
            touch(root, MotionEvent.ACTION_MOVE, .2f);
            assertEquals("01:02:00 (-36초)", preview.getText().toString());
            touch(root, MotionEvent.ACTION_CANCEL, .2f);
            assertEquals(View.GONE, preview.getVisibility());
            assertEquals(3756000, video.getCurrentPosition());
            swipe(root, .8f, .2f);
            assertEquals(3720000, video.getCurrentPosition());
            swipe(root, .48f, .52f);
            assertEquals(3720000, video.getCurrentPosition());
            video.seekTo(3798000);
            swipe(root, .2f, .8f);
            assertEquals(3800000, video.getCurrentPosition());
            video.seekTo(1000);
            swipe(root, .8f, .2f);
            assertEquals(0, video.getCurrentPosition());
            assertFalse(activity.isFinishing());
        }
    }

    @Test @Config(qualifiers = "land")
    public void landscapePlaybackBackgroundSpansViewportWhileControlsAvoidInsets() throws Exception {
        Intent intent = new Intent().putExtra(InAppStream.SERVER, Server.LOCAL_ID)
                .putExtra(InAppStream.PATH, "/movie.mp4");
        try (var controller = Robolectric.buildActivity(PlayerActivity.class, intent).create()) {
            PlayerActivity activity = controller.get();
            View root = (View) value(activity, "root");
            VideoView video = (VideoView) value(activity, "video");
            field(activity, "prepared").setBoolean(activity, true);
            field(activity, "videoW").setInt(activity, 640);
            field(activity, "videoH").setInt(activity, 480);
            org.robolectric.Shadows.shadowOf(video).setDuration(3723000);
            WindowInsets insets = new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.of(100, 0, 0, 0))
                    .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 24, 16))
                    .setVisible(WindowInsets.Type.displayCutout(), true)
                    .setVisible(WindowInsets.Type.navigationBars(), true)
                    .build();
            root.dispatchApplyWindowInsets(insets);
            layout(root, 1000, 400);
            touch(root, MotionEvent.ACTION_DOWN, .5f);
            touch(root, MotionEvent.ACTION_UP, .5f);
            layout(root, 1000, 400);

            LinearLayout controls = (LinearLayout) value(activity, "controls");
            TextView duration = (TextView) value(activity, "durationLabel");
            View times = (View) duration.getParent();
            assertEquals(View.VISIBLE, controls.getVisibility());
            assertEquals("1:02:03", duration.getText().toString());
            assertEquals(0, controls.getLeft());
            assertEquals(1000, controls.getRight());
            assertEquals(384, controls.getBottom());
            assertTrue(times.getLeft() >= 100);
            assertTrue(times.getLeft() + duration.getRight() <= 976);
            assertTrue(duration.getWidth() >= duration.getPaint().measureText("1:02:03"));
            int videoWidth = video.getWidth();
            assertTrue(videoWidth < controls.getWidth());

            root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.displayCutout(), Insets.of(0, 0, 100, 0))
                    .setVisible(WindowInsets.Type.displayCutout(), true).build());
            layout(root, 1000, 400);
            assertEquals(0, controls.getLeft());
            assertEquals(1000, controls.getRight());
            assertTrue(times.getLeft() < 100);
            assertTrue(times.getLeft() + duration.getRight() <= 900);
            assertEquals(videoWidth, video.getWidth());
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void videoPageHidesMangaControlsWithoutResettingImageMode() throws Exception {
        try (var controller = gallery("clip.mp4")) {
            GalleryActivity activity = controller.get();
            View bar = (View) value(activity, "bar");
            resize((View) bar.getParent(), 432);
            View manga = (View) value(activity, "mangaButton");
            View page = (View) value(activity, "page");
            touch(page, MotionEvent.ACTION_DOWN, .8f);
            touch(page, MotionEvent.ACTION_MOVE, .2f);
            touch(page, MotionEvent.ACTION_UP, .2f);
            assertEquals(1, value(activity, "index"));
            assertEquals(View.GONE, manga.getVisibility());
            assertEquals(View.GONE, ((View) value(activity, "splitButton")).getVisibility());
            View previous = (View) value(activity, "previous");
            assertEquals(View.VISIBLE, previous.getVisibility());
            assertTrue(previous.performClick());
            assertEquals(0, value(activity, "index"));
            assertEquals(View.VISIBLE, manga.getVisibility());
            assertEquals("만화 ON", ((TextView) manga).getText().toString());
            assertEquals(View.GONE, previous.getVisibility());
        }
    }

    private static ActivityController<GalleryActivity> gallery() {
        return gallery("page-02.png");
    }

    private static ActivityController<GalleryActivity> gallery(String secondName) {
        Server local = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        String root = local.startPath + "/missing-comic-toolbar-fixture/";
        RemoteEntry first = new RemoteEntry("long-comic-filename-page-01.png", root + "page-01.png", false);
        RemoteEntry second = new RemoteEntry(secondName, root + secondName, false);
        try (var source = Robolectric.buildActivity(android.app.Activity.class).create()) {
            GalleryActivity.open(source.get(), local, first, null, Arrays.asList(first, second));
            Intent intent = org.robolectric.Shadows.shadowOf(source.get()).getNextStartedActivity()
                    .putExtra("manga", true).putExtra("split", 0);
            return Robolectric.buildActivity(GalleryActivity.class, intent).create();
        }
    }

    private static void swipe(View view, float from, float to) {
        touch(view, MotionEvent.ACTION_DOWN, from);
        touch(view, MotionEvent.ACTION_MOVE, to);
        touch(view, MotionEvent.ACTION_UP, to);
    }

    private static void touch(View view, int action, float x) {
        touch(view, action, x, .5f);
    }

    private static void touch(View view, int action, float x, float y) {
        long time = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(time, time, action, view.getWidth() * x, view.getHeight() * y, 0);
        try {
            assertTrue(view.dispatchTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    private static Object value(android.app.Activity activity, String name) throws Exception {
        return field(activity, name).get(activity);
    }

    private static Field field(android.app.Activity activity, String name) throws Exception {
        Field field = activity.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void resize(View view, int dp) {
        int width = AdaptiveLayout.pixels(view.getContext(), dp);
        int height = AdaptiveLayout.pixels(view.getContext(), 900);
        layout(view, width, height);
    }

    private static void layout(View view, int width, int height) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }
}
