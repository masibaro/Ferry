package com.ferry.sftp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.util.Log;

/** Keeps the process alive while an external player is pulling a stream. */
public class KeepAliveService extends Service {
    private static final String CHANNEL = "stream";
    private static final long IDLE_STOP_MS = 5 * 60 * 1000;
    private static final String ACTION_STOP = "com.ferry.sftp.STOP_STREAM";
    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            boolean idle = App.STREAMS.activeConnections() == 0
                    && System.currentTimeMillis() - App.STREAMS.lastActivity() > IDLE_STOP_MS;
            if (idle) {
                App.STREAMS.stop();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            } else {
                App.uiDelayed(this, 5000);
            }
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            App.STREAMS.stop();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "스트리밍", NotificationManager.IMPORTANCE_LOW));
        boolean privateNames = Privacy.hideNotificationNames(this);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_play)
                .setContentTitle("Ferry")
                .setContentText(privateNames ? "미디어 재생 중" : "서버 파일을 스트리밍하는 중")
                .setVisibility(privateNames ? Notification.VISIBILITY_SECRET : Notification.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, ServerListActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(new Notification.Action.Builder(null, "중지", PendingIntent.getService(this, 0,
                        new Intent(this, KeepAliveService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)).build())
                .build();
        try {
            startForeground(1, n, intent != null && intent.getBooleanExtra("dataSync", false)
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } catch (RuntimeException error) {
            Log.w("Ferry", "Streaming foreground service rejected", error);
            Ui.toast(this, "백그라운드 스트리밍을 시작하지 못했어요. 앱을 열어 두세요.");
            stopSelf();
            return START_NOT_STICKY;
        }
        App.cancelUi(check);
        App.uiDelayed(check, 5000);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        App.cancelUi(check);
        super.onDestroy();
    }

    public void onTimeout(int startId, int fgsType) {
        Log.w("Ferry", "Streaming foreground service timed out");
        App.cancelUi(check);
        App.STREAMS.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
