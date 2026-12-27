package com.ferry.sftp;

import android.os.ProxyFileDescriptorCallback;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.function.BooleanSupplier;

/** Serves a remote file to a seekable descriptor, fetching only the blocks that are read. */
final class RangeFile extends ProxyFileDescriptorCallback {
    interface Source {
        InputStream open(long offset) throws IOException;
    }

    private static final int BLOCK = 256 * 1024;
    private static final int RUN = 4;
    private final RandomAccessFile raf;
    private final long size;
    private final Source source;
    private final boolean[] have;
    private boolean closed;
    private volatile long fetched;

    RangeFile(File file, long size, Source source) throws IOException {
        this.raf = new RandomAccessFile(file, "rw");
        this.size = size;
        this.source = source;
        this.have = new boolean[(int) ((size + BLOCK - 1) / BLOCK)];
        raf.setLength(size);
    }

    @Override public long onGetSize() {
        return size;
    }

    @Override public int onRead(long offset, int length, byte[] data) throws ErrnoException {
        try {
            if (offset >= size) return 0;
            int n = (int) Math.min(length, size - offset);
            for (int b = (int) (offset / BLOCK); b <= (int) ((offset + n - 1) / BLOCK); b++) ensure(b);
            synchronized (this) {
                raf.seek(offset);
                raf.readFully(data, 0, n);
            }
            return n;
        } catch (IOException | RuntimeException e) {
            throw new ErrnoException("read", OsConstants.EIO);
        }
    }

    @Override public void onRelease() { }

    private synchronized void ensure(int b) throws IOException {
        if (have[b]) return;
        if (closed) throw new IOException("closed");
        int count = 1;
        while (count < RUN && b + count < have.length && !have[b + count]) count++;
        long start = (long) b * BLOCK;
        byte[] buffer = new byte[(int) (Math.min(size, (long) (b + count) * BLOCK) - start)];
        try (InputStream in = source.open(start)) {
            int off = 0, n;
            while (off < buffer.length && (n = in.read(buffer, off, buffer.length - off)) > 0) off += n;
            if (off < buffer.length) throw new EOFException();
        }
        raf.seek(start);
        raf.write(buffer);
        for (int i = 0; i < count; i++) have[b + i] = true;
        fetched += buffer.length;
    }

    long fetched() {
        return fetched;
    }

    void fetchAll(BooleanSupplier abort) throws IOException {
        for (int b = 0; b < have.length; b++) {
            if (abort.getAsBoolean()) throw new IOException("cancelled");
            ensure(b);
        }
    }

    synchronized void close() {
        closed = true;
        try {
            raf.close();
        } catch (IOException ignored) {
            // already closing
        }
    }
}
