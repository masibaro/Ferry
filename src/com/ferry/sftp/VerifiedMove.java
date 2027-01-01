package com.ferry.sftp;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** A cross-client cut must establish that the published copy survives staging the original. */
final class VerifiedMove {
    interface Journal {
        void staged(String original, String temporary) throws IOException;
    }

    private VerifiedMove() {}

    static void copyAndRemove(RemoteClient source, RemoteEntry entry, RemoteClient destination,
                              String target, String originalTarget, RemoteEntry replace, FileOperations.Check check,
                              RemoteClient.Progress progress, Consumer<String> writing, Runnable published,
                              Journal journal) throws IOException {
        check.run();
        if (entry.link || !RemoteClient.sameEntry(source.stat(entry.path), entry)) throw changed(entry.path);
        RemoteEntry conflict = target.equals(originalTarget) ? null : destination.stat(originalTarget);
        Staged saved = new Staged(source, entry.path);
        try {
            RemoteClient.pasteEntry(FileOperations.checkedSource(source, entry, check, true), entry, destination,
                    target, false, replace, progress, writing, published, false, stagedCopy -> {
                        // The target backup, if any, must not have hidden the original through another profile.
                        saved.rename(entry, journal);
                        if (conflict != null && !RemoteClient.sameEntry(destination.stat(originalTarget), conflict)) {
                            throw changed(originalTarget);
                        }
                    });
            List<Verified> verified = new ArrayList<>();
            RemoteEntry staged = source.stat(saved.temporary);
            if (!RemoteClient.sameAfterRename(staged, entry)) throw changed(entry.path);
            verifyTree(source, staged, destination, target, check, verified, new HashSet<>(), 0);
            for (Verified item : verified) {
                check.run();
                RemoteEntry original = item.source;
                if (original.dir) {
                    if (!source.supportsEmptyDirectoryDelete()) continue;
                    if (!sameDirectory(source.stat(original.path), original)) throw changed(original.path);
                    source.deleteEmptyDir(original.path);
                } else {
                    verifyFile(source, original, destination, item.copy, check);
                    source.deleteFile(original);
                }
            }
            if (staged.dir && !source.supportsEmptyDirectoryDelete()) saved.restore();
        } catch (IOException | RuntimeException error) {
            saved.restoreAfter(error);
            throw error;
        }
    }

    static void removeMergedDirectory(RemoteClient source, RemoteEntry original, RemoteClient destination,
                                      String target, boolean sameServer, FileOperations.Check check, Journal journal)
            throws IOException {
        if (!source.supportsEmptyDirectoryDelete()) return;
        check.run();
        RemoteEntry current = source.stat(original.path);
        if (!sameDirectory(current, original)) throw changed(original.path);
        if (!source.list(original.path).isEmpty()) return;
        if (sameServer) {
            check.run();
            source.deleteEmptyDir(original.path);
            return;
        }
        RemoteEntry copy = destination.stat(target);
        if (copy == null || !copy.dir || copy.link) throw changed(target);
        Staged saved = new Staged(source, original.path);
        try {
            saved.rename(current, journal);
            check.run();
            if (!RemoteClient.sameEntry(destination.stat(target), copy)) throw changed(target);
            if (!sameDirectory(source.stat(saved.temporary), current)) throw changed(saved.temporary);
            source.deleteEmptyDir(saved.temporary);
        } catch (IOException | RuntimeException error) {
            saved.restoreAfter(error);
            throw error;
        }
    }

    private static final class Staged {
        final RemoteClient client;
        final String original, temporary;
        private RemoteEntry expected;

        Staged(RemoteClient client, String original) throws IOException {
            this.client = client;
            this.original = original;
            temporary = FileOperations.unique(client, Paths.parent(original), "Ferry-move-" + UUID.randomUUID());
        }

        void rename(RemoteEntry expected, Journal journal) throws IOException {
            if (!RemoteClient.sameEntry(client.stat(original), expected)) throw changed(original);
            journal.staged(original, temporary);
            this.expected = expected;
            client.renameToAbsent(original, temporary, expected);
        }

        void restore() throws IOException {
            if (expected == null) return;
            RemoteEntry saved = client.stat(temporary);
            RemoteEntry current = client.stat(original);
            if (saved == null && isOriginal(current)) return;
            if (current != null || !isOriginal(saved)) throw changed(temporary);
            try {
                client.renameToAbsent(temporary, original, saved);
            } catch (IOException error) {
                if (client.stat(temporary) != null || !isOriginal(client.stat(original))) throw error;
            }
        }

        private boolean isOriginal(RemoteEntry entry) {
            if (expected.identity.isEmpty()) return RemoteClient.sameAfterRename(entry, expected);
            return entry != null && entry.dir == expected.dir && !entry.link && entry.identity.equals(expected.identity);
        }

        void restoreAfter(Exception error) throws IOException {
            try {
                restore();
            } catch (IOException | RuntimeException recovery) {
                error.addSuppressed(recovery);
                throw new IOException("원본 위치를 복구할 수 없어요. 임시 원본 경로를 확인하세요: " + temporary, error);
            }
        }
    }

    private static final class Verified {
        final RemoteEntry source, copy;
        Verified(RemoteEntry source, RemoteEntry copy) { this.source = source; this.copy = copy; }
    }

    private static void verifyTree(RemoteClient source, RemoteEntry entry, RemoteClient destination, String target,
                                   FileOperations.Check check, List<Verified> verified, Set<String> seen, int depth)
            throws IOException {
        check.run();
        if (depth > 64 || seen.size() >= 100_000 || !seen.add(entry.path)) throw changed(entry.path);
        RemoteEntry copy = destination.stat(target);
        if (copy == null || copy.dir != entry.dir || copy.link || entry.link
                || !entry.dir && copy.size != entry.size) throw changed(entry.path);
        if (entry.dir) {
            Map<String, RemoteEntry> children = new HashMap<>();
            for (RemoteEntry child : destination.list(target)) {
                check.run();
                if (children.size() >= 100_000 || children.put(child.name, child) != null) throw changed(target);
            }
            for (RemoteEntry child : source.list(entry.path)) {
                check.run();
                if (children.remove(child.name) == null || !child.path.equals(Paths.child(entry.path, child.name))) {
                    throw changed(entry.path);
                }
                verifyTree(source, child, destination, Paths.child(target, child.name), check, verified, seen, depth + 1);
            }
            if (!children.isEmpty() || !RemoteClient.sameEntry(source.stat(entry.path), entry)
                    || !RemoteClient.sameEntry(destination.stat(target), copy)) throw changed(entry.path);
        } else {
            verifyFile(source, entry, destination, copy, check);
        }
        // Postorder, so no unverified entry is ever discovered by the removal walk.
        verified.add(new Verified(entry, copy));
    }

    private static void verifyFile(RemoteClient source, RemoteEntry entry, RemoteClient destination, RemoteEntry copy,
                                   FileOperations.Check check) throws IOException {
        check.run();
        if (!RemoteClient.sameEntry(source.stat(entry.path), entry)
                || !RemoteClient.sameEntry(destination.stat(copy.path), copy)) throw changed(entry.path);
        try (InputStream original = source.open(entry.path, 0); InputStream saved = destination.open(copy.path, 0)) {
            byte[] first = new byte[64 * 1024], second = new byte[first.length];
            long bytes = 0;
            for (int count; (count = original.read(first)) != -1;) {
                check.run();
                if (count > entry.size - bytes && entry.size >= 0) throw changed(entry.path);
                for (int offset = 0; offset < count;) {
                    check.run();
                    int n = saved.read(second, offset, count - offset);
                    if (n < 0) throw changed(entry.path);
                    offset += n;
                }
                for (int i = 0; i < count; i++) if (first[i] != second[i]) throw changed(entry.path);
                bytes += count;
            }
            if ((entry.size >= 0 && bytes != entry.size) || saved.read() != -1) throw changed(entry.path);
        }
        if (!RemoteClient.sameEntry(source.stat(entry.path), entry)
                || !RemoteClient.sameEntry(destination.stat(copy.path), copy)) throw changed(entry.path);
    }

    private static boolean sameDirectory(RemoteEntry current, RemoteEntry expected) {
        return current != null && current.dir && !current.link && current.identity.equals(expected.identity);
    }

    private static IOException changed(String path) {
        return new IOException("원본과 저장 위치가 겹치거나 내용이 변경됐어요. 원본 삭제를 중단했어요: " + path);
    }
}
