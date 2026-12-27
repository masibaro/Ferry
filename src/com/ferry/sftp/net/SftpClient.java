package com.ferry.sftp.net;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.HostKey;
import com.jcraft.jsch.HostKeyRepository;
import com.jcraft.jsch.JSch;
import com.jcraft.jsch.JSchException;
import com.jcraft.jsch.Session;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;
import com.jcraft.jsch.SftpProgressMonitor;
import com.jcraft.jsch.UIKeyboardInteractive;
import com.jcraft.jsch.UserInfo;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

public class SftpClient extends RemoteClient {
    private final Server cfg;
    private final Server.HostKeys hostKeys;
    private JSch jsch;
    private Session session;

    public SftpClient(Server cfg, Server.HostKeys hostKeys) {
        this.cfg = cfg;
        this.hostKeys = hostKeys;
    }

    @Override
    public synchronized void connect() throws IOException {
        if (isConnected()) return;
        close();
        PinnedKeys pins = new PinnedKeys();
        try {
            jsch = new JSch();
            if (cfg.useKey) {
                byte[] pass = cfg.passphrase.isEmpty() ? null : cfg.passphrase.getBytes(StandardCharsets.UTF_8);
                jsch.addIdentity("key", cfg.keyText.trim().concat("\n").getBytes(StandardCharsets.UTF_8), null, pass);
            }
            Session s = jsch.getSession(cfg.user, cfg.host, cfg.port);
            final String secret = cfg.password;
            s.setUserInfo(new KbdUserInfo(secret));
            if (!cfg.useKey) s.setPassword(secret);
            s.setHostKeyRepository(pins);
            s.setConfig("StrictHostKeyChecking", "yes");
            s.setConfig("PreferredAuthentications",
                    cfg.useKey ? "publickey,keyboard-interactive,password" : "password,keyboard-interactive,publickey");
            // Keep legacy ssh-rsa servers reachable alongside the modern defaults.
            s.setConfig("server_host_key", JSch.getConfig("server_host_key") + ",ssh-rsa");
            s.setConfig("PubkeyAcceptedAlgorithms", JSch.getConfig("PubkeyAcceptedAlgorithms") + ",ssh-rsa");
            s.setServerAliveInterval(15000);
            s.setTimeout(30000);
            s.connect(15000);
            session = s;
        } catch (JSchException e) {
            if (pins.change != null) throw pins.change;
            throw wrap(e);
        }
    }

    public static final class HostKeyChanged extends IOException {
        public final String endpoint, previous, offered;

        HostKeyChanged(String endpoint, String previous, String offered) {
            super("서버 호스트 키가 변경되었어요. 접속을 차단했어요.\n이전: " + previous + "\n현재: " + offered);
            this.endpoint = endpoint;
            this.previous = previous;
            this.offered = offered;
        }
    }

    private final class PinnedKeys implements HostKeyRepository {
        private HostKeyChanged change;
        private String sessionPin;

        @Override public int check(String host, byte[] key) {
            try {
                HostKey hk = new HostKey(host, key);
                String fingerprint = hk.getType() + " SHA256:" + Base64.getEncoder().withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
                String endpoint = cfg.host + ":" + cfg.port;
                if (hostKeys == null) {
                    if (sessionPin == null) sessionPin = fingerprint;
                    return sessionPin.equals(fingerprint) ? OK : CHANGED;
                }
                synchronized (hostKeys) {
                    String known = hostKeys.get(endpoint);
                    if (known != null && !known.equals(fingerprint)
                            && !known.equals(hk.getType() + " " + hk.getFingerPrint(jsch))) {
                        change = new HostKeyChanged(endpoint, known, fingerprint);
                        return CHANGED;
                    }
                    if (!fingerprint.equals(known)) hostKeys.put(endpoint, fingerprint);
                    return OK;
                }
            } catch (JSchException | NoSuchAlgorithmException e) {
                return NOT_INCLUDED;
            }
        }

        @Override public void add(HostKey key, UserInfo ui) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "Ferry"; }
        @Override public HostKey[] getHostKey() { return new HostKey[0]; }
        @Override public HostKey[] getHostKey(String host, String type) { return getHostKey(); }
    }

    @Override
    public synchronized boolean isConnected() {
        return session != null && session.isConnected();
    }

    private synchronized ChannelSftp channel() throws IOException {
        if (!isConnected()) connect();
        try {
            ChannelSftp c = (ChannelSftp) session.openChannel("sftp");
            c.connect(15000);
            return c;
        } catch (JSchException e) {
            throw wrap(e);
        }
    }

    private static IOException wrap(Exception e) {
        String m = e.getMessage();
        if (m == null) m = e.getClass().getSimpleName();
        if (m.contains("Auth fail") || m.contains("Auth cancel") || m.contains("Too many authentication"))
            m = "인증 실패: 아이디/비밀번호/키를 확인하세요";
        else if (m.contains("UnknownHost")) m = "호스트를 찾을 수 없습니다";
        else if (m.contains("timeout") || m.contains("timed out")) m = "연결 시간 초과";
        else if (m.contains("Connection refused")) m = "연결이 거부되었습니다 (포트 확인)";
        else if (m.contains("invalid privatekey") || m.contains("USERAUTH fail")) m = "키 인증 실패: 키 또는 암호문구를 확인하세요 (" + m + ")";
        return new IOException(m, e);
    }

    private static void done(ChannelSftp c) {
        if (c != null) c.disconnect();
    }

    private static String literal(String path) {
        return path.replace("\\", "\\\\").replace("*", "\\*").replace("?", "\\?");
    }

    @Override
    public String home() throws IOException {
        ChannelSftp c = channel();
        try {
            return c.getHome();
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public String canonicalDirectory(String path) throws IOException {
        ChannelSftp c = channel();
        try {
            return c.realpath(path);
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public List<RemoteEntry> list(String dir) throws IOException {
        ChannelSftp c = channel();
        try {
            List<RemoteEntry> out = new ArrayList<>();
            for (Object o : c.ls(literal(dir))) {
                ChannelSftp.LsEntry e = (ChannelSftp.LsEntry) o;
                String n = e.getFilename();
                if (!Paths.isFileName(n)) continue;
                SftpATTRS a = e.getAttrs();
                RemoteEntry r = new RemoteEntry(n, Paths.join(dir, n), a.isDir());
                r.link = a.isLink();
                r.size = a.getSize();
                r.mtime = a.getMTime() * 1000L;
                r.perms = a.getPermissionsString();
                if (r.link) {
                    try {
                        SftpATTRS t = c.stat(literal(r.path));
                        r.dir = t.isDir();
                        r.size = t.getSize();
                    } catch (SftpException ignored) {
                        // dangling link stays a file
                    }
                }
                out.add(r);
            }
            return out;
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public RemoteEntry stat(String path) throws IOException {
        ChannelSftp c = channel();
        try {
            SftpATTRS a = c.lstat(literal(path));
            RemoteEntry r = new RemoteEntry(Paths.name(path), path, a.isDir());
            r.link = a.isLink();
            r.size = a.getSize();
            r.mtime = a.getMTime() * 1000L;
            r.perms = a.getPermissionsString();
            return r;
        } catch (SftpException e) {
            if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null;
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public void mkdir(String path) throws IOException {
        ChannelSftp c = channel();
        try {
            c.mkdir(path);
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public void rename(String from, String to) throws IOException {
        ChannelSftp c = channel();
        try {
            c.rename(literal(from), literal(to));
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public void deleteFile(String path) throws IOException {
        ChannelSftp c = channel();
        try {
            c.rm(literal(path));
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public void deleteEmptyDir(String path) throws IOException {
        ChannelSftp c = channel();
        try {
            c.rmdir(literal(path));
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public InputStream open(String path, long offset) throws IOException {
        final ChannelSftp c = channel();
        try {
            InputStream in = c.get(literal(path), (SftpProgressMonitor) null, offset);
            return new FilterInputStream(in) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } catch (IOException ignored) {
                        // channel is torn down below regardless
                    } finally {
                        c.disconnect();
                    }
                }
            };
        } catch (SftpException e) {
            done(c);
            throw wrap(e);
        }
    }

    @Override
    public void upload(InputStream in, String path, final Progress progress) throws IOException {
        ChannelSftp c = channel();
        final boolean[] cancelled = {false};
        try {
            c.put(in, literal(path), new SftpProgressMonitor() {
                @Override public void init(int op, String src, String dest, long max) {}
                @Override public boolean count(long count) {
                    if (progress != null && !progress.update(count)) {
                        cancelled[0] = true;
                        return false;
                    }
                    return true;
                }
                @Override public void end() {}
            }, ChannelSftp.OVERWRITE);
            if (cancelled[0]) throw new Cancelled();
        } catch (SftpException e) {
            if (cancelled[0]) throw new Cancelled();
            throw wrap(e);
        } finally {
            done(c);
        }
    }

    @Override
    public synchronized void close() {
        if (session != null) {
            session.disconnect();
            session = null;
        }
    }

    private static class KbdUserInfo implements UserInfo, UIKeyboardInteractive {
        private final String secret;

        KbdUserInfo(String secret) { this.secret = secret; }

        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return secret; }
        @Override public boolean promptPassword(String message) { return true; }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
        @Override public void showMessage(String message) {}

        @Override
        public String[] promptKeyboardInteractive(String destination, String name, String instruction,
                                                  String[] prompt, boolean[] echo) {
            String[] r = new String[prompt.length];
            for (int i = 0; i < r.length; i++) r[i] = secret;
            return r;
        }
    }
}
