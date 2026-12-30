package com.ferry.sftp.net;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

    public boolean supportsTimestamps() { return false; }

    public void setModificationTime(String path, long millis) throws IOException {
        throw new IOException("이 저장소는 수정 시간 설정을 지원하지 않아요");
    }

    @Override
    public abstract void close();

    public void delete(RemoteEntry e) throws IOException {
        delete(e, delta -> true);
    }

    public void delete(RemoteEntry e, Progress progress) throws IOException {
        if (!progress.update(0)) throw new Cancelled();
        if (e.dir && !e.link) {
            for (RemoteEntry c : list(e.path)) delete(c, progress);
            if (!progress.update(0)) throw new Cancelled();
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
        copyTree(src, e, dst, dstPath, Paths.name(dstPath), p, path -> {}, false);
    }

    private static void copyTree(RemoteClient src, RemoteEntry e, RemoteClient dst, String dstPath,
                                 String displayPath, Progress p, Consumer<String> file, boolean verifyContent) throws IOException {
        if (p != null && !p.update(0)) throw new Cancelled();
        if (e.dir && !e.link) {
            dst.mkdir(dstPath);
            for (RemoteEntry c : src.list(e.path)) {
                copyTree(src, c, dst, Paths.child(dstPath, c.name), displayPath + "/" + c.name, p, file, verifyContent);
            }
        } else {
            file.accept(displayPath);
            try (InputStream in = src.open(e.path, 0)) {
                transfer(in, dst, dstPath, e.link ? -1 : e.size, p, displayPath, verifyContent);
            }
            if (!e.link && !sameEntry(src.stat(e.path), e)) throw new IOException("복사 중 원본이 변경됐어요: " + displayPath);
            if (e.mtime > 0 && dst.supportsTimestamps()) dst.setModificationTime(dstPath, e.mtime);
        }
    }

    private static void transfer(InputStream input, RemoteClient dst, String target, long expectedSize,
                                 Progress progress, String displayPath, boolean verifyContent) throws IOException {
        MessageDigest hash = verifyContent ? digest() : null;
        long[] bytes = {0};
        boolean[] ended = {false};
        InputStream measured = new FilterInputStream(input) {
            @Override public int read(byte[] buffer, int off, int len) throws IOException {
                int n = in.read(buffer, off, len);
                if (n > 0) {
                    bytes[0] += n;
                    if (hash != null) hash.update(buffer, off, n);
                }
                if (n < 0) ended[0] = true;
                return n;
            }
            @Override public int read() throws IOException {
                int n = in.read();
                if (n >= 0) {
                    bytes[0]++;
                    if (hash != null) hash.update((byte) n);
                }
                if (n < 0) ended[0] = true;
                return n;
            }
        };
        dst.upload(measured, target, progress);
        if (!ended[0] && measured.read() != -1) {
            throw new IOException("원본을 끝까지 전송하지 못했어요: " + displayPath);
        }
        if (progress != null && !progress.update(0)) throw new Cancelled();
        RemoteEntry saved = dst.stat(target);
        if (saved == null || saved.dir || saved.size != bytes[0]
                || (expectedSize >= 0 && expectedSize != bytes[0])) {
            throw new IOException("파일 크기 검증에 실패했어요: " + displayPath);
        }
        if (hash != null && !MessageDigest.isEqual(hash.digest(), checksum(dst, target, bytes[0], progress))) {
            throw new IOException("파일 내용 검증에 실패했어요: " + displayPath);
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
        pasteEntry(src, entry, dst, target, moveByRename, replace, progress, file, published, false);
    }

    public static void pasteEntry(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target,
                                  boolean moveByRename, RemoteEntry replace, Progress progress,
                                  Consumer<String> file, Runnable published, boolean verifyContent) throws IOException {
        publish(dst, target, moveByRename ? entry.path : null, replace, progress,
                staged -> copyTree(src, entry, dst, staged, Paths.name(target), progress, file, verifyContent), published);
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static byte[] checksum(RemoteClient client, String path, long size, Progress progress) throws IOException {
        MessageDigest hash = digest();
        byte[] buffer = new byte[64 * 1024];
        long read = 0;
        try (InputStream in = client.open(path, 0)) {
            for (int n; (n = in.read(buffer)) != -1;) {
                if (progress != null && !progress.update(0)) throw new Cancelled();
                read += n;
                if (read > size) throw new IOException("검증 중 대상 파일이 변경됐어요");
                hash.update(buffer, 0, n);
            }
        }
        if (read != size) throw new IOException("검증 중 대상 파일이 변경됐어요");
        return hash.digest();
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress) throws IOException {
        uploadEntry(input, dst, target, replace, progress, path -> {});
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress, Stage verifyOriginal) throws IOException {
        uploadEntry(input, dst, target, replace, progress, verifyOriginal, false);
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress, boolean verifyContent) throws IOException {
        uploadEntry(input, dst, target, replace, progress, path -> {}, verifyContent);
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress, Stage verifyOriginal,
                                   boolean verifyContent) throws IOException {
        publish(dst, target, null, replace, progress, staged -> {
            transfer(input, dst, staged, -1, progress, Paths.name(target), verifyContent);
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
            if (progress != null && !progress.update(0)) throw new Cancelled();
            if (source == null) stage.write(staged);
            if (progress != null && !progress.update(0)) throw new Cancelled();
            if (!sameEntry(dst.stat(target), replace)) {
                throw new IOException("대상 항목이 변경됐어요. 새로고침한 뒤 다시 시도해 주세요");
            }
            if (replace != null) {
                String path = temporaryPath(dst, dir);
                if (progress != null && !progress.update(0)) throw new Cancelled();
                dst.rename(target, path);
                backup = path;
            }
            try {
                if (progress != null && !progress.update(0)) throw new Cancelled();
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

    public static boolean sameEntry(RemoteEntry a, RemoteEntry b) {
        if (a == null || b == null) return a == b;
        return a.dir == b.dir && a.link == b.link && a.size == b.size && a.mtime == b.mtime;
    }
}
