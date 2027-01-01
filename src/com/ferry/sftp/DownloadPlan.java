package com.ferry.sftp;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.function.LongConsumer;

/** A private partial and its immutable source identity survive process death, not just a retry lambda. */
final class DownloadPlan {
    private static final long RETAIN_MILLIS = 30L * 24 * 60 * 60 * 1000;
    final String id, serverId, path, name, destination;
    final long size, mtime;
    final File partial, metadata;
    private String state;

    private DownloadPlan(File base, String id, Properties p) throws IOException {
        this.id = id;
        serverId = required(p, "server");
        path = required(p, "path");
        name = required(p, "name");
        destination = required(p, "destination");
        try {
            size = Long.parseLong(required(p, "size"));
            mtime = Long.parseLong(required(p, "mtime"));
        } catch (NumberFormatException bad) {
            throw new IOException("다운로드 복구 정보가 올바르지 않아요", bad);
        }
        state = required(p, "state");
        partial = new File(base, id + ".part");
        metadata = new File(base, id + ".properties");
        if (!com.ferry.sftp.net.Paths.isFileName(name) || name.indexOf('\\') >= 0 || size < -1) {
            throw new IOException("다운로드 복구 정보가 올바르지 않아요");
        }
    }

    static DownloadPlan create(File base, String serverId, RemoteEntry source, String destination) throws IOException {
        if (!base.isDirectory() && !base.mkdirs()) throw new IOException("다운로드 작업 폴더를 만들 수 없어요");
        sweep(base);
        File[] records = base.listFiles((dir, name) -> name.endsWith(".properties"));
        if (records == null || records.length >= 128) throw new IOException("부분 다운로드가 너무 많아요. 저장 위치 메뉴에서 부분 파일을 정리하세요.");
        if (source.size > (20L << 30)) throw new IOException("부분 다운로드는 최대 20 GB까지 지원해요");
        if (source.size >= 0 && source.size > base.getUsableSpace() - (16L << 20)) {
            throw new IOException("완료 전까지 보관할 앱 저장 공간이 부족해요");
        }
        Properties p = new Properties();
        p.setProperty("server", serverId);
        p.setProperty("path", source.path);
        p.setProperty("name", source.name);
        p.setProperty("destination", destination);
        p.setProperty("size", Long.toString(source.size));
        p.setProperty("mtime", Long.toString(source.mtime));
        p.setProperty("state", "reading");
        DownloadPlan plan = new DownloadPlan(base, UUID.randomUUID().toString(), p);
        plan.write(p);
        return plan;
    }

    static DownloadPlan load(File base, String id) throws IOException {
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException bad) {
            throw new IOException("다운로드 식별자가 올바르지 않아요");
        }
        Properties p = new Properties();
        File metadata = new File(base, id + ".properties");
        if (metadata.length() > 64L * 1024) throw new IOException("다운로드 복구 정보가 너무 커요");
        try (InputStream input = new FileInputStream(metadata)) {
            p.load(input);
        }
        DownloadPlan plan = new DownloadPlan(base, id, p);
        if (!plan.state.equals("reading")) throw new IOException("저장을 시작한 작업은 중복 저장 방지를 위해 복구하지 않아요");
        return plan;
    }

    String historyDestination() { return destination + "\npartial:" + id; }

    static String recoveryId(String value) throws IOException {
        int marker = value.lastIndexOf("\npartial:");
        if (marker < 0) throw new IOException("복구 가능한 다운로드 정보가 없어요");
        return value.substring(marker + 9);
    }

    private static String required(Properties p, String key) throws IOException {
        String value = p.getProperty(key);
        if (value == null || value.isEmpty()) throw new IOException("다운로드 복구 정보가 누락됐어요: " + key);
        return value;
    }

    private Properties properties() {
        Properties p = new Properties();
        p.setProperty("server", serverId);
        p.setProperty("path", path);
        p.setProperty("name", name);
        p.setProperty("destination", destination);
        p.setProperty("size", Long.toString(size));
        p.setProperty("mtime", Long.toString(mtime));
        p.setProperty("state", state);
        return p;
    }

    private void write(Properties p) throws IOException {
        File staging = new File(metadata.getParentFile(), id + ".new");
        try (FileOutputStream out = new FileOutputStream(staging)) {
            p.store(out, "Ferry private download");
            out.getFD().sync();
        }
        java.nio.file.Files.move(staging.toPath(), metadata.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    void read(RemoteClient client, FileOperations.Check check, LongConsumer progress) throws IOException {
        check.run();
        RemoteEntry source = client.stat(path);
        validate(source);
        write(properties());
        long offset = partial.isFile() ? partial.length() : 0;
        if (offset > 0 && (mtime <= 0 || size < 0)) {
            throw new IOException("수정일·크기를 확인할 수 없는 원본은 이어받을 수 없어요. 새 다운로드를 시작하세요");
        }
        if (size >= 0 && offset > size) throw new IOException("부분 다운로드의 크기가 원본보다 커요");
        if (size >= 0 && size - offset > partial.getParentFile().getUsableSpace() - (16L << 20)) {
            throw new IOException("부분 다운로드를 완료할 앱 저장 공간이 부족해요");
        }
        progress.accept(offset);
        // Size/mtime alone cannot identify a replacement on coarse-timestamp servers.
        // Validate the saved prefix and append from that same stream instead of joining two source versions.
        try (InputStream in = client.open(path, 0);
             FileOutputStream out = new FileOutputStream(partial, true)) {
            byte[] bytes = new byte[64 * 1024];
            if (offset > 0) {
                try (InputStream saved = new FileInputStream(partial)) {
                    long remaining = offset;
                    byte[] local = new byte[bytes.length];
                    while (remaining > 0) {
                        check.run();
                        int expected = (int) Math.min(bytes.length, remaining);
                        readExactly(in, bytes, expected);
                        readExactly(saved, local, expected);
                        for (int i = 0; i < expected; i++) if (bytes[i] != local[i]) {
                            throw new IOException("부분 파일과 원본 내용이 달라요. 새 다운로드를 시작하세요");
                        }
                        remaining -= expected;
                    }
                }
            }
            long received = offset;
            while (true) {
                check.run();
                int count = in.read(bytes);
                if (count < 0) break;
                if (count == 0) continue;
                if (size >= 0 && count > size - received) throw new IOException("원본 파일의 크기가 다운로드 중 변경됐어요");
                if (count > (20L << 30) - received) throw new IOException("다운로드가 최대 20 GB를 초과했어요");
                out.write(bytes, 0, count);
                received += count;
                progress.accept(received);
            }
            out.getFD().sync();
            if (size >= 0 && received != size) throw new IOException("원본 크기보다 적게 받았어요. 이어받기로 다시 시도하세요");
        }
        check.run();
        validate(client.stat(path));
    }

    private static void readExactly(InputStream input, byte[] bytes, int count) throws IOException {
        for (int offset = 0; offset < count;) {
            int read = input.read(bytes, offset, count - offset);
            if (read < 0) throw new IOException("다운로드 부분 파일의 내용을 확인할 수 없어요");
            if (read > 0) offset += read;
        }
    }

    static void sweep(File base) throws IOException {
        File[] files = base.listFiles();
        if (files == null) throw new IOException("부분 다운로드 목록을 읽을 수 없어요");
        long oldest = System.currentTimeMillis() - RETAIN_MILLIS;
        for (File file : files) {
            if (!file.isFile() || file.lastModified() >= oldest) continue;
            String name = file.getName();
            String pair = name.endsWith(".part") ? name.substring(0, name.length() - 5) + ".properties"
                    : name.endsWith(".properties") ? name.substring(0, name.length() - 11) + ".part" : null;
            if (pair != null) {
                File companion = new File(base, pair);
                if (companion.exists() && companion.lastModified() >= oldest) continue;
            }
            java.nio.file.Files.deleteIfExists(file.toPath());
        }
    }

    static List<DownloadPlan> resumable(File base) {
        List<DownloadPlan> plans = new ArrayList<>();
        File[] records = base.listFiles((dir, name) -> name.endsWith(".properties"));
        if (records == null) return plans;
        for (File record : records) {
            String name = record.getName();
            try {
                DownloadPlan plan = load(base, name.substring(0, name.length() - ".properties".length()));
                if (plan.hasResumableBytes()) plans.add(plan);
            } catch (IOException | IllegalArgumentException invalid) {
                // A stale or damaged manifest must not hide other recoverable downloads.
            }
        }
        plans.sort((a, b) -> Long.compare(b.partial.lastModified(), a.partial.lastModified()));
        return plans;
    }

    boolean hasResumableBytes() {
        long bytes = partial.length();
        return "reading".equals(state) && mtime > 0 && size >= 0 && partial.isFile() && bytes > 0 && bytes <= size
                && Math.max(partial.lastModified(), metadata.lastModified()) >= System.currentTimeMillis() - RETAIN_MILLIS;
    }

    static void clear(File base) throws IOException {
        if (!base.exists()) return;
        File[] files = base.listFiles();
        if (files == null) throw new IOException("부분 다운로드 목록을 읽을 수 없어요");
        for (File file : files) if (file.isFile()) java.nio.file.Files.deleteIfExists(file.toPath());
    }

    private void validate(RemoteEntry source) throws IOException {
        if (source == null || source.dir || source.link || source.size != size || source.mtime != mtime) {
            throw new IOException("원본 파일이 변경됐어요. 부분 파일을 이어받지 않고 새 다운로드를 시작하세요");
        }
    }

    void publishing() throws IOException {
        state = "publishing";
        write(properties());
    }

    void discard() throws IOException {
        java.nio.file.Files.deleteIfExists(partial.toPath());
        java.nio.file.Files.deleteIfExists(metadata.toPath());
    }
}
