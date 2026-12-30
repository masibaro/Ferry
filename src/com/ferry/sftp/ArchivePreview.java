package com.ferry.sftp;

import android.app.Activity;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/** Reads CBZ/ZIP images from bounded, private temporary extraction; never extracts to a remote folder. */
final class ArchivePreview {
    private static final long COMPRESSED_LIMIT = 200L << 20, EXPANDED_LIMIT = 512L << 20;
    private static final int ENTRY_LIMIT = 2000;
    private static final Set<File> PINNED = new HashSet<>();

    private ArchivePreview() {}

    static void open(Activity activity, Server server, RemoteEntry entry) {
        if (entry.dir || entry.size > COMPRESSED_LIMIT) {
            Ui.toast(activity, "CBZ/ZIP은 200MiB 이하만 읽을 수 있어요");
            return;
        }
        Ui.confirm(activity, "CBZ/ZIP 이미지 읽기", "앱의 임시 캐시에 압축을 풀어 읽어요. 원본은 변경하지 않아요.\n"
                + "최대 200MiB 압축 / 512MiB 해제 / 2000항목 (이미지당 40MiB)", "읽기", false, () -> {
            Transfers.run(activity, "CBZ 읽기 준비", server.label(), entry.name, task -> {
                File zip = null, root = null;
                boolean handedOff = false;
                try {
                    task.checkpoint();
                    RemoteClient client = App.connected(activity, server);
                    RemoteEntry before = client.stat(entry.path);
                    if (before == null || before.dir || before.link || before.size > COMPRESSED_LIMIT) {
                        throw new IOException("원본 압축 파일을 찾을 수 없거나 용량 한도를 넘었어요");
                    }
                    zip = CacheFiles.temp(activity, "cbz-download-", ".zip");
                    task.total = before.size;
                    try (InputStream input = client.open(entry.path, 0); FileOutputStream output = new FileOutputStream(zip)) {
                        byte[] buffer = new byte[64 * 1024];
                        for (int n; (n = input.read(buffer)) != -1;) {
                            if (!task.progress(n)) throw new RemoteClient.Cancelled();
                            if (task.done > COMPRESSED_LIMIT) throw new IOException("압축 파일이 너무 커요");
                            output.write(buffer, 0, n);
                        }
                    }
                    RemoteEntry after = client.stat(entry.path);
                    if (after == null || before.size != zip.length() || before.size != after.size || before.mtime != after.mtime) {
                        throw new IOException("다운로드 중 압축 파일이 변경됐어요. 새로고침해 주세요");
                    }
                    task.checkpoint();
                    root = createRoot(activity.getCacheDir());
                    task.current = "이미지 확인 및 임시 캐시 준비";
                    task.total = 0;
                    List<RemoteEntry> images = extract(zip, root, () -> {
                        try { task.checkpoint(); return false; }
                        catch (RemoteClient.Cancelled error) { return true; }
                    });
                    task.checkpoint();
                    File opened = root;
                    App.ui(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) release(opened);
                        else GalleryActivity.openArchive(activity, opened, images);
                    });
                    handedOff = true;
                } finally {
                    CacheFiles.remove(zip);
                    if (!handedOff) release(root);
                }

            }, null);
        });
    }

    private static File createRoot(File cache) throws IOException {
        synchronized (CacheFiles.class) {
            if (PINNED.size() >= 2) throw new IOException("다른 CBZ 갤러리를 닫은 뒤 다시 열어 주세요 (동시 2개 제한)");
            File root = CacheFiles.directory(new File(cache, "cbz-" + UUID.randomUUID()).getCanonicalFile());
            PINNED.add(root);
            return root;
        }
    }

    /** After process death, adopt cached contents into a newly pinned directory under the cache-clear lock. */
    static File retain(File root) throws IOException {
        synchronized (CacheFiles.class) {
            if (PINNED.contains(root)) return root;
            File[] children = root.listFiles();
            if (children == null || children.length > ENTRY_LIMIT * 2) throw new IOException("압축 캐시를 복원할 수 없어요");
            File owned = createRoot(root.getParentFile());
            try {
                for (File child : children) Files.move(child.toPath(), new File(owned, child.getName()).toPath());
                CacheFiles.remove(root);
                return owned;
            } catch (IOException | RuntimeException error) {
                release(owned);
                throw new IOException("압축 캐시를 복원할 수 없어요. 원본을 다시 열어 주세요", error);
            }
        }
    }

    static void release(File root) {
        if (root == null) return;
        synchronized (CacheFiles.class) {
            PINNED.remove(root);
            CacheFiles.remove(root);
        }
    }

    static List<RemoteEntry> extract(File zip, File root, BooleanSupplier cancelled) throws IOException {
        if (zip.length() > COMPRESSED_LIMIT) throw new IOException("압축 파일은 200MiB 이하만 지원해요");
        long[] bytes = {0};
        int[] entries = {0};
        Set<String> paths = new HashSet<>();
        Set<String> directories = new HashSet<>();
        List<RemoteEntry> images = new ArrayList<>();
        ArchiveFiles.read(zip, "preview.zip", n -> !cancelled.getAsBoolean(), (parts, directory, input) -> {
            if (++entries[0] > ENTRY_LIMIT) throw new IOException("압축 항목은 2000개 이하만 지원해요");
            String relative = String.join("/", parts);
            if (!paths.add(relative)) throw new IOException("압축 파일에 같은 경로가 있어요");
            File output = root;
            for (String part : parts) output = new File(Paths.child(output.getPath(), part));
            if (!output.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator)) {
                throw new IOException("안전하지 않은 압축 경로예요");
            }
            if (directory) return;
            RemoteEntry image = new RemoteEntry(relative, output.getPath(), false);
            boolean supported = MediaPreview.image(image);
            if (supported) {
                String parent = "";
                for (int i = 0; i + 1 < parts.size(); i++) {
                    parent += parts.get(i) + "/";
                    directories.add(parent);
                    if (directories.size() > ENTRY_LIMIT) throw new IOException("압축 폴더 개수 한도를 넘었어요");
                }
                Files.createDirectories(output.getParentFile().toPath());
            }
            try (FileOutputStream destination = supported ? new FileOutputStream(output) : null) {
                byte[] buffer = new byte[32 * 1024];
                long size = 0;
                for (int n; (n = input.read(buffer)) != -1;) {
                    if (cancelled.getAsBoolean()) throw new RemoteClient.Cancelled();
                    bytes[0] += n; size += n;
                    if (bytes[0] > EXPANDED_LIMIT || (supported && size > OriginalImageCache.FILE_LIMIT)) {
                        throw new IOException("압축 해제 용량 한도를 넘었어요 (전체512MiB/이미지40MiB)");
                    }
                    if (destination != null) destination.write(buffer, 0, n);
                }
                if (supported) {
                    image.size = size; image.mtime = output.lastModified();
                    images.add(image);
                }
            }
        });
        if (images.isEmpty()) throw new IOException("압축 파일 안에 지원되는 이미지가 없어요");
        BrowserActivity.sortEntries(images, 0);
        return images;
    }

    static List<RemoteEntry> rebuild(File root) throws IOException {
        List<RemoteEntry> images = new ArrayList<>();
        try (Stream<java.nio.file.Path> files = Files.walk(root.toPath(), 65)) {
            int scanned = 0;
            long bytes = 0;
            for (java.util.Iterator<java.nio.file.Path> iterator = files.iterator(); iterator.hasNext();) {
                java.nio.file.Path path = iterator.next();
                if (++scanned > ENTRY_LIMIT * 2 + 1) throw new IOException("압축 캐시 항목 한도를 넘었어요");
                if (Files.isSymbolicLink(path)) throw new IOException("캐시에 안전하지 않은 링크가 있어요");
                if (!Files.isRegularFile(path)) continue;
                if (images.size() >= ENTRY_LIMIT) throw new IOException("압축 이미지 개수 한도를 넘었어요");
                File file = path.toFile();
                bytes += file.length();
                if (bytes > EXPANDED_LIMIT || file.length() > OriginalImageCache.FILE_LIMIT) {
                    throw new IOException("압축 이미지 캐시 용량 한도를 넘었어요");
                }
                RemoteEntry image = new RemoteEntry(root.toPath().relativize(path).toString(), file.getPath(), false);
                if (!MediaPreview.image(image)) continue;
                image.size = file.length(); image.mtime = file.lastModified();
                images.add(image);
            }
        }
        BrowserActivity.sortEntries(images, 0);
        if (images.isEmpty()) throw new IOException("압축 이미지 캐시가 삭제됐어요. 원본 CBZ/ZIP을 다시 열어 주세요");
        return images;
    }
}
