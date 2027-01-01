package com.ferry.sftp;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Looper;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = "AndroidManifest.xml", resourceDir = "res")
public class TransferQueueTest {
    @Before
    public void resetStore() {
        RuntimeEnvironment.getApplication().getSharedPreferences("ferry", Context.MODE_PRIVATE).edit().clear().commit();
        ReflectionHelpers.setStaticField(Store.class, "instance", null);
    }

    @Test
    public void cancellationOfPendingTransferDoesNotRunItsBody() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger cancelledRuns = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Transfers.run(context, "copy", "server", "first", t -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("timed out");
        }, null);
        Transfers.run(context, "delete", "server", "second", t -> cancelledRuns.incrementAndGet(), null);
        assertEquals(1, started.getCount());
        ServiceController<TransferService> service = startService();
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Transfers.Task waiting = Transfers.waiting().get(0);
            assertEquals("second", waiting.name);
            Transfers.cancelPending(waiting);
        } finally {
            release.countDown();
        }
        awaitHistory(context, 2);
        assertEquals(0, cancelledRuns.get());
        assertTrue(Store.get(context).history().stream().anyMatch(r ->
                r.name.equals("second") && r.status.equals(Store.Rec.CANCELLED)));
        service.destroy();
    }

    @Test
    public void pauseDoesNotBlockACommitGuardAndCancellationWakesNextCheckpoint() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger publications = new AtomicInteger();
        AtomicReference<Thread> worker = new AtomicReference<>();
        CountDownLatch staged = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch passedCommitGuard = new CountDownLatch(1);
        Transfers.run(context, "save", "server", t -> {
            worker.set(Thread.currentThread());
            staged.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("timed out");
            if (!t.progress(0)) throw new RemoteClient.Cancelled();
            passedCommitGuard.countDown();
            t.checkpoint();
            publications.incrementAndGet();
        }, null);
        ServiceController<TransferService> service = startService();
        try {
            assertTrue(staged.await(5, TimeUnit.SECONDS));
            Transfers.Task task = Transfers.active();
            Transfers.pause(task);
            release.countDown();
            // A cancellation-only guard must not wait while a replacement backup is in place.
            assertTrue(passedCommitGuard.await(5, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (worker.get().getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(Thread.State.WAITING, worker.get().getState());
            assertEquals(0, publications.get());
            Transfers.cancel(task);
            assertEquals(Store.Rec.CANCELLED, awaitHistory(context, 1).get(0).status);
            assertEquals(0, publications.get());
        } finally {
            release.countDown();
            Transfers.Task task = Transfers.active();
            if (task != null) Transfers.resume(task);
            service.destroy();
        }
    }

    @Test
    public void onlyExplicitRetryRunsOnceAndDoesNotReplayEarlierWork() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        AtomicInteger earlier = new AtomicInteger();
        AtomicInteger retry = new AtomicInteger();
        Transfers.run(context, "move", "server", t -> { throw new IOException("uncertain"); }, null);
        Transfers.run(context, "save", "server", t -> {
            earlier.incrementAndGet();
            t.retryWith(ignored -> retry.incrementAndGet());
            throw new IOException("unpublished");
        }, null);
        ServiceController<TransferService> service = startService();
        List<Store.Rec> results = awaitHistory(context, 2);
        assertFalse(Transfers.retry(results.get(1).id));
        assertTrue(Transfers.retry(results.get(0).id));
        assertFalse(Transfers.retry(results.get(0).id));
        assertEquals(Store.Rec.DONE, awaitHistory(context, 3).get(0).status);
        assertEquals(1, earlier.get());
        assertEquals(1, retry.get());
        service.destroy();
    }

    @Test
    public void foregroundStartRejectionDoesNotRunTheTransfer() throws Exception {
        Context context = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public ComponentName startForegroundService(Intent intent) {
                throw new IllegalStateException("foreground start rejected");
            }
        };
        AtomicInteger runs = new AtomicInteger();
        Transfers.run(context, "copy", "server", t -> runs.incrementAndGet(), null);
        shadowOf(Looper.getMainLooper()).idle();
        Store.Rec result = awaitHistory(context, 1).get(0);
        assertEquals(Store.Rec.FAILED, result.status);
        assertFalse(result.error.isEmpty());
        assertEquals(0, runs.get());
    }

    @Test
    public void etaRequiresKnownRemainingBytesAndDropsWhenProgressStalls() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Transfers.run(context, "copy", "server", t -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("timed out");
        }, null);
        ServiceController<TransferService> service = startService();
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Transfers.Task task = Transfers.active();
            assertFalse(task.detail().contains("/s"));
            task.done = 1024;
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
            assertTrue(task.detail().contains("/s"));
            assertFalse(task.detail().contains("약 "));
            task.total = 4096;
            assertTrue(task.detail().contains("약 3초"));
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
            assertFalse(task.detail().contains("약 "));
        } finally {
            release.countDown();
        }
        awaitHistory(context, 1);
        service.destroy();
    }

    @Test
    public void recoveringInterruptedWorkDoesNotRestoreRunnableBodies() {
        Context context = RuntimeEnvironment.getApplication();
        Store original = Store.get(context);
        Store.Rec pending = new Store.Rec();
        pending.id = "pending";
        pending.status = Store.Rec.QUEUED;
        assertTrue(original.saveTransfer(pending));
        Store.Rec running = new Store.Rec();
        running.id = "running";
        running.status = Store.Rec.RUNNING;
        assertTrue(original.saveTransfer(running));

        List<Store.Rec> recovered = reloadStore(context).history();
        assertEquals(2, recovered.size());
        for (Store.Rec r : recovered) {
            assertEquals(Store.Rec.INTERRUPTED, r.status);
            assertFalse(Transfers.canRetry(r.id));
        }
        assertNotEquals(recovered.get(0).error, recovered.get(1).error);
        assertEquals(2, reloadStore(context).history().size());
    }

    @Test
    public void durableClaimMovesRetryEligibilityToNewAttemptAcrossProcessRestart() {
        Context context = RuntimeEnvironment.getApplication();
        Store store = Store.get(context);
        Store.Rec failed = downloadRecord("old", Store.Rec.FAILED);
        Store.Rec queued = downloadRecord("new", Store.Rec.QUEUED);
        assertTrue(store.finishTransfer(failed));
        assertTrue(store.claimTransferRetry(failed.id, queued));
        assertFalse(store.claimTransferRetry(failed.id, downloadRecord("duplicate", Store.Rec.QUEUED)));

        List<Store.Rec> records = reloadStore(context).history();
        assertEquals(2, records.size());
        assertEquals(queued.id, records.get(0).id);
        assertEquals(Store.Rec.INTERRUPTED, records.get(0).status);
        assertTrue(Transfers.canRetry(context, records.get(0)));
        assertEquals(failed.id, records.get(1).id);
        assertFalse(Transfers.canRetry(context, records.get(1)));
    }

    @Test
    public void failureAfterDisarmingRecoveryCannotReplayDownload() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Transfers.run(context, "save", "server", t -> {
            t.recovery("download", "server", "/file", "destination");
            t.retryWith(ignored -> fail("Should not replay after publication starts"));
            t.clearRecovery();
            throw new IOException("publication result unknown");
        }, null);
        ServiceController<TransferService> service = startService();
        try {
            Store.Rec result = awaitHistory(context, 1).get(0);
            assertEquals(Store.Rec.FAILED, result.status);
            assertFalse(Transfers.canRetry(context, result));
            assertFalse(Transfers.retry(context, result.id));
        } finally {
            service.destroy();
        }
    }

    @Test
    public void interruptedPartialStaysDiscoverableWithoutHistoryAndCannotBeQueuedTwice() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = Store.get(context);
        store.setPref("privacy_history", 0);
        RemoteEntry source = new RemoteEntry("file.bin", "/source/file.bin", false);
        source.size = 3;
        source.mtime = 1000;
        File base = BrowserActivity.downloadBase(context);
        DownloadPlan plan = DownloadPlan.create(base, Server.LOCAL_ID, source, "media:Download/Ferry/server");
        try {
            Files.write(plan.partial.toPath(), new byte[]{1});
            Store.Rec running = downloadRecord("first", Store.Rec.RUNNING);
            running.serverId = plan.serverId;
            running.path = plan.path;
            running.destination = plan.historyDestination();
            assertTrue(store.saveTransfer(running));
            assertTrue(reloadStore(context).history().isEmpty());
            Transfers.clearHistory(context);
            assertTrue(Transfers.resumableDownloads(context).stream().anyMatch(p -> p.id.equals(plan.id)));
            assertTrue(Transfers.retryDownload(context, plan.id));
            assertFalse(Transfers.retryDownload(context, plan.id));
            assertTrue(Transfers.resumableDownloads(context).isEmpty());
        } finally {
            for (Transfers.Task waiting : Transfers.waiting()) Transfers.cancelPending(waiting);
            plan.discard();
        }
    }

    private static Store.Rec downloadRecord(String id, String status) {
        Store.Rec r = new Store.Rec();
        r.id = id;
        r.status = status;
        r.kind = "download";
        r.serverId = "server";
        r.path = "/file";
        r.destination = "destination";
        return r;
    }

    private static Store reloadStore(Context context) {
        return ReflectionHelpers.callConstructor(Store.class,
                ReflectionHelpers.ClassParameter.from(Context.class, context));
    }

    private static ServiceController<TransferService> startService() {
        shadowOf(Looper.getMainLooper()).idle();
        return Robolectric.buildService(TransferService.class).create().startCommand(0, 1);
    }

    private static List<Store.Rec> awaitHistory(Context c, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        List<Store.Rec> records;
        Store store = Store.get(c);
        while ((records = store.history()).size() < expected && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(expected, records.size());
        return records;
    }
}
