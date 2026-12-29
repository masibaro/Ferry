package com.ferry.sftp;

import static org.junit.Assert.assertEquals;

import android.graphics.Bitmap;
import android.graphics.Rect;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class MangaOcrTest {
    @Test public void showsRecognizedLinesAndMarksUncertainOnes() throws Exception {
        assertEquals("안녕하세요\n[불확실] 다음 장",
                MangaOcr.format("[{\"text\":\" 안녕하세요 \",\"confidence\":92},"
                        + "{\"text\":\" \",\"confidence\":0},"
                        + "{\"text\":\"다음 장\",\"confidence\":52}]"));
        assertEquals("", MangaOcr.format("[]"));
    }

    @Test public void analyzesOnlyTheVisibleHalfWithoutDroppingTheCenterPixel() {
        Bitmap spread = Bitmap.createBitmap(901, 650, Bitmap.Config.ARGB_8888);
        assertEquals(new Rect(0, 0, 450, 650), MangaOcr.sourceRect(spread, 1));
        assertEquals(new Rect(450, 0, 901, 650), MangaOcr.sourceRect(spread, 2));
    }
}
