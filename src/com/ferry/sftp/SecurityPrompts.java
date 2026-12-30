package com.ferry.sftp;

import android.app.Activity;
import android.app.Dialog;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Worker-only bounded interaction. No UI means no new trust and no authentication response. */
final class SecurityPrompts {
    private static final Semaphore SERIAL = new Semaphore(1, true);
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static Request<?> active;

    private SecurityPrompts() {}

    static void resumed(Activity activity) { foreground = new WeakReference<>(activity); }

    static void paused(Activity activity) {
        if (foreground.get() != activity) return;
        foreground.clear();
        cancelAll();
    }

    static void cancelAll() {
        if (active != null) {
            active.complete(null);
            if (active.dialog != null) active.dialog.dismiss();
            active = null;
        }
    }

    private interface Display<T> { void show(Activity activity, Request<T> request); }

    private static final class Request<T> {
        final CountDownLatch done = new CountDownLatch(1);
        volatile T result;
        private boolean completed;
        Dialog dialog;

        synchronized void complete(T answer) {
            if (completed) return;
            completed = true;
            result = answer;
            done.countDown();
        }
    }

    private static <T> T await(Display<T> display) {
        if (Looper.myLooper() == Looper.getMainLooper()) return null;
        Request<T> request = new Request<>();
        boolean acquired = false;
        try {
            acquired = SERIAL.tryAcquire(120, TimeUnit.SECONDS);
            if (!acquired) return null;
            App.ui(() -> {
                if (request.done.getCount() == 0) return;
                Activity activity = foreground.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed() || !Privacy.canInteract()) {
                    request.complete(null);
                    return;
                }
                try {
                    active = request;
                    display.show(activity, request);
                } catch (RuntimeException e) {
                    request.complete(null);
                    Diagnostics.event("SECURITY_PROMPT_UNAVAILABLE");
                }
            });
            if (!request.done.await(120, TimeUnit.SECONDS)) {
                request.complete(null);
                Diagnostics.event("SECURITY_PROMPT_TIMEOUT");
            }
            return request.result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            request.complete(null);
            return null;
        } finally {
            if (acquired) {
                App.ui(() -> {
                    if (request.dialog != null) request.dialog.dismiss();
                    if (active == request) active = null;
                });
                SERIAL.release();
            }
        }
    }

    static boolean confirmHost(String endpoint, String fingerprint) {
        Boolean confirmed = await((activity, request) -> {
            LinearLayout box = Ui.card(activity);
            box.setPadding(Ui.dp(22), Ui.dp(24), Ui.dp(22), Ui.dp(20));
            TextView title = Ui.text(activity, "처음 연결하는 SSH 서버", 19, Ui.TEXT, true);
            title.setAccessibilityHeading(true);
            box.addView(title);
            box.addView(Ui.space(activity, 12));
            box.addView(Ui.text(activity, endpoint, 15, Ui.TEXT, true));
            box.addView(Ui.space(activity, 12));
            TextView key = Ui.mono(activity, fingerprint, 13, Ui.TEXT);
            key.setTextIsSelectable(true);
            box.addView(key);
            box.addView(Ui.space(activity, 12));
            box.addView(Ui.text(activity, "서버 관리자에게 별도로 받은 지문과 일치하는지 확인하세요. "
                    + "확인하기 전에는 비밀번호·키 인증을 보내지 않아요.", 14, Ui.SUB, false));
            Dialog dialog = secureDialog(activity, box, request);
            box.addView(Ui.space(activity, 18));
            box.addView(Ui.button(activity, "지문 확인 · 신뢰하고 연결", true, view -> {
                request.complete(true);
                dialog.dismiss();
            }), Ui.lp(-1, -2));
            box.addView(Ui.space(activity, 8));
            box.addView(Ui.button(activity, "취소", false, view -> dialog.dismiss()), Ui.lp(-1, -2));
            dialog.show();
        });
        Diagnostics.event(Boolean.TRUE.equals(confirmed) ? "SSH_HOST_CONFIRMED" : "SSH_HOST_REJECTED");
        return Boolean.TRUE.equals(confirmed);
    }

    static String[] challenge(String endpoint, String name, String instruction, String[] prompts, boolean[] echo) {
        if (prompts == null || echo == null || prompts.length != echo.length || prompts.length > 8) return null;
        for (String prompt : prompts) if (prompt == null || prompt.length() > 4096) return null;
        if ((name != null && name.length() > 4096) || (instruction != null && instruction.length() > 4096)) return null;
        return await((activity, request) -> {
            LinearLayout box = Ui.card(activity);
            box.setPadding(Ui.dp(22), Ui.dp(24), Ui.dp(22), Ui.dp(20));
            TextView title = Ui.text(activity, "서버 추가 인증", 19, Ui.TEXT, true);
            title.setAccessibilityHeading(true);
            box.addView(title);
            box.addView(Ui.text(activity, endpoint, 14, Ui.TEXT, true));
            if (name != null && !name.isEmpty()) box.addView(Ui.text(activity, name, 14, Ui.SUB, false));
            if (instruction != null && !instruction.isEmpty()) box.addView(Ui.text(activity, instruction, 14, Ui.SUB, false));
            EditText[] fields = new EditText[prompts.length];
            for (int i = 0; i < fields.length; i++) {
                box.addView(Ui.space(activity, 12));
                TextView label = Ui.text(activity, prompts[i], 14, Ui.TEXT, true);
                box.addView(label);
                EditText field = Ui.field(activity, "", InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | (echo[i] ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                field.setSaveEnabled(false);
                field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
                field.setId(View.generateViewId());
                label.setLabelFor(field.getId());
                field.setContentDescription(prompts[i]);
                fields[i] = field;
                box.addView(field, Ui.lp(-1, -2));
            }
            Dialog dialog = secureDialog(activity, box, request);
            dialog.setOnDismissListener(ignored -> {
                for (EditText field : fields) field.setText("");
                request.complete(null);
            });
            box.addView(Ui.space(activity, 18));
            box.addView(Ui.button(activity, "응답 보내기", true, view -> {
                String[] answers = new String[fields.length];
                for (int i = 0; i < fields.length; i++) answers[i] = fields[i].getText().toString();
                request.complete(answers);
                dialog.dismiss();
            }), Ui.lp(-1, -2));
            box.addView(Ui.space(activity, 8));
            box.addView(Ui.button(activity, "취소", false, view -> dialog.dismiss()), Ui.lp(-1, -2));
            dialog.show();
        });
    }

    private static <T> Dialog secureDialog(Activity activity, LinearLayout box, Request<T> request) {
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        Dialog dialog = Ui.dialog(activity, scroll, false);
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(ignored -> request.complete(null));
        request.dialog = dialog;
        return dialog;
    }
}
