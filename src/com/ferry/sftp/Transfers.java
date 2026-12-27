package com.ferry.sftp;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import com.ferry.sftp.net.RemoteClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Process-wide transfer queue. Bodies are not started until foreground service promotion succeeds. */
final class Transfers {
    interface Body {
        void run(Task t) throws Exception;
    }

    static final class Task {
        final String id = UUID.randomUUID().toString();
        final String title;
        final String server;
        final String name;
        volatile String current = "";
        volatile long done, total;
        volatile boolean cancel;
        volatile int idx, count;
        volatile String warning = "";
        String historyName = "";
        private final Job job;
        private long started, sampledAt, sampledBytes;
        private double bytesPerSecond;
        private Body retry;
        private final FileBatch completed = new FileBatch(Store.TRANSFER_FILE_LIMIT);

        static final class FileBatch {
            final List<String> paths = new ArrayList<>();
            final int limit;
            int count;

            FileBatch(int limit) { this.limit = limit; }

            void add(String path) {
                count++;
                if (paths.size() < limit) paths.add(path);
            }
        }

        FileBatch fileBatch() {
            return new FileBatch(completed.limit - completed.paths.size());
        }

        void completeFiles(FileBatch batch) {
            completed.count += batch.count;
            completed.paths.addAll(batch.paths);
        }

        private Task(Job job) {
            this.job = job;
            title = job.title;
            server = job.server;
            name = job.name;
        }

        /**
         * Offer a fresh attempt, not byte resume. Register only work known to be safe to repeat;
         * clear it before publishing an item or taking an action with uncertain side effects.
         */
        void retryWith(Body safeRetry) {
            retry = safeRetry;
        }

        String heading() {
            return title + (count > 1 ? "  " + idx + "/" + count : "");
        }

        String detail() {
            String sub = current.isEmpty() ? name : current;
            long bytes = done, size = total;
            if (size > 0) sub = join(sub, Ui.size(bytes) + " / " + Ui.size(size));
            else if (bytes > 0) sub = join(sub, Ui.size(bytes));
            double rate = sampleRate(bytes, SystemClock.elapsedRealtime());
            if (rate >= 1) {
                sub = join(sub, Ui.size((long) rate) + "/s");
                if (size > bytes && size > 0) {
                    long seconds = (long) Math.ceil((size - bytes) / rate);
                    sub = join(sub, "약 " + (seconds >= 60 ? ((seconds - 1) / 60 + 1) + "분" : seconds + "초"));
                }
            }
            return cancel ? join(sub, "취소 요청됨") : sub;
        }

        private synchronized double sampleRate(long bytes, long now) {
            if (sampledAt == 0 || bytes < sampledBytes) {
                sampledAt = now;
                sampledBytes = bytes;
                bytesPerSecond = 0;
            } else if (now - sampledAt >= 500) {
                double instant = (bytes - sampledBytes) * 1000d / (now - sampledAt);
                bytesPerSecond = instant == 0 || bytesPerSecond == 0
                        ? instant : .7 * bytesPerSecond + .3 * instant;
                sampledAt = now;
                sampledBytes = bytes;
            }
            return bytesPerSecond;
        }

        int permille() {
            long size = total;
            return size > 0 ? (int) Math.min(1000, done * 1000d / size) : -1;
        }

        private Store.Rec record(String status, String error) {
            Store.Rec r = new Store.Rec();
            r.id = id;
            r.title = title;
            r.server = server;
            r.name = !historyName.isEmpty() ? historyName : current.isEmpty() ? name : current;
            r.fileCount = completed.count;
            r.files.addAll(completed.paths);
            r.count = Math.max(1, count);
            r.bytes = done;
            r.status = status;
            r.error = error;
            r.time = System.currentTimeMillis();
            r.duration = started == 0 ? 0 : SystemClock.elapsedRealtime() - started;
            return r;
        }
    }

    private static final class Job {
        final Context app;
        final String title, server, name;
        final Body body;
        final Runnable after;

        Job(Context app, String title, String server, String name, Body body, Runnable after) {
            this.app = app;
            this.title = title;
            this.server = server;
            this.name = name;
            this.body = body;
            this.after = after;
        }
    }

    private static final Object LOCK = new Object();
    private static final List<Task> PENDING = new ArrayList<>();
    private static final Map<String, Job> RETRIES = new LinkedHashMap<>();
    private static final int MAX_RETRIES = 12;
    private static final String SERVICE_FAILURE = "백그라운드 전송 서비스를 시작할 수 없어 전송을 시작하지 못했어요.";
    private static final String JOURNAL_FAILURE = "전송 기록을 저장할 수 없어 전송을 시작하지 못했어요.";
    private static volatile Task active;
    private static TransferService service;
    private static boolean draining;
    private static Runnable startTimeout;

    private Transfers() {}

    static Task active() {
        return active;
    }

    static int queued() {
        synchronized (LOCK) {
            return PENDING.size() + (active == null ? 0 : 1);
        }
    }

    static List<Task> waiting() {
        synchronized (LOCK) {
            return new ArrayList<>(PENDING);
        }
    }

    static void run(Context c, String title, String server, Body body, Runnable after) {
        run(c, title, server, "", body, after);
    }

    static boolean run(Context c, String title, String server, String name, Body body, Runnable after) {
        synchronized (LOCK) {
            return enqueue(new Job(c.getApplicationContext(), title, server, name, body, after));
        }
    }

    private static boolean enqueue(Job job) {
        Task t = new Task(job);
        if (!Store.get(job.app).saveTransfer(t.record(Store.Rec.QUEUED, ""))) {
            finish(t, Store.Rec.FAILED, JOURNAL_FAILURE);
            warn(job.app, JOURNAL_FAILURE);
            return false;
        }
        PENDING.add(t);
        if (service != null) {
            drainIfReady();
        } else if (startTimeout == null) {
            Runnable timeout = () -> serviceFailure(job.app, null, null);
            startTimeout = timeout;
            App.ui(() -> {
                synchronized (LOCK) {
                    if (startTimeout != timeout) return;
                    if (PENDING.isEmpty()) {
                        startTimeout = null;
                        return;
                    }
                    try {
                        job.app.startForegroundService(new Intent(job.app, TransferService.class));
                        App.uiDelayed(timeout, 10000);
                    } catch (RuntimeException e) {
                        serviceFailure(job.app, null, e);
                    }
                }
            });
        }
        return true;
    }

    static boolean canRetry(String id) {
        synchronized (LOCK) {
            return RETRIES.containsKey(id);
        }
    }

    static boolean retry(String id) {
        synchronized (LOCK) {
            Job job = RETRIES.remove(id);
            if (job == null) return false;
            return enqueue(job);
        }
    }

    static void clearHistory(Context c) {
        synchronized (LOCK) {
            RETRIES.clear();
            Store.get(c).clearHistory();
        }
    }

    static void cancel(String id) {
        synchronized (LOCK) {
            Task t = active;
            if (t != null && t.id.equals(id)) t.cancel = true;
        }
    }

    static void cancel(Task t) {
        synchronized (LOCK) {
            if (active == t) t.cancel = true;
            else if (PENDING.remove(t)) finish(t, Store.Rec.CANCELLED, "");
        }
    }

    static void cancelPending(Task t) {
        synchronized (LOCK) {
            if (PENDING.remove(t)) finish(t, Store.Rec.CANCELLED, "");
        }
    }

    static void serviceReady(TransferService running) {
        synchronized (LOCK) {
            clearStartTimeout();
            service = running;
            if (active != null) active.warning = "";
            drainIfReady();
        }
    }

    static boolean retireIfIdle(TransferService running) {
        synchronized (LOCK) {
            if (active != null || !PENDING.isEmpty()) return false;
            if (service == running) service = null;
            return true;
        }
    }

    static void serviceLost(TransferService running) {
        synchronized (LOCK) {
            if (service == running) serviceFailure(running, running, null);
        }
    }

    static void serviceFailure(Context c, TransferService failed, RuntimeException error) {
        synchronized (LOCK) {
            if (service != null && service != failed) return;
            service = null;
            clearStartTimeout();
            if (error != null) Log.w("Ferry", "Transfer foreground service failed", error);
            boolean waiting = !PENDING.isEmpty();
            for (Task t : PENDING) finish(t, Store.Rec.FAILED, SERVICE_FAILURE);
            PENDING.clear();
            if (active != null) {
                active.warning = "백그라운드 전송이 중단될 수 있어요. 앱을 열어 두세요.";
                warn(c, active.warning);
            } else if (waiting) {
                warn(c, SERVICE_FAILURE);
            }
        }
    }

    private static void clearStartTimeout() {
        if (startTimeout != null) App.cancelUi(startTimeout);
        startTimeout = null;
    }

    private static void drainIfReady() {
        if (draining || service == null || PENDING.isEmpty()) return;
        draining = true;
        App.queue(Transfers::drain);
    }

    private static void drain() {
        while (true) {
            Task t;
            synchronized (LOCK) {
                if (service == null || PENDING.isEmpty()) {
                    draining = false;
                    return;
                }
                t = PENDING.remove(0);
                if (!Store.get(t.job.app).saveTransfer(t.record(Store.Rec.RUNNING, ""))) {
                    finish(t, Store.Rec.FAILED, JOURNAL_FAILURE);
                    warn(t.job.app, JOURNAL_FAILURE);
                    continue;
                }
                t.started = SystemClock.elapsedRealtime();
                t.sampledAt = t.started;
                active = t;
            }
            String status = Store.Rec.DONE;
            String error = "";
            try {
                if (t.cancel) throw new RemoteClient.Cancelled();
                t.job.body.run(t);
            } catch (RemoteClient.Cancelled x) {
                status = Store.Rec.CANCELLED;
            } catch (Exception x) {
                status = Store.Rec.FAILED;
                error = x.getMessage() == null ? x.toString() : x.getMessage();
            }
            synchronized (LOCK) {
                if (Store.Rec.FAILED.equals(status) && !t.cancel && t.retry != null) {
                    RETRIES.put(t.id, new Job(t.job.app, t.title, t.server,
                            t.current.isEmpty() ? t.name : t.current, t.retry, t.job.after));
                    if (RETRIES.size() > MAX_RETRIES) RETRIES.remove(RETRIES.keySet().iterator().next());
                }
                t.retry = null;
                finish(t, status, error);
                active = null;
            }
        }
    }

    private static void finish(Task t, String status, String error) {
        Job job = t.job;
        Store.Rec r = t.record(status, error);
        if (!Store.get(job.app).finishTransfer(r)) {
            Log.w("Ferry", "Could not persist transfer result");
            warn(job.app, "전송 결과를 저장할 수 없어요.");
        }
        App.ui(() -> {
            TransferService.notifyResult(job.app, r);
            if (job.after != null) job.after.run();
        });
    }

    private static void warn(Context c, String message) {
        App.ui(() -> Ui.toast(c.getApplicationContext(), message));
    }

    private static String join(String first, String next) {
        return first.isEmpty() ? next : first + "  ·  " + next;
    }
}
