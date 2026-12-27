package com.ferry.sftp;

import static org.junit.Assert.assertEquals;

import android.app.Activity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "/root/ferry/AndroidManifest.xml", resourceDir = "/root/ferry/res")
public class ReaderBrightnessTest {
    @Test public void leftSwipeChangesOnlyWindowBrightnessAndCancelsReaderTouch() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout body = new FrameLayout(activity);
        View view = new View(activity);
        view.layout(0, 0, 400, 800);
        activity.getWindow().getAttributes().screenBrightness = .5f;
        List<Integer> readerActions = new ArrayList<>();
        View.OnTouchListener gesture = new ReaderBrightness(activity, body).wrap((v, event) -> {
            readerActions.add(event.getActionMasked());
            return true;
        });

        swipe(gesture, view, 40, 500, 45, 300);
        assertEquals(.75f, activity.getWindow().getAttributes().screenBrightness, .001f);
        assertEquals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL), readerActions);
        assertEquals(View.VISIBLE, body.getChildAt(0).getVisibility());

        swipe(gesture, view, 40, 200, 40, 600);
        assertEquals(.25f, activity.getWindow().getAttributes().screenBrightness, .001f);
    }

    @Test public void scrollingOutsideEdgeAndHorizontalSwipesReachReader() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout body = new FrameLayout(activity);
        View view = new View(activity);
        view.layout(0, 0, 400, 800);
        activity.getWindow().getAttributes().screenBrightness = .5f;
        List<Integer> readerActions = new ArrayList<>();
        View.OnTouchListener gesture = new ReaderBrightness(activity, body).wrap((v, event) -> {
            readerActions.add(event.getActionMasked());
            return true;
        });

        swipe(gesture, view, 220, 500, 225, 300);
        swipe(gesture, view, 40, 500, 200, 505);
        assertEquals(.5f, activity.getWindow().getAttributes().screenBrightness, .001f);
        assertEquals(Arrays.asList(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP,
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), readerActions);
        assertEquals(View.GONE, body.getChildAt(0).getVisibility());
    }

    private static void swipe(View.OnTouchListener listener, View view, int x1, int y1, int x2, int y2) {
        send(listener, view, MotionEvent.ACTION_DOWN, x1, y1);
        send(listener, view, MotionEvent.ACTION_MOVE, x2, y2);
        send(listener, view, MotionEvent.ACTION_UP, x2, y2);
    }

    private static void send(View.OnTouchListener listener, View view, int action, int x, int y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        listener.onTouch(view, event);
        event.recycle();
    }
}
