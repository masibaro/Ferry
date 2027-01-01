package com.ferry.sftp;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

import com.ferry.sftp.net.RemoteClient;

import java.io.IOException;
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
        volatile boolean cancel, paused, interrupted;
        private volatile boolean waitingForResume;
        volatile int idx, count;
        volatile String warning = "";
        String historyName = "";
        private final Job job;
        private long started, sampledAt, sampledBytes;
        private double bytesPerSecond;
        private Body retry;
        private String kind = "", serverId = "", path = "", destination = "";
        private final FileBatch completed = new FileBatch(Store.TRANSFER_FILE_LIMIT);

        static final class FileBatch {
            final List<String> paths = new ArrayList<>();
            final int limit;
            volatile int count;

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
            kind = job.kind;
            serverId = job.serverId;
            path = job.path;
            destination = job.destination;
        }

        /**
         * Offer a fresh attempt, not byte resume. Register only work known to be safe to repeat;
         * clear it before publishing an item or taking an action with uncertain side effects.
         */
        void retryWith(Body safeRetry) {
            retry = safeRetry;
        }

        /** Cooperate with pause/cancel before work or publication, never after irreversible commit. */
        synchronized void checkpoint() throws RemoteClient.Cancelled {
            try {
                while (paused && !cancel) {
                    waitingForResume = true;
                    wait();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RemoteClient.Cancelled();
            } finally {
                waitingForResume = false;
            }
            if (cancel) throw new RemoteClient.Cancelled();
        }

        /** Do not pause in a zero-byte guard: the previous destination may already be backed up. */
        boolean progress(long delta) {
            if (delta <= 0) return !cancel;
            try {
                checkpoint();
                done += delta;
                return true;
            } catch (RemoteClient.Cancelled e) {
                return false;
            }
        }

        boolean isPaused() {
            return paused;
        }

        void recovery(String kind, String serverId, String path, String destination) throws IOException {
            Store.Rec marker = record(Store.Rec.RUNNING, "");
            marker.kind = kind == null ? "" : kind;
            marker.serverId = serverId == null ? "" : serverId;
            marker.path = path == null ? "" : path;
            marker.destination = destination == null ? "" : destination;
            if (!Store.get(job.app).saveTransfer(marker)) {
                throw new IOException(JOURNAL_FAILURE);
            }
            recoveryFrom(marker);
        }

        /** Disarm restart before an action whose result cannot be inferred after a crash. */
        void clearRecovery() throws IOException {
            retry = null;
            if (!kind.isEmpty()) recovery("", "", "", "");
        }

        private void recoveryFrom(Store.Rec r) {
            kind = r.kind;
            serverId = r.serverId;
            path = r.path;
            destination = r.destination;
        }

        String heading() {
            return title + (count > 1 ? "  " + idx + "/" + count : "");
        }

        String detail() {
            String sub = current.isEmpty() ? name : current;
            long bytes = done, size = total;
            if (size > 0) sub = join(sub, Ui.size(bytes) + " / " + Ui.size(size));
            else if (bytes > 0) sub = join(sub, Ui.size(bytes));
            int files = completed.count;
            if (size == -1 && files > 0) sub = join(sub, files + "개 파일 완료");
            if (cancel) return join(sub, "취소 요청됨");
            if (paused) return join(sub, waitingForResume ? "일시 중지됨" : "일시 중지 요청됨");
            double rate = sampleRate(bytes, SystemClock.elapsedRealtime());
            if (rate >= 1) {
                sub = join(sub, Ui.size((long) rate) + "/s");
                if (size > bytes && size > 0) {
                    long seconds = (long) Math.ceil((size - bytes) / rate);
                    sub = join(sub, "약 " + (seconds >= 60 ? ((seconds - 1) / 60 + 1) + "분" : seconds + "초"));
                }
            }
            return sub;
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
            r.kind = kind;
            r.serverId = serverId;
            r.path = path;
            r.destination = destination;
            return r;
        }
    }

    private static final class Job {
        final Context app;
        final String title, server, name;
        final Body body;
        final Runnable after;
        final String kind, serverId, path, destination;

        Job(Context app, String title, String server, String name, Body body, Runnable after) {
            this(app, title, server, name, body, after, "", "", "", "");
        }

        Job(Context app, String title, String server, String name, Body body, Runnable after,
            String kind, String serverId, String path, String destination) {
            this.app = app;
            this.title = title;
            this.server = server;
            this.name = name;
            this.body = body;
            this.after = after;
            this.kind = kind;
            this.serverId = serverId;
            this.path = path;
            this.destination = destination;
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

    static boolean runRecoverable(Context c, String title, String server, String name,
                                  String kind, String serverId, String path, String destination,
                                  Body body, Runnable after) {
        synchronized (LOCK) {
            return enqueue(new Job(c.getApplicationContext(), title, server, name, body, after,
                    kind, serverId, path, destination));
        }
    }

    private static boolean enqueue(Job job) {
        return enqueue(new Task(job), null);
    }

    private static boolean enqueue(Task t, String replaceId) {
        Job job = t.job;
        Store store = Store.get(job.app);
        Store.Rec queued = t.record(Store.Rec.QUEUED, "");
        if (replaceId == null) {
            if (!store.saveTransfer(queued)) {
                finish(t, Store.Rec.FAILED, JOURNAL_FAILURE);
                warn(job.app, JOURNAL_FAILURE);
                return false;
            }
        } else if (!store.claimTransferRetry(replaceId, queued)) {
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

    static boolean canRetry(Context c, String id) {
        synchronized (LOCK) {
            if (RETRIES.containsKey(id)) return true;
            for (Store.Rec r : Store.get(c).history()) {
                if (r.id.equals(id)) return recoverable(r);
            }
            return false;
        }
    }

    static boolean canRetry(Context c, Store.Rec r) {
        return recoverable(r) || (Store.Rec.FAILED.equals(r.status) && canRetry(r.id));
    }

    private static boolean recoverable(Store.Rec r) {
        return "download".equals(r.kind) && !r.serverId.isEmpty() && !r.path.isEmpty()
                && !r.destination.isEmpty()
                && (Store.Rec.FAILED.equals(r.status) || Store.Rec.INTERRUPTED.equals(r.status));
    }

    static boolean retry(Context c, String id) {
        if (id == null || id.isEmpty()) return false;
        Context app = c.getApplicationContext();
        synchronized (LOCK) {
            for (Store.Rec r : Store.get(app).history()) {
                if (!r.id.equals(id)) continue;
                if (!recoverable(r)) return retry(id);
                if (downloadQueued(r.destination)) return false;
                Body body = BrowserActivity.recoverDownload(app, r);
                if (body == null) return false;
                Task t = new Task(new Job(app, r.title, r.server, r.name, body, null, r.kind, r.serverId, r.path, r.destination));
                if (!enqueue(t, id)) return false;
                RETRIES.remove(id);
                return true;
            }
            return false;
        }
    }

    static List<DownloadPlan> resumableDownloads(Context context) {
        Context app = context.getApplicationContext();
        List<DownloadPlan> plans = DownloadPlan.resumable(BrowserActivity.downloadBase(app));
        java.util.Set<String> profiles = new java.util.HashSet<>();
        profiles.add(com.ferry.sftp.net.Server.LOCAL_ID);
        for (com.ferry.sftp.net.Server server : Store.get(app).servers()) profiles.add(server.id);
        synchronized (LOCK) {
            plans.removeIf(plan -> !profiles.contains(plan.serverId) || downloadQueued(plan.historyDestination()));
        }
        return plans;
    }

    static boolean retryDownload(Context context, String id) {
        Context app = context.getApplicationContext();
        synchronized (LOCK) {
            try {
                DownloadPlan plan = DownloadPlan.load(BrowserActivity.downloadBase(app), id);
                if (!plan.hasResumableBytes() || downloadQueued(plan.historyDestination())) return false;
                com.ferry.sftp.net.Server profile = Store.get(app).server(plan.serverId);
                if (profile == null) return false;
                for (Store.Rec r : Store.get(app).history()) {
                    if (recoverable(r) && plan.serverId.equals(r.serverId) && plan.path.equals(r.path)
                            && plan.historyDestination().equals(r.destination)) return retry(app, r.id);
                }
                return enqueue(new Job(app, "기기에 저장", profile.label(), plan.name,
                        BrowserActivity.downloadRetry(app, profile, plan.id), null, "download", plan.serverId,
                        plan.path, plan.historyDestination()));
            } catch (IOException | IllegalArgumentException invalid) {
                return false;
            }
        }
    }

    private static boolean downloadQueued(String destination) {
        if (matchesDownload(active, destination)) return true;
        for (Task pending : PENDING) if (matchesDownload(pending, destination)) return true;
        return false;
    }

    private static boolean matchesDownload(Task task, String destination) {
        return task != null && "download".equals(task.job.kind) && destination.equals(task.job.destination);
    }

    static void clearPartials(Context context) throws IOException {
        synchronized (LOCK) {
            if (active != null || !PENDING.isEmpty()) throw new IOException("전송이 시작됐어요. 완료 후 다시 시도하세요.");
            DownloadPlan.clear(BrowserActivity.downloadBase(context));
        }
    }

    static void pause(Task t) {
        setPaused(t, true);
    }

    static void resume(Task t) {
        setPaused(t, false);
    }

    static void setPaused(Task t, boolean paused) {
        synchronized (LOCK) {
            if (t == null || active != t || t.cancel) return;
            synchronized (t) {
                if (t.paused == paused) return;
                t.paused = paused;
                t.sampledAt = SystemClock.elapsedRealtime();
                t.sampledBytes = t.done;
                t.bytesPerSecond = 0;
                if (!paused) t.notifyAll();
            }
        }
    }

    static void togglePause(String id) {
        synchronized (LOCK) {
            Task t = active;
            if (t != null && t.id.equals(id)) setPaused(t, !t.paused);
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
            if (t != null && t.id.equals(id)) signalCancel(t);
        }
    }

    static void cancel(Task t) {
        synchronized (LOCK) {
            if (t != null && active == t) signalCancel(t);
            else if (PENDING.remove(t)) finish(t, Store.Rec.CANCELLED, "");
        }
    }

    static void cancelPending(Task t) {
        synchronized (LOCK) {
            if (PENDING.remove(t)) finish(t, Store.Rec.CANCELLED, "");
        }
    }

    private static void signalCancel(Task t) {
        synchronized (t) {
            t.cancel = true;
            t.paused = false;
            t.notifyAll();
        }
    }

    static void timeout(TransferService running) {
        synchronized (LOCK) {
            if (service != running) return;
            if (active != null) {
                active.interrupted = true;
                signalCancel(active);
            }
            serviceFailure(running, running, null);
        }
    }

    static void serviceReady(TransferService running) {
        synchronized (LOCK) {
            clearStartTimeout();
            service = running;
            if (active != null && !active.interrupted) active.warning = "";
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
                active.warning = "백그라운드 전송 서비스가 중단됐어요. 전송 관리에서 이어받을 다운로드를 확인하세요.";
                active.interrupted = true;
                signalCancel(active);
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
                t.checkpoint();
                t.job.body.run(t);
            } catch (RemoteClient.Cancelled x) {
                status = t.interrupted ? Store.Rec.INTERRUPTED : Store.Rec.CANCELLED;
                if (t.interrupted) error = t.warning;
            } catch (Exception x) {
                status = Store.Rec.FAILED;
                error = x.getMessage() == null ? x.toString() : x.getMessage();
            }
            synchronized (LOCK) {
                if (Store.Rec.FAILED.equals(status) && !t.cancel && t.retry != null
                        && !"download".equals(t.kind)) {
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
