package com.ferry.sftp.net;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** The phone's own storage exposed through the same interface as the remote protocols. */
public class LocalClient extends RemoteClient {
    private final String root;

    public LocalClient(String root) {
        this.root = root;
    }

    @Override
    public void connect() {}

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public String home() {
        return root;
    }

    @Override
    public String canonicalDirectory(String path) throws IOException {
        return checked(path, true).getCanonicalPath();
    }

    private File checked(String path, boolean followLeaf) throws IOException {
        Path base = new File(root).getAbsoluteFile().toPath().normalize();
        Path candidate = new File(path).getAbsoluteFile().toPath().normalize();
        if (!candidate.startsWith(base)) throw new IOException("휴대폰 저장소 밖의 경로는 열 수 없어요");
        Path current = base;
        Path relative = base.relativize(candidate);
        for (int i = 0; i < relative.getNameCount() && !candidate.equals(base); i++) {
            current = current.resolve(relative.getName(i));
            if ((followLeaf || !current.equals(candidate)) && Files.isSymbolicLink(current)) {
                throw new IOException("휴대폰 저장소의 심볼릭 링크는 따라갈 수 없어요");
            }
        }
        return candidate.toFile();
    }

    private static RemoteEntry entry(File f) throws IOException {
        return entry(f, Files.readAttributes(f.toPath(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    }

    private static RemoteEntry entry(File f, BasicFileAttributes a) {
        RemoteEntry e = new RemoteEntry(f.getName(), f.getPath(), a.isDirectory());
        e.size = a.isDirectory() ? 0 : a.size();
        e.mtime = a.lastModifiedTime().toMillis();
        e.link = a.isSymbolicLink();
        if (a.fileKey() != null) e.identity = a.fileKey().toString();
        return e;
    }

    @Override
    public List<RemoteEntry> list(String dir) throws IOException {
        File[] fs = checked(dir, true).listFiles();
        if (fs == null) throw new IOException("폴더를 열 수 없어요. 파일 접근 권한을 확인해 주세요");
        List<RemoteEntry> out = new ArrayList<>();
        for (File f : fs) out.add(entry(f));
        return out;
    }

    @Override
    public RemoteEntry stat(String path) throws IOException {
        try {
            return entry(checked(path, false));
        } catch (NoSuchFileException e) {
            return null;
        }
    }

    @Override
    public void mkdir(String path) throws IOException {
        Files.createDirectory(checked(path, true).toPath());
    }

    @Override
    public void rename(String from, String to) throws IOException {
        Files.move(checked(from, false).toPath(), checked(to, false).toPath());
    }

    @Override
    public void deleteFile(String path) throws IOException {
        Files.deleteIfExists(checked(path, false).toPath());
    }

    @Override
    public void deleteEmptyDir(String path) throws IOException {
        Path directory = checked(path, false).toPath();
        try (java.nio.file.DirectoryStream<Path> parent = Files.newDirectoryStream(directory.getParent())) {
            if (parent instanceof java.nio.file.SecureDirectoryStream) {
                ((java.nio.file.SecureDirectoryStream<Path>) parent).deleteDirectory(directory.getFileName());
            } else {
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("삭제할 폴더가 변경됐어요: " + path);
                }
                Files.delete(directory);
            }
        }
    }

    @Override
    public InputStream open(String path, long offset) throws IOException {
        FileInputStream in = new FileInputStream(checked(path, true));
        try {
            if (offset > 0) in.getChannel().position(offset);
            return in;
        } catch (IOException e) {
            in.close();
            throw e;
        }
    }

    @Override
    public void upload(InputStream in, String path, Progress progress) throws IOException {
        File f = checked(path, true);
        OutputStream stream = Files.newOutputStream(f.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try (OutputStream out = stream) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (progress != null && !progress.update(n)) throw new Cancelled();
            }
        } catch (IOException e) {
            try {
                Files.deleteIfExists(f.toPath());
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    @Override
    public void close() {}

    @Override public boolean supportsTimestamps() { return true; }

    @Override public void setModificationTime(String path, long millis) throws IOException {
        Files.setLastModifiedTime(checked(path, true).toPath(), java.nio.file.attribute.FileTime.fromMillis(millis));
    }
}
