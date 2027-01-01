package com.ferry.sftp;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.ComponentCallbacks2;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.MotionEvent;
import android.view.View;

import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowLooper;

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
            var compare = type.getDeclaredMethod("compare", Bitmap.class, boolean.class, int.class);
            show.setAccessible(true); compare.setAccessible(true);
            show.invoke(view, enhanced, 0);
            compare.invoke(view, original, true, 2);
            view.layout(0, 0, 200, 200);
            Bitmap screen = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
            view.draw(new Canvas(screen));
            assertEquals(Color.RED, screen.getPixel(30, 100));
            assertEquals(Color.BLUE, screen.getPixel(170, 100));
            compare.invoke(view, original, false, 2);
            view.draw(new Canvas(screen));
            assertEquals(Color.BLUE, screen.getPixel(30, 100));
            assertEquals(Color.BLUE, screen.getPixel(170, 100));
        }
    }

    @Test public void currentPageRestoresTilesOnResumeAndAtTheNextZoomAfterTrim() throws Exception {
        var context = RuntimeEnvironment.getApplication();
        Server server = Store.get(context).server(Server.LOCAL_ID);
        App.drop(server.id);
        File root = new File(server.startPath);
        assertTrue(root.isDirectory() || root.mkdirs());
        File file = File.createTempFile("gallery-trim-", ".png", root);
        try {
            Bitmap sample = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            try (var output = new FileOutputStream(file)) {
                assertTrue(sample.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            RemoteEntry entry = App.connected(context, server).stat(file.getPath());
            assertNotNull(entry);
            RemoteEntry other = new RemoteEntry("neighbor.png", file.getPath() + "-neighbor.png", false);
            Intent intent;
            try (var source = Robolectric.buildActivity(Activity.class).create()) {
                GalleryActivity.open(source.get(), server, entry, null, List.of(entry, other));
                intent = Shadows.shadowOf(source.get()).getNextStartedActivity().putExtra("manga", false);
            }

            var controller = Robolectric.buildActivity(GalleryActivity.class, intent).setup();
            GalleryActivity gallery = controller.get();
            ZoomImageTiles active;
            View image;
            Bitmap visible;
            var render = GalleryActivity.class.getDeclaredMethod("showPreviewBitmap", Bitmap.class);
            render.setAccessible(true);
            try (controller) {
                image = (View) value(gallery, "image");
                View neighbor = (View) value(gallery, "neighbor");
                ZoomImageTiles first = awaitTiles(gallery);
                visible = (Bitmap) value(image, "bitmap");

                controller.pause();
                gallery.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN);
                assertTrue((boolean) value(first, "closed"));
                assertNull(value(image, "tiles"));
                assertSame(visible, value(image, "bitmap"));
                render.invoke(gallery, visible);
                assertNull(value(gallery, "tiles"));

                controller.resume();
                ZoomImageTiles resumed = awaitTiles(gallery);
                assertNotSame(first, resumed);
                assertSame(resumed, value(image, "tiles"));

                gallery.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
                assertNull(value(gallery, "tiles"));
                View page = (View) value(gallery, "page");
                View.OnTouchListener touch = Shadows.shadowOf(page).getOnTouchListener();
                MotionEvent down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10, 10, 0);
                try {
                    touch.onTouch(page, down);
                    assertNull(value(gallery, "tiles"));
                    image.setScaleX(2f);
                    touch.onTouch(page, down);
                } finally {
                    down.recycle();
                }
                active = awaitTiles(gallery);
                assertNotSame(resumed, active);
                assertSame(active, value(image, "tiles"));
                assertEquals(0, value(gallery, "index"));
                assertNull(value(neighbor, "tiles"));
            }
            assertTrue((boolean) value(active, "closed"));
            render.invoke(gallery, visible);
            assertNull(value(gallery, "tiles"));
            assertNull(value(image, "tiles"));
        } finally {
            OriginalImageCache.trim();
            file.delete();
        }
    }

    private static ZoomImageTiles awaitTiles(GalleryActivity gallery) throws Exception {
        for (int i = 0; i < 150; i++) {
            ShadowLooper.idleMainLooper();
            ZoomImageTiles tiles = (ZoomImageTiles) value(gallery, "tiles");
            if (tiles != null) return tiles;
            Thread.sleep(20);
        }
        throw new AssertionError("The visible page never received a tiled decoder");
    }

    private static Object value(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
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
