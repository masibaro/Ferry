package com.ferry.sftp;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

final class PullRefreshLayout extends FrameLayout {
    interface Listener {
        boolean canPull();
        void showPull(boolean visible, boolean ready);
        void refresh();
    }

    private final Listener listener;
    private final int slop, threshold;
    private float startX, startY;
    private boolean tracking, pulling;

    PullRefreshLayout(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        threshold = Ui.dp(72);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                begin(event);
                break;
            case MotionEvent.ACTION_MOVE:
                if (recognize(event)) return true;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                tracking = false;
                break;
            default:
                break;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                begin(event);
                return tracking;
            case MotionEvent.ACTION_MOVE:
                if (pulling || recognize(event)) listener.showPull(true, ready(event));
                return true;
            case MotionEvent.ACTION_UP:
                boolean refresh = pulling && ready(event) && listener.canPull();
                reset();
                if (refresh) listener.refresh();
                else performClick();
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                reset();
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        return super.performClick();
    }

    private void begin(MotionEvent event) {
        startX = event.getX();
        startY = event.getY();
        tracking = listener.canPull();
        pulling = false;
    }

    private boolean recognize(MotionEvent event) {
        if (!tracking || !listener.canPull()) return false;
        float dx = Math.abs(event.getX() - startX);
        float dy = event.getY() - startY;
        if (dy < -slop || (dx > slop && dx >= dy)) tracking = false;
        if (tracking && dy > slop && dy > dx) {
            pulling = true;
            listener.showPull(true, ready(event));
        }
        return pulling;
    }

    private boolean ready(MotionEvent event) {
        return event.getY() - startY >= threshold;
    }

    private void reset() {
        if (pulling) listener.showPull(false, false);
        tracking = false;
        pulling = false;
    }
}
