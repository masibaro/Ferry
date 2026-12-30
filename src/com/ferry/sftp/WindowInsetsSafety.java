package com.ferry.sftp;

import android.app.Activity;
import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

import java.util.Map;
import java.util.WeakHashMap;

/** Applies edge-to-edge safety to the activity content container, not individual viewer layouts. */
final class WindowInsetsSafety {
    private static final Map<View, int[]> ORIGINAL = new WeakHashMap<>();

    private WindowInsetsSafety() {}

    static void install(Activity activity) {
        if (Build.VERSION.SDK_INT < 35 || activity.getApplicationInfo().targetSdkVersion < 35) return;
        apply(activity);
    }

    static void apply(Activity activity) {
        View root = activity.findViewById(android.R.id.content);
        if (root == null) return;
        activity.getWindow().setDecorFitsSystemWindows(false);
        if (!ORIGINAL.containsKey(root)) {
            int[] padding = {root.getPaddingLeft(), root.getPaddingTop(), root.getPaddingRight(), root.getPaddingBottom()};
            ORIGINAL.put(root, padding);
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(padding[0] + safe.left, padding[1] + safe.top,
                        padding[2] + safe.right, padding[3] + safe.bottom);
                return insets;
            });
        }
        root.requestApplyInsets();
    }
}
