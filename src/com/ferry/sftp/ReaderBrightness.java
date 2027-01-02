package com.ferry.sftp;

import android.app.Activity;
import android.graphics.Color;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

final class ReaderBrightness {
    private final Activity activity;
    private final TextView indicator;
    private final Runnable hide;
    private final int slop;

    ReaderBrightness(Activity activity, FrameLayout body) {
        this.activity = activity;
        slop = ViewConfiguration.get(activity).getScaledTouchSlop();
        indicator = Ui.text(activity, "", 14, Color.WHITE, true);
        indicator.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(14), Ui.dp(8));
        indicator.setBackground(Ui.rect(0xDF242424, 12, 0));
        indicator.setVisibility(View.GONE);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        params.topMargin = Ui.dp(28);
        body.addView(indicator, params);
        hide = () -> indicator.setVisibility(View.GONE);
    }

    View.OnTouchListener wrap(View.OnTouchListener reader) {
        return new View.OnTouchListener() {
            private float x, y, start;
            private boolean candidate, adjusting, multiTouch;

            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    x = event.getX();
                    y = event.getY();
                    candidate = x >= 0 && x < view.getWidth() * .2f && view.getHeight() > 0;
                    adjusting = false;
                    multiTouch = false;
                } else if (action == MotionEvent.ACTION_MOVE && (candidate || adjusting)) {
                    if (multiTouch) return true;
                    float dy = y - event.getY();
                    if (!adjusting) {
                        float dx = Math.abs(event.getX() - x);
                        if (Math.max(dx, Math.abs(dy)) > slop) {
                            candidate = false;
                            if (Math.abs(dy) > dx * 1.25f) {
                                adjusting = true;
                                start = current(activity);
                                MotionEvent cancel = MotionEvent.obtain(event);
                                cancel.setAction(MotionEvent.ACTION_CANCEL);
                                if (!reader.onTouch(view, cancel)) view.onTouchEvent(cancel);
                                cancel.recycle();
                            }
                        }
                    }
                    if (adjusting) {
                        set(start + dy / Math.max(1, view.getHeight()));
                        return true;
                    }
                } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
                    candidate = false;
                    multiTouch = true;
                    if (adjusting) return true;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    candidate = false;
                    if (adjusting) {
                        if (action == MotionEvent.ACTION_UP && !multiTouch) {
                            set(start + (y - event.getY()) / Math.max(1, view.getHeight()));
                        }
                        adjusting = false;
                        return true;
                    }
                }
                if (adjusting) return true;
                return reader.onTouch(view, event);
            }
        };
    }

    static float current(Activity activity) {
        float value = activity.getWindow().getAttributes().screenBrightness;
        return value >= 0 ? value
                : Settings.System.getInt(activity.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128) / 255f;
    }

    private void set(float value) {
        float brightness = apply(activity, value);
        indicator.setText("밝기 " + Math.round(brightness * 100) + "%");
        indicator.setVisibility(View.VISIBLE);
        indicator.removeCallbacks(hide);
        indicator.postDelayed(hide, 850);
    }

    static float apply(Activity activity, float value) {
        WindowManager.LayoutParams params = activity.getWindow().getAttributes();
        float brightness = Math.max(.01f, Math.min(1f, value));
        if (params.screenBrightness != brightness) {
            params.screenBrightness = brightness;
            activity.getWindow().setAttributes(params);
        }
        return brightness;
    }
}
