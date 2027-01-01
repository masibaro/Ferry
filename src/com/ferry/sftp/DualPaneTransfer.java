package com.ferry.sftp;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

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
        copy.identity = e.identity;
        copy.revision = e.revision;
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
                        events::sourceStaged);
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
            Consumer<String> writing = path -> {
                String full = fullPath(plan.destination, path);
                events.writing(full);
                files.add(full);
            };
            Runnable published = () -> files.forEach(events::published);
            if (plan.move && !rename) {
                VerifiedMove.copyAndRemove(src, entry, dst, resolved, Paths.child(plan.destination, entry.name), replace,
                        check, progress, writing, published, events::sourceStaged);
                if (src.stat(entry.path) != null) result.sourceRemainders = true;
            } else {
                RemoteClient reader = rename ? src : FileOperations.checkedSource(src, entry, check);
                RemoteClient.pasteEntry(reader, entry, dst, resolved, rename, replace, progress, writing, published, verifyContent);
            }
            result.transferred++;
        }
        return result;
    }

    private static boolean inside(String path, String root) {
        return path.equals(root) || path.startsWith(root.endsWith("/") ? root : root + "/");
    }

    private static String fullPath(String destination, String path) {
        return path.startsWith("/") ? path : Paths.join(destination, path);
    }
}
