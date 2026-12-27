package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Intent;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "/root/ferry/AndroidManifest.xml", resourceDir = "/root/ferry/res")
public class EpubSwipeTest {
    @Test public void horizontalSwipesTurnOnePageInFixedDirectionsWithoutTakingBrightnessGestures() throws Exception {
        var controller = Robolectric.buildActivity(EpubActivity.class, new Intent()
                .putExtra("id", "local").putExtra("path", "/book.epub").putExtra("size", 201L << 20)).setup();
        EpubActivity reader = controller.get();
        field("paged").setBoolean(reader, true);
        field("ready").setBoolean(reader, true);
        field("leftNext").setBoolean(reader, true);
        WebView web = (WebView) field("web").get(reader);
        var shadow = Shadows.shadowOf(web);
        View.OnTouchListener touch = shadow.getOnTouchListener();
        View viewport = new View(reader);
        viewport.layout(0, 0, 400, 800);

        swipe(touch, viewport, 310, 450, 110, 447);
        assertTrue(shadow.getLastEvaluatedJavascript().endsWith("})(1)})()"));
        assertEquals(1, field("motion").getInt(reader));
        swipe(touch, viewport, 100, 440, 300, 455);
        assertTrue(shadow.getLastEvaluatedJavascript().endsWith("})(-1)})()"));
        assertEquals(2, field("motion").getInt(reader));

        swipe(touch, viewport, 180, 400, 206, 402);
        swipe(touch, viewport, 180, 400, 285, 290);
        reader.getWindow().getAttributes().screenBrightness = .5f;
        swipe(touch, viewport, 40, 500, 45, 300);
        assertEquals(.75f, reader.getWindow().getAttributes().screenBrightness, .001f);
        assertEquals(2, field("motion").getInt(reader));

        field("paged").setBoolean(reader, false);
        swipe(touch, viewport, 310, 450, 110, 447);
        assertEquals(2, field("motion").getInt(reader));
        controller.pause().stop().destroy();
    }

    private static Field field(String name) throws Exception {
        Field field = EpubActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static void swipe(View.OnTouchListener touch, View view, int x1, int y1, int x2, int y2) {
        send(touch, view, MotionEvent.ACTION_DOWN, x1, y1);
        send(touch, view, MotionEvent.ACTION_MOVE, x2, y2);
        send(touch, view, MotionEvent.ACTION_UP, x2, y2);
    }

    private static void send(View.OnTouchListener touch, View view, int action, int x, int y) {
        MotionEvent event = MotionEvent.obtain(0, 0, action, x, y, 0);
        touch.onTouch(view, event);
        event.recycle();
    }
}
