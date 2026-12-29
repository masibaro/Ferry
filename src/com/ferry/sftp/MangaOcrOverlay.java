package com.ferry.sftp;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;

final class MangaOcrOverlay {
    private MangaOcrOverlay() {}

    static final class Line {
        final RectF bounds;
        final String text;
        final int background;

        Line(RectF bounds, String text, int background) {
            this.bounds = bounds;
            this.text = text;
            this.background = background;
        }
    }

    static List<Line> prepare(Bitmap source, Rect crop, int width, int height, String data,
                              BooleanSupplier obsolete) throws JSONException {
        List<Line> result = new ArrayList<>();
        JSONArray lines = new JSONArray(data);
        for (int i = 0; i < Math.min(250, lines.length()); i++) {
            if (obsolete.getAsBoolean()) return Collections.emptyList();
            JSONObject item = lines.getJSONObject(i);
            if (item.getDouble("confidence") < 85) continue;
            String text = item.getString("text").trim();
            if (text.isEmpty() || text.length() > 200 || text.indexOf('\n') >= 0) continue;
            JSONObject box = item.optJSONObject("box");
            if (box == null) continue;
            int x0 = box.getInt("x0"), y0 = box.getInt("y0");
            int x1 = box.getInt("x1"), y1 = box.getInt("y1");
            if (x0 < 0 || y0 < 0 || x1 > width || y1 > height || x1 <= x0 || y1 <= y0) continue;
            Rect rect = new Rect(crop.left + (int) Math.floor((double) x0 * crop.width() / width),
                    crop.top + (int) Math.floor((double) y0 * crop.height() / height),
                    crop.left + (int) Math.ceil((double) x1 * crop.width() / width),
                    crop.top + (int) Math.ceil((double) y1 * crop.height() / height));
            if (rect.height() < 3 || rect.width() < rect.height() || rect.height() > 96) continue;
            rect.inset(-1, -1);
            int background = background(source, crop, rect);
            if (background == Color.TRANSPARENT) continue;
            RectF normalized = new RectF((rect.left - crop.left) / (float) crop.width(),
                    (rect.top - crop.top) / (float) crop.height(),
                    (rect.right - crop.left) / (float) crop.width(),
                    (rect.bottom - crop.top) / (float) crop.height());
            boolean overlaps = false;
            for (Line previous : result) {
                if (RectF.intersects(previous.bounds, normalized)) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) result.add(new Line(normalized, text, background));
        }
        return result;
    }

    private static int background(Bitmap source, Rect crop, Rect rect) {
        if (rect.left <= crop.left || rect.top <= crop.top
                || rect.right >= crop.right || rect.bottom >= crop.bottom) return Color.TRANSPARENT;
        int stride = rect.width() + 2, rows = rect.height() + 2;
        int[] pixels = new int[stride * rows];
        source.getPixels(pixels, 0, stride, rect.left - 1, rect.top - 1, stride, rows);
        int paper = pixels[0];
        if (Color.alpha(paper) != 255 || Color.red(paper) < 225
                || Color.green(paper) < 225 || Color.blue(paper) < 225) return Color.TRANSPARENT;
        int rim = 0, rimMatches = 0, fillMatches = 0, dark = 0;
        // A bright, nearly uniform rim and mostly paper-colored interior exclude panel edges and artwork.
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < stride; x++) {
                int pixel = pixels[y * stride + x];
                if (Color.alpha(pixel) != 255 || Math.abs(Color.red(pixel) - Color.blue(pixel)) > 28
                        || Math.abs(Color.red(pixel) - Color.green(pixel)) > 28
                        || Math.abs(Color.green(pixel) - Color.blue(pixel)) > 28) return Color.TRANSPARENT;
                boolean matches = Math.abs(Color.red(pixel) - Color.red(paper)) <= 20
                        && Math.abs(Color.green(pixel) - Color.green(paper)) <= 20
                        && Math.abs(Color.blue(pixel) - Color.blue(paper)) <= 20;
                if (x == 0 || y == 0 || x == stride - 1 || y == rows - 1) {
                    rim++;
                    if (matches) rimMatches++;
                } else if (matches) {
                    fillMatches++;
                } else if (Color.red(pixel) < Color.red(paper) - 30
                        && Color.green(pixel) < Color.green(paper) - 30
                        && Color.blue(pixel) < Color.blue(paper) - 30) {
                    dark++;
                }
            }
        }
        return dark >= 3 && rimMatches * 100 >= 98 * rim && fillMatches * 100 >= 45 * rect.width() * rect.height()
                ? paper : Color.TRANSPARENT;
    }

    static void draw(Canvas canvas, RectF image, List<Line> lines, Paint paint, Rect ink) {
        for (Line line : lines) {
            float left = image.left + line.bounds.left * image.width();
            float top = image.top + line.bounds.top * image.height();
            float width = line.bounds.width() * image.width();
            float height = line.bounds.height() * image.height();
            if (width <= 0 || height <= 0) continue;
            // Measure at a fixed size so the overlay scales continuously with the page.
            paint.setTextSize(100);
            paint.getTextBounds(line.text, 0, line.text.length(), ink);
            if (ink.isEmpty()) continue;
            float scale = Math.min(height * .85f / ink.height(), width * .96f / ink.width());
            if (ink.height() * scale < height * .60f) continue;
            canvas.save();
            canvas.clipRect(left, top, left + width, top + height);
            paint.setColor(line.background);
            canvas.drawRect(left, top, left + width, top + height, paint);
            canvas.translate(left + width / 2, top + height / 2);
            canvas.scale(scale, scale);
            paint.setColor(Color.BLACK);
            canvas.drawText(line.text, -ink.exactCenterX(), -ink.exactCenterY(), paint);
            canvas.restore();
        }
    }
}
