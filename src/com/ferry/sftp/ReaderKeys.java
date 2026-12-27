package com.ferry.sftp;

import android.content.Context;
import android.view.KeyEvent;

final class ReaderKeys {
    private ReaderKeys() {}

    static int direction(Context context, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || event.getRepeatCount() != 0
                || !event.hasNoModifiers()) return 0;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                return 1;
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                return -1;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_UP:
                return volumeIsPageKey(context, event)
                        ? (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN ? 1 : -1) : 0;
            default:
                return 0;
        }
    }

    static boolean volumeIsPageKey(Context context, KeyEvent event) {
        return (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP)
                && event.hasNoModifiers() && Store.get(context).pref("reader_volume_keys", 0) == 1;
    }
}
