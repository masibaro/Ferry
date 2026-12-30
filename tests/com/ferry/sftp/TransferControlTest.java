package com.ferry.sftp;

import android.content.Context;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import com.ferry.sftp.net.RemoteClient;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class TransferControlTest {
    @Before public void reset() {
        RuntimeEnvironment.getApplication().getSharedPreferences("ferry", Context.MODE_PRIVATE).edit().clear().commit();
        RuntimeEnvironment.getApplication().getSystemService(NotificationManager.class).cancelAll();
        ReflectionHelpers.setStaticField(Store.class, "instance", null);
    }

    @Test public void pausedProgressWaitsUntilResume() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), progressed = new CountDownLatch(1);
        Transfers.run(context, "copy", "fixture", task -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("fixture timeout");
            if (!task.progress(3)) throw new RemoteClient.Cancelled();
            progressed.countDown();
        }, null);
        ShadowLooper.idleMainLooper();
        ServiceController<TransferService> service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
        Transfers.Task task = null;
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            task = Transfers.active();
            assertNotNull(task);
            service.get().onStartCommand(new Intent(), 0, 2);
            Notification running = shadowOf(service.get()).getLastForegroundNotification();
            assertEquals("일시정지", running.actions[0].title);
            service.get().onStartCommand(shadowOf(running.actions[0].actionIntent).getSavedIntent(), 0, 3);
            assertTrue(task.isPaused());
            release.countDown();
            assertFalse(progressed.await(100, TimeUnit.MILLISECONDS));
            assertEquals(0, task.done);
            Notification paused = shadowOf(service.get()).getLastForegroundNotification();
            assertEquals("재개", paused.actions[0].title);
            service.get().onStartCommand(shadowOf(paused.actions[0].actionIntent).getSavedIntent(), 0, 4);
            assertTrue(progressed.await(5, TimeUnit.SECONDS));
            awaitResult(context);
            assertEquals(Store.Rec.DONE, Store.get(context).history().get(0).status);
            assertEquals(3, Store.get(context).history().get(0).bytes);
        } finally {
            release.countDown();
            if (task != null) Transfers.cancel(task);
            service.destroy();
        }
    }

    @Test public void cancellationReleasesPausedWorker() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        Transfers.run(context, "copy", "fixture", task -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("fixture timeout");
            task.checkpoint();
            fail("Cancelled work must not continue");
        }, null);
        ShadowLooper.idleMainLooper();
        ServiceController<TransferService> service = Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Transfers.Task task = Transfers.active();
            Transfers.pause(task);
            release.countDown();
            Transfers.cancel(task);
            awaitResult(context);
            assertEquals(Store.Rec.CANCELLED, Store.get(context).history().get(0).status);
        } finally {
            release.countDown();
            service.destroy();
        }
    }

    @Test public void privateInterruptedNotificationHidesAllSensitiveFields() {
        Context context = RuntimeEnvironment.getApplication();
        Store.get(context).setPref("private_notifications", 1);
        Store.Rec record = new Store.Rec();
        record.title = "PRIVATE_TITLE";
        record.name = "PRIVATE_NAME";
        record.server = "PRIVATE_SERVER";
        record.error = "PRIVATE_ERROR";
        record.status = Store.Rec.INTERRUPTED;
        TransferService.notifyResult(context, record);
        Notification notification = shadowOf(context.getSystemService(NotificationManager.class))
                .getAllNotifications().get(0);
        assertEquals("파일 전송 중단됨", notification.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals("전송 관리에서 결과를 확인하세요",
                notification.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
    }

    private static void awaitResult(Context context) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (Store.get(context).history().isEmpty() && System.nanoTime() < until) Thread.sleep(10);
        assertFalse(Store.get(context).history().isEmpty());
    }
}
