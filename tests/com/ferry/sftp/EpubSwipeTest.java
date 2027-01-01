package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Intent;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.WebView;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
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

    @Test public void tocCanJumpBetweenTwoSectionsWithinOneSpineDocument() throws Exception {
        File fixture = Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "nav").toFile();
        var controller = Robolectric.buildActivity(EpubActivity.class, new Intent()
                .putExtra("id", "local").putExtra("path", "/fixture.epub").putExtra("size", 201L << 20)).setup();
        try {
            Epub book = book(fixture, "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml' properties='nav'/>",
                    "<spine><itemref idref='c'/></spine>", Map.of("chapter.xhtml",
                            "<html><body><nav type='toc'><a href='chapter.xhtml#intro'>Opening</a>"
                                    + "<a href='#%EB%B3%B8%EB%AC%B8'>Later</a></nav>"
                                    + "<h1 id='intro'>Intro</h1><h1 id='본문'>Body</h1></body></html>"));
            assertEquals(2, book.toc.size());
            assertEquals("intro", book.toc.get(0).fragment);
            assertEquals("본문", book.toc.get(1).fragment);

            EpubActivity reader = controller.get();
            field("book").set(reader, book);
            field("chapterBytes").set(reader, new long[]{100});
            field("chapter").setInt(reader, 0);
            WebView web = (WebView) field("web").get(reader);
            // Robolectric's WebView provider does not set the frame during layout.
            web.setRight(500);
            web.setBottom(800);
            field("ready").setBoolean(reader, true);
            field("pageFinished").setBoolean(reader, true);
            var toc = EpubActivity.class.getDeclaredMethod("toc");
            toc.setAccessible(true);
            toc.invoke(reader);
            var labels = new ArrayList<View>();
            ShadowDialog.getLatestDialog().getWindow().getDecorView().findViewsWithText(labels, "Later", View.FIND_VIEWS_WITH_TEXT);
            assertEquals(1, labels.size());
            assertTrue(((View) labels.get(0).getParent()).performClick());
            assertEquals(0, field("chapter").getInt(reader));
            assertEquals("본문", field("targetFragment").get(reader));
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(64, TimeUnit.MILLISECONDS);
            String script = Shadows.shadowOf(web).getLastEvaluatedJavascript();
            assertNotNull("TOC navigation did not dispatch JavaScript", script);
            assertTrue(script.contains("document.getElementById(" + JSONObject.quote("본문") + ")"));
        } finally {
            controller.pause().stop().destroy();
            CacheFiles.remove(fixture);
        }
    }

    @Test public void legacyNcxRetainsTheDecodedSectionAnchor() throws Exception {
        File fixture = Files.createTempDirectory(RuntimeEnvironment.getApplication().getCacheDir().toPath(), "ncx").toFile();
        try {
            Epub book = book(fixture, "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>"
                            + "<item id='nav' href='toc.ncx' media-type='application/x-dtbncx+xml'/>",
                    "<spine toc='nav'><itemref idref='c'/></spine>",
                    Map.of("chapter.xhtml", "<html><body><h1 id='part 2'>Second part</h1></body></html>",
                            "toc.ncx", "<ncx><navMap><navPoint><navLabel><text>Second part</text></navLabel>"
                                    + "<content src='chapter.xhtml#part%202'/></navPoint></navMap></ncx>"));
            assertEquals(1, book.toc.size());
            assertEquals("Second part", book.toc.get(0).title);
            assertEquals("part 2", book.toc.get(0).fragment);
        } finally {
            CacheFiles.remove(fixture);
        }
    }

    private static Epub book(File fixture, String manifest, String spine, Map<String, String> documents) throws Exception {
        File archive = new File(fixture, "fixture.epub");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive.toPath()))) {
            entry(zip, "META-INF/container.xml", "<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>");
            entry(zip, "book.opf", "<package><manifest>" + manifest + "</manifest>" + spine + "</package>");
            for (var doc : documents.entrySet()) entry(zip, doc.getKey(), doc.getValue());
        }
        return Epub.open(archive, new File(fixture, "book"));
    }

    private static void entry(ZipOutputStream zip, String name, String contents) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(contents.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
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
