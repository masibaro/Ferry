package com.ferry.sftp.net;

import java.util.UUID;

/** Connection profile. Plain POJO so the net layer stays free of Android classes. */
public class Server {
    public static final String SFTP = "sftp", FTP = "ftp", FTPS = "ftps", LOCAL = "local",
            DROPBOX = "dropbox", GDRIVE = "gdrive";
    public static final String LOCAL_ID = "local";

    public static Server local(String root) {
        Server s = new Server();
        s.id = LOCAL_ID;
        s.name = "내 휴대폰";
        s.protocol = LOCAL;
        s.startPath = root;
        return s;
    }

    public boolean isLocal() {
        return LOCAL.equals(protocol);
    }

    /** Cloud profiles keep the app key in {@code host}, the OAuth refresh token in {@code password}
     *  and the Google client secret in {@code passphrase}. */
    public boolean isCloud() {
        return DROPBOX.equals(protocol) || GDRIVE.equals(protocol);
    }

    public static String providerName(String protocol) {
        return DROPBOX.equals(protocol) ? "Dropbox" : GDRIVE.equals(protocol) ? "Google Drive" : protocol;
    }

    public String id = UUID.randomUUID().toString();
    public String name = "";
    public String protocol = SFTP;
    public String host = "";
    public int port = 22;
    public String user = "";
    public boolean useKey = false;
    public String password = "";
    public String keyText = "";
    public String passphrase = "";
    public String credentialsError;
    public String startPath = "";
    public String group = "";
    public int connectTimeoutSeconds = 15;
    public int readTimeoutSeconds = 30;
    public String ftpEncoding = "UTF-8";
    public boolean ftpPassive = true;
    /** New profiles disable SHA-1 RSA; Store explicitly preserves the old default on migration. */
    public boolean legacySshRsa;

    public int connectTimeoutMillis() {
        return Math.max(5, Math.min(120, connectTimeoutSeconds)) * 1000;
    }

    public int readTimeoutMillis() {
        return Math.max(5, Math.min(600, readTimeoutSeconds)) * 1000;
    }

    public static int defaultPort(String protocol) {
        return FTP.equals(protocol) || FTPS.equals(protocol) ? 21 : 22;
    }

    public String label() {
        if (name.isEmpty() && isCloud()) return providerName(protocol);
        return name.isEmpty() ? host : name;
    }

    public Server copy() {
        Server s = new Server();
        s.id = id; s.name = name; s.protocol = protocol; s.host = host; s.port = port;
        s.user = user; s.useKey = useKey; s.password = password; s.keyText = keyText;
        s.passphrase = passphrase; s.startPath = startPath;
        s.credentialsError = credentialsError;
        s.group = group; s.connectTimeoutSeconds = connectTimeoutSeconds;
        s.readTimeoutSeconds = readTimeoutSeconds; s.ftpEncoding = ftpEncoding;
        s.ftpPassive = ftpPassive; s.legacySshRsa = legacySshRsa;
        return s;
    }

    /** Pin storage and interactive authentication. Missing UI must fail closed on first contact. */
    public interface HostKeys {
        String get(String hostPort);
        void put(String hostPort, String fingerprint);
        default boolean confirm(String hostPort, String fingerprint) { return false; }
        default String[] challenge(String hostPort, String name, String instruction,
                                   String[] prompts, boolean[] echo) { return null; }
    }
}
