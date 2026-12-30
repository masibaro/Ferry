package com.ferry.sftp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.media.ExifInterface;
import android.view.View;

import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** A single bounded visible-region tile, decoded from the original rather than an enlarged preview. */
final class ZoomImageTiles implements AutoCloseable {
    private static final int EDGE = 1536;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final View view;
    private final Consumer<String> information;
    private final Context context;
    private final Server server;
    private final RemoteEntry entry;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix orientation = new Matrix(), inverse = new Matrix();
    private volatile boolean closed;
    private boolean busy, unavailable;
    private OriginalImageCache.Lease original;
    private BitmapRegionDecoder decoder;
    private int width, height, rawWidth, rawHeight;
    private Spec desired;
    private Tile tile;

    private static final class Spec {
        final Rect rect;
        final int sample;
        final int strength;
        Spec(Rect rect, int sample, int strength) { this.rect = rect; this.sample = sample; this.strength = strength; }
        boolean same(Spec other) {
            return other != null && sample == other.sample && strength == other.strength && rect.equals(other.rect);
        }
    }

    private static final class Tile {
        final Spec spec;
        final Bitmap bitmap, enhanced;
        Tile(Spec spec, Bitmap bitmap, Bitmap enhanced) {
            this.spec = spec; this.bitmap = bitmap; this.enhanced = enhanced;
        }
    }

    ZoomImageTiles(View view, Server server, RemoteEntry entry, Consumer<String> information) {
        this.view = view;
        context = view.getContext().getApplicationContext();
        this.server = server;
        this.entry = entry;
        this.information = information;
        busy = true;
        worker.execute(() -> {
            try {
                original = OriginalImageCache.acquire(context, server, entry, () -> closed);
                if (closed) return;
                decoder = BitmapRegionDecoder.newInstance(original.file.getPath(), false);
                rawWidth = decoder.getWidth();
                rawHeight = decoder.getHeight();
                int exif = new ExifInterface(original.file.getPath()).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                orientation.setValues(orientation(exif, rawWidth, rawHeight));
                orientation.invert(inverse);
                boolean swapped = exif >= 5 && exif <= 8;
                int w = swapped ? rawHeight : rawWidth, h = swapped ? rawWidth : rawHeight;
                App.ui(() -> {
                    if (closed) return;
                    width = w; height = h; busy = false;
                    information.accept("원본 " + w + "×" + h + " · 확대 영역만 디코딩 (복원·OCR 아님)");
                    view.invalidate();
                });
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                App.ui(() -> {
                    if (closed) return;
                    busy = false; unavailable = true;
                    information.accept("이 원본은 영역 확대를 지원하지 않아요 · 미리보기 사용\n"
                            + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
                });
                release();
            } finally {
                if (closed) release();
            }
        });
    }

    static float[] orientation(int value, int w, int h) {
        switch (value) {
            case 2: return new float[]{-1, 0, w, 0, 1, 0, 0, 0, 1};
            case 3: return new float[]{-1, 0, w, 0, -1, h, 0, 0, 1};
            case 4: return new float[]{1, 0, 0, 0, -1, h, 0, 0, 1};
            case 5: return new float[]{0, 1, 0, 1, 0, 0, 0, 0, 1};
            case 6: return new float[]{0, -1, h, 1, 0, 0, 0, 0, 1};
            case 7: return new float[]{0, -1, h, -1, 0, w, 0, 0, 1};
            case 8: return new float[]{0, 1, 0, -1, 0, w, 0, 0, 1};
            default: return new float[]{1, 0, 0, 0, 1, 0, 0, 0, 1};
        }
    }

    void draw(Canvas canvas, RectF bounds, int part, int strength, boolean compare) {
        if (closed || unavailable || width == 0 || view.getScaleX() <= 1.05f || bounds.isEmpty()) return;
        float from = part == 2 ? width / 2f : 0;
        float to = part == 1 ? width / 2f : width;
        float sx = bounds.width() / (to - from), sy = bounds.height() / height;
        Tile shown = tile;
        if (shown != null && shown.spec.strength == strength) {
            int save = canvas.save();
            canvas.clipRect(bounds);
            Bitmap first = shown.enhanced == null || compare ? shown.bitmap : shown.enhanced;
            canvas.drawBitmap(first, tileMatrix(shown.spec, first, from, sx, sy, bounds), paint);
            if (compare && shown.enhanced != null) {
                canvas.clipRect(bounds.centerX(), bounds.top, bounds.right, bounds.bottom);
                canvas.drawBitmap(shown.enhanced, tileMatrix(shown.spec, shown.enhanced, from, sx, sy, bounds), paint);
            }
            canvas.restoreToCount(save);
        }
        float zoom = view.getScaleX(), vw = view.getWidth(), vh = view.getHeight();
        RectF visible = new RectF((0 - view.getTranslationX() - vw / 2) / zoom + vw / 2,
                (0 - view.getTranslationY() - vh / 2) / zoom + vh / 2,
                (vw - view.getTranslationX() - vw / 2) / zoom + vw / 2,
                (vh - view.getTranslationY() - vh / 2) / zoom + vh / 2);
        if (!visible.intersect(bounds)) return;
        visible.set(from + (visible.left - bounds.left) / sx, (visible.top - bounds.top) / sy,
                from + (visible.right - bounds.left) / sx, (visible.bottom - bounds.top) / sy);
        inverse.mapRect(visible);
        Rect rect = new Rect(Math.max(0, (int) Math.floor(visible.left / 64) * 64),
                Math.max(0, (int) Math.floor(visible.top / 64) * 64),
                Math.min(rawWidth, (int) Math.ceil(visible.right / 64) * 64),
                Math.min(rawHeight, (int) Math.ceil(visible.bottom / 64) * 64));
        if (rect.isEmpty()) return;
        int sample = 1;
        while (Math.max(rect.width(), rect.height()) / sample > EDGE
                || (long) rect.width() * rect.height() / sample / sample > 2L * 1024 * 1024
                || sx * zoom * sample < .75f) sample *= 2;
        Spec spec = new Spec(rect, sample, strength);
        desired = spec;
        if (!busy && (tile == null || !spec.same(tile.spec))) decode(spec);
    }

    private Matrix tileMatrix(Spec spec, Bitmap bitmap, float from, float sx, float sy, RectF bounds) {
        Matrix matrix = new Matrix();
        matrix.setScale(spec.rect.width() / (float) bitmap.getWidth(), spec.rect.height() / (float) bitmap.getHeight());
        matrix.postTranslate(spec.rect.left, spec.rect.top);
        matrix.postConcat(orientation);
        matrix.postTranslate(-from, 0);
        matrix.postScale(sx, sy);
        matrix.postTranslate(bounds.left, bounds.top);
        return matrix;
    }

    private void decode(Spec spec) {
        busy = true;
        worker.execute(() -> {
            Tile result = null;
            String error = null;
            try {
                if (!closed) {
                    BitmapFactory.Options options = new BitmapFactory.Options();
                    options.inSampleSize = spec.sample;
                    options.inPreferredConfig = Bitmap.Config.ARGB_8888;
                    Bitmap bitmap = decoder.decodeRegion(spec.rect, options);
                    if (bitmap == null) throw new IOException("확대 영역을 읽을 수 없어요");
                    Bitmap enhanced = spec.strength == 0 ? null
                            : MangaEnhancement.apply(bitmap, spec.strength, () -> closed);
                    result = new Tile(spec, bitmap, enhanced);
                }
            } catch (IOException | RuntimeException | OutOfMemoryError failure) {
                error = "원본 영역 확대 실패 · 미리보기 사용";
            }
            Tile decoded = result;
            String message = error;
            App.ui(() -> {
                busy = false;
                if (closed) return;
                if (message != null) { unavailable = true; information.accept(message); }
                else if (spec.same(desired)) {
                    tile = decoded;
                    information.accept("원본 " + width + "×" + height + " · 영역 샘플 1/" + spec.sample
                            + (spec.strength == 0 ? "" : " · 보정은 추정 필터 (세부 복원 아님)"));
                }
                view.invalidate();
            });
        });
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        tile = null;
        worker.execute(this::release);
        worker.shutdown();
    }

    private void release() {
        if (decoder != null) { decoder.recycle(); decoder = null; }
        if (original != null) { original.close(); original = null; }
    }
}
