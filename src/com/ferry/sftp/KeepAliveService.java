package com.ferry.sftp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;

/** Keeps the process alive while an external player is pulling a stream. */
public class KeepAliveService extends Service {
    private static final String CHANNEL = "stream";
    private static final long IDLE_STOP_MS = 30 * 1000;
    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            boolean idle = App.STREAMS.activeConnections() == 0
                    && System.currentTimeMillis() - App.STREAMS.lastActivity() > IDLE_STOP_MS;
            if (idle) {
                App.STREAMS.stop();
                stopSelf();
            } else {
                App.uiDelayed(this, 5000);
            }
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "스트리밍", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_play)
                .setContentTitle("Ferry")
                .setContentText("서버 파일을 스트리밍하는 중")
                .setOngoing(true)
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        App.cancelUi(check);
        App.uiDelayed(check, 5000);
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        App.cancelUi(check);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
