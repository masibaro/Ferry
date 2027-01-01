package com.ferry.sftp.net;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.commons.net.ftp.FTPSClient;
import org.apache.commons.net.util.TrustManagerUtils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** FTP / explicit FTPS. A fresh control connection is used per operation so calls are thread safe. */
public class FtpClient extends RemoteClient {
    private final Server cfg;
    private volatile boolean ok;

    public FtpClient(Server cfg) {
        this.cfg = cfg;
    }

    private FTPClient open() throws IOException {
        FTPClient f;
        if (Server.FTPS.equals(cfg.protocol)) {
            FTPSClient s = new FTPSClient("TLS") {
                @Override public int sendCommand(String command, String args) throws IOException {
                    validateArgument(args);
                    return super.sendCommand(command, args);
                }
            };
            try {
                s.setTrustManager(TrustManagerUtils.getDefaultTrustManager(null));
            } catch (GeneralSecurityException e) {
                throw new IOException("TLS 인증서 검증을 초기화할 수 없어요", e);
            }
            s.setEndpointCheckingEnabled(true);
            f = s;
        } else {
            f = new FTPClient() {
                @Override public int sendCommand(String command, String args) throws IOException {
                    validateArgument(args);
                    return super.sendCommand(command, args);
                }
            };
        }
        try {
            if (cfg.ftpEncoding == null || !Charset.isSupported(cfg.ftpEncoding)) {
                throw new IOException("지원하지 않는 FTP 문자 인코딩이에요");
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("FTP 문자 인코딩이 올바르지 않아요", e);
        }
        f.setConnectTimeout(cfg.connectTimeoutMillis());
        f.setDefaultTimeout(cfg.readTimeoutMillis());
        f.setDataTimeout(Duration.ofMillis(cfg.readTimeoutMillis()));
        f.setControlEncoding(cfg.ftpEncoding);
        try {
            f.connect(cfg.host, cfg.port);
            f.setSoTimeout(cfg.readTimeoutMillis());
            if (!FTPReply.isPositiveCompletion(f.getReplyCode())) throw new IOException("서버가 연결을 거부했습니다");
            if (f instanceof FTPSClient) {
                ((FTPSClient) f).execPBSZ(0);
                ((FTPSClient) f).execPROT("P");
            }
            String user = cfg.user.isEmpty() ? "anonymous" : cfg.user;
            if (!f.login(user, cfg.password)) throw new IOException("인증 실패: 아이디/비밀번호를 확인하세요");
            if (cfg.ftpPassive) f.enterLocalPassiveMode();
            else f.enterLocalActiveMode();
            f.setFileType(FTP.BINARY_FILE_TYPE);
            f.setListHiddenFiles(true);
            f.setBufferSize(64 * 1024);
            return f;
        } catch (IOException e) {
            quiet(f);
            throw e;
        }
    }

    static void validateArgument(String arg) throws IOException {
        if (arg != null && (arg.indexOf('\r') >= 0 || arg.indexOf('\n') >= 0 || arg.indexOf('\0') >= 0)) {
            throw new IOException("FTP 명령에 사용할 수 없는 문자가 있어요");
        }
    }

    private static void quiet(FTPClient f) {
        try {
            if (f.isConnected()) f.disconnect();
        } catch (IOException ignored) {
            // nothing else to do
        }
    }

    @Override
    public void connect() throws IOException {
        FTPClient f = open();
        quiet(f);
        ok = true;
    }

    @Override
    public boolean isConnected() {
        return ok;
    }

    @Override
    public String home() throws IOException {
        FTPClient f = open();
        try {
            String p = f.printWorkingDirectory();
            return p == null ? "/" : p;
        } finally {
            quiet(f);
        }
    }

    @Override public String canonicalDirectory(String path) throws IOException {
        FTPClient f = open();
        try {
            check(f, f.changeWorkingDirectory(path), "폴더 열기");
            String directory = f.printWorkingDirectory();
            if (directory == null) throw new IOException("현재 폴더를 확인할 수 없어요");
            return directory;
        } finally {
            quiet(f);
        }
    }

    @Override
    public List<RemoteEntry> list(String dir) throws IOException {
        FTPClient f = open();
        try {
            FTPFile[] files = f.listFiles(dir);
            if (files.length == 0) {
                // some servers choke on the "-a" flag that exposes dotfiles
                f.setListHiddenFiles(false);
                files = f.listFiles(dir);
            }
            check(f, FTPReply.isPositiveCompletion(f.getReplyCode()), "폴더 조회");
            List<RemoteEntry> out = new ArrayList<>();
            for (FTPFile x : files) {
                if (x == null) continue;
                String n = x.getName();
                if (n == null || n.equals(".") || n.equals("..")) continue;
                n = Paths.name(n);
                if (!Paths.isFileName(n)) continue;
                RemoteEntry r = new RemoteEntry(n, Paths.join(dir, n), x.isDirectory());
                r.size = Math.max(0, x.getSize());
                r.mtime = x.getTimestamp() == null ? 0 : x.getTimestamp().getTimeInMillis();
                if (x.isSymbolicLink()) {
                    r.link = true;
                    r.dir = f.changeWorkingDirectory(r.path);
                    f.changeWorkingDirectory("/");
                }
                r.perms = perms(x);
                out.add(r);
            }
            return out;
        } finally {
            quiet(f);
        }
    }

    private static String perms(FTPFile x) {
        StringBuilder sb = new StringBuilder(x.isDirectory() ? "d" : "-");
        int[] types = {FTPFile.USER_ACCESS, FTPFile.GROUP_ACCESS, FTPFile.WORLD_ACCESS};
        for (int t : types) {
            sb.append(x.hasPermission(t, FTPFile.READ_PERMISSION) ? 'r' : '-');
            sb.append(x.hasPermission(t, FTPFile.WRITE_PERMISSION) ? 'w' : '-');
            sb.append(x.hasPermission(t, FTPFile.EXECUTE_PERMISSION) ? 'x' : '-');
        }
        return sb.toString();
    }

    @Override
    public RemoteEntry stat(String path) throws IOException {
        if (path.equals("/")) return new RemoteEntry("/", "/", true);
        String parent = Paths.parent(path);
        String name = Paths.name(path);
        for (RemoteEntry e : list(parent)) {
            if (e.name.equals(name)) return e;
        }
        return null;
    }

    private static void check(FTPClient f, boolean ok, String what) throws IOException {
        if (!ok) throw new IOException(what + " 실패: " + f.getReplyString().trim());
    }

    @Override
    public void mkdir(String path) throws IOException {
        FTPClient f = open();
        try {
            check(f, f.makeDirectory(path), "폴더 생성");
        } finally {
            quiet(f);
        }
    }

    @Override
    public void rename(String from, String to) throws IOException {
        FTPClient f = open();
        try {
            check(f, f.rename(from, to), "이름 변경");
        } finally {
            quiet(f);
        }
    }

    @Override
    public void deleteFile(String path) throws IOException {
        FTPClient f = open();
        try {
            check(f, f.deleteFile(path), "삭제");
        } finally {
            quiet(f);
        }
    }

    @Override
    public void deleteEmptyDir(String path) throws IOException {
        FTPClient f = open();
        try {
            check(f, f.removeDirectory(path), "폴더 삭제");
        } finally {
            quiet(f);
        }
    }

    @Override
    public InputStream open(String path, long offset) throws IOException {
        final FTPClient f = open();
        try {
            if (offset > 0) f.setRestartOffset(offset);
            InputStream in = f.retrieveFileStream(path);
            if (in == null) throw new IOException("파일을 열 수 없습니다: " + f.getReplyString().trim());
            return new FilterInputStream(in) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } catch (IOException ignored) {
                        // connection is dropped below
                    } finally {
                        quiet(f);
                    }
                }
            };
        } catch (IOException e) {
            quiet(f);
            throw e;
        }
    }

    @Override
    public void upload(InputStream in, String path, Progress progress) throws IOException {
        FTPClient f = open();
        try {
            OutputStream out = f.storeFileStream(path);
            if (out == null) throw new IOException("업로드 실패: " + f.getReplyString().trim());
            boolean cancelled = false;
            try {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (progress != null && !progress.update(n)) {
                        cancelled = true;
                        break;
                    }
                }
            } finally {
                out.close();
            }
            if (cancelled) {
                quiet(f);
                throw new Cancelled();
            }
            check(f, f.completePendingCommand(), "업로드");
        } finally {
            quiet(f);
        }
    }

    @Override
    public void close() {
        ok = false;
    }
}
