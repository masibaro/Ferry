package com.ferry.sftp;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** An immutable preview binds consent to the selected sources and observed destination conflicts. */
final class DualPaneTransfer {
    private DualPaneTransfer() {}

    static final class Plan {
        final List<RemoteEntry> entries;
        final Map<String, RemoteEntry> conflicts;
        final String source, destination;
        final boolean sameServer, move;

        private Plan(List<RemoteEntry> entries, Map<String, RemoteEntry> conflicts, String source,
                     String destination, boolean sameServer, boolean move) {
            this.entries = Collections.unmodifiableList(entries);
            this.conflicts = Collections.unmodifiableMap(conflicts);
            this.source = source;
            this.destination = destination;
            this.sameServer = sameServer;
            this.move = move;
        }
    }

    interface Events {
        void starting(RemoteEntry entry, int index);
        void writing(String path);
        void published(String path);
        default void sourceStaged(String original, String temporary) throws IOException {}
        default void refreshDestination(RemoteClient client, String target, FileOperations.Check check) throws IOException {}
    }

    static final class Result {
        int transferred, skipped;
        boolean sourceRemainders;
    }

    static RemoteEntry snapshot(RemoteEntry e) {
        RemoteEntry copy = new RemoteEntry(e.name, e.path, e.dir);
        copy.link = e.link;
        copy.size = e.size;
        copy.mtime = e.mtime;
        copy.perms = e.perms;
        return copy;
    }

    static Plan inspect(RemoteClient src, RemoteClient dst, List<RemoteEntry> chosen, String source,
                        String destination, boolean sameServer, boolean move, FileOperations.Check check)
            throws IOException {
        check.run();
        if (chosen.isEmpty()) throw new IOException("전송할 항목을 선택하세요");
        source = src.canonicalDirectory(source);
        destination = dst.canonicalDirectory(destination);
        if (sameServer && move && source.equals(destination)) throw new IOException("같은 폴더로 이동할 수 없어요");
        RemoteEntry folder = dst.stat(destination);
        if (folder == null || !folder.dir || folder.link) throw new IOException("대상 폴더를 사용할 수 없어요");
        List<RemoteEntry> entries = new ArrayList<>();
        Map<String, RemoteEntry> conflicts = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (RemoteEntry e : chosen) {
            check.run();
            if (!Paths.isFileName(e.name) || !e.path.equals(Paths.child(source, e.name)) || !seen.add(e.path)) {
                throw new IOException("선택한 원본 경로가 변경됐어요. 목록을 새로고침하세요");
            }
            if (e.link) throw new IOException("링크는 두 창 전송에서 지원하지 않아요: " + e.name);
            if (!FileOperations.same(src.stat(e.path), e)) throw new IOException("원본이 변경됐어요: " + e.path);
            if (sameServer && e.dir && inside(destination, e.path)) {
                throw new IOException("폴더를 자기 자신 안으로 전송할 수 없어요");
            }
            entries.add(snapshot(e));
            RemoteEntry existing = dst.stat(Paths.child(destination, e.name));
            if (existing != null) conflicts.put(e.name, snapshot(existing));
        }
        FileOperations.sort(entries, 0);
        return new Plan(entries, conflicts, source, destination, sameServer, move);
    }

    static Result execute(RemoteClient src, RemoteClient dst, Plan plan, FileOperations.Conflict policy,
                          FileOperations.Check check, RemoteClient.Progress progress, Events events,
                          boolean verifyContent) throws IOException {
        check.run();
        if (!dst.canonicalDirectory(plan.destination).equals(plan.destination)
                || !src.canonicalDirectory(plan.source).equals(plan.source)) {
            throw new IOException("원본 또는 대상 폴더가 변경됐어요");
        }
        RemoteEntry directory = dst.stat(plan.destination);
        if (directory == null || !directory.dir || directory.link) throw new IOException("대상 폴더를 사용할 수 없어요");
        Result result = new Result();
        int index = 0;
        for (RemoteEntry entry : plan.entries) {
            check.run();
            events.starting(entry, ++index);
            if (!FileOperations.same(src.stat(entry.path), entry)) throw new IOException("원본이 변경됐어요: " + entry.path);
            if (plan.sameServer && entry.dir && inside(plan.destination, entry.path)) {
                throw new IOException("폴더를 자기 자신 안으로 전송할 수 없어요");
            }
            String target = Paths.child(plan.destination, entry.name);
            RemoteEntry current = dst.stat(target);
            if (policy == FileOperations.Conflict.SKIP && current != null) {
                result.skipped++;
                continue;
            }
            boolean merge = policy == FileOperations.Conflict.MERGE_KEEP_BOTH || policy == FileOperations.Conflict.MERGE_SKIP;
            if (plan.sameServer && policy != FileOperations.Conflict.KEEP_BOTH
                    && policy != FileOperations.Conflict.SKIP && (inside(entry.path, target) || inside(target, entry.path))) {
                throw new IOException("원본과 겹치는 대상은 교체하거나 합칠 수 없어요. 번호 붙이기를 선택하세요");
            }
            RemoteEntry approved = plan.conflicts.get(entry.name);
            if (merge) {
                if (approved != null && !FileOperations.same(current, approved)) throw new IOException("합칠 대상이 변경됐어요: " + target);
                FileOperations.merge(src, entry, dst, target, plan.move, plan.sameServer, policy, check, progress,
                        path -> events.published(fullPath(plan.destination, path)), verifyContent,
                        (source, moved, destination, publishedTarget, checkpoint) ->
                                finishMove(source, moved, destination, publishedTarget, checkpoint, events));
                if (plan.move && src.stat(entry.path) != null) result.sourceRemainders = true;
                result.transferred++;
                continue;
            }
            RemoteEntry replace = policy == FileOperations.Conflict.REPLACE ? approved : null;
            if (replace != null && !FileOperations.same(current, replace)) throw new IOException("교체할 대상이 변경됐어요: " + target);
            if (replace == null) target = FileOperations.unique(dst, plan.destination, entry.name);
            final String resolved = target;
            boolean rename = plan.move && plan.sameServer;
            List<String> files = rename ? FileOperations.collectFiles(src, entry, resolved, check) : new ArrayList<>();
            check.run();
            if (!FileOperations.same(src.stat(entry.path), entry)) throw new IOException("원본이 변경됐어요: " + entry.path);
            RemoteClient reader = rename ? src : FileOperations.checkedSource(src, entry, check);
            RemoteClient.pasteEntry(reader, entry, dst, resolved, rename, replace, progress,
                    path -> {
                        String full = fullPath(plan.destination, path);
                        events.writing(full);
                        files.add(full);
                    }, () -> {
                        for (String file : files) events.published(file);
                    }, verifyContent);
            result.transferred++;
            if (plan.move && !rename) {
                finishMove(src, entry, dst, resolved, check, events);
            }
        }
        return result;
    }

    private static void finishMove(RemoteClient source, RemoteEntry entry, RemoteClient destination, String target,
                                   FileOperations.Check check, Events events) throws IOException {
        check.run();
        if (!RemoteClient.sameEntry(source.stat(entry.path), entry)) {
            throw new IOException("복사본은 저장됐지만 원본이 변경되어 지우지 않았어요: " + entry.path);
        }
        RemoteEntry published = destination.stat(target);
        if (published == null) throw new IOException("복사본을 확인할 수 없어 원본을 유지했어요: " + target);
        String temporary = FileOperations.unique(source, Paths.parent(entry.path), "Ferry-move-" + UUID.randomUUID());
        events.sourceStaged(entry.path, temporary);
        check.run();
        try {
            source.rename(entry.path, temporary);
            check.run();
            events.refreshDestination(destination, target, check);
            // Profile aliases can refer to the same object. Never delete when staging hid the destination.
            if (!RemoteClient.sameEntry(destination.stat(target), published)) {
                throw new IOException("대상이 원본과 겹치거나 변경되어 원본 삭제를 중단했어요");
            }
            RemoteEntry staged = source.stat(temporary);
            if (staged == null || staged.dir != entry.dir || staged.link != entry.link
                    || !staged.dir && staged.size != entry.size) throw new IOException("임시 이동 원본이 변경됐어요");
            Map<String, RemoteEntry> verified = new LinkedHashMap<>();
            compareTree(source, staged, destination, target, check, verified, 0);
            check.run();
            FileOperations.delete(source, staged, check, path -> {}, removing -> {
                RemoteEntry expected = verified.get(removing.path);
                if (!RemoteClient.sameEntry(source.stat(removing.path), expected)) {
                    throw new IOException("이동 검증 뒤 원본이 변경되어 삭제를 중단했어요: " + removing.path);
                }
            });
        } catch (IOException | RuntimeException error) {
            try {
                if (source.stat(temporary) != null) {
                    if (source.exists(entry.path)) throw new IOException("원래 경로에 새 항목이 있어 복원할 수 없어요");
                    source.rename(temporary, entry.path);
                }
            } catch (IOException | RuntimeException recovery) {
                error.addSuppressed(recovery);
                throw new IOException("복사본은 저장됐어요. 원본의 임시 복구 경로를 확인하세요: " + temporary, error);
            }
            throw error;
        }
    }

    private static void compareTree(RemoteClient source, RemoteEntry entry, RemoteClient destination, String target,
                                    FileOperations.Check check, Map<String, RemoteEntry> verified, int depth) throws IOException {
        check.run();
        if (depth > 64 || verified.size() >= 100_000 || verified.put(entry.path, snapshot(entry)) != null) {
            throw new IOException("이동 원본이 너무 깊거나 반복돼요");
        }
        RemoteEntry copy = destination.stat(target);
        if (copy == null || copy.dir != entry.dir || copy.link || entry.link
                || !entry.dir && copy.size != entry.size) throw new IOException("저장본과 원본이 달라 삭제하지 않았어요: " + entry.path);
        if (entry.dir) {
            List<RemoteEntry> children = source.list(entry.path), copies = destination.list(target);
            Set<String> names = new HashSet<>();
            for (RemoteEntry child : copies) names.add(child.name);
            if (children.size() != names.size()) throw new IOException("이동 중 폴더 내용이 변경됐어요: " + entry.path);
            for (RemoteEntry child : children) {
                if (!names.remove(child.name) || !child.path.equals(Paths.child(entry.path, child.name))) {
                    throw new IOException("이동 중 폴더 내용이 변경됐어요: " + entry.path);
                }
                compareTree(source, child, destination, Paths.child(target, child.name), check, verified, depth + 1);
            }
        } else {
            try (InputStream original = source.open(entry.path, 0); InputStream saved = destination.open(target, 0)) {
                byte[] first = new byte[64 * 1024], second = new byte[first.length];
                while (true) {
                    check.run();
                    int count = original.read(first);
                    if (count < 0) {
                        if (saved.read() != -1) throw new IOException("이동 검증 크기가 달라요");
                        break;
                    }
                    int offset = 0;
                    while (offset < count) {
                        check.run();
                        int n = saved.read(second, offset, count - offset);
                        if (n < 0) throw new IOException("이동 검증 크기가 달라요");
                        offset += n;
                    }
                    for (int i = 0; i < count; i++) if (first[i] != second[i]) {
                        throw new IOException("저장본과 원본의 내용이 달라 삭제하지 않았어요: " + entry.path);
                    }
                }
            }
        }
        if (!RemoteClient.sameEntry(source.stat(entry.path), entry) || !RemoteClient.sameEntry(destination.stat(target), copy)) {
            throw new IOException("이동 검증 중 파일이나 폴더가 변경됐어요");
        }
    }

    private static boolean inside(String path, String root) {
        return path.equals(root) || path.startsWith(root.endsWith("/") ? root : root + "/");
    }

    private static String fullPath(String destination, String path) {
        return path.startsWith("/") ? path : Paths.join(destination, path);
    }
}
