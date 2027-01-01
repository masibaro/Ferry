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
import java.util.concurrent.atomic.AtomicInteger;

public class SftpClient extends RemoteClient {
    private final Server cfg;
    private final Server.HostKeys hostKeys;
    private final Object connectionLock = new Object();
    private final Object sessionLock = new Object();
    private final AtomicInteger generation = new AtomicInteger();
    private final ThreadLocal<MetadataBatch> metadata = new ThreadLocal<>();
    private JSch jsch;
    private volatile Session session, connectingSession;

    public SftpClient(Server cfg, Server.HostKeys hostKeys) {
        this.cfg = cfg;
        this.hostKeys = hostKeys;
    }

    @Override
    public void connect() throws IOException {
        synchronized (connectionLock) { connectLocked(); }
    }

    private void connectLocked() throws IOException {
        if (isConnected()) return;
        close();
        PinnedKeys pins = new PinnedKeys();
        pins.attempt = generation.get();
        Session connecting = null;
        try {
            jsch = new JSch();
            if (cfg.useKey) {
                byte[] pass = cfg.passphrase.isEmpty() ? null : cfg.passphrase.getBytes(StandardCharsets.UTF_8);
                jsch.addIdentity("key", cfg.keyText.trim().concat("\n").getBytes(StandardCharsets.UTF_8), null, pass);
            }
            Session s = jsch.getSession(cfg.user, cfg.host, cfg.port);
            connecting = s;
            synchronized (sessionLock) {
                if (pins.attempt != generation.get()) throw new IOException("접속이 취소되었어요.");
                connectingSession = s;
            }
            final String secret = cfg.password;
            s.setUserInfo(new KbdUserInfo(secret, cfg.host + ":" + cfg.port, hostKeys));
            if (!cfg.useKey) s.setPassword(secret);
            s.setHostKeyRepository(pins);
            s.setConfig("StrictHostKeyChecking", "yes");
            s.setConfig("PreferredAuthentications",
                    cfg.useKey ? "publickey,keyboard-interactive,password" : "password,keyboard-interactive,publickey");
            if (cfg.legacySshRsa) {
                s.setConfig("server_host_key", JSch.getConfig("server_host_key") + ",ssh-rsa");
                s.setConfig("PubkeyAcceptedAlgorithms", JSch.getConfig("PubkeyAcceptedAlgorithms") + ",ssh-rsa");
            }
            s.setServerAliveInterval(15000);
            s.setTimeout(cfg.readTimeoutMillis());
            s.connect(cfg.connectTimeoutMillis());
            synchronized (sessionLock) {
                if (pins.attempt != generation.get()) throw new IOException("접속이 취소되었어요.");
                session = s;
            }
        } catch (JSchException e) {
            if (connecting != null) connecting.disconnect();
            if (pins.failure != null) throw pins.failure;
            throw wrap(e);
        } catch (RuntimeException e) {
            if (connecting != null) connecting.disconnect();
            throw new IOException("SSH 연결 설정을 적용하지 못했어요", e);
        } catch (IOException e) {
            if (connecting != null) connecting.disconnect();
            throw e;
        } finally {
            synchronized (sessionLock) {
                if (connectingSession == connecting) connectingSession = null;
            }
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

    public static final class HostKeyUnconfirmed extends IOException {
        public final String endpoint, offered;

        HostKeyUnconfirmed(String endpoint, String offered) {
            super("처음 연결하는 서버의 호스트 키를 확인하지 않아 접속을 취소했어요. "
                    + "앱 화면에서 다시 연결해 지문을 확인하세요. 인증 정보는 보내지 않았어요.");
            this.endpoint = endpoint;
            this.offered = offered;
        }
    }

    private final class PinnedKeys implements HostKeyRepository {
        private IOException failure;
        private int attempt;

        @Override public int check(String host, byte[] key) {
            try {
                if (attempt != generation.get()) {
                    failure = new IOException("접속이 취소되었어요.");
                    return CHANGED;
                }
                HostKey hk = new HostKey(host, key);
                String fingerprint = hk.getType() + " SHA256:" + Base64.getEncoder().withoutPadding()
                        .encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
                String endpoint = cfg.host + ":" + cfg.port;
                if (hostKeys == null) {
                    failure = new HostKeyUnconfirmed(endpoint, fingerprint);
                    return CHANGED;
                }
                String known;
                synchronized (hostKeys) {
                    known = hostKeys.get(endpoint);
                }
                if (known == null && !hostKeys.confirm(endpoint, fingerprint)) {
                    failure = new HostKeyUnconfirmed(endpoint, fingerprint);
                    return CHANGED;
                }
                // Never hold the store monitor while a foreground user is deciding.
                synchronized (hostKeys) {
                    if (attempt != generation.get()) {
                        failure = new IOException("접속이 취소되었어요.");
                        return CHANGED;
                    }
                    known = hostKeys.get(endpoint);
                    if (known != null && !known.equals(fingerprint)
                            && !known.equals(hk.getType() + " " + hk.getFingerPrint(jsch))) {
                        failure = new HostKeyChanged(endpoint, known, fingerprint);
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
    public boolean isConnected() {
        Session current = session;
        return current != null && current.isConnected();
    }

    private static final class MetadataBatch {
        Session session;
        ChannelSftp channel;
        boolean discard;

        void release() {
            done(channel);
            clear();
        }

        void clear() {
            channel = null;
            session = null;
            discard = false;
        }
    }

    @Override MetadataScope reuseMetadataChannel() {
        if (metadata.get() != null) return super.reuseMetadataChannel();
        MetadataBatch batch = new MetadataBatch();
        metadata.set(batch);
        return () -> {
            metadata.remove();
            batch.release();
        };
    }

    private ChannelSftp channel(MetadataBatch batch) throws IOException {
        if (!isConnected()) connect();
        Session current = session;
        if (current == null) throw new IOException("접속이 취소되었어요.");
        if (batch != null) {
            if (batch.session == current && batch.channel.isConnected()) return batch.channel;
            batch.release();
        }
        try {
            ChannelSftp c = openChannel(current);
            if (batch != null) {
                batch.session = current;
                batch.channel = c;
            }
            return c;
        } catch (JSchException e) {
            throw wrap(e);
        }
    }

    ChannelSftp openChannel(Session current) throws JSchException {
        ChannelSftp c = (ChannelSftp) current.openChannel("sftp");
        c.connect(cfg.connectTimeoutMillis());
        return c;
    }

    private interface MetadataOperation<T> {
        T run(ChannelSftp channel) throws SftpException;
    }

    private <T> T withMetadata(MetadataOperation<T> operation) throws IOException {
        MetadataBatch batch = metadata.get();
        ChannelSftp c = channel(batch);
        boolean success = false;
        try {
            T result = operation.run(c);
            success = true;
            return result;
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            if (batch == null) done(c);
            else if (!success || batch.discard) batch.release();
        }
    }

    private final class DataChannel {
        final MetadataBatch batch = metadata.get();
        final ChannelSftp channel;
        final Session owner;

        DataChannel() throws IOException {
            channel = channel(batch);
            owner = batch == null ? null : batch.session;
            // JSch cannot issue metadata requests while this channel owns an open file handle.
            if (batch != null) batch.clear();
        }

        void release(boolean complete) {
            if (complete && batch != null && metadata.get() == batch && batch.channel == null
                    && session == owner && channel.isConnected()) {
                batch.session = owner;
                batch.channel = channel;
            } else {
                done(channel);
            }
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
        return withMetadata(ChannelSftp::getHome);
    }

    @Override
    public String canonicalDirectory(String path) throws IOException {
        return withMetadata(c -> c.realpath(path));
    }

    @Override
    public List<RemoteEntry> list(String dir) throws IOException {
        return withMetadata(c -> {
            List<RemoteEntry> out = new ArrayList<>();
            for (Object o : c.ls(literal(dir))) {
                ChannelSftp.LsEntry e = (ChannelSftp.LsEntry) o;
                String n = e.getFilename();
                if (!Paths.isFileName(n)) continue;
                out.add(entry(c, Paths.join(dir, n), e.getAttrs()));
            }
            return out;
        });
    }

    @Override
    public RemoteEntry stat(String path) throws IOException {
        return withMetadata(c -> {
            try {
                return entry(c, path, c.lstat(literal(path)));
            } catch (SftpException e) {
                if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) return null;
                throw e;
            }
        });
    }

    private RemoteEntry entry(ChannelSftp channel, String path, SftpATTRS attrs) {
        RemoteEntry result = new RemoteEntry(Paths.name(path), path, attrs.isDir());
        result.link = attrs.isLink();
        result.size = attrs.getSize();
        result.mtime = attrs.getMTime() * 1000L;
        result.perms = attrs.getPermissionsString();
        if (result.link) {
            try {
                SftpATTRS target = channel.stat(literal(path));
                result.dir = target.isDir();
                result.size = target.getSize();
            } catch (SftpException e) {
                // Dangling links remain file entries and are never treated as directories for removal.
                MetadataBatch batch = metadata.get();
                if (e.id != ChannelSftp.SSH_FX_NO_SUCH_FILE && batch != null && batch.channel == channel) {
                    batch.discard = true;
                }
            }
        }
        return result;
    }

    @Override
    public void mkdir(String path) throws IOException {
        withMetadata(c -> {
            c.mkdir(path);
            return null;
        });
    }

    @Override
    public void rename(String from, String to) throws IOException {
        withMetadata(c -> {
            c.rename(literal(from), literal(to));
            return null;
        });
    }

    @Override public boolean supportsTimestamps() { return true; }

    @Override public void setModificationTime(String path, long millis) throws IOException {
        long seconds = millis / 1000;
        if (millis < 0 || seconds > 0xffffffffL) throw new IOException("SFTP 수정 시간 범위를 벗어났어요.");
        withMetadata(c -> {
            c.setMtime(literal(path), (int) seconds);
            return null;
        });
    }

    @Override
    public void deleteFile(String path) throws IOException {
        withMetadata(c -> {
            c.rm(literal(path));
            return null;
        });
    }

    @Override
    public void deleteEmptyDir(String path) throws IOException {
        withMetadata(c -> {
            c.rmdir(literal(path));
            return null;
        });
    }

    @Override
    public InputStream open(String path, long offset) throws IOException {
        DataChannel data = new DataChannel();
        boolean opened = false;
        try {
            InputStream in = data.channel.get(literal(path), (SftpProgressMonitor) null, offset);
            InputStream stream = new FilterInputStream(in) {
                private boolean eof, closed;

                @Override public int read() throws IOException {
                    int n = super.read();
                    if (n < 0) eof = true;
                    return n;
                }

                @Override public int read(byte[] bytes, int off, int len) throws IOException {
                    int n = super.read(bytes, off, len);
                    if (n < 0) eof = true;
                    return n;
                }

                @Override
                public void close() throws IOException {
                    if (closed) return;
                    closed = true;
                    boolean clean = false;
                    try {
                        super.close();
                        clean = eof;
                    } catch (IOException ignored) {
                        // channel is torn down below regardless
                    } finally {
                        data.release(clean);
                    }
                }
            };
            opened = true;
            return stream;
        } catch (SftpException e) {
            throw wrap(e);
        } finally {
            if (!opened) data.release(false);
        }
    }

    @Override
    public void upload(InputStream in, String path, final Progress progress) throws IOException {
        DataChannel data = new DataChannel();
        final boolean[] cancelled = {false};
        boolean complete = false;
        try {
            data.channel.put(in, literal(path), new SftpProgressMonitor() {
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
            complete = true;
        } catch (SftpException e) {
            if (cancelled[0]) throw new Cancelled();
            throw wrap(e);
        } finally {
            data.release(complete);
        }
    }

    @Override
    public void close() {
        Session current, pending;
        synchronized (sessionLock) {
            generation.incrementAndGet();
            current = session; pending = connectingSession;
            session = null;
            connectingSession = null;
        }
        if (current != null) current.disconnect();
        if (pending != null && pending != current) pending.disconnect();
    }

    private static class KbdUserInfo implements UserInfo, UIKeyboardInteractive {
        private final String secret;
        private final String endpoint;
        private final Server.HostKeys interaction;
        private boolean passwordRequested;
        private int challengeRounds;

        KbdUserInfo(String secret, String endpoint, Server.HostKeys interaction) {
            this.secret = secret;
            this.endpoint = endpoint;
            this.interaction = interaction;
        }

        @Override public String getPassphrase() { return null; }
        @Override public String getPassword() { return secret; }
        @Override public boolean promptPassword(String message) {
            if (passwordRequested || secret.isEmpty()) return false;
            passwordRequested = true;
            return true;
        }
        @Override public boolean promptPassphrase(String message) { return false; }
        @Override public boolean promptYesNo(String message) { return false; }
        @Override public void showMessage(String message) {}

        @Override
        public String[] promptKeyboardInteractive(String destination, String name, String instruction,
                                                  String[] prompt, boolean[] echo) {
            if (interaction == null || prompt == null || echo == null || prompt.length != echo.length
                    || prompt.length > 8 || ++challengeRounds > 5) return null;
            if (prompt.length == 0) return new String[0];
            return interaction.challenge(endpoint, name, instruction, prompt, echo);
        }
    }
}
