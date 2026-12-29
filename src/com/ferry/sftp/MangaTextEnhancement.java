package com.ferry.sftp;

import android.graphics.Bitmap;
import android.graphics.Rect;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.function.BooleanSupplier;

final class MangaTextEnhancement {
    private MangaTextEnhancement() {}

    // Returns a new display bitmap only when there are confident text candidates.
    static Bitmap apply(Bitmap source, BooleanSupplier obsolete) {
        int width = source.getWidth(), height = source.getHeight();
        if (width < 24 || height < 24 || obsolete.getAsBoolean()) return null;
        Scan scan = new Scan(source, obsolete);
        return scan.enhance();
    }

    private static boolean ink(int color) {
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
        return color >>> 24 == 255 && max <= 228 && max - min <= 24;
    }

    private static boolean paper(int color) {
        return color >>> 24 == 255 && (color & 255) >= 214
                && ((color >> 8) & 255) >= 214 && ((color >> 16) & 255) >= 214;
    }

    private static int gray(int color) {
        return (((color >> 16) & 255) + ((color >> 8) & 255) + (color & 255)) / 3;
    }

    private static final class Glyph {
        final Rect box;
        final int paper;

        Glyph(Rect box, int paper) {
            this.box = box;
            this.paper = paper;
        }
    }

    private static final class Scan {
        private final Bitmap source;
        private final BooleanSupplier obsolete;
        private final int width, height;
        private final int[] pixels;
        private final BitSet inkSeen = new BitSet();
        private int[] component = new int[256];
        private int size;

        Scan(Bitmap source, BooleanSupplier obsolete) {
            this.source = source;
            this.obsolete = obsolete;
            width = source.getWidth();
            height = source.getHeight();
            pixels = new int[width * height];
            source.getPixels(pixels, 0, width, 0, 0, width, height);
        }

        Bitmap enhance() {
            List<Glyph> glyphs = new ArrayList<>();
            int maxGlyph = Math.max(12, Math.max(width, height) / 28);
            for (int p = 0; p < pixels.length; p++) {
                if ((p & 4095) == 0 && obsolete.getAsBoolean()) return null;
                if (inkSeen.get(p) || !ink(pixels[p])) continue;
                Rect box = flood(p);
                if (box == null) return null;
                int w = box.width(), h = box.height();
                if (size < 2 || w > maxGlyph || h > maxGlyph
                        || w > 4 * h || h > 5 * w) continue;
                int background = localPaper(box);
                if (background == 0) continue;
                int darkest = 255;
                for (int i = 0; i < size; i++) darkest = Math.min(darkest, gray(pixels[component[i]]));
                if (background - darkest < 16) continue;
                if (glyphs.size() == 4096) return null;
                glyphs.add(new Glyph(box, background));
            }

            BitSet corrected = new BitSet();
            for (Glyph glyph : glyphs) {
                if (obsolete.getAsBoolean()) return null;
                Rect box = glyph.box;
                if (!inTextLine(glyph, glyphs)) continue;
                for (int y = box.top; y < box.bottom; y++) {
                    for (int x = box.left; x < box.right; x++) {
                        int p = y * width + x, color = pixels[p];
                        if (corrected.get(p) || !ink(color)) continue;
                        int contrast = glyph.paper - gray(color);
                        if (contrast < 12 || gray(color) == 0) continue;
                        int amount = Math.min(80, (contrast - 8) * 2);
                        pixels[p] = 0xff000000
                                | (Math.max(0, ((color >> 16) & 255) - amount) << 16)
                                | (Math.max(0, ((color >> 8) & 255) - amount) << 8)
                                | Math.max(0, (color & 255) - amount);
                        corrected.set(p);
                    }
                }
            }
            if (corrected.isEmpty() || obsolete.getAsBoolean()) return null;
            Bitmap result = source.copy(Bitmap.Config.ARGB_8888, true);
            if (result == null) throw new IllegalStateException("Could not copy manga preview");
            result.setPixels(pixels, 0, width, 0, 0, width, height);
            return result;
        }

        // A local bright surround survives JPEG halos and balloons that open into the gutter.
        private int localPaper(Rect box) {
            int margin = Math.max(2, Math.max(box.width(), box.height()) / 3);
            int left = box.left - margin, right = box.right + margin;
            int top = box.top - margin, bottom = box.bottom + margin;
            if (left < 0 || right > width || top < 0 || bottom > height) return 0;
            int bright = 0, sum = 0;
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++) {
                    if (box.contains(x, y)) continue;
                    int color = pixels[y * width + x];
                    if (paper(color)) {
                        bright++;
                        sum += gray(color);
                    }
                }
            }
            int surround = (right - left) * (bottom - top) - box.width() * box.height();
            return bright * 3 >= surround * 2 ? sum / bright : 0;
        }

        private Rect flood(int start) {
            size = 0;
            enqueue(start);
            int left = width, top = height, right = 0, bottom = 0;
            for (int i = 0; i < size; i++) {
                if ((i & 4095) == 0 && obsolete.getAsBoolean()) return null;
                int p = component[i], x = p % width, y = p / width;
                left = Math.min(left, x);
                top = Math.min(top, y);
                right = Math.max(right, x + 1);
                bottom = Math.max(bottom, y + 1);
                if (x > 0) enqueue(p - 1);
                if (x + 1 < width) enqueue(p + 1);
                if (y > 0) enqueue(p - width);
                if (y + 1 < height) enqueue(p + width);
            }
            return new Rect(left, top, right, bottom);
        }

        private void enqueue(int p) {
            if (inkSeen.get(p) || !ink(pixels[p])) return;
            inkSeen.set(p);
            if (size == component.length) {
                component = Arrays.copyOf(component, Math.min(pixels.length, component.length * 2));
            }
            component[size++] = p;
        }
    }

    private static boolean inTextLine(Glyph glyph, List<Glyph> glyphs) {
        Rect box = glyph.box;
        int horizontal = 0, vertical = 0;
        for (Glyph neighbor : glyphs) {
            if (neighbor == glyph || Math.abs(neighbor.paper - glyph.paper) > 16) continue;
            Rect other = neighbor.box;
            int dx = Math.abs(other.centerX() - box.centerX());
            int dy = Math.abs(other.centerY() - box.centerY());
            int w = Math.max(box.width(), other.width()), h = Math.max(box.height(), other.height());
            if (Math.min(box.height(), other.height()) * 2 >= h
                    && dy <= Math.max(2, h / 3) && dx >= Math.max(2, w / 2) && dx <= Math.max(12, h * 4)
                    && ++horizontal == 2) return true;
            if (Math.min(box.width(), other.width()) * 2 >= w
                    && dx <= Math.max(2, w / 3) && dy >= Math.max(2, h / 2) && dy <= Math.max(12, w * 4)
                    && ++vertical == 2) return true;
        }
        return false;
    }
}
