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

    interface MetadataScope extends AutoCloseable {
        @Override void close();
    }

    private static final MetadataScope NO_METADATA_SCOPE = () -> {};

    MetadataScope reuseMetadataChannel() {
        return NO_METADATA_SCOPE;
    }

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

    public void deleteFile(RemoteEntry expected) throws IOException {
        if (expected.dir && !expected.link || !sameEntry(stat(expected.path), expected)) {
            throw new IOException("삭제할 파일이 변경됐어요: " + expected.path);
        }
        deleteFile(expected.path);
    }

    /** Must never remove children. Backends without this operation must fail closed. */
    public abstract void deleteEmptyDir(String path) throws IOException;

    public boolean supportsEmptyDirectoryDelete() { return true; }

    public void renameToAbsent(String from, String to, RemoteEntry expected) throws IOException {
        if (exists(to)) throw new IOException("대상 경로에 새 항목이 생겼어요: " + to);
        if (!sameEntry(stat(from), expected)) throw new IOException("이름을 바꿀 항목이 변경됐어요: " + from);
        rename(from, to);
    }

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
        copyTree(src, e, dst, dstPath, Paths.name(dstPath), p, path -> {}, false, null);
    }

    private static void copyTree(RemoteClient src, RemoteEntry e, RemoteClient dst, String dstPath,
                                 String displayPath, Progress p, Consumer<String> file, boolean verifyContent,
                                 Consumer<RemoteEntry> staged) throws IOException {
        if (p != null && !p.update(0)) throw new Cancelled();
        if (e.dir && !e.link) {
            dst.mkdir(dstPath);
            if (staged != null) staged.accept(dst.stat(dstPath));
            for (RemoteEntry c : src.list(e.path)) {
                copyTree(src, c, dst, Paths.child(dstPath, c.name), displayPath + "/" + c.name, p, file, verifyContent, null);
            }
        } else {
            file.accept(displayPath);
            try (InputStream in = src.open(e.path, 0)) {
                transfer(in, dst, dstPath, e.link ? -1 : e.size, p, displayPath, verifyContent, staged);
            }
            if (!e.link && !sameEntry(src.stat(e.path), e)) throw new IOException("복사 중 원본이 변경됐어요: " + displayPath);
            if (e.mtime > 0 && dst.supportsTimestamps()) {
                dst.setModificationTime(dstPath, e.mtime);
                if (staged != null) staged.accept(dst.stat(dstPath));
            }
        }
    }

    private static void transfer(InputStream input, RemoteClient dst, String target, long expectedSize,
                                 Progress progress, String displayPath, boolean verifyContent,
                                 Consumer<RemoteEntry> staged) throws IOException {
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
        RemoteEntry saved = dst.stat(target);
        if (staged != null) staged.accept(saved);
        if (!ended[0] && measured.read() != -1) {
            throw new IOException("원본을 끝까지 전송하지 못했어요: " + displayPath);
        }
        if (progress != null && !progress.update(0)) throw new Cancelled();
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
        pasteEntry(src, entry, dst, target, moveByRename, replace, progress, file, published, verifyContent, path -> {});
    }

    public static void pasteEntry(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target,
                                  boolean moveByRename, RemoteEntry replace, Progress progress,
                                  Consumer<String> file, Runnable published, boolean verifyContent,
                                  Stage beforePublish) throws IOException {
        try (MetadataScope ignored = moveByRename ? NO_METADATA_SCOPE : dst.reuseMetadataChannel()) {
            publish(dst, target, moveByRename ? entry : null, replace, progress,
                    (staged, created) -> copyTree(src, entry, dst, staged, Paths.name(target), progress, file, verifyContent, created),
                    beforePublish, published);
        }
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
        uploadEntry(input, dst, target, replace, progress, verifyOriginal, path -> {}, verifyContent);
    }

    public static void uploadEntry(InputStream input, RemoteClient dst, String target,
                                   RemoteEntry replace, Progress progress, Stage verifyOriginal,
                                   Stage verifyDestination, boolean verifyContent) throws IOException {
        if (replace != null && (replace.dir || replace.link || !target.equals(replace.path))) {
            throw new IOException("업로드는 확인한 일반 파일만 교체할 수 있어요");
        }
        try (MetadataScope ignored = dst.reuseMetadataChannel()) {
            publish(dst, target, null, replace, progress, (staged, created) -> {
                transfer(input, dst, staged, -1, progress, Paths.name(target), verifyContent, created);
                verifyOriginal.write(target);
            }, verifyDestination, () -> {});
        }
    }

    public static void publishDirectory(RemoteClient dst, String target, Progress progress, Stage stage)
            throws IOException {
        publish(dst, target, null, null, progress, (path, created) -> {
            dst.mkdir(path);
            created.accept(dst.stat(path));
            stage.write(path);
        }, path -> {}, () -> {});
    }

    /** Returns the directory kept on a backend that cannot remove an empty folder safely. */
    public static String withTemporaryDirectory(RemoteClient client, String parent, Stage work) throws IOException {
        String path = temporaryPath(client, parent);
        client.mkdir(path);
        RemoteEntry created = client.stat(path);
        try {
            work.write(path);
        } catch (IOException | RuntimeException error) {
            try {
                removeTemporary(client, path, created);
            } catch (IOException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
                throw temporaryKept(path, error);
            }
            throw error;
        }
        RemoteEntry remaining = client.stat(path);
        if (remaining == null) return null;
        if (!sameStagingRoot(remaining, created)) throw temporaryKept(path, null);
        if (!client.supportsEmptyDirectoryDelete()) return path;
        try {
            client.deleteEmptyDir(path);
        } catch (IOException error) {
            throw temporaryKept(path, error);
        }
        return null;
    }

    private static boolean sameStagingRoot(RemoteEntry current, RemoteEntry created) {
        if (current == null || created == null) return false;
        if (!created.dir) return sameEntry(current, created);
        return current.dir && !current.link && current.identity.equals(created.identity);
    }

    private static void removeTemporary(RemoteClient client, String path, RemoteEntry created) throws IOException {
        RemoteEntry current = client.stat(path);
        if (current == null) return;
        if (!sameStagingRoot(current, created) || current.dir && !client.supportsEmptyDirectoryDelete()) {
            throw temporaryKept(path, null);
        }
        if (current.dir) client.delete(current);
        else client.deleteFile(current);
    }

    private static IOException temporaryKept(String path, Throwable error) {
        return new IOException("임시 항목을 안전하게 정리할 수 없어요. 경로를 확인하세요: " + path, error);
    }

    public interface Stage {
        void write(String path) throws IOException;
    }

    private interface Preparation {
        void write(String path, Consumer<RemoteEntry> created) throws IOException;
    }

    private static void publish(RemoteClient dst, String target, RemoteEntry source, RemoteEntry replace,
                                Progress progress, Preparation stage, Stage beforePublish,
                                Runnable published) throws IOException {
        String dir = Paths.parent(target);
        String staged = source != null ? source.path : temporaryPath(dst, dir);
        RemoteEntry[] created = {null};
        String backup = null;
        RemoteEntry backedUp = null;
        boolean stagingAttempted = false;
        boolean backupAcknowledged = false;
        boolean publicationAttempted = false;
        try {
            if (progress != null && !progress.update(0)) throw new Cancelled();
            if (!sameEntry(dst.stat(target), replace)) throw targetChanged();
            if (source == null) {
                stagingAttempted = true;
                stage.write(staged, entry -> created[0] = entry);
            }
            RemoteEntry ready = dst.stat(staged);
            if (source != null ? !sameEntry(ready, source) : !sameStagingRoot(ready, created[0])) {
                throw targetChanged();
            }
            if (progress != null && !progress.update(0)) throw new Cancelled();
            if (!sameEntry(dst.stat(target), replace)) throw targetChanged();
            if (replace != null) {
                String path = temporaryPath(dst, dir);
                if (progress != null && !progress.update(0)) throw new Cancelled();
                if (!sameEntry(dst.stat(target), replace)) throw targetChanged();
                backup = path;
                dst.renameToAbsent(target, backup, replace);
                backupAcknowledged = true;
                backedUp = dst.stat(backup);
                if (!sameAfterRename(backedUp, replace)) throw targetChanged();
            }
            if (progress != null && !progress.update(0)) throw new Cancelled();
            beforePublish.write(staged);
            publicationAttempted = true;
            dst.renameToAbsent(staged, target, ready);
        } catch (IOException | RuntimeException error) {
            IOException unresolved = null;
            if (backup != null) {
                try {
                    RemoteEntry saved = dst.stat(backup);
                    RemoteEntry current = dst.stat(target);
                    if (saved == null && !backupAcknowledged && sameEntry(current, replace)) {
                        // The backup rename did not take effect.
                    } else if (saved != null && current == null && sameAfterRename(saved, replace)) {
                            try {
                                dst.renameToAbsent(backup, target, saved);
                            } catch (IOException restore) {
                                if (dst.stat(backup) != null || !sameAfterRename(dst.stat(target), saved)) throw restore;
                            }
                    } else {
                        throw targetChanged();
                    }
                } catch (IOException | RuntimeException recovery) {
                    error.addSuppressed(recovery);
                    unresolved = new IOException("이전 항목의 복구 상태를 확인하세요. 대상: " + target
                            + " · 백업: " + backup, error);
                }
            } else if (publicationAttempted) {
                try {
                    if (dst.stat(staged) == null && dst.stat(target) != null) {
                        unresolved = new IOException("저장 결과를 확인할 수 없어요. 대상: " + target, error);
                    }
                } catch (IOException | RuntimeException recovery) {
                    error.addSuppressed(recovery);
                    unresolved = new IOException("저장 결과를 확인할 수 없어요. 대상: " + target + " · 임시: " + staged, error);
                }
            }
            if (stagingAttempted) {
                try {
                    removeTemporary(dst, staged, created[0]);
                } catch (IOException | RuntimeException cleanup) {
                    error.addSuppressed(cleanup);
                    if (unresolved == null) unresolved = temporaryKept(staged, error);
                }
            }
            if (unresolved != null) throw unresolved;
            throw error;
        }
        published.run();
        if (backup != null) {
            try {
                RemoteEntry old = dst.stat(backup);
                if (old != null) {
                    if (!sameEntry(old, backedUp) || old.dir && !dst.supportsEmptyDirectoryDelete()) throw targetChanged();
                    if (old.dir) dst.delete(old);
                    else dst.deleteFile(old);
                }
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
        return sameAfterRename(a, b) && a.revision.equals(b.revision);
    }

    /** A provider may update its revision as part of the rename itself. */
    public static boolean sameAfterRename(RemoteEntry a, RemoteEntry b) {
        return a != null && b != null && a.dir == b.dir && a.link == b.link && a.size == b.size && a.mtime == b.mtime
                && a.identity.equals(b.identity);
    }

    private static IOException targetChanged() {
        return new IOException("대상 항목이 변경됐어요. 새로고침한 뒤 다시 시도해 주세요");
    }
}
