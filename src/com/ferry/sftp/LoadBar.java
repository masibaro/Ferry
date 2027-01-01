package com.ferry.sftp;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.function.LongSupplier;

/** Download progress that only appears once loading has taken more than two seconds. */
final class LoadBar extends LinearLayout {
    private static final long DELAY = 2000, POLL = 250;
    private final ProgressBar bar;
    private final TextView label;
    private boolean active;
    private long total;
    private volatile long lastPost;
    private volatile int generation;
    private Runnable pollTick;
    private final Runnable reveal = () -> {
        if (active) setVisibility(VISIBLE);
    };

    LoadBar(Context c, int color) {
        super(c);
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setVisibility(GONE);
        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setIndeterminate(true);
        addView(bar, new LayoutParams(Ui.dp(220), Ui.dp(8)));
        label = Ui.text(c, "", 13, color, false);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, Ui.dp(10), 0, 0);
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(label, new LayoutParams(-2, -2));
    }

    void tint(int color) {
        label.setTextColor(color);
    }

    /** Starts timing; total may be 0 when unknown. Call on the UI thread. */
    void begin(long totalBytes) {
        stopPolling();
        active = true;
        total = totalBytes;
        generation++;
        lastPost = 0;
        bar.setIndeterminate(totalBytes <= 0);
        bar.setProgress(0);
        label.setText("");
        setVisibility(GONE);
        App.cancelUi(reveal);
        App.uiDelayed(reveal, DELAY);
    }

    void end() {
        active = false;
        generation++;
        App.cancelUi(reveal);
        stopPolling();
        setVisibility(GONE);
    }

    @Override protected void onDetachedFromWindow() {
        end();
        super.onDetachedFromWindow();
    }

    /** Any thread. */
    void update(long done) {
        long now = System.currentTimeMillis();
        if (now - lastPost < 100) return;
        int g = generation;
        lastPost = now;
        App.ui(() -> {
            if (g == generation) show(done);
        });
    }

    void poll(LongSupplier done) {
        stopPolling();
        if (!active) return;
        pollTick = new Runnable() {
            @Override public void run() {
                if (pollTick != this) return;
                show(done.getAsLong());
                if (pollTick == this) App.uiDelayed(this, POLL);
            }
        };
        App.uiDelayed(pollTick, POLL);
    }

    private void stopPolling() {
        if (pollTick == null) return;
        App.cancelUi(pollTick);
        pollTick = null;
    }

    private void show(long done) {
        if (!active) return;
        if (total > 0) {
            int pct = (int) Math.min(100, done * 100 / total);
            bar.setIndeterminate(false);
            bar.setProgress((int) Math.min(1000, done * 1000 / total));
            label.setText(Ui.size(done) + " / " + Ui.size(total) + "  ·  " + pct + "%");
        } else {
            label.setText(Ui.size(done));
        }
    }
}
