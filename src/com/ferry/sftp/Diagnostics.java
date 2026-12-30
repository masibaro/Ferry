package com.ferry.sftp;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** Local-only diagnostics deliberately omit messages, thread names, profiles and file paths. */
final class Diagnostics {
    private static SharedPreferences preferences;

    private Diagnostics() {}

    static synchronized void initialize(Context context) {
        if (preferences != null) return;
        preferences = context.getApplicationContext().getSharedPreferences("ferry_diagnostics", Context.MODE_PRIVATE);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                capture(error);
            } catch (Throwable ignored) {
                // The platform handler must still terminate the process if storage is unavailable.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
                else {
                    android.os.Process.killProcess(android.os.Process.myPid());
                    System.exit(10);
                }
            }
        });
    }

    static synchronized void event(String code) {
        if (preferences == null || code == null || !code.matches("[A-Z_]{1,48}")) return;
        try {
            JSONArray saved = new JSONArray(preferences.getString("events", "[]"));
            JSONArray bounded = new JSONArray();
            for (int i = Math.max(0, saved.length() - 31); i < saved.length(); i++) bounded.put(saved.get(i));
            bounded.put(new JSONObject().put("time", System.currentTimeMillis()).put("code", code));
            preferences.edit().putString("events", bounded.toString()).apply();
        } catch (JSONException ignored) {
        }
    }

    static String describe(Throwable error) {
        StringBuilder report = new StringBuilder();
        int causes = 0;
        while (error != null && causes++ < 4) {
            report.append(error.getClass().getName()).append('\n');
            StackTraceElement[] frames = error.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, 24); i++) {
                StackTraceElement frame = frames[i];
                report.append("  ").append(frame.getClassName()).append('.').append(frame.getMethodName())
                        .append(':').append(frame.getLineNumber()).append('\n');
            }
            Throwable next = error.getCause();
            if (next == error) break;
            error = next;
        }
        return report.toString();
    }

    private static synchronized void capture(Throwable error) {
        if (preferences != null) preferences.edit().putString("crash", describe(error))
                .putLong("crash_time", System.currentTimeMillis()).commit();
    }

    static synchronized byte[] export(Context context) throws JSONException {
        initialize(context);
        String version = "unknown";
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        return new JSONObject().put("format", "ferry-diagnostics").put("version", 1)
                .put("appVersion", version).put("apiLevel", Build.VERSION.SDK_INT)
                .put("exportedAt", System.currentTimeMillis())
                .put("events", new JSONArray(preferences.getString("events", "[]")))
                .put("lastCrashAt", preferences.getLong("crash_time", 0))
                .put("lastCrash", preferences.getString("crash", "")).toString(2).getBytes(StandardCharsets.UTF_8);
    }

    static synchronized void clear(Context context) {
        initialize(context);
        preferences.edit().clear().apply();
    }
}
