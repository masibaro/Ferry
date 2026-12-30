package com.ferry.sftp;

import static org.junit.Assert.*;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;

import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class GalleryOriginalTest {
    @Test public void comparisonDrawsBothVersionsAtIdenticalPositionAndTogglesBack() throws Exception {
        try (var activity = Robolectric.buildActivity(Activity.class).setup()) {
            Class<?> type = Class.forName("com.ferry.sftp.GalleryActivity$PreviewView");
            var constructor = type.getDeclaredConstructor(Activity.class);
            constructor.setAccessible(true);
            View view = (View) constructor.newInstance(activity.get());
            Bitmap original = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888);
            original.eraseColor(Color.RED);
            Bitmap enhanced = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
            enhanced.eraseColor(Color.BLUE);
            var show = type.getDeclaredMethod("show", Bitmap.class, int.class);
            var compare = type.getDeclaredMethod("compare", Bitmap.class, boolean.class, int.class, ZoomImageTiles.class);
            show.setAccessible(true); compare.setAccessible(true);
            show.invoke(view, enhanced, 0);
            compare.invoke(view, original, true, 2, null);
            view.layout(0, 0, 200, 200);
            Bitmap screen = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(screen));
            assertEquals(Color.RED, screen.getPixel(30, 100));
            assertEquals(Color.BLUE, screen.getPixel(170, 100));
            compare.invoke(view, original, false, 2, null);
            view.draw(new Canvas(screen));
            assertEquals(Color.BLUE, screen.getPixel(30, 100));
            assertEquals(Color.BLUE, screen.getPixel(170, 100));
        }
    }

    @Test public void cacheKeepsOriginalDetailAfterSmallPreviewDecode() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        Server server = Store.get(context).server(Server.LOCAL_ID);
        App.drop(server.id);
        File root = new File(server.startPath);
        assertTrue(root.isDirectory() || root.mkdirs());
        File file = new File(root, "native-original-detail.png");
        Bitmap source = Bitmap.createBitmap(3200, 100, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.BLACK);
        for (int y = 0; y < 100; y++) source.setPixel(1601, y, Color.WHITE);
        try {
            try (FileOutputStream output = new FileOutputStream(file)) {
                assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            RemoteEntry entry = App.connected(context, server).stat(file.getPath());
            Bitmap preview = MediaPreview.load(context, server, entry, 64, () -> false);
            assertTrue(preview.getWidth() <= 64);
            try (OriginalImageCache.Lease original = OriginalImageCache.acquire(context, server, entry, () -> false)) {
                // Robolectric's region-decoder shadow returns blank pixels even with native graphics.
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 1;
                Bitmap decoded = BitmapFactory.decodeFile(original.file.getPath(), options);
                assertNotNull(decoded);
                assertEquals(3200, decoded.getWidth());
                Bitmap region = Bitmap.createBitmap(decoded, 1600, 0, 64, 100);
                assertEquals(64, region.getWidth());
                assertEquals(Color.WHITE, region.getPixel(1, 50));
                assertEquals(Color.BLACK, region.getPixel(0, 50));
            }
        } finally {
            OriginalImageCache.trim(); file.delete();
        }
    }
}
