package com.ferry.sftp;

import static org.junit.Assert.*;

import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.view.View;

import com.ferry.sftp.net.Server;

import java.util.ArrayList;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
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

    @Test public void makesBlurredEdgesVisiblyClearerAtBothLevels() {
        Bitmap page = Bitmap.createBitmap(2048, 8, Bitmap.Config.ARGB_8888);
        for (int y = 0; y < page.getHeight(); y++) {
            for (int x = 0; x < page.getWidth(); x++) {
                int gray = x < 600 ? 64 : x == 600 ? 100 : x == 601 ? 156 : 192;
                page.setPixel(x, y, 0xff000000 | gray * 0x010101);
            }
        }
        Bitmap weak = MangaEnhancement.apply(page, 1, () -> false);
        Bitmap strong = MangaEnhancement.apply(page, 2, () -> false);
        assertTrue(edgeContrast(weak) >= edgeContrast(page) + 14);
        assertTrue(edgeContrast(strong) >= edgeContrast(weak) + 14);
        assertEquals(0xff404040, strong.getPixel(590, 4));
        assertEquals(0xffc0c0c0, strong.getPixel(610, 4));
    }

    @Test public void cyclesAndSavesTheLevelWithEachTap() {
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("ferry_reader", 0);
        prefs.edit().remove("gallery_enhancement").commit();
        Server local = Store.get(RuntimeEnvironment.getApplication()).server(Server.LOCAL_ID);
        Intent intent = new Intent().putExtra("id", Server.LOCAL_ID)
                .putExtra("path", local.startPath + "/unavailable-enhancement-fixture.jpg").putExtra("manga", true);
        try (ActivityController<GalleryActivity> controller = Robolectric.buildActivity(GalleryActivity.class, intent).setup()) {
            View root = controller.get().getWindow().getDecorView();
            String[] levels = {"끔", "약하게", "강하게", "끔"};
            for (int i = 0; i < levels.length; i++) {
                ArrayList<View> buttons = new ArrayList<>();
                root.findViewsWithText(buttons, "화질 보정: " + levels[i], View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                assertEquals(1, buttons.size());
                assertEquals(i % 3, prefs.getInt("gallery_enhancement", 0));
                if (i < levels.length - 1) assertTrue(buttons.get(0).performClick());
            }
        }
    }

    private static int edgeContrast(Bitmap page) {
        return (page.getPixel(601, 4) & 255) - (page.getPixel(600, 4) & 255);
    }
}
