package com.ferry.sftp.net;

import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** Authorization-code + PKCE flow using a loopback redirect, so no per-app manifest entries are needed. */
public final class OAuth {
    public static final int PORT = 53682;
    public static final String REDIRECT = "http://127.0.0.1:" + PORT + "/";

    private OAuth() {}

    public static final class Session {
        public final String verifier, state, url;
        final String protocol, clientId, clientSecret;
        private volatile ServerSocket socket;
        private volatile boolean cancelled;

        /** Stops a pending {@link #awaitCode} and frees the loopback port. */
        public void cancel() {
            cancelled = true;
            ServerSocket sock = socket;
            if (sock != null) {
                try {
                    sock.close();
                } catch (IOException ignored) {
                    // already closed
                }
            }
        }

        public boolean isCancelled() {
            return cancelled;
        }

        Session(String protocol, String clientId, String clientSecret, String verifier, String state, String url) {
            this.protocol = protocol;
            this.clientId = clientId;
            this.clientSecret = clientSecret;
            this.verifier = verifier;
            this.state = state;
            this.url = url;
        }
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return b64(b);
    }

    private static String b64(byte[] b) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static Session begin(String protocol, String clientId, String clientSecret) {
        return begin(protocol, clientId, clientSecret, null);
    }

    /** {@code role} ("personal" or "work") only applies to Dropbox and pins which account type signs in. */
    public static Session begin(String protocol, String clientId, String clientSecret, String role) {
        String verifier = random(48), state = random(16);
        String challenge;
        try {
            challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        String url;
        if (Server.DROPBOX.equals(protocol)) {
            url = "https://www.dropbox.com/oauth2/authorize?" + Http.form("client_id", clientId,
                    "response_type", "code", "redirect_uri", REDIRECT, "state", state,
                    "code_challenge", challenge, "code_challenge_method", "S256", "token_access_type", "offline", "require_role", role);
        } else {
            url = "https://accounts.google.com/o/oauth2/v2/auth?" + Http.form("client_id", clientId,
                    "response_type", "code", "redirect_uri", REDIRECT, "state", state,
                    "scope", "https://www.googleapis.com/auth/drive", "access_type", "offline", "prompt", "consent",
                    "code_challenge", challenge, "code_challenge_method", "S256");
        }
        return new Session(protocol, clientId, clientSecret, verifier, state, url);
    }

    /** Listens on the loopback port for the browser redirect and returns the authorization code. */
    public static String awaitCode(Session s, int port, long timeoutMs) throws IOException {
        long end = System.currentTimeMillis() + timeoutMs;
        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4);
            s.socket = server;
            if (s.cancelled) server.close();
            while (true) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) throw new IOException("로그인 시간이 지났어요");
                server.setSoTimeout((int) left);
                try (Socket sock = server.accept()) {
                    sock.setSoTimeout(5000);
                    String line = readLine(sock.getInputStream());
                    String[] parts = line.split(" ");
                    if (parts.length < 2 || !parts[1].startsWith("/?")) {
                        reply(sock, 404, "Not found");
                        continue;
                    }
                    String code = null, state = null, error = null;
                    for (String kv : parts[1].substring(2).split("&")) {
                        int i = kv.indexOf('=');
                        if (i < 0) continue;
                        String v = java.net.URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                        String k = kv.substring(0, i);
                        if (k.equals("code")) code = v;
                        else if (k.equals("state")) state = v;
                        else if (k.equals("error")) error = v;
                    }
                    if (!s.state.equals(state)) {
                        reply(sock, 400, "Invalid state");
                        continue;
                    }
                    if (code == null) {
                        reply(sock, 200, "로그인이 취소됐어요. Ferry 앱으로 돌아가세요.");
                        throw new IOException("로그인이 취소됐어요" + (error == null ? "" : " (" + error + ")"));
                    }
                    reply(sock, 200, "연결됐어요. 이제 Ferry 앱으로 돌아가세요.");
                    return code;
                } catch (SocketTimeoutException e) {
                    if (System.currentTimeMillis() >= end) throw new IOException("로그인 시간이 지났어요", e);
                }
            }
        }
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) >= 0 && c != '\n' && sb.length() < 4096) sb.append((char) c);
        return sb.toString().trim();
    }

    private static void reply(Socket sock, int status, String message) throws IOException {
        byte[] body = ("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'>"
                + "<body style='font-family:sans-serif;text-align:center;padding:48px 16px'><h3>Ferry</h3><p>"
                + message + "</p>").getBytes(StandardCharsets.UTF_8);
        OutputStream out = sock.getOutputStream();
        out.write(("HTTP/1.1 " + status + " OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    /** Exchanges the code and returns the refresh token. */
    public static String exchange(Session s, String code) throws IOException {
        return exchange(s, code, Server.DROPBOX.equals(s.protocol)
                ? "https://api.dropboxapi.com/oauth2/token" : "https://oauth2.googleapis.com/token");
    }

    static String exchange(Session s, String code, String tokenUrl) throws IOException {
        HttpURLConnection c = Http.open(tokenUrl, "POST");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        String body = Http.form("grant_type", "authorization_code", "code", code, "redirect_uri", REDIRECT,
                "client_id", s.clientId, "client_secret", s.clientSecret == null || s.clientSecret.isEmpty() ? null : s.clientSecret,
                "code_verifier", s.verifier);
        try {
            JSONObject o = Http.json(Http.send(c, Http.bytes(body)));
            String refresh = o.optString("refresh_token");
            if (refresh.isEmpty()) throw new IOException("갱신 토큰을 받지 못했어요. 앱 설정(오프라인 접근)을 확인하세요");
            return refresh;
        } catch (Http.StatusException e) {
            throw new IOException("로그인 코드를 확인하지 못했어요 · " + e.getMessage(), e);
        }
    }
}
