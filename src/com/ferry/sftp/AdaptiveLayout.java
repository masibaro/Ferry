package com.ferry.sftp;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

final class AdaptiveLayout {
    static final int MEDIUM = 600;
    static final int EXPANDED = 840;

    private AdaptiveLayout() {}

    static int widthDp(View view) {
        return (int) (view.getWidth() / view.getResources().getDisplayMetrics().density);
    }

    static FrameLayout centered(View content, int maxWidthDp) {
        FrameLayout frame = new FrameLayout(content.getContext()) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                LayoutParams child = (LayoutParams) content.getLayoutParams();
                child.width = width > 0 ? Math.min(width, pixels(getContext(), maxWidthDp)) : LayoutParams.MATCH_PARENT;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        frame.addView(content, new FrameLayout.LayoutParams(-1, -1, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        return frame;
    }

    static int pixels(Context context, int dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    static LinearLayout readerBar(LinearLayout heading) {
        return readerBar(heading, 400);
    }

    static LinearLayout readerBar(LinearLayout heading, int compactWidthDp) {
        Context context = heading.getContext();
        LinearLayout actions = new LinearLayout(context);
        actions.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        while (heading.getChildCount() > 2) {
            View action = heading.getChildAt(2);
            heading.removeViewAt(2);
            actions.addView(action);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.addView(actions, new FrameLayout.LayoutParams(-2, -2));
        LinearLayout bar = new LinearLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                boolean compact = MeasureSpec.getSize(widthSpec) < pixels(context, compactWidthDp);
                setOrientation(compact ? VERTICAL : HORIZONTAL);
                LayoutParams title = (LayoutParams) heading.getLayoutParams();
                title.width = compact ? -1 : 0;
                title.weight = compact ? 0 : 1;
                ((LayoutParams) scroll.getLayoutParams()).width = compact ? -1 : -2;
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(heading.getBackground());
        heading.setBackground(null);
        bar.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(scroll, new LinearLayout.LayoutParams(-2, -2));
        return bar;
    }
}
