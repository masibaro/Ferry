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
        return color >>> 24 == 255 && max <= 207 && max - min <= 24;
    }

    private static boolean paper(int color) {
        return color >>> 24 == 255 && (color & 255) >= 222
                && ((color >> 8) & 255) >= 222 && ((color >> 16) & 255) >= 222;
    }

    private static final class Scan {
        private final Bitmap source;
        private final BooleanSupplier obsolete;
        private final int width, height;
        private final int[] pixels;
        private final BitSet inkSeen = new BitSet(), paperSeen = new BitSet(), enclosed = new BitSet();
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
            List<Rect> glyphs = new ArrayList<>();
            int maxGlyph = Math.max(12, Math.max(width, height) / 28);
            for (int p = 0; p < pixels.length; p++) {
                if ((p & 4095) == 0 && obsolete.getAsBoolean()) return null;
                if (inkSeen.get(p) || !ink(pixels[p])) continue;
                Rect box = flood(p, false);
                if (box == null) return null;
                int w = box.width(), h = box.height();
                if (w < 2 || h < 3 || size < 5 || w > maxGlyph || h > maxGlyph
                        || w > 3 * h || h > 5 * w || !paperRing(box)) continue;
                if (glyphs.size() == 4096) return null;
                glyphs.add(box);
            }

            List<Rect> matches = new ArrayList<>();
            for (Rect box : glyphs) {
                if (obsolete.getAsBoolean()) return null;
                if (!inTextLine(box, glyphs)) continue;
                int seed = (box.top - 1) * width + box.left;
                if (!paperSeen.get(seed)) {
                    Rect background = flood(seed, true);
                    if (background == null) return null;
                    if (background.left > 0 && background.top > 0
                            && background.right < width && background.bottom < height
                            && background.width() <= width * 3 / 4 && background.height() <= height * 3 / 4
                            && size * 2 >= background.width() * background.height()) {
                        for (int i = 0; i < size; i++) enclosed.set(component[i]);
                    }
                }
                if (enclosed.get(seed)) matches.add(box);
            }

            if (matches.isEmpty() || obsolete.getAsBoolean()) return null;
            for (Rect box : matches) {
                for (int y = box.top; y < box.bottom; y++) {
                    for (int x = box.left; x < box.right; x++) {
                        int p = y * width + x, color = pixels[p];
                        if (ink(color)) {
                            pixels[p] = 0xff000000
                                    | ((((color >> 16) & 255) * 2 / 3) << 16)
                                    | ((((color >> 8) & 255) * 2 / 3) << 8)
                                    | ((color & 255) * 2 / 3);
                        }
                    }
                }
            }
            if (obsolete.getAsBoolean()) return null;
            Bitmap result = source.copy(Bitmap.Config.ARGB_8888, true);
            if (result == null) throw new IllegalStateException("Could not copy manga preview");
            result.setPixels(pixels, 0, width, 0, 0, width, height);
            return result;
        }

        private boolean paperRing(Rect box) {
            if (box.left == 0 || box.top == 0 || box.right == width || box.bottom == height) return false;
            for (int x = box.left; x < box.right; x++) {
                if (!paper(pixels[(box.top - 1) * width + x])
                        || !paper(pixels[box.bottom * width + x])) return false;
            }
            for (int y = box.top; y < box.bottom; y++) {
                if (!paper(pixels[y * width + box.left - 1])
                        || !paper(pixels[y * width + box.right])) return false;
            }
            return true;
        }

        private Rect flood(int start, boolean bright) {
            BitSet seen = bright ? paperSeen : inkSeen;
            size = 0;
            enqueue(start, bright, seen);
            int left = width, top = height, right = 0, bottom = 0;
            for (int i = 0; i < size; i++) {
                if ((i & 4095) == 0 && obsolete.getAsBoolean()) return null;
                int p = component[i], x = p % width, y = p / width;
                left = Math.min(left, x);
                top = Math.min(top, y);
                right = Math.max(right, x + 1);
                bottom = Math.max(bottom, y + 1);
                if (x > 0) enqueue(p - 1, bright, seen);
                if (x + 1 < width) enqueue(p + 1, bright, seen);
                if (y > 0) enqueue(p - width, bright, seen);
                if (y + 1 < height) enqueue(p + width, bright, seen);
            }
            return new Rect(left, top, right, bottom);
        }

        private void enqueue(int p, boolean bright, BitSet seen) {
            if (seen.get(p) || !(bright ? paper(pixels[p]) : ink(pixels[p]))) return;
            seen.set(p);
            if (size == component.length) {
                component = Arrays.copyOf(component, Math.min(pixels.length, component.length * 2));
            }
            component[size++] = p;
        }
    }

    private static boolean inTextLine(Rect box, List<Rect> glyphs) {
        int horizontal = 0, vertical = 0;
        for (Rect other : glyphs) {
            if (other == box) continue;
            int dx = Math.abs(other.centerX() - box.centerX());
            int dy = Math.abs(other.centerY() - box.centerY());
            int w = Math.max(box.width(), other.width()), h = Math.max(box.height(), other.height());
            if (Math.min(box.height(), other.height()) * 2 >= h
                    && dy <= Math.max(1, h / 3) && dx >= w / 2 && dx <= h * 4
                    && ++horizontal == 2) return true;
            if (Math.min(box.width(), other.width()) * 2 >= w
                    && dx <= Math.max(1, w / 3) && dy >= h / 2 && dy <= w * 4
                    && ++vertical == 2) return true;
        }
        return false;
    }
}
