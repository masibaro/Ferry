package com.ferry.sftp;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Paint;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.LineHeightSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Text size, line/paragraph spacing and page margins shared by the TXT and EPUB readers. */
final class ReaderFormat {
    interface Fmt {
        String of(int v);
    }

    static final class Row {
        final String label, key;
        final int[] values;
        final int def;
        final Fmt fmt;

        Row(String label, String key, int[] values, int def, Fmt fmt) {
            this.label = label;
            this.key = key;
            this.values = values;
            this.def = def;
            this.fmt = fmt;
        }
    }

    static final int SIZE = 0, LINE = 1, PARA = 2, TOP = 3, SIDE = 4;
    private final SharedPreferences prefs;
    private final Row[] rows;

    private ReaderFormat(SharedPreferences prefs, Row[] rows) {
        this.prefs = prefs;
        this.rows = rows;
    }

    static ReaderFormat forText(Context c) {
        SharedPreferences p = c.getSharedPreferences("ferry_reader", Context.MODE_PRIVATE);
        int size = Math.round(p.getFloat("text_size", 17f));
        return new ReaderFormat(p, new Row[]{
                new Row("글자 크기", "text_fs", range(11, 32, 1), size, v -> v + "sp"),
                new Row("줄 간격", "text_line", range(100, 250, 10), 150, v -> v / 100f + "배"),
                new Row("문단 간격", "text_para", range(0, 200, 10), 0, v -> v == 0 ? "없음" : v + "%"),
                new Row("상하 여백", "text_top", range(0, 96, 4), 24, v -> v + "dp"),
                new Row("좌우 여백", "text_side", range(0, 80, 2), 18, v -> v + "dp")});
    }

    static ReaderFormat forEpub(Context c) {
        SharedPreferences p = c.getSharedPreferences("ferry_reader", Context.MODE_PRIVATE);
        return new ReaderFormat(p, new Row[]{
                new Row("글자 크기", "epub_zoom", range(60, 260, 10), 100, v -> v + "%"),
                new Row("줄 간격", "epub_line", withZero(range(100, 250, 10)), 0, v -> v == 0 ? "책 기본" : v / 100f + "배"),
                new Row("문단 간격", "epub_para", withZero(range(10, 200, 10)), 0, v -> v == 0 ? "책 기본" : v + "%"),
                new Row("상하 여백", "epub_top", range(0, 96, 4), 24, v -> v + "dp"),
                new Row("좌우 여백", "epub_side", range(0, 80, 2), 18, v -> v + "dp")});
    }

    int get(int row) {
        return prefs.getInt(rows[row].key, rows[row].def);
    }

    private static int[] range(int min, int max, int step) {
        int[] out = new int[(max - min) / step + 1];
        for (int i = 0; i < out.length; i++) out[i] = min + i * step;
        return out;
    }

    private static int[] withZero(int[] v) {
        int[] out = new int[v.length + 1];
        System.arraycopy(v, 0, out, 1, v.length);
        return out;
    }

    private static int indexOf(int[] values, int v) {
        int best = 0;
        for (int i = 0; i < values.length; i++) {
            if (Math.abs(values[i] - v) < Math.abs(values[best] - v)) best = i;
        }
        return best;
    }

    /** Live-editing sheet; changed runs after every adjustment. */
    void show(Context c, Runnable changed) {
        LinearLayout panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(Ui.rect(Ui.SURFACE, 24, Ui.LINE));
        panel.setPadding(Ui.dp(8), Ui.dp(14), Ui.dp(8), Ui.dp(10));
        TextView head = Ui.text(c, "서식", 17, Ui.TEXT, true);
        head.setPadding(Ui.dp(14), 0, Ui.dp(14), Ui.dp(6));
        head.setAccessibilityHeading(true);
        panel.addView(head);
        TextView[] values = new TextView[rows.length];
        for (int i = 0; i < rows.length; i++) {
            final int row = i;
            LinearLayout line = new LinearLayout(c);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(Ui.dp(14), 0, Ui.dp(6), 0);
            line.addView(Ui.text(c, rows[i].label, 15, Ui.TEXT, false), Ui.weight(1));
            line.addView(step(c, "−", rows[i].label + " 줄이기", v -> change(row, -1, values, changed)));
            values[i] = Ui.text(c, "", 14, Ui.TEXT, true);
            values[i].setGravity(Gravity.CENTER);
            values[i].setMinWidth(Ui.dp(64));
            line.addView(values[i]);
            line.addView(step(c, "+", rows[i].label + " 늘리기", v -> change(row, 1, values, changed)));
            panel.addView(line);
            values[i].setText(rows[i].fmt.of(get(i)));
        }
        TextView reset = Ui.text(c, "기본값으로", 14, Ui.ACCENT, true);
        reset.setGravity(Gravity.CENTER);
        reset.setMinHeight(Ui.dp(48));
        reset.setOnClickListener(v -> {
            SharedPreferences.Editor e = prefs.edit();
            for (Row r : rows) e.remove(r.key);
            e.apply();
            for (int i = 0; i < rows.length; i++) values[i].setText(rows[i].fmt.of(get(i)));
            changed.run();
        });
        panel.addView(reset, Ui.lp(-1, -2));
        Dialog d = Ui.dialog(c, panel, true);
        d.getWindow().setDimAmount(0f);
        d.show();
    }

    private TextView step(Context c, String label, String description, View.OnClickListener l) {
        TextView b = Ui.text(c, label, 22, Ui.TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinimumWidth(Ui.dp(52));
        b.setMinimumHeight(Ui.dp(48));
        b.setContentDescription(description);
        b.setOnClickListener(l);
        return b;
    }

    private void change(int row, int dir, TextView[] labels, Runnable changed) {
        int[] values = rows[row].values;
        int i = Math.max(0, Math.min(values.length - 1, indexOf(values, get(row)) + dir));
        prefs.edit().putInt(rows[row].key, values[i]).apply();
        labels[row].setText(rows[row].fmt.of(values[i]));
        changed.run();
    }

    /** Adds the gap after each paragraph as extra height on its last line. */
    static CharSequence style(String text, int gapPx) {
        if (gapPx <= 0) return text;
        SpannableString s = new SpannableString(text);
        int start = 0;
        while (start < text.length()) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? text.length() : nl + 1;
            s.setSpan(new Gap(gapPx, end), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            start = end;
        }
        return s;
    }

    private static final class Gap implements LineHeightSpan {
        private final int extra, end;

        Gap(int extra, int end) {
            this.extra = extra;
            this.end = end;
        }

        @Override public void chooseHeight(CharSequence text, int start, int lineEnd, int spanStartV, int lineHeight,
                Paint.FontMetricsInt fm) {
            if (lineEnd >= end) {
                fm.descent += extra;
                fm.bottom += extra;
            }
        }
    }
}
