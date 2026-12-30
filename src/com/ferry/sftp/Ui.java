package com.ferry.sftp;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Design tokens and small view factories. The look: warm paper, ink text, hairline borders, one accent. */
final class Ui {
    static boolean dark;
    static int BG, SURFACE, LINE, TEXT, SUB, ACCENT, PRIMARY, ON_PRIMARY, DANGER, SELECT;
    private static float density = 1f;

    private Ui() {}

    static void init(Context c) {
        App.initialize(c);
        if (c instanceof Activity && Privacy.enabled(c)) {
            ((Activity) c).getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        int theme = Store.get(c).pref("theme", 0);
        dark = theme == 2 || (theme == 0
                && (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES);
        density = c.getResources().getDisplayMetrics().density;
        if (dark) {
            BG = 0xFF0F0F0E; SURFACE = 0xFF171716; LINE = 0xFF2A2A28; TEXT = 0xFFF1F0EC; SUB = 0xFFABA79F;
            ACCENT = 0xFF3DD6B0; PRIMARY = 0xFFF1F0EC; ON_PRIMARY = 0xFF111111; DANGER = 0xFFFF6B5E; SELECT = 0xFF1B2A26;
        } else {
            BG = 0xFFFAF9F6; SURFACE = 0xFFFFFFFF; LINE = 0xFFE8E6E1; TEXT = 0xFF151515; SUB = 0xFF66635D;
            ACCENT = 0xFF0C715D; PRIMARY = 0xFF151515; ON_PRIMARY = 0xFFFFFFFF; DANGER = 0xFFB32C21; SELECT = 0xFFE7F1EE;
        }
    }

    static int dp(float v) {
        return Math.round(v * density);
    }

    static void window(Activity a) {
        init(a);
        Window w = a.getWindow();
        if (Privacy.enabled(a)) w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        w.setBackgroundDrawable(new ColorDrawable(BG));
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        int flags = w.getDecorView().getSystemUiVisibility();
        if (dark) {
            flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } else {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        w.getDecorView().setSystemUiVisibility(flags);
    }

    static GradientDrawable rect(int fill, float radiusDp, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radiusDp));
        if (stroke != 0) g.setStroke(Math.max(1, dp(0.75f)), stroke);
        return g;
    }

    static Drawable ripple(Drawable content, float radiusDp) {
        int c = dark ? 0x22FFFFFF : 0x14000000;
        return new RippleDrawable(ColorStateList.valueOf(c), content, rect(Color.WHITE, radiusDp, 0));
    }

    static void press(View v, int fill, float radiusDp, int stroke) {
        v.setBackground(ripple(rect(fill, radiusDp, stroke), radiusDp));
    }

    static TextView text(Context c, CharSequence s, float sp, int color, boolean medium) {
        TextView t = new TextView(c) {
            @Override public CharSequence getAccessibilityClassName() {
                return isClickable() ? android.widget.Button.class.getName() : super.getAccessibilityClassName();
            }
        };
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        return t;
    }

    static TextView mono(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color, false);
        t.setTypeface(Typeface.MONOSPACE);
        return t;
    }

    static TextView ellipsized(TextView t, TextUtils.TruncateAt where) {
        t.setSingleLine(true);
        t.setEllipsize(where);
        return t;
    }

    static ImageView icon(Context c, int res, int tint, float sizeDp) {
        ImageView v = new ImageView(c);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setImageResource(res);
        v.setColorFilter(tint);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return v;
    }

    static FrameLayout iconButton(Context c, int res, int tint, String label, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(c) {
            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        ImageView i = new ImageView(c);
        i.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        i.setImageResource(res);
        i.setColorFilter(tint);
        f.addView(i, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        f.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        f.setMinimumWidth(dp(48));
        f.setMinimumHeight(dp(48));
        f.setBackground(ripple(null, 24));
        f.setContentDescription(label);
        f.setFocusable(true);
        f.setOnClickListener(l);
        f.setClickable(true);
        return f;
    }

    static void setIcon(FrameLayout button, int res, int tint) {
        ImageView i = (ImageView) button.getChildAt(0);
        i.setImageResource(res);
        i.setColorFilter(tint);
    }

    static final int[][] READER_THEMES = {{0xFFFAF9F6, 0xFF222222}, {0xFFF3E9D2, 0xFF4B3B26}, {Color.BLACK, 0xFFD6D6D6}};

    // Text button used in the dark top bars of every viewer so they look and size alike.
    static TextView barButton(Context c, String label, String description, View.OnClickListener l) {
        TextView b = text(c, label, 13, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setMinimumWidth(dp(48));
        b.setMinimumHeight(dp(48));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setContentDescription(description);
        b.setOnClickListener(l);
        return b;
    }

    static TextView button(Context c, String label, boolean primary, View.OnClickListener l) {
        TextView t = text(c, label, 15, primary ? ON_PRIMARY : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(20), 0, dp(20), 0);
        t.setMinHeight(dp(50));
        press(t, primary ? PRIMARY : SURFACE, 14, primary ? 0 : LINE);
        t.setOnClickListener(l);
        t.setFocusable(true);
        return t;
    }

    static EditText field(Context c, String hint, int inputType) {
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setHintTextColor(SUB);
        e.setTextColor(TEXT);
        e.setTextSize(16);
        e.setInputType(inputType);
        e.setMinHeight(dp(48));
        e.setContentDescription(hint);
        if ((inputType & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD) {
            e.setSaveEnabled(false);
            e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        e.setSingleLine((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        e.setPadding(dp(16), dp(13), dp(16), dp(13));
        e.setBackground(rect(SURFACE, 12, LINE));
        e.setHighlightColor((ACCENT & 0x00FFFFFF) | 0x55000000);
        return e;
    }

    static View hairline(Context c) {
        View v = new View(c);
        v.setBackgroundColor(LINE);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f))));
        return v;
    }

    static View space(Context c, float h) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(h)));
        return v;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    static void toast(Context c, String m) {
        Toast.makeText(c, m, Toast.LENGTH_SHORT).show();
    }

    static void hideKeyboard(View v) {
        InputMethodManager m = (InputMethodManager) v.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    static String size(long b) {
        if (b < 1024) return b + " B";
        double v = b;
        String[] u = {"KB", "MB", "GB", "TB"};
        int i = -1;
        do {
            v /= 1024;
            i++;
        } while (v >= 1024 && i < u.length - 1);
        return String.format(Locale.US, v >= 100 ? "%.0f %s" : "%.1f %s", v, u[i]);
    }

    static String date(long ms) {
        if (ms <= 0) return "";
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    static String dateOnly(long ms) {
        return ms <= 0 ? "" : DateFormat.getDateInstance(DateFormat.MEDIUM).format(new Date(ms));
    }

    /** Floating panel. bottom=true docks it as a sheet. */
    static Dialog dialog(Context c, View content, boolean bottom) {
        Dialog d = new Dialog(c, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        Window w = d.getWindow();
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setDimAmount(0.45f);
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        FrameLayout wrap = new FrameLayout(c);
        wrap.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                bottom ? Gravity.BOTTOM : Gravity.CENTER));
        wrap.setPadding(dp(bottom ? 8 : 20), 0, dp(bottom ? 8 : 20), dp(bottom ? 8 : 0));
        wrap.setOnClickListener(v -> d.dismiss());
        content.setClickable(true);
        d.setContentView(wrap);
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.setGravity(Gravity.BOTTOM);
        return d;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(rect(SURFACE, 22, LINE));
        l.setPadding(dp(8), dp(8), dp(8), dp(8));
        return l;
    }

    interface Text {
        void accept(String s);
    }

    static void prompt(Context c, String title, String initial, String action, Text cb) {
        LinearLayout box = card(c);
        box.setPadding(dp(20), dp(22), dp(20), dp(16));
        TextView heading = text(c, title, 18, TEXT, true);
        heading.setAccessibilityHeading(true);
        box.addView(heading);
        box.addView(space(c, 14));
        EditText e = field(c, "", InputType.TYPE_CLASS_TEXT);
        e.setText(initial);
        e.setSelection(initial.length());
        box.addView(e, lp(-1, -2));
        box.addView(space(c, 16));
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        Dialog d = dialog(c, box, false);
        TextView cancel = button(c, "취소", false, v -> d.dismiss());
        TextView ok = button(c, action, true, v -> {
            String s = e.getText().toString().trim();
            if (s.isEmpty()) return;
            d.dismiss();
            cb.accept(s);
        });
        row.addView(cancel);
        row.addView(space(c, 1), lp(dp(8), 1));
        row.addView(ok);
        box.addView(row);
        d.setOnShowListener(x -> {
            e.requestFocus();
            d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        });
        d.show();
    }

    static void confirm(Context c, String title, String body, String action, boolean danger, Runnable yes) {
        LinearLayout box = card(c);
        box.setPadding(dp(20), dp(22), dp(20), dp(16));
        box.addView(text(c, title, 18, TEXT, true));
        if (body != null) {
            box.addView(space(c, 8));
            TextView b = text(c, body, 14, SUB, false);
            b.setLineSpacing(dp(2), 1f);
            box.addView(b);
        }
        box.addView(space(c, 18));
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        ScrollView scroll = new ScrollView(c);
        scroll.addView(box);
        Dialog d = dialog(c, scroll, false);
        row.addView(button(c, "취소", false, v -> d.dismiss()), weight(1));
        row.addView(space(c, 1), lp(dp(8), 1));
        TextView ok = button(c, action, true, v -> {
            d.dismiss();
            yes.run();
        });
        if (danger) {
            ok.setBackground(ripple(rect(DANGER, 14, 0), 14));
            ok.setTextColor(Color.WHITE);
        }
        row.addView(ok, weight(2));
        box.addView(row);
        d.show();
    }

    /** Action sheet builder. */
    static class Sheet {
        private final Context c;
        private final LinearLayout box;
        private final ScrollView scroll;
        private Dialog dialog;

        Sheet(Context c, String title, String subtitle) {
            this.c = c;
            box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(0, dp(6), 0, dp(6));
            LinearLayout head = new LinearLayout(c);
            head.setOrientation(LinearLayout.VERTICAL);
            head.setPadding(dp(18), dp(12), dp(18), dp(10));
            TextView t = ellipsized(text(c, title, 17, TEXT, true), TextUtils.TruncateAt.MIDDLE);
            t.setAccessibilityHeading(true);
            head.addView(t);
            if (subtitle != null && !subtitle.isEmpty()) {
                TextView s = ellipsized(text(c, subtitle, 12.5f, SUB, false), TextUtils.TruncateAt.MIDDLE);
                s.setPadding(0, dp(4), 0, 0);
                head.addView(s);
            }
            box.addView(head);
            scroll = new ScrollView(c);
            scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            scroll.addView(box);
        }

        Sheet item(int icon, String label, boolean danger, Runnable r) {
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), 0, dp(18), 0);
            row.setMinimumHeight(dp(52));
            int col = danger ? DANGER : TEXT;
            ImageView i = icon(c, icon, danger ? DANGER : SUB, 22);
            row.addView(i);
            TextView t = text(c, label, 15.5f, col, false);
            LinearLayout.LayoutParams p = lp(-2, -2);
            p.leftMargin = dp(16);
            row.addView(t, p);
            row.setBackground(ripple(null, 14));
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                r.run();
            });
            box.addView(row, lp(-1, -2));
            return this;
        }

        Sheet divider() {
            View h = hairline(c);
            LinearLayout.LayoutParams p = (LinearLayout.LayoutParams) h.getLayoutParams();
            p.setMargins(dp(18), dp(4), dp(18), dp(4));
            box.addView(h);
            return this;
        }

        void show() {
            LinearLayout panel = new LinearLayout(c);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackground(rect(SURFACE, 24, LINE));
            panel.addView(scroll, lp(-1, -2));
            dialog = Ui.dialog(c, panel, true);
            dialog.show();
        }
    }
}
