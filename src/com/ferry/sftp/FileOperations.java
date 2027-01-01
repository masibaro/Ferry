package com.ferry.sftp;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.IOException;
import java.io.InputStream;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** File plans are validated before touching data; conflicting changes never become overwrite consent. */
final class FileOperations {
    private FileOperations() {}

    interface Check { void run() throws IOException; }
    enum Conflict { KEEP_BOTH, SKIP, REPLACE, MERGE_KEEP_BOTH, MERGE_SKIP }

    static int naturalCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ac = a.charAt(i), bc = b.charAt(j);
            if (digit(ac) && digit(bc)) {
                int ae = i, be = j;
                while (ae < a.length() && digit(a.charAt(ae))) ae++;
                while (be < b.length() && digit(b.charAt(be))) be++;
                int az = i, bz = j;
                while (az < ae && a.charAt(az) == '0') az++;
                while (bz < be && b.charAt(bz) == '0') bz++;
                int cmp = Integer.compare(ae - az, be - bz);
                if (cmp != 0) return cmp;
                for (int k = 0; k < ae - az; k++) {
                    cmp = Character.compare(a.charAt(az + k), b.charAt(bz + k));
                    if (cmp != 0) return cmp;
                }
                cmp = Integer.compare(ae - i, be - j);
                if (cmp != 0) return cmp;
                i = ae;
                j = be;
            } else {
                int cmp = Character.compare(Character.toLowerCase(ac), Character.toLowerCase(bc));
                if (cmp != 0) return cmp;
                i++;
                j++;
            }
        }
        int cmp = Integer.compare(a.length() - i, b.length() - j);
        return cmp != 0 ? cmp : a.compareTo(b);
    }

    private static boolean digit(char c) { return c >= '0' && c <= '9'; }

    static void sort(List<RemoteEntry> files, int mode) {
        Collections.sort(files, (a, b) -> {
            if (a.dir != b.dir) return a.dir ? -1 : 1;
            if (mode == 1 && a.mtime != b.mtime) return Long.compare(b.mtime, a.mtime);
            if (mode == 2 && !a.dir && a.size != b.size) return Long.compare(b.size, a.size);
            int cmp = naturalCompare(a.name, b.name);
            return cmp != 0 ? cmp : a.path.compareTo(b.path);
        });
    }

    static final class Search {
        final String text;
        final Set<String> extensions;
        final long min, max, after, before;

        Search(String text, String extensions, String min, String max, String after, String before)
                throws IOException {
            this.text = text.trim().toLowerCase(Locale.ROOT);
            this.extensions = new HashSet<>();
            for (String ext : extensions.toLowerCase(Locale.ROOT).split("[,;\\s]+")) {
                ext = ext.replaceFirst("^\\.", "");
                if (!ext.isEmpty()) {
                    if (!ext.matches("[a-z0-9_-]+")) throw new IOException("확장자는 jpg, png처럼 입력하세요");
                    this.extensions.add(ext);
                }
            }
            this.min = bytes(min, 0);
            this.max = bytes(max, Long.MAX_VALUE);
            this.after = date(after, 0, false);
            this.before = date(before, Long.MAX_VALUE, true);
            if (this.min > this.max || this.after > this.before) throw new IOException("최소값이 최대값보다 커요");
        }

        boolean hasOptions() {
            return !extensions.isEmpty() || min > 0 || max != Long.MAX_VALUE || after > 0 || before != Long.MAX_VALUE;
        }

        boolean matches(RemoteEntry e, String needle) {
            if (!e.name.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT))) return false;
            if (!extensions.isEmpty()) {
                int dot = e.name.lastIndexOf('.');
                if (e.dir || dot < 0 || !extensions.contains(e.name.substring(dot + 1).toLowerCase(Locale.ROOT))) return false;
            }
            if ((min > 0 || max != Long.MAX_VALUE) && (e.dir || e.size < 0)) return false;
            if (e.size < min || e.size > max) return false;
            if ((after > 0 || before != Long.MAX_VALUE) && e.mtime <= 0) return false;
            return e.mtime >= after && e.mtime <= before;
        }

        private static long bytes(String value, long empty) throws IOException {
            String v = value.trim().toUpperCase(Locale.ROOT);
            if (v.isEmpty()) return empty;
            try {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("([0-9]+(?:\\.[0-9]+)?)\\s*(B|KB|MB|GB|KIB|MIB|GIB)?").matcher(v);
                if (!m.matches()) throw new NumberFormatException();
                String unit = m.group(2);
                long factor = unit == null || unit.equals("B") ? 1 : unit.startsWith("K") ? 1024
                        : unit.startsWith("M") ? 1024L * 1024 : 1024L * 1024 * 1024;
                return new java.math.BigDecimal(m.group(1)).multiply(java.math.BigDecimal.valueOf(factor)).longValueExact();
            } catch (NumberFormatException | ArithmeticException bad) {
                throw new IOException("크기는 1024, 10 MB처럼 입력하세요 (음수·소수 바이트 제외)");
            }
        }

        private static long date(String value, long empty, boolean endOfDay) throws IOException {
            String v = value.trim();
            if (v.isEmpty()) return empty;
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            format.setLenient(false);
            ParsePosition position = new ParsePosition(0);
            Date parsed = format.parse(v, position);
            if (!v.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || parsed == null || position.getIndex() != v.length()) {
                throw new IOException("날짜는 YYYY-MM-DD 형식으로 입력하세요");
            }
            java.util.Calendar day = java.util.Calendar.getInstance();
            day.setTime(parsed);
            if (endOfDay) {
                day.add(java.util.Calendar.DAY_OF_MONTH, 1);
                return day.getTimeInMillis() - 1;
            }
            return parsed.getTime();
        }
    }

    static final class Rename {
        final RemoteEntry source;
        final String target;
        Rename(RemoteEntry source, String target) { this.source = source; this.target = target; }
    }

    static List<Rename> renamePlan(List<RemoteEntry> entries, String find, String replace,
                                   String prefix, String suffix, long start, int digits) throws IOException {
        if (start < 0 || digits < 0 || digits > 12) throw new IOException("시작 번호와 자릿수를 확인하세요");
        List<Rename> plan = new ArrayList<>();
        Set<String> targets = new HashSet<>();
        Set<String> sources = new HashSet<>();
        for (RemoteEntry e : entries) sources.add(e.path);
        long number = start;
        for (RemoteEntry entry : entries) {
            int dot = entry.dir ? -1 : entry.name.lastIndexOf('.');
            String base = dot > 0 ? entry.name.substring(0, dot) : entry.name;
            String ext = dot > 0 ? entry.name.substring(dot) : "";
            if (!find.isEmpty()) base = base.replace(find, replace);
            String sequence = digits == 0 ? "" : String.format(Locale.ROOT, "%0" + digits + "d", number);
            String targetName = prefix + base + suffix + sequence + ext;
            if (!Paths.isFileName(targetName) || targetName.indexOf('\\') >= 0 || targetName.length() > 240) {
                throw new IOException("사용할 수 없는 이름: " + targetName);
            }
            String target = Paths.child(Paths.parent(entry.path), targetName);
            if (!targets.add(target)) throw new IOException("새 이름이 중복돼요: " + targetName);
            if (!target.equals(entry.path) && sources.contains(target)) {
                throw new IOException("다른 선택 항목의 원래 이름과 겹쳐요: " + targetName);
            }
            for (RemoteEntry parent : entries) {
                if (!parent.path.equals(entry.path) && entry.path.startsWith(parent.path + "/")) {
                    throw new IOException("폴더와 그 안의 항목은 함께 이름을 바꿀 수 없어요");
                }
            }
            plan.add(new Rename(entry, target));
            if (number == Long.MAX_VALUE && plan.size() < entries.size()) throw new IOException("번호가 너무 커요");
            number++;
        }
        return plan;
    }

    static boolean same(RemoteEntry a, RemoteEntry b) {
        return a != null && b != null && RemoteClient.sameEntry(a, b);
    }

    static void validateRenames(RemoteClient client, List<Rename> plan, Check check) throws IOException {
        for (Rename item : plan) {
            check.run();
            if (!same(client.stat(item.source.path), item.source)) throw new IOException("원본이 변경됐어요: " + item.source.path);
            if (!item.target.equals(item.source.path) && client.exists(item.target)) {
                throw new IOException("새 이름이 이미 있어요: " + item.target);
            }
        }
    }

    static long knownCopySize(List<RemoteEntry> entries, Predicate<RemoteEntry> skip, Check check)
            throws IOException {
        long total = 0;
        for (RemoteEntry entry : entries) {
            check.run();
            if (skip.test(entry)) continue;
            if (entry.dir || entry.link || entry.size < 0) return -1;
            if (Long.MAX_VALUE - total < entry.size) throw new IOException("전송 크기의 합이 너무 커요");
            total += entry.size;
        }
        return total;
    }

    static long size(RemoteClient client, RemoteEntry e, Check check) throws IOException {
        return size(client, e, check, new HashSet<>(), 0);
    }

    private static long size(RemoteClient client, RemoteEntry e, Check check, Set<String> seen, int depth)
            throws IOException {
        check.run();
        if (!e.dir || e.link) return Math.max(0, e.size);
        if (depth > 64 || !seen.add(e.path) || seen.size() > 100_000) throw new IOException("폴더가 너무 깊거나 반복돼요");
        long total = 0;
        for (RemoteEntry child : client.list(e.path)) {
            long next = size(client, child, check, seen, depth + 1);
            if (Long.MAX_VALUE - total < next) throw new IOException("파일 크기의 합이 너무 커요");
            total += next;
        }
        return total;
    }

    static void delete(RemoteClient client, RemoteEntry entry, Check check, Consumer<String> deleted) throws IOException {
        check.run();
        if (entry.dir && !entry.link && !client.supportsEmptyDirectoryDelete()) {
            // Only the explicitly requested permanent delete may use a provider's recursive operation.
            client.delete(entry);
            deleted.accept(entry.path);
        } else {
            delete(client, entry, check, deleted, new HashSet<>(), 0);
        }
    }

    private static void delete(RemoteClient client, RemoteEntry e, Check check, Consumer<String> deleted,
                               Set<String> seen, int depth) throws IOException {
        check.run();
        if (e.dir && !e.link) {
            if (depth > 64 || !seen.add(e.path) || seen.size() > 100_000) throw new IOException("폴더가 너무 깊거나 반복돼요");
            for (RemoteEntry child : client.list(e.path)) delete(client, child, check, deleted, seen, depth + 1);
            check.run();
            RemoteEntry current = client.stat(e.path);
            if (current == null || !current.dir || current.link) throw new IOException("삭제할 폴더가 변경됐어요: " + e.path);
            client.deleteEmptyDir(e.path);
        } else {
            client.deleteFile(e);
            deleted.accept(e.path);
        }
    }

    static String unique(RemoteClient client, String dir, String name) throws IOException {
        String target = Paths.child(dir, name);
        if (!client.exists(target)) return target;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            target = Paths.child(dir, base + " (" + i + ")" + ext);
            if (!client.exists(target)) return target;
        }
        throw new IOException("사용 가능한 이름을 찾을 수 없어요");
    }

    static final class UploadTarget {
        final String requested, directory, identity;
        private final RemoteClient reviewedClient;

        private UploadTarget(String requested, String directory, String identity, RemoteClient reviewedClient) {
            this.requested = requested;
            this.directory = directory;
            this.identity = identity;
            this.reviewedClient = reviewedClient;
        }

        static UploadTarget inspect(RemoteClient client, String requested) throws IOException {
            String directory = client.canonicalDirectory(requested);
            RemoteEntry entry = client.stat(directory);
            if (entry == null || !entry.dir || entry.link) throw changed();
            return new UploadTarget(requested, directory, entry.identity, client);
        }

        void check(RemoteClient client) throws IOException {
            if (client != reviewedClient) throw changed();
            UploadTarget now = inspect(client, requested);
            if (!directory.equals(now.directory) || !identity.equals(now.identity)) throw changed();
        }

        private static IOException changed() {
            return new IOException("업로드 대상 폴더가 변경됐어요. 다시 선택해 주세요");
        }
    }

    /** A merge keeps existing directories and never replaces a conflicting leaf. */
    static void merge(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target, boolean cut,
                      boolean sameServer, Conflict policy, Check check, RemoteClient.Progress progress,
                      Consumer<String> published) throws IOException {
        merge(src, entry, dst, target, cut, sameServer, policy, check, progress, published, false);
    }

    static void merge(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target, boolean cut,
                      boolean sameServer, Conflict policy, Check check, RemoteClient.Progress progress,
                      Consumer<String> published, boolean verifyContent) throws IOException {
        merge(src, entry, dst, target, cut, sameServer, policy, check, progress, published, verifyContent, (original, temporary) -> {});
    }

    static void merge(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target, boolean cut,
                      boolean sameServer, Conflict policy, Check check, RemoteClient.Progress progress,
                      Consumer<String> published, boolean verifyContent, VerifiedMove.Journal journal) throws IOException {
        merge(src, entry, dst, target, cut, sameServer, policy, check, progress, published, new HashSet<>(), 0,
                verifyContent, journal);
    }

    private static void merge(RemoteClient src, RemoteEntry entry, RemoteClient dst, String target, boolean cut,
                              boolean sameServer, Conflict policy, Check check, RemoteClient.Progress progress,
                              Consumer<String> published, Set<String> seen, int depth, boolean verifyContent,
                              VerifiedMove.Journal journal) throws IOException {
        check.run();
        if (depth > 64 || !seen.add(entry.path) || seen.size() > 100_000) throw new IOException("폴더가 너무 깊거나 반복돼요");
        RemoteEntry current = src.stat(entry.path);
        if (!same(current, entry)) throw new IOException("원본이 변경됐어요: " + entry.path);
        RemoteEntry existing = dst.stat(target);
        if (entry.dir && !entry.link && existing != null && existing.dir && !existing.link) {
            for (RemoteEntry child : src.list(entry.path)) {
                merge(src, child, dst, Paths.child(target, child.name), cut, sameServer, policy,
                        check, progress, published, seen, depth + 1, verifyContent, journal);
            }
            if (cut) VerifiedMove.removeMergedDirectory(src, entry, dst, target, sameServer, check, journal);
            return;
        }
        if (existing != null && policy == Conflict.MERGE_SKIP) return;
        String resolved = existing == null ? target : unique(dst, Paths.parent(target), Paths.name(target));
        List<String> files = new ArrayList<>();
        if (cut && sameServer) collect(src, entry, resolved, check, files, depth);
        Consumer<String> writing = path -> files.add(path.startsWith("/") ? path : Paths.join(Paths.parent(resolved), path));
        Runnable committed = () -> files.forEach(published);
        if (cut && !sameServer) {
            VerifiedMove.copyAndRemove(src, entry, dst, resolved, target, null, check, progress, writing, committed, journal);
        } else {
            RemoteClient reader = cut ? src : checkedSource(src, entry, check);
            RemoteClient.pasteEntry(reader, entry, dst, resolved, cut, null, progress, writing, committed, verifyContent);
        }
    }

    static List<String> collectFiles(RemoteClient client, RemoteEntry entry, String target, Check check) throws IOException {
        List<String> files = new ArrayList<>();
        collect(client, entry, target, check, files, 0);
        return files;
    }

    static RemoteClient checkedSource(RemoteClient client, RemoteEntry entry, Check check) {
        return checkedSource(client, entry, check, false);
    }

    static RemoteClient checkedSource(RemoteClient client, RemoteEntry entry, Check check, boolean rejectLinks) {
        if (!entry.dir || entry.link) return client;
        return new RemoteClient() {
            private final Set<String> seen = new HashSet<>();
            private int children;
            @Override public void connect() throws IOException { client.connect(); }
            @Override public boolean isConnected() { return client.isConnected(); }
            @Override public String home() throws IOException { return client.home(); }
            @Override public String canonicalDirectory(String path) throws IOException { return client.canonicalDirectory(path); }
            @Override public RemoteEntry stat(String path) throws IOException {
                check.run();
                return client.stat(path);
            }
            @Override public InputStream open(String path, long offset) throws IOException {
                check.run();
                return client.open(path, offset);
            }
            @Override public List<RemoteEntry> list(String path) throws IOException {
                check.run();
                if (!(path.equals(entry.path) || path.startsWith(entry.path + "/"))
                        || path.substring(entry.path.length()).split("/").length > 64 || !seen.add(path)) {
                    throw new IOException("원본 폴더가 너무 깊거나 반복돼요");
                }
                List<RemoteEntry> listed = client.list(path);
                for (RemoteEntry child : listed) {
                    check.run();
                    if (++children > 100_000 || rejectLinks && child.link || !Paths.isFileName(child.name)
                            || !child.path.equals(Paths.child(path, child.name))) {
                        throw new IOException("원본에 안전하지 않은 경로 또는 너무 많은 항목이 있어요");
                    }
                    if (temporaryName(child.name)) {
                        throw new IOException("원본 안에 전송 임시 폴더가 있어요. 서버 별칭으로 대상이 원본과 겹치지 않는지 확인하세요: " + child.path);
                    }
                }
                return listed;
            }
            private IOException readOnly() { return new IOException("읽기 전용 전송 원본이에요"); }
            @Override public void mkdir(String path) throws IOException { throw readOnly(); }
            @Override public void rename(String from, String to) throws IOException { throw readOnly(); }
            @Override public void deleteFile(String path) throws IOException { throw readOnly(); }
            @Override public void deleteEmptyDir(String path) throws IOException { throw readOnly(); }
            @Override public void upload(InputStream input, String path, Progress progress) throws IOException { throw readOnly(); }
            // The transfer owns and closes the underlying connection.
            @Override public void close() {}
        };
    }

    private static boolean temporaryName(String name) {
        if (!name.startsWith("Ferry-transfer-")) return false;
        String id = name.substring("Ferry-transfer-".length());
        try { return UUID.fromString(id).toString().equalsIgnoreCase(id); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static void collect(RemoteClient client, RemoteEntry entry, String target, Check check,
                                List<String> paths, int depth) throws IOException {
        check.run();
        if (depth > 64 || paths.size() > 100_000) throw new IOException("폴더가 너무 깊거나 항목이 많아요");
        if (entry.dir && !entry.link) {
            for (RemoteEntry child : client.list(entry.path)) collect(client, child, Paths.child(target, child.name), check, paths, depth + 1);
        } else {
            paths.add(target);
        }
    }
}
