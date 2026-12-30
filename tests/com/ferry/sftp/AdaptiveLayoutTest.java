package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.Intent;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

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

    private static ActivityController<GalleryActivity> gallery() {
        Server local = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        String root = local.startPath + "/missing-comic-toolbar-fixture/";
        RemoteEntry first = new RemoteEntry("long-comic-filename-page-01.png", root + "page-01.png", false);
        RemoteEntry second = new RemoteEntry("page-02.png", root + "page-02.png", false);
        try (var source = Robolectric.buildActivity(android.app.Activity.class).create()) {
            GalleryActivity.open(source.get(), local, first, null, Arrays.asList(first, second));
            Intent intent = org.robolectric.Shadows.shadowOf(source.get()).getNextStartedActivity()
                    .putExtra("manga", true).putExtra("split", 0);
            return Robolectric.buildActivity(GalleryActivity.class, intent).create();
        }
    }

    private static void touch(View view, int action, float x) {
        long time = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(time, time, action, view.getWidth() * x, view.getHeight() / 2f, 0);
        try {
            assertTrue(view.dispatchTouchEvent(event));
        } finally {
            event.recycle();
        }
    }

    private static Object value(android.app.Activity activity, String name) throws Exception {
        Field field = activity.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(activity);
    }

    private static void resize(View view, int dp) {
        int width = AdaptiveLayout.pixels(view.getContext(), dp);
        int height = AdaptiveLayout.pixels(view.getContext(), 900);
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, width, height);
    }
}
