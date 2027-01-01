package com.ferry.sftp;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;
import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class ArchiveFiles {
    static final long BYTE_LIMIT = 20L << 30;
    private static final int ENTRY_LIMIT = 100_000;
    private static final int MEMORY_LIMIT_KIB = 64 * 1024;
    private static final String[] SUFFIXES = {
            ".tar.gz", ".tar.bz2", ".tar.xz", ".tgz", ".tbz2", ".tbz", ".txz",
            ".zip", ".cbz", ".7z", ".tar", ".gz", ".bz2", ".xz"
    };

    private ArchiveFiles() {}

    interface Sink {
        void accept(List<String> path, boolean directory, InputStream data) throws IOException;
    }

    static String suffix(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String suffix : SUFFIXES) if (lower.endsWith(suffix)) return suffix;
        return "";
    }

    static String folderName(String name) {
        String base = name.substring(0, name.length() - suffix(name).length());
        return Paths.isFileName(base) && base.indexOf('\\') < 0 ? base : "압축 풀기";
    }

    static void writeZip(File file, RemoteClient client, List<RemoteEntry> entries,
                         RemoteClient.Progress progress, Consumer<String> current) throws IOException {
        Budget budget = new Budget(BYTE_LIMIT, progress);
        Set<String> names = new HashSet<>();
        byte[] buffer = new byte[64 * 1024];
        try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(file)))) {
            for (RemoteEntry selected : entries) {
                if (!progress.update(0)) throw new RemoteClient.Cancelled();
                RemoteEntry entry = client.stat(selected.path);
                if (entry == null || !RemoteClient.sameEntry(entry, selected)) {
                    throw new IOException("압축할 원본이 변경됐어요: " + selected.name);
                }
                writeZipEntry(zip, client, entry, entry.name, 1, names, budget, current, buffer);
            }
        }
    }

    private static void writeZipEntry(ZipOutputStream zip, RemoteClient client, RemoteEntry entry, String path,
                                      int depth, Set<String> names, Budget budget, Consumer<String> current,
                                      byte[] buffer) throws IOException {
        if (!budget.check.update(0)) throw new RemoteClient.Cancelled();
        if (entry.link) throw new IOException("링크는 압축할 수 없어요: " + path);
        if (++budget.entries > ENTRY_LIMIT || (!entry.dir && entry.size > budget.remaining)) throw tooLarge();
        if (!Paths.isFileName(entry.name) || entry.name.indexOf('\\') >= 0 || depth > 64 || path.length() > 4096
                || (depth == 1 && path.length() >= 2 && path.charAt(1) == ':')) throw unsafe();
        if (!names.add(path)) throw new IOException("압축 파일에 같은 경로가 있어요: " + path);
        current.accept(path);
        zip.putNextEntry(new ZipEntry(entry.dir ? path + "/" : path));
        if (entry.dir) {
            zip.closeEntry();
            for (RemoteEntry child : client.list(entry.path)) {
                writeZipEntry(zip, client, child, path + "/" + child.name, depth + 1, names, budget, current, buffer);
            }
        } else {
            long received = 0;
            try (InputStream input = budget.wrap(client.open(entry.path, 0))) {
                for (int n; (n = input.read(buffer)) != -1;) {
                    received += n;
                    if (entry.size >= 0 && received > entry.size) throw changed(path);
                    zip.write(buffer, 0, n);
                    if (!budget.check.update(n)) throw new RemoteClient.Cancelled();
                }
            }
            if ((entry.size >= 0 && received != entry.size) || !RemoteClient.sameEntry(client.stat(entry.path), entry)) {
                throw changed(path);
            }
            zip.closeEntry();
        }
    }

    private static IOException changed(String path) {
        return new IOException("압축 중 원본 파일의 크기 또는 정보가 달라졌어요: " + path);
    }

    static void read(File file, String name, RemoteClient.Progress check, Sink sink) throws IOException {
        Budget budget = new Budget(BYTE_LIMIT, check);
        String type = suffix(name);
        switch (type) {
            case ".zip": case ".cbz":
                try (ZipFile zip = openZip(file)) {
                    for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                        ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory()) emit(budget, sink, entry.getName(), true, 0, null);
                        else try (CheckedInputStream data = new CheckedInputStream(zip.getInputStream(entry), new CRC32())) {
                            long before = budget.remaining;
                            emit(budget, sink, entry.getName(), false, entry.getSize(), data);
                            if (entry.getSize() != before - budget.remaining || entry.getCrc() != data.getChecksum().getValue()) {
                                throw new IOException("ZIP 파일의 내용이 손상됐어요");
                            }
                        }
                    }
                }
                break;
            case ".7z":
                try (SevenZFile archive = SevenZFile.builder().setFile(file).setMaxMemoryLimitKiB(MEMORY_LIMIT_KIB).get()) {
                    InputStream data = new InputStream() {
                        @Override public int read() throws IOException { return archive.read(); }
                        @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                            return archive.read(bytes, offset, count);
                        }
                    };
                    for (SevenZArchiveEntry entry; (entry = archive.getNextEntry()) != null;) {
                        if (entry.isAntiItem()) throw unsupportedEntry();
                        int mode = (entry.getWindowsAttributes() >>> 16) & 0170000;
                        if (mode != 0 && mode != (entry.isDirectory() ? 0040000 : 0100000)) throw unsupportedEntry();
                        if (entry.isDirectory()) emit(budget, sink, entry.getName(), true, 0, null);
                        else emit(budget, sink, entry.getName(), false, entry.getSize(), data);
                    }
                }
                break;
            case ".tar": case ".tar.gz": case ".tar.bz2": case ".tar.xz":
            case ".tgz": case ".tbz": case ".tbz2": case ".txz":
                Budget tarReads = new Budget(0, check);
                try (InputStream raw = new BufferedInputStream(new FileInputStream(file));
                     InputStream decoded = decompress(raw, type);
                     TarArchiveInputStream tar = new TarArchiveInputStream(tarReads.wrap(decoded))) {
                    while (true) {
                        // Bound metadata (including chained PAX and GNU headers) independently of file data.
                        tarReads.remaining = 64L << 10;
                        TarArchiveEntry entry = tar.getNextEntry();
                        if (entry == null) break;
                        if (entry.isSparse() || entry.isLink() || entry.isSymbolicLink() || entry.isFIFO()
                                || entry.isBlockDevice() || entry.isCharacterDevice()
                                || !(entry.isDirectory() || entry.isFile())
                                || (entry.isDirectory() && entry.getSize() != 0)) throw unsupportedEntry();
                        tarReads.remaining = budget.remaining;
                        emit(budget, sink, entry.getName(), entry.isDirectory(), entry.getSize(), tar);
                    }
                    // Let the compressor verify its trailer even when TAR has already ended.
                    byte[] end = new byte[8192];
                    InputStream tail = new Budget(1L << 20, check).wrap(decoded);
                    while (tail.read(end) != -1) { }
                }
                break;
            case ".gz": case ".bz2": case ".xz":
                try (InputStream raw = new BufferedInputStream(new FileInputStream(file));
                     InputStream decoded = decompress(raw, type)) {
                    emit(budget, sink, folderName(name), false, -1, decoded);
                }
                break;
            default:
                throw new IOException("지원하지 않는 압축 형식이에요");
        }
    }

    private static InputStream decompress(InputStream raw, String type) throws IOException {
        if (type.endsWith(".gz") || type.equals(".tgz")) return new GZIPInputStream(raw);
        if (type.endsWith(".bz2") || type.equals(".tbz2") || type.equals(".tbz")) {
            return new BZip2CompressorInputStream(raw, true);
        }
        if (type.endsWith(".xz") || type.equals(".txz")) return new XZInputStream(raw, MEMORY_LIMIT_KIB);
        return raw;
    }

    private static ZipFile openZip(File file) throws IOException {
        try {
            return new ZipFile(file, StandardCharsets.UTF_8);
        } catch (ZipException | IllegalArgumentException utf8) {
            return new ZipFile(file, Charset.forName("EUC-KR"));
        }
    }

    private static IOException unsupportedEntry() {
        return new IOException("압축 파일의 링크 또는 특수 항목은 풀 수 없어요");
    }

    private static void emit(Budget budget, Sink sink, String name, boolean directory, long size, InputStream data)
            throws IOException {
        if (!budget.check.update(0)) throw new RemoteClient.Cancelled();
        if (++budget.entries > ENTRY_LIMIT || size > budget.remaining) throw tooLarge();
        String normalized = name == null ? "" : name.replace('\\', '/');
        if (normalized.length() > 4096 || normalized.startsWith("/")
                || (normalized.length() >= 2 && normalized.charAt(1) == ':')) throw unsafe();
        List<String> path = new ArrayList<>();
        for (String part : normalized.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (!Paths.isFileName(part) || path.size() == 64) throw unsafe();
            path.add(part);
        }
        if (path.isEmpty()) {
            if (directory && !normalized.isEmpty()) return;
            throw unsafe();
        }
        sink.accept(path, directory, directory ? null : budget.wrap(data));
    }

    private static IOException unsafe() {
        return new IOException("압축 파일에 안전하지 않은 경로가 있어요");
    }

    private static IOException tooLarge() {
        return new IOException("압축 파일이 너무 커요");
    }

    private static final class Budget {
        final RemoteClient.Progress check;
        long remaining;
        int entries;

        Budget(long remaining, RemoteClient.Progress check) {
            this.remaining = remaining;
            this.check = check;
        }

        InputStream wrap(InputStream input) {
            return new FilterInputStream(input) {
                @Override public int read(byte[] bytes, int offset, int count) throws IOException {
                    if (!check.update(0)) throw new RemoteClient.Cancelled();
                    int n = in.read(bytes, offset, (int) Math.min(count, remaining + 1));
                    if (n > remaining) throw tooLarge();
                    if (n > 0) remaining -= n;
                    return n;
                }

                @Override public int read() throws IOException {
                    if (!check.update(0)) throw new RemoteClient.Cancelled();
                    int b = in.read();
                    if (b != -1 && remaining-- == 0) throw tooLarge();
                    return b;
                }

                @Override public long skip(long n) throws IOException {
                    if (n <= 0) return 0;
                    byte[] bytes = new byte[(int) Math.min(8192, n)];
                    int count = read(bytes, 0, bytes.length);
                    return Math.max(count, 0);
                }
            };
        }
    }
}
