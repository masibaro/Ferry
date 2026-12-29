package com.ferry.sftp.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

public abstract class RemoteClient implements Closeable {

    /** Receives byte deltas; return false to cancel the transfer. */
    public interface Progress {
        boolean update(long delta);
    }

    public static class Cancelled extends IOException {
        public Cancelled() { super("취소됨"); }
    }

    public abstract void connect() throws IOException;

    public abstract boolean isConnected();

    public abstract String home() throws IOException;

    public String canonicalDirectory(String path) throws IOException {
        return path;
    }

    public abstract List<RemoteEntry> list(String dir) throws IOException;

    /** Returns null when the path does not exist. */
    public abstract RemoteEntry stat(String path) throws IOException;

    public abstract void mkdir(String path) throws IOException;

    public abstract void rename(String from, String to) throws IOException;

    public abstract void deleteFile(String path) throws IOException;

    public abstract void deleteEmptyDir(String path) throws IOException;

    /** Caller must close the returned stream. */
    public abstract InputStream open(String path, long offset) throws IOException;

    public abstract void upload(InputStream in, String path, Progress progress) throws IOException;

    @Override
    public abstract void close();

    public void delete(RemoteEntry e) throws IOException {
        if (e.dir && !e.link) {
            for (RemoteEntry c : list(e.path)) delete(c);
            deleteEmptyDir(e.path);
        } else {
            deleteFile(e.path);
        }
    }

    public boolean exists(String path) throws IOException {
        return stat(path) != null;
    }

    public static void copyTree(RemoteClient src, RemoteEntry e, RemoteClient dst, String dstPath, Progress p)
            throws IOException {
        copyTree(src, e, dst, dstPath, Paths.name(dstPath), p, path -> {});
    }

    private static void copyTree(RemoteClient src, RemoteEntry e, RemoteClient dst, String dstPath,
                                 String displayPath, Progress p, Consumer<String> file) throws IOException {
        if (p != null && !p.update(0)) throw new Cancelled();
        if (e.dir && !e.link) {
            dst.mkdir(dstPath);
            for (RemoteEntry c : src.list(e.path)) {
                copyTree(src, c, dst, Paths.child(dstPath, c.name), displayPath + "/" + c.name, p, file);
            }
        } else {
            file.accept(displayPath);
            try (InputStream in = src.open(e.path, 0)) {
                dst.upload(in, dstPath, p);
            }
        }
    }

    public static void pasteEntry(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target,
                                  boolean moveByRename, RemoteEntry replace, Progress progress) throws IOException {
        pasteEntry(src, entry, dst, target, moveByRename, replace, progress, path -> {}, () -> {});
    }

    /** Reports copy paths before writing, and publication only after the destination rename succeeds. */
    public static void pasteEntry(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target,
                                  boolean moveByRename, RemoteEntry replace, Progress progress,
                                  Consumer<String> file, Runnable published) throws IOException {
        publish(dst, target, moveByRename ? entry.path : null, replace, progress,
                staged -> copyTree(src, entry, dst, staged, Paths.name(target), progress, file), published);
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress) throws IOException {
        uploadEntry(input, dst, target, replace, progress, path -> {});
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress, Stage verifyOriginal) throws IOException {
        publish(dst, target, null, replace, progress, staged -> {
            dst.upload(input, staged, progress);
            verifyOriginal.write(target);
        }, () -> {});
    }

    public static void publishDirectory(RemoteClient dst, String target, Progress progress, Stage stage)
            throws IOException {
        publish(dst, target, null, null, progress, path -> {
            dst.mkdir(path);
            stage.write(path);
        }, () -> {});
    }

    public static void withTemporaryDirectory(RemoteClient client, String parent, Stage work) throws IOException {
        String path = temporaryPath(client, parent);
        client.mkdir(path);
        try {
            work.write(path);
        } catch (IOException | RuntimeException error) {
            try {
                removeTemporaryDirectory(client, path);
            } catch (IOException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        removeTemporaryDirectory(client, path);
    }

    private static void removeTemporaryDirectory(RemoteClient client, String path) throws IOException {
        RemoteEntry directory = client.stat(path);
        if (directory != null) client.delete(directory);
    }

    public interface Stage {
        void write(String path) throws IOException;
    }

    private static void publish(RemoteClient dst, String target, String source, RemoteEntry replace,
                                Progress progress, Stage stage, Runnable published) throws IOException {
        String dir = Paths.parent(target);
        String staged = source != null ? source : temporaryPath(dst, dir);
        String backup = null;
        try {
            if (!progress.update(0)) throw new Cancelled();
            if (source == null) stage.write(staged);
            if (!progress.update(0)) throw new Cancelled();
            if (!sameEntry(dst.stat(target), replace)) {
                throw new IOException("대상 항목이 변경됐어요. 새로고침한 뒤 다시 시도해 주세요");
            }
            if (replace != null) {
                String path = temporaryPath(dst, dir);
                dst.rename(target, path);
                backup = path;
            }
            try {
                dst.rename(staged, target);
            } catch (IOException | RuntimeException error) {
                if (backup != null) {
                    try {
                        if (dst.exists(target)) throw new IOException("대상 경로에 새 항목이 생겼어요");
                        dst.rename(backup, target);
                    } catch (IOException | RuntimeException recovery) {
                        error.addSuppressed(recovery);
                        throw new IOException("이전 항목을 복원하지 못했어요. 백업 위치: " + backup, error);
                    }
                }
                throw error;
            }
        } catch (IOException | RuntimeException error) {
            if (source == null) {
                try {
                    RemoteEntry partial = dst.stat(staged);
                    if (partial != null) dst.delete(partial);
                } catch (IOException | RuntimeException cleanup) {
                    error.addSuppressed(cleanup);
                }
            }
            throw error;
        }
        published.run();
        if (backup != null) {
            try {
                RemoteEntry old = dst.stat(backup);
                if (old != null) dst.delete(old);
            } catch (IOException error) {
                throw new IOException("새 항목은 저장됐지만 이전 항목의 임시 백업을 지우지 못했어요: " + backup, error);
            }
        }
    }

    private static String temporaryPath(RemoteClient client, String dir) throws IOException {
        String path = Paths.join(dir, "Ferry-transfer-" + UUID.randomUUID());
        if (client.exists(path)) throw new IOException("전송용 임시 이름이 이미 사용 중이에요");
        return path;
    }

    private static boolean sameEntry(RemoteEntry a, RemoteEntry b) {
        if (a == null || b == null) return a == b;
        return a.dir == b.dir && a.link == b.link && a.size == b.size && a.mtime == b.mtime;
    }
}
