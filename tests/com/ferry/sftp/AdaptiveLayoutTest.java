package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.ClipboardManager;
import android.content.Intent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Set;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "/root/ferry/AndroidManifest.xml", resourceDir = "/root/ferry/res")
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

    private static Object value(BrowserActivity activity, String name) throws Exception {
        Field field = BrowserActivity.class.getDeclaredField(name);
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
