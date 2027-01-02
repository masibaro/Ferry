package com.ferry.sftp;

import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

final class MediaGestures implements View.OnTouchListener {
    interface Paging {
        boolean hasPage(int direction);
        void drag(float offset);
        void release(int direction, float offset);
    }

    interface VerticalDrag {
        boolean start(boolean left);
        void change(float fraction);
        void end();
    }

    private final View viewport, media;
    private final Paging paging;
    private final Runnable tap;
    private final VerticalDrag verticalDrag;
    private final ScaleGestureDetector pinch;
    private float zoom = 1f, x, y, downX, downY, lastX, lastY;
    private boolean multi, pan, horizontal, vertical, moved;
    private float upX;

    MediaGestures(View viewport, View media, Paging paging, Runnable tap) {
        this(viewport, media, paging, tap, null);
    }

    MediaGestures(View viewport, View media, Paging paging, Runnable tap, VerticalDrag verticalDrag) {
        this.viewport = viewport;
        this.media = media;
        this.paging = paging;
        this.tap = tap;
        this.verticalDrag = verticalDrag;
        pinch = new ScaleGestureDetector(viewport.getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float next = Math.max(1f, Math.min(5f, zoom * detector.getScaleFactor()));
                float ratio = next / zoom;
                float focusX = detector.getFocusX() - viewport.getWidth() / 2f;
                float focusY = detector.getFocusY() - viewport.getHeight() / 2f;
                x = focusX - (focusX - x) * ratio;
                y = focusY - (focusY - y) * ratio;
                zoom = next;
                apply();
                return true;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    float tapX() {
        return upX;
    }

    static int swipeThreshold() {
        return Ui.dp(56);
    }

    void reset() {
        endVerticalDrag();
        zoom = 1f;
        x = y = 0;
        apply();
    }

    private void endVerticalDrag() {
        if (vertical) verticalDrag.end();
        vertical = false;
    }

    private void apply() {
        float maxX = Math.max(0, (media.getWidth() * zoom - viewport.getWidth()) / 2f);
        float maxY = Math.max(0, (media.getHeight() * zoom - viewport.getHeight()) / 2f);
        x = zoom == 1f ? 0 : Math.max(-maxX, Math.min(maxX, x));
        y = zoom == 1f ? 0 : Math.max(-maxY, Math.min(maxY, y));
        media.setScaleX(zoom);
        media.setScaleY(zoom);
        media.setTranslationX(x);
        media.setTranslationY(y);
    }

    @Override public boolean onTouch(View view, MotionEvent event) {
        pinch.onTouchEvent(event);
        float px = event.getX(), py = event.getY();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                endVerticalDrag();
                downX = lastX = px;
                downY = lastY = py;
                multi = horizontal = moved = false;
                pan = zoom > 1f;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                multi = true;
                endVerticalDrag();
                if (horizontal && paging != null) paging.drag(0);
                horizontal = false;
                break;
            case MotionEvent.ACTION_MOVE:
                if (multi) break;
                float dx = px - downX, dy = py - downY;
                if (!moved && Math.max(Math.abs(dx), Math.abs(dy)) > Ui.dp(10)) {
                    moved = true;
                    horizontal = !pan && paging != null && Math.abs(dx) > Math.abs(dy) * 1.25f;
                    vertical = !pan && verticalDrag != null && Math.abs(dy) > Math.abs(dx) * 1.25f
                            && verticalDrag.start(downX < viewport.getWidth() / 2f);
                }
                if (moved && pan) {
                    x += px - lastX;
                    y += py - lastY;
                    apply();
                } else if (horizontal) {
                    paging.drag(paging.hasPage(dx < 0 ? 1 : -1) ? dx : dx * .2f);
                } else if (vertical) {
                    verticalDrag.change(-dy / Math.max(1, viewport.getHeight()));
                }
                lastX = px;
                lastY = py;
                break;
            case MotionEvent.ACTION_UP:
                if (vertical) {
                    verticalDrag.change((downY - py) / Math.max(1, viewport.getHeight()));
                    endVerticalDrag();
                    break;
                }
                upX = px;
                float distance = px - downX;
                int direction = distance < 0 ? 1 : -1;
                boolean swipe = !multi && !pan && paging != null && (horizontal || !moved)
                        && Math.abs(distance) >= swipeThreshold() && Math.abs(distance) > Math.abs(py - downY) * 1.25f;
                if (swipe && paging.hasPage(direction)) paging.release(direction, distance);
                else if (horizontal && paging != null) paging.release(0, 0);
                else if (!multi && !moved && !swipe && tap != null) tap.run();
                break;
            case MotionEvent.ACTION_CANCEL:
                endVerticalDrag();
                if (horizontal && paging != null) paging.release(0, 0);
                break;
            default:
                break;
        }
        return true;
    }
}
