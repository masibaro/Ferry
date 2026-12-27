package com.ferry.sftp;

import android.content.Context;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;
import com.tom_roush.pdfbox.text.TextPosition;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Text search over a PDF with per-match page rectangles (normalized 0..1, top-left origin). */
final class PdfText implements Closeable {
    static final class Hit {
        final int page;
        final List<float[]> rects;

        Hit(int page, List<float[]> rects) {
            this.page = page;
            this.rects = rects;
        }
    }

    private static final class Collector extends PDFTextStripper {
        final StringBuilder text = new StringBuilder();
        final List<TextPosition> positions = new ArrayList<>();

        Collector() throws IOException {
            setSortByPosition(true);
        }

        @Override protected void writeString(String string, List<TextPosition> glyphs) {
            for (int i = 0; i < string.length(); i++) {
                text.append(Character.toLowerCase(string.charAt(i)));
                positions.add(glyphs.isEmpty() ? null : glyphs.get(Math.min(i, glyphs.size() - 1)));
            }
        }

        @Override protected void writeWordSeparator() {
            text.append(' ');
            positions.add(null);
        }

        @Override protected void writeLineSeparator() {
            text.append(' ');
            positions.add(null);
        }
    }

    private final PDDocument document;

    PdfText(Context context, File file) throws IOException {
        PDFBoxResourceLoader.init(context.getApplicationContext());
        document = PDDocument.load(file);
    }

    List<Hit> search(int page, String query) throws IOException {
        List<Hit> hits = new ArrayList<>();
        StringBuilder needle = new StringBuilder();
        for (int i = 0; i < query.length(); i++) needle.append(Character.toLowerCase(query.charAt(i)));
        if (needle.length() == 0) return hits;
        Collector collector = new Collector();
        collector.setStartPage(page + 1);
        collector.setEndPage(page + 1);
        collector.getText(document);
        String haystack = collector.text.toString();
        for (int at = haystack.indexOf(needle.toString()); at >= 0;
             at = haystack.indexOf(needle.toString(), at + needle.length())) {
            List<float[]> rects = new ArrayList<>();
            float[] line = null;
            float lineHeight = 0;
            for (int i = at; i < at + needle.length(); i++) {
                TextPosition p = collector.positions.get(i);
                if (p == null || p.getPageWidth() <= 0 || p.getPageHeight() <= 0) continue;
                float left = p.getXDirAdj() / p.getPageWidth();
                float right = (p.getXDirAdj() + p.getWidthDirAdj()) / p.getPageWidth();
                float bottom = p.getYDirAdj() / p.getPageHeight();
                float top = (p.getYDirAdj() - p.getHeightDir()) / p.getPageHeight();
                if (line != null && Math.abs(bottom - line[3]) < lineHeight / 2) {
                    line[0] = Math.min(line[0], left);
                    line[1] = Math.min(line[1], top);
                    line[2] = Math.max(line[2], right);
                    line[3] = Math.max(line[3], bottom);
                } else {
                    line = new float[]{left, top, right, bottom};
                    lineHeight = bottom - top;
                    rects.add(line);
                }
            }
            hits.add(new Hit(page, rects));
        }
        return hits;
    }

    @Override public void close() throws IOException {
        document.close();
    }
}
