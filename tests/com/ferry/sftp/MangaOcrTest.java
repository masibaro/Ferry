package com.ferry.sftp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MangaOcrTest {
    @Test public void mapsAConfidentLineToTheDisplayedHalfWithoutChangingTheSource() throws Exception {
        Bitmap spread = Bitmap.createBitmap(200, 80, Bitmap.Config.ARGB_8888);
        spread.eraseColor(Color.WHITE);
        for (int x = 119; x <= 124; x++) spread.setPixel(x, 15, Color.GRAY);
        Rect crop = MangaOcr.sourceRect(spread, 2);
        List<MangaOcrOverlay.Line> lines = MangaOcrOverlay.prepare(spread, crop, 200, 160,
                "[" + line(92, 40, 30, 120, 52) + "]", () -> false);
        assertEquals(1, lines.size());
        assertEquals(.19f, lines.get(0).bounds.left, .001f);
        assertEquals(14 / 80f, lines.get(0).bounds.top, .001f);

        Bitmap screen = Bitmap.createBitmap(240, 200, Bitmap.Config.ARGB_8888);
        screen.eraseColor(Color.BLUE);
        MangaOcrOverlay.draw(new Canvas(screen), new RectF(20, 20, 220, 180), lines,
                new Paint(Paint.ANTI_ALIAS_FLAG), new Rect());
        assertEquals(Color.BLUE, screen.getPixel(57, 48));
        assertEquals(Color.WHITE, screen.getPixel(58, 48));
        assertNotEquals(Color.BLUE, screen.getPixel(100, 60));
        assertEquals(Color.BLUE, screen.getPixel(142, 60));
        assertEquals(Color.GRAY, spread.getPixel(119, 15));
    }

    @Test public void leavesLowConfidenceLinesAndColoredArtworkUntouched() throws Exception {
        Bitmap page = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888);
        page.eraseColor(Color.WHITE);
        for (int x = 21; x < 36; x++) {
            page.setPixel(x, 13, Color.GRAY);
            page.setPixel(x, 52, Color.GRAY);
        }
        page.setPixel(24, 53, Color.RED);
        Rect crop = MangaOcr.sourceRect(page, 0);
        assertEquals(0, MangaOcrOverlay.prepare(page, crop, 120, 80,
                "[" + line(60, 20, 12, 60, 23) + "," + line(99, 20, 50, 60, 61)
                        + "," + line(99, 20, 70, 60, 95) + "]", () -> false).size());
    }

    @Test public void analyzesOnlyTheVisibleHalfWithoutDroppingTheCenterPixel() {
        Bitmap spread = Bitmap.createBitmap(901, 650, Bitmap.Config.ARGB_8888);
        assertEquals(new Rect(0, 0, 450, 650), MangaOcr.sourceRect(spread, 1));
        assertEquals(new Rect(450, 0, 901, 650), MangaOcr.sourceRect(spread, 2));
    }

    private static String line(int confidence, int x0, int y0, int x1, int y1) {
        return "{\"text\":\"OCR\",\"confidence\":" + confidence + ",\"box\":{\"x0\":" + x0
                + ",\"y0\":" + y0 + ",\"x1\":" + x1 + ",\"y1\":" + y1 + "}}";
    }
}
