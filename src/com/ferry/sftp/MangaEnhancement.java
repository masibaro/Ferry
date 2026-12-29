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
        width = Math.max(1, (int) Math.round(width * scale));
        height = Math.max(1, (int) Math.round(height * scale));
        Bitmap result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new Canvas(result).drawBitmap(source, null, new Rect(0, 0, width, height),
                new Paint(Paint.FILTER_BITMAP_FLAG));
        if (width < 3 || height < 3) return result;
        int[] above = new int[width], row = new int[width], below = new int[width], output = new int[width];
        result.getPixels(above, 0, width, 0, 0, width, 1);
        result.getPixels(row, 0, width, 0, 1, width, 1);
        for (int y = 1; y < height - 1; y++) {
            if (obsolete.getAsBoolean()) {
                result.recycle();
                return null;
            }
            result.getPixels(below, 0, width, 0, y + 1, width, 1);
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
        return result;
    }

    static int sharpen(int center, int left, int right, int above, int below, int strength) {
        if ((center & left & right & above & below) >>> 24 != 255) return center;
        int rgb = 0xff000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int value = (center >>> shift) & 255;
            int sum = ((left >>> shift) & 255) + ((right >>> shift) & 255)
                    + ((above >>> shift) & 255) + ((below >>> shift) & 255);
            int delta = (4 * value - sum) * strength / 16;
            rgb |= Math.max(0, Math.min(255, value + delta)) << shift;
        }
        return rgb;
    }
}
