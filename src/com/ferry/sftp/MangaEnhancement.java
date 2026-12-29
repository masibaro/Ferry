package com.ferry.sftp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.util.function.BooleanSupplier;

final class MangaEnhancement {
    private MangaEnhancement() {}

    static Bitmap apply(Bitmap source, int strength, BooleanSupplier obsolete) {
        if (obsolete.getAsBoolean()) return null;
        int width = source.getWidth(), height = source.getHeight();
        double scale = Math.min(2, 2048.0 / Math.max(width, height));
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        Bitmap sharpened = source.copy(Bitmap.Config.ARGB_8888, true);
        if (sharpened == null) throw new IllegalStateException("Could not copy manga preview");
        if ((width >= 3 && height >= 3 && !sharpenRows(source, sharpened, strength, obsolete))
                || obsolete.getAsBoolean()) {
            sharpened.recycle();
            return null;
        }
        if (targetWidth == width && targetHeight == height) return sharpened;
        try {
            Bitmap result = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888);
            new Canvas(result).drawBitmap(sharpened, null, new Rect(0, 0, targetWidth, targetHeight),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            return result;
        } finally {
            sharpened.recycle();
        }
    }

    private static boolean sharpenRows(Bitmap source, Bitmap result, int strength, BooleanSupplier obsolete) {
        int width = source.getWidth(), height = source.getHeight();
        int[] above = new int[width], row = new int[width], below = new int[width], output = new int[width];
        source.getPixels(above, 0, width, 0, 0, width, 1);
        source.getPixels(row, 0, width, 0, 1, width, 1);
        for (int y = 1; y < height - 1; y++) {
            if (obsolete.getAsBoolean()) return false;
            source.getPixels(below, 0, width, 0, y + 1, width, 1);
            output[0] = row[0];
            output[width - 1] = row[width - 1];
            for (int x = 1; x < width - 1; x++) {
                output[x] = sharpen(row[x], row[x - 1], row[x + 1], above[x], below[x], strength);
            }
            result.setPixels(output, 0, width, 0, y, width, 1);
            int[] used = above;
            above = row;
            row = below;
            below = used;
        }
        return true;
    }

    private static int sharpen(int center, int left, int right, int above, int below, int strength) {
        if ((center & left & right & above & below) >>> 24 != 255) return center;
        int value = luma(center), l = luma(left), r = luma(right), a = luma(above), b = luma(below);
        int low = Math.min(value, Math.min(Math.min(l, r), Math.min(a, b)));
        int high = Math.max(value, Math.max(Math.max(l, r), Math.max(a, b)));
        if (high - low < 6) return center;
        int edge = 4 * value - l - r - a - b;
        int haloLimit = Math.min(strength == 1 ? 24 : 44, (high - low) / 2);
        int delta = Math.min(haloLimit, Math.max(0, Math.abs(edge) - 4) * strength / 2);
        if (edge < 0) delta = -delta;
        return 0xff000000 | (channel((center >>> 16) & 255, delta) << 16)
                | (channel((center >>> 8) & 255, delta) << 8) | channel(center & 255, delta);
    }

    private static int luma(int color) {
        return (77 * ((color >>> 16) & 255) + 150 * ((color >>> 8) & 255) + 29 * (color & 255)) >>> 8;
    }

    private static int channel(int value, int delta) {
        return Math.max(0, Math.min(255, value + delta));
    }
}
