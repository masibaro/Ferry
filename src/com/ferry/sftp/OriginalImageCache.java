package com.ferry.sftp;

import android.content.Context;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Originals are pinned against cache clearing; only idle entries may be evicted. */
final class OriginalImageCache {
    static final long FILE_LIMIT = 40L << 20;
    private static final long BUDGET = 96L << 20;
    private static final int MAX_FILES = 12;
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>(16, .75f, true);
    private static long bytes;

    private static final class Entry {
        File file;
        long reserved = FILE_LIMIT;
        int users;
        boolean loading = true, reusable;
    }

    static final class Lease implements AutoCloseable {
        final File file;
        private Entry entry;

        Lease(Entry entry) { this.entry = entry; file = entry.file; }

        @Override public void close() {
            synchronized (ENTRIES) {
                if (entry == null) return;
                entry.users--;
                if (!entry.reusable && entry.users == 0) remove(entry);
                entry = null;
                ENTRIES.notifyAll();
            }
        }
    }

    private OriginalImageCache() {}

    static String key(Server server, RemoteEntry entry) {
        return server.id + '\0' + server.protocol + '\0' + server.host + '\0' + server.port + '\0'
                + server.user + '\0' + server.startPath + '\0' + entry.path + '\0' + entry.size + '\0' + entry.mtime;
    }

    static Lease acquire(Context context, Server server, RemoteEntry expected, BooleanSupplier obsolete)
            throws IOException {
        check(obsolete);
        RemoteClient client = App.connected(context, server);
        RemoteEntry actual = client.stat(expected.path);
        if (!same(expected, actual) || actual.link || actual.size > FILE_LIMIT) {
            throw new IOException("이미지가 변경됐거나 원본 용량 한도(40MiB)를 넘었어요. 새로고침해 주세요");
        }
        String key = key(server, actual);
        Entry entry;
        synchronized (ENTRIES) {
            for (;;) {
                check(obsolete);
                entry = ENTRIES.get(key);
                if (entry == null) break;
                if (!entry.loading) {
                    if (entry.file.isFile() && entry.file.length() == actual.size) {
                        entry.users++;
                        return new Lease(entry);
                    }
                    if (entry.users != 0) throw new IOException("사용 중인 원본 캐시가 변경됐어요");
                    remove(entry);
                    break;
                }
                try { ENTRIES.wait(100); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RemoteClient.Cancelled();
                }
            }
            evict(FILE_LIMIT);
            if (bytes + FILE_LIMIT > BUDGET || ENTRIES.size() >= MAX_FILES) {
                throw new IOException("원본 캐시가 사용 중이에요. 다른 뷰어를 닫고 다시 시도해 주세요");
            }
            entry = new Entry();
            ENTRIES.put(key, entry);
            bytes += entry.reserved;
        }
        File file = null;
        try {
            file = CacheFiles.temp(context, "original-", ".image");
            long total = 0;
            try (InputStream input = client.open(actual.path, 0); FileOutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[32 * 1024];
                for (int n; (n = input.read(buffer)) != -1;) {
                    check(obsolete);
                    total += n;
                    if (total > FILE_LIMIT || total > actual.size) throw new IOException("이미지 원본 용량이 변경됐어요");
                    output.write(buffer, 0, n);
                }
            }
            check(obsolete);
            if (total != actual.size || !same(actual, client.stat(actual.path))) {
                throw new IOException("다운로드 중 이미지가 변경됐어요. 새로고침해 주세요");
            }
            synchronized (ENTRIES) {
                bytes += total - entry.reserved;
                entry.reserved = total;
                entry.file = file;
                entry.reusable = actual.mtime > 0;
                entry.loading = false;
                entry.users = 1;
                ENTRIES.notifyAll();
                return new Lease(entry);
            }
        } catch (IOException | RuntimeException | OutOfMemoryError error) {
            CacheFiles.remove(file);
            synchronized (ENTRIES) {
                bytes -= entry.reserved;
                ENTRIES.remove(key);
                ENTRIES.notifyAll();
            }
            throw error;
        }
    }

    static void trim() {
        synchronized (ENTRIES) { evict(BUDGET); }
    }

    private static void evict(long incoming) {
        Iterator<Entry> iterator = ENTRIES.values().iterator();
        while (iterator.hasNext() && (bytes + incoming > BUDGET || ENTRIES.size() >= MAX_FILES)) {
            Entry entry = iterator.next();
            if (entry.loading || entry.users != 0) continue;
            iterator.remove();
            bytes -= entry.reserved;
            CacheFiles.remove(entry.file);
        }
    }

    private static void remove(Entry entry) {
        ENTRIES.values().remove(entry);
        bytes -= entry.reserved;
        CacheFiles.remove(entry.file);
    }

    private static boolean same(RemoteEntry a, RemoteEntry b) {
        return a != null && b != null && !a.dir && !b.dir && a.size >= 0 && a.size == b.size && a.mtime == b.mtime;
    }

    private static void check(BooleanSupplier obsolete) throws RemoteClient.Cancelled {
        if (Thread.currentThread().isInterrupted() || obsolete.getAsBoolean()) throw new RemoteClient.Cancelled();
    }
}
