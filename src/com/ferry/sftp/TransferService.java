package com.ferry.sftp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/** Foreground service that keeps transfers alive in the background and shows their progress in the status bar. */
public class TransferService extends Service {
    private static final String CH_RUN = "transfer";
    private static final String CH_DONE = "transfer_done";
    private static final String ACTION_CANCEL = "com.ferry.sftp.CANCEL";
    private static final String ACTION_PAUSE = "com.ferry.sftp.PAUSE";
    private static final int ID_RUN = 2;
    private static int nextId = 100;
    private PowerManager.WakeLock wakeLock;
    private long wakeRenewed;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (Transfers.retireIfIdle(TransferService.this)) {
                releaseWakeLock();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return;
            }
            updateWakeLock();
            try {
                getSystemService(NotificationManager.class).notify(ID_RUN, build(Transfers.active()));
            } catch (RuntimeException e) {
                Log.w("Ferry", "Could not update transfer notification", e);
            }
            App.uiDelayed(this, 700);
        }
    };

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CH_RUN, "파일 전송", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel(CH_DONE, "전송 결과", NotificationManager.IMPORTANCE_LOW));
    }

    private static PendingIntent openHistory(Context c) {
        Intent i = new Intent(c, HistoryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification build(Transfers.Task t) {
        boolean privateNames = Store.get(this).pref("private_notifications", 0) == 1;
        Notification.Builder b = new Notification.Builder(this, CH_RUN)
                .setSmallIcon(R.drawable.ic_upload)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openHistory(this));
        if (t == null) {
            b.setContentTitle("Ferry").setContentText("전송 준비 중…").setProgress(0, 0, true);
        } else {
            int waiting = Transfers.queued() - 1;
            b.setContentTitle((privateNames ? "파일 전송" : t.heading())
                    + (waiting > 0 ? "  (+" + waiting + " 대기)" : ""));
            b.setContentText(privateNames ? t.paused ? "일시정지" : "파일 전송 중" : t.detail());
            if (!privateNames) b.setSubText(t.server);
            int p = t.permille();
            if (p < 0) b.setProgress(0, 0, true);
            else b.setProgress(1000, p, false);
            if (!t.cancel) {
                Intent pause = new Intent(this, TransferService.class).setAction(ACTION_PAUSE)
                        .setData(Uri.fromParts("ferry-transfer", t.id, null));
                b.addAction(new Notification.Action.Builder(null, t.paused ? "재개" : "일시정지",
                        PendingIntent.getService(this, 2, pause, PendingIntent.FLAG_IMMUTABLE)).build());
                Intent cancel = new Intent(this, TransferService.class).setAction(ACTION_CANCEL)
                        .setData(Uri.fromParts("ferry-transfer", t.id, null));
                b.addAction(new Notification.Action.Builder(null, "취소",
                        PendingIntent.getService(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE)).build());
            }
        }
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            if (intent.getData() != null) Transfers.cancel(intent.getData().getSchemeSpecificPart());
        }
        if (intent != null && ACTION_PAUSE.equals(intent.getAction()) && intent.getData() != null) {
            Transfers.togglePause(intent.getData().getSchemeSpecificPart());
        }
        try {
            channels(this);
            startForeground(ID_RUN, build(Transfers.active()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            Transfers.serviceFailure(this, this, e);
            App.cancelUi(tick);
            stopSelf();
            return START_NOT_STICKY;
        }
        Transfers.serviceReady(this);
        updateWakeLock();
        App.cancelUi(tick);
        App.uiDelayed(tick, 400);
        return START_NOT_STICKY;
    }

    // Called on Android 15+ when the data-sync foreground time budget expires.
    public void onTimeout(int startId, int fgsType) {
        Transfers.timeout(this);
        releaseWakeLock();
        App.cancelUi(tick);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    static void notifyResult(Context c, Store.Rec r) {
        try {
            channels(c);
            boolean privateNames = Store.get(c).pref("private_notifications", 0) == 1;
            String head = (privateNames ? "파일 전송" : r.title) + (Store.Rec.DONE.equals(r.status) ? " 완료"
                    : Store.Rec.CANCELLED.equals(r.status) ? " 취소됨"
                    : Store.Rec.INTERRUPTED.equals(r.status) ? " 중단됨" : " 실패");
            String body = r.name + (r.count > 1 ? " 외 " + (r.count - 1) + "개" : "");
            if ((Store.Rec.FAILED.equals(r.status) || Store.Rec.INTERRUPTED.equals(r.status))
                    && !r.error.isEmpty()) body = r.error;
            Notification n = new Notification.Builder(c, CH_DONE)
                    .setSmallIcon(Store.Rec.DONE.equals(r.status) ? R.drawable.ic_check : R.drawable.ic_close)
                    .setContentTitle(head)
                    .setContentText(privateNames ? "전송 관리에서 결과를 확인하세요" : body)
                    .setSubText(privateNames ? null : r.server)
                    .setAutoCancel(true)
                    .setContentIntent(openHistory(c))
                    .build();
            c.getSystemService(NotificationManager.class).notify(nextId++, n);
        } catch (RuntimeException e) {
            Log.w("Ferry", "Could not show transfer result notification", e);
        }
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        App.cancelUi(tick);
        Transfers.serviceLost(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void updateWakeLock() {
        Transfers.Task active = Transfers.active();
        if (active == null || active.paused || active.cancel) {
            releaseWakeLock();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        try {
            if (wakeLock == null) {
                wakeLock = getSystemService(PowerManager.class).newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "Ferry:transfer");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld() || now - wakeRenewed > 5 * 60 * 1000L) {
                wakeLock.acquire(10 * 60 * 1000L);
                wakeRenewed = now;
            }
        } catch (RuntimeException e) {
            Log.w("Ferry", "Could not acquire transfer wake lock", e);
            active.warning = "화면이 꺼지면 전송이 지연될 수 있어요.";
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }
}
