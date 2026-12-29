package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Looper;
import android.view.View;

import com.ferry.sftp.net.Server;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MangaTextEnhancementTest {
    private static final int PANEL = 0xff627383;
    private static final int INK = 0xffa4a4a4;

    @Test public void makesSmallAntialiasedLettersDarkerWithoutChangingArtwork() {
        Bitmap page = pageWithBalloon("TEXT");
        Bitmap result = MangaTextEnhancement.apply(page, () -> false);
        assertNotNull(result);
        int darker = 0;
        int ink = 0;
        for (int y = 0; y < page.getHeight(); y++) {
            for (int x = 0; x < page.getWidth(); x++) {
                int before = page.getPixel(x, y), after = result.getPixel(x, y);
                if (before == INK) ink++;
                if (x >= 75 && x < 145 && y >= 65 && y < 92 && before != after) {
                    assertTrue((after & 255) < (before & 255));
                    if (before == INK) darker++;
                } else {
                    assertEquals(before, after);
                }
            }
        }
        assertTrue("Most of the original lettering should have visibly darker cores", darker > ink * 0.75);
        assertEquals(256, result.getWidth());
        assertEquals(200, result.getHeight());
        assertEquals(PANEL, page.getPixel(0, 0));
    }

    @Test public void leavesIsolatedMarksAndArtworkWithoutPaleSurroundUntouched() {
        Bitmap artwork = Bitmap.createBitmap(256, 200, Bitmap.Config.ARGB_8888);
        artwork.eraseColor(PANEL);
        new Canvas(artwork).drawText("TEXT", 85, 88, textPaint());
        assertNull(MangaTextEnhancement.apply(artwork, () -> false));
        assertNull(MangaTextEnhancement.apply(pageWithBalloon("T"), () -> false));
    }

    @Test public void boostsTinyFadedJpegStrokesInAnOpenBalloonWithoutDarkeningThePanel() {
        Bitmap spread = Bitmap.createBitmap(900, 650, Bitmap.Config.ARGB_8888);
        spread.eraseColor(PANEL);
        Canvas canvas = new Canvas(spread);
        Paint brush = new Paint();
        brush.setColor(0xfff7f5f2);
        canvas.drawRect(20, 33, 146, 174, brush);
        canvas.drawRect(88, 0, 130, 40, brush);
        brush.setColor(0xffcecece);
        for (int line = 0; line < 2; line++) {
            for (int glyph = 0; glyph < 6; glyph++) {
                int x = 70 + glyph * 8, y = 81 + line * 10;
                canvas.drawRect(x, y, x + 1, y + 4, brush);
                canvas.drawRect(x + 1, y + 3, x + 4, y + 4, brush);
                canvas.drawRect(x + 5, y, x + 6, y + 2, brush);
            }
        }
        brush.setColor(0xffad632c);
        canvas.drawCircle(190, 130, 36, brush);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(spread.compress(Bitmap.CompressFormat.JPEG, 56, bytes));
        byte[] jpeg = bytes.toByteArray();
        Bitmap preview = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        Bitmap result = MangaTextEnhancement.apply(preview, () -> false);
        assertNotNull("Tiny discontinuous JPEG strokes should still be detected", result);

        int contrastGain = 0;
        int corePixels = 0;
        for (int y = 0; y < preview.getHeight(); y++) {
            for (int x = 0; x < preview.getWidth(); x++) {
                int before = preview.getPixel(x, y) & 255;
                int after = result.getPixel(x, y) & 255;
                if (x >= 69 && x <= 116 && y >= 80 && y <= 96) {
                    if (before <= 220) {
                        contrastGain += before - after;
                        corePixels++;
                    }
                } else {
                    assertEquals(preview.getPixel(x, y), result.getPixel(x, y));
                }
            }
        }
        assertTrue(corePixels > 35);
        assertTrue("Expected a visible contrast gain, got " + contrastGain / (double) corePixels,
                contrastGain >= 25 * corePixels);
    }

    @Test public void abandonsSupersededPagesDuringScanning() {
        AtomicInteger checks = new AtomicInteger();
        assertNull(MangaTextEnhancement.apply(pageWithBalloon("TEXT"), () -> checks.incrementAndGet() >= 4));
        assertEquals(4, checks.get());
    }

    @Test public void joinsFaintBrokenStrokesBetweenLettersWithoutFillingTheirCounters() {
        int paper = 0xfffafafa, gap = 0xfff1f1f1, faint = 0xffe6e6e6;
        Bitmap page = Bitmap.createBitmap(256, 200, Bitmap.Config.ARGB_8888);
        page.eraseColor(PANEL);
        Canvas canvas = new Canvas(page);
        Paint brush = new Paint();
        brush.setColor(paper);
        canvas.drawRect(20, 40, 220, 150, brush);
        brush.setColor(INK);
        for (int x : new int[]{60, 70, 90, 100}) {
            canvas.drawRect(x, 80, x + 6, 87, brush);
        }
        brush.setColor(gap);
        canvas.drawRect(62, 82, 64, 85, brush);
        page.setPixel(81, 81, faint);
        page.setPixel(84, 85, faint);
        page.setPixel(81, 97, faint);
        page.setPixel(75, 83, 0xffc99150);

        Bitmap result = MangaTextEnhancement.apply(page, () -> false);
        assertNotNull(result);
        assertTrue("The disconnected faint strokes should gain contrast",
                (result.getPixel(81, 81) & 255) <= (faint & 255) - 8);
        assertEquals(result.getPixel(81, 81), result.getPixel(84, 85));
        assertEquals(gap, result.getPixel(62, 83));
        assertEquals(paper, result.getPixel(82, 83));
        assertEquals(faint, result.getPixel(81, 97));
        assertEquals(0xffc99150, result.getPixel(75, 83));
        assertEquals(faint, page.getPixel(81, 81));
    }

    @Test public void optionFollowsPageChangesAndCanRestoreTheUnprocessedPreview() throws Exception {
        Server server = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        File folder = new File(server.startPath, "text-enhancement");
        assertTrue(folder.mkdirs() || folder.isDirectory());
        File first = new File(folder, "a.png"), second = new File(folder, "b.png");
        write(first, pageWithBalloon("TEXT"));
        Bitmap secondPage = pageWithBalloon("TEXT");
        secondPage.setPixel(0, 0, Color.BLUE);
        write(second, secondPage);

        try (ActivityController<GalleryActivity> controller = Robolectric.buildActivity(GalleryActivity.class,
                new Intent().putExtra("id", Server.LOCAL_ID).putExtra("path", first.getPath())
                        .putExtra("manga", true)).setup()) {
            GalleryActivity activity = controller.get();
            awaitPage(activity, PANEL, false);
            assertTrue(button(activity, "글자 자동 보정: 끔").performClick());
            awaitPage(activity, PANEL, true);
            assertTrue(button(activity, "다음 페이지").performClick());
            awaitPage(activity, Color.BLUE, true);
            assertTrue(button(activity, "글자 자동 보정: 켬").performClick());
            awaitPage(activity, Color.BLUE, false);
        }
    }

    private static void write(File file, Bitmap bitmap) throws Exception {
        try (FileOutputStream stream = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
        }
    }

    private static View button(GalleryActivity activity, String description) {
        java.util.ArrayList<View> views = new java.util.ArrayList<>();
        activity.getWindow().getDecorView().findViewsWithText(views, description,
                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        assertFalse(description, views.isEmpty());
        return views.get(0);
    }

    private static void awaitPage(GalleryActivity activity, int marker, boolean darker) throws Exception {
        Field image = GalleryActivity.class.getDeclaredField("image");
        image.setAccessible(true);
        Object preview = image.get(activity);
        Field bitmap = preview.getClass().getDeclaredField("bitmap");
        bitmap.setAccessible(true);
        for (int attempt = 0; attempt < 160; attempt++) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20));
            Bitmap shown = (Bitmap) bitmap.get(preview);
            if (shown != null && shown.getPixel(0, 0) == marker) {
                boolean darkCore = false;
                for (int y = 73; y < 89; y++) {
                    for (int x = 85; x < 128; x++) {
                        darkCore |= (shown.getPixel(x, y) & 255) < (INK & 255);
                    }
                }
                if (darker == darkCore) return;
            }
            Thread.sleep(20);
        }
        fail("Page not displayed with requested text enhancement: " + darker);
    }

    private static Bitmap pageWithBalloon(String text) {
        Bitmap page = Bitmap.createBitmap(256, 200, Bitmap.Config.ARGB_8888);
        page.eraseColor(PANEL);
        Canvas canvas = new Canvas(page);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Color.BLACK);
        canvas.drawOval(42, 38, 182, 121, paint);
        paint.setColor(Color.WHITE);
        canvas.drawOval(44, 40, 180, 119, paint);
        canvas.drawText(text, 85, 88, textPaint());
        paint.setColor(0xff9f9f9f);
        canvas.drawLine(18, 168, 218, 172, paint);
        return page;
    }

    private static Paint textPaint() {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.MONOSPACE);
        paint.setColor(INK);
        paint.setTextSize(15);
        return paint;
    }
}
