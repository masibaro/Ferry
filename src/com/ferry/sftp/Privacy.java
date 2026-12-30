package com.ferry.sftp;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/** Foreground UI lock only: networking and background transfers remain untouched. */
final class Privacy implements Application.ActivityLifecycleCallbacks {
    private static Privacy instance;
    private final Context context;
    private boolean unlocked;
    private int started;
    private WeakReference<Activity> foreground = new WeakReference<>(null);
    private Dialog curtain;
    private WeakReference<Activity> lockOwner = new WeakReference<>(null);
    private CancellationSignal authentication;
    private int generation;
    private final Runnable background = () -> {
        if (started == 0) {
            unlocked = false;
            SecurityPrompts.cancelAll();
        }
    };

    private Privacy(Context context) { this.context = context; }

    static void initialize(Application application) {
        if (instance != null) return;
        instance = new Privacy(application);
        application.registerActivityLifecycleCallbacks(instance);
    }

    static boolean hideNotificationNames(Context context) {
        return Store.get(context).pref("private_notifications", 0) == 1;
    }

    static boolean recordHistory(Context context) {
        return Store.get(context).pref("privacy_history", 1) == 1;
    }

    static boolean enabled(Context context) {
        return context.getApplicationContext().getSharedPreferences("ferry", Context.MODE_PRIVATE)
                .getBoolean("app_lock", false);
    }

    static boolean deviceSecure(Context context) {
        KeyguardManager keyguard = (KeyguardManager) context.getSystemService(Context.KEYGUARD_SERVICE);
        return keyguard != null && keyguard.isDeviceSecure();
    }

    static boolean canInteract() {
        return instance == null || !enabled(instance.context) || instance.unlocked;
    }

    static void setEnabled(Activity activity, boolean enable) {
        if (enable && !deviceSecure(activity)) {
            Ui.toast(activity, "먼저 휴대폰에 PIN·패턴·비밀번호를 설정하세요.");
            return;
        }
        if (!enable && !canInteract()) return;
        activity.getApplicationContext().getSharedPreferences("ferry", Context.MODE_PRIVATE)
                .edit().putBoolean("app_lock", enable).apply();
        if (instance != null) {
            instance.unlocked = !enable;
            if (enable) {
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                instance.show(activity);
            } else instance.dismiss();
        }
    }

    private void show(Activity activity) {
        if (unlocked || !enabled(context) || activity.isFinishing() || activity.isDestroyed()) return;
        if (curtain != null && lockOwner.get() == activity) return;
        dismiss();
        lockOwner = new WeakReference<>(activity);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(Ui.dp(28), Ui.dp(28), Ui.dp(28), Ui.dp(28));
        panel.setBackgroundColor(Ui.BG);
        TextView title = Ui.text(activity, "Ferry 잠김", 22, Ui.TEXT, true);
        title.setAccessibilityHeading(true);
        panel.addView(title);
        panel.addView(Ui.space(activity, 16));
        TextView status = Ui.text(activity, "휴대폰 잠금 또는 생체 인증으로 잠금을 해제하세요.", 15, Ui.SUB, false);
        panel.addView(status);
        panel.addView(Ui.space(activity, 20));
        panel.addView(Ui.button(activity, "잠금 해제", true, view -> authenticate(activity, status)));
        panel.addView(Ui.space(activity, 12));
        panel.addView(Ui.button(activity, "나가기", false, view -> activity.finishAffinity()));
        curtain = new Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar);
        curtain.setCancelable(false);
        curtain.setContentView(panel);
        curtain.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        curtain.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Ui.BG));
        curtain.show();
        curtain.getWindow().setLayout(-1, -1);
        authenticate(activity, status);
    }

    private void authenticate(Activity activity, TextView status) {
        if (authentication != null) authentication.cancel();
        if (!deviceSecure(activity)) {
            status.setText("휴대폰 잠금이 없어 인증할 수 없어요. 휴대폰 설정에서 잠금을 복구하세요.");
            return;
        }
        CancellationSignal signal = new CancellationSignal();
        authentication = signal;
        int attempt = ++generation;
        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(activity).setTitle("Ferry 잠금 해제");
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK
                        | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
            } else builder.setDeviceCredentialAllowed(true);
            builder.build().authenticate(signal, activity.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    if (attempt != generation || lockOwner.get() != activity || activity.isDestroyed()
                            || activity.isFinishing()) return;
                    unlocked = true;
                    authentication = null;
                    dismiss();
                    if (foreground.get() == activity) SecurityPrompts.resumed(activity);
                }

                @Override public void onAuthenticationError(int code, CharSequence message) {
                    if (attempt != generation) return;
                    authentication = null;
                    status.setText("인증하지 못했어요. 잠금 해제를 다시 누르세요.");
                }
            });
        } catch (RuntimeException e) {
            authentication = null;
            status.setText("기기 인증을 시작하지 못했어요. 다시 시도하세요.");
            Diagnostics.event("DEVICE_AUTH_UNAVAILABLE");
        }
    }

    private void dismiss() {
        generation++;
        if (authentication != null) {
            authentication.cancel();
            authentication = null;
        }
        if (curtain != null) {
            curtain.dismiss();
            curtain = null;
        }
        lockOwner.clear();
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {
        if (enabled(context)) activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    @Override public void onActivityPostCreated(Activity activity, Bundle state) {
        WindowInsetsSafety.install(activity);
        BackNavigationSafety.register(activity);
    }

    @Override public void onActivityStarted(Activity activity) {
        started++;
        App.cancelUi(background);
    }

    @Override public void onActivityResumed(Activity activity) {
        WindowInsetsSafety.install(activity);
        BackNavigationSafety.register(activity);
        foreground = new WeakReference<>(activity);
        if (enabled(context)) {
            activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            if (!unlocked) show(activity);
        }
        if (canInteract()) SecurityPrompts.resumed(activity);
    }

    @Override public void onActivityPaused(Activity activity) {
        SecurityPrompts.paused(activity);
        if (foreground.get() == activity) {
            foreground.clear();
        }
    }

    @Override public void onActivityStopped(Activity activity) {
        started = Math.max(0, started - 1);
        if (started == 0 && !activity.isChangingConfigurations()) App.uiDelayed(background, 400);
    }

    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {
        SecurityPrompts.paused(activity);
        BackNavigationSafety.unregister(activity);
        if (lockOwner.get() == activity) dismiss();
    }
}
