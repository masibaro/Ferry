package com.ferry.sftp;

import android.app.Activity;
import android.os.Build;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.util.Map;
import java.util.WeakHashMap;

/** Retains activity-specific navigation and unsaved-edit prompts for the Android 16 back dispatcher. */
final class BackNavigationSafety {
    private static final Map<Activity, OnBackInvokedCallback> CALLBACKS = new WeakHashMap<>();

    private BackNavigationSafety() {}

    static void register(Activity activity) {
        if (Build.VERSION.SDK_INT < 33 || activity.getApplicationInfo().targetSdkVersion < 36
                || CALLBACKS.containsKey(activity)) return;
        OnBackInvokedCallback callback = activity::onBackPressed;
        activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback);
        CALLBACKS.put(activity, callback);
    }

    static void unregister(Activity activity) {
        if (Build.VERSION.SDK_INT < 33) return;
        OnBackInvokedCallback callback = CALLBACKS.remove(activity);
        if (callback != null) activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(callback);
    }
}
