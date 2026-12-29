package com.ferry.sftp;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MangaEnhancementTest {
    @Test public void strengthensEdgesWithoutChangingFlatColorsOrTransparency() {
        int gray = 0xff808080, dark = 0xff404040;
        Bitmap page = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) page.setPixel(x, y, x < 4 ? dark : gray);
        }
        page.setPixel(0, 0, 0);
        Bitmap weak = MangaEnhancement.apply(page, 1, () -> false);
        Bitmap strong = MangaEnhancement.apply(page, 2, () -> false);
        assertTrue((weak.getPixel(9, 8) & 255) > (gray & 255));
        assertTrue((strong.getPixel(9, 8) & 255) > (weak.getPixel(9, 8) & 255));
        assertEquals(gray, strong.getPixel(12, 8));
        assertEquals(0, strong.getPixel(0, 0));
        assertEquals(gray, page.getPixel(4, 4));
    }

    @Test public void enlargesSmallPagesButLeavesOriginalBitmapUntouched() {
        Bitmap page = Bitmap.createBitmap(10, 6, Bitmap.Config.ARGB_8888);
        page.eraseColor(0xff565656);
        Bitmap enhanced = MangaEnhancement.apply(page, 2, () -> false);
        assertEquals(20, enhanced.getWidth());
        assertEquals(12, enhanced.getHeight());
        assertEquals(0xff565656, enhanced.getPixel(7, 7));
        assertEquals(10, page.getWidth());
        assertEquals(0xff565656, page.getPixel(3, 3));
        assertNull(MangaEnhancement.apply(page, 1, () -> true));
    }

    @Test public void capsTheLongEdgeWithoutDistortingThePage() {
        Bitmap page = Bitmap.createBitmap(1600, 200, Bitmap.Config.ARGB_8888);
        Bitmap enhanced = MangaEnhancement.apply(page, 1, () -> false);
        assertEquals(2048, enhanced.getWidth());
        assertEquals(256, enhanced.getHeight());
    }
}
