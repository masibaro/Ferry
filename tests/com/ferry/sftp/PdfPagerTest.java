package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ScrollView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34, manifest="AndroidManifest.xml", resourceDir="res")
public class PdfPagerTest {
    static Object get(Object o, String n) throws Exception { Field f = PdfActivity.class.getDeclaredField(n); f.setAccessible(true); return f.get(o); }

    @Test public void tapsTurnPagesAndKeepZoom() throws Exception {
        PdfActivity a = Robolectric.buildActivity(PdfActivity.class).create().get();
        Method build = PdfActivity.class.getDeclaredMethod("build"); build.setAccessible(true);
        build.invoke(a);
        Class<?> pv = Class.forName("com.ferry.sftp.PdfActivity$PageView");
        Constructor<?> c = pv.getDeclaredConstructors()[0]; c.setAccessible(true);
        @SuppressWarnings("unchecked") List<View> pages = (List<View>) get(a, "pages");
        android.widget.LinearLayout column = (android.widget.LinearLayout) get(a, "column");
        for (int i = 0; i < 3; i++) { View v = (View) c.newInstance(a, i, 1.4f); pages.add(v); column.addView(v); }
        Field zf = PdfActivity.class.getDeclaredField("zoom"); zf.setAccessible(true); zf.setFloat(a, 2.5f);
        Method set = PdfActivity.class.getDeclaredMethod("setSingle", boolean.class); set.setAccessible(true);
        set.invoke(a, true);
        Method sp = PdfActivity.class.getDeclaredMethod("setPage", int.class); sp.setAccessible(true);
        sp.invoke(a, 0);
        assertEquals(View.VISIBLE, pages.get(0).getVisibility());
        assertEquals(View.GONE, pages.get(1).getVisibility());
        ScrollView sv = (ScrollView) get(a, "scroll");
        int[] o = new int[2]; sv.getLocationOnScreen(o);
        sv.layout(0, 0, 900, 1600);
        tap(a, o[0] + 800, o[1] + 500);
        assertEquals(1, get(a, "page"));
        assertEquals(View.VISIBLE, pages.get(1).getVisibility());
        assertEquals(View.GONE, pages.get(0).getVisibility());
        tap(a, o[0] + 450, o[1] + 500);
        assertEquals(1, get(a, "page"));
        tap(a, o[0] + 50, o[1] + 500);
        assertEquals(0, get(a, "page"));
        tap(a, o[0] + 50, o[1] + 500);
        assertEquals(0, get(a, "page"));
        assertTrue(a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN)));
        assertEquals(1, get(a, "page"));
        assertTrue(a.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_UP)));
        assertEquals(0, get(a, "page"));
        KeyEvent volumeDown = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN);
        a.dispatchKeyEvent(volumeDown);
        assertEquals(0, get(a, "page"));
        Store.get(a).setPref("reader_volume_keys", 1);
        assertTrue(a.dispatchKeyEvent(volumeDown));
        assertEquals(1, get(a, "page"));
        Store.get(a).setPref("reader_volume_keys", 0);
        assertEquals(2.5f, zf.getFloat(a), 0f);
    }

    @Test public void destroyingThePdfStopsPollingAndRejectsLatePolls() throws Exception {
        var controller = Robolectric.buildActivity(PdfActivity.class, new Intent()
                .putExtra("id", "local").putExtra("path", "/fixture.pdf").putExtra("size", 301L << 20)).setup();
        LoadBar loadBar = (LoadBar) get(controller.get(), "loadBar");
        AtomicInteger samples = new AtomicInteger();
        var main = Shadows.shadowOf(Looper.getMainLooper());
        loadBar.begin(1024);
        loadBar.poll(samples::incrementAndGet);
        main.idleFor(500, TimeUnit.MILLISECONDS);
        assertTrue(samples.get() > 0);
        controller.pause().stop().destroy();

        int before = samples.get();
        loadBar.poll(samples::incrementAndGet);
        main.idleFor(2500, TimeUnit.MILLISECONDS);
        assertEquals(before, samples.get());
        assertEquals(View.GONE, loadBar.getVisibility());
    }

    private static void tap(PdfActivity a, float x, float y) {
        long t = SystemClock.uptimeMillis();
        a.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0));
        a.dispatchTouchEvent(MotionEvent.obtain(t, t + 50, MotionEvent.ACTION_UP, x, y, 0));
    }
}
