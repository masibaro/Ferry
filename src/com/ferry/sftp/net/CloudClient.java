package com.ferry.sftp.net;

import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.io.FilterInputStream;
import java.io.InputStream;

/** Shared OAuth2 refresh-token handling for the cloud-storage clients. */
abstract class CloudClient extends RemoteClient {
    protected final String clientId, clientSecret, refreshToken;
    private final String tokenUrl;
    private final Object tokenState = new Object(), refreshLock = new Object();
    private String accessToken;
    private long expiresAt;
    private boolean closed;

    CloudClient(String tokenUrl, String clientId, String clientSecret, String refreshToken) {
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret == null || clientSecret.isEmpty() ? null : clientSecret;
        this.refreshToken = refreshToken;
    }

    @Override public void connect() throws IOException {
        token();
    }

    JSONObject refresh() throws IOException {
        if (refreshToken == null || refreshToken.isEmpty()) {
            throw new IOException("계정이 연결되지 않았어요. 서버 편집에서 '계정 연결'을 눌러 주세요");
        }
        HttpURLConnection c = Http.open(tokenUrl, "POST");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try {
            return Http.json(Http.send(c, Http.bytes(Http.form("grant_type", "refresh_token",
                    "refresh_token", refreshToken, "client_id", clientId, "client_secret", clientSecret))));
        } catch (Http.StatusException e) {
            if (e.code == 400 || e.code == 401) {
                throw new IOException("계정 연결이 만료됐어요. 서버 편집에서 '계정 연결'을 다시 눌러 주세요", e);
            }
            throw e;
        }
    }

    @Override public boolean isConnected() {
        synchronized (tokenState) {
            return !closed && accessToken != null && System.currentTimeMillis() < expiresAt;
        }
    }

    protected String token() throws IOException {
        synchronized (tokenState) {
            checkOpen();
            if (isConnected()) return accessToken;
        }
        synchronized (refreshLock) {
            synchronized (tokenState) {
                checkOpen();
                if (isConnected()) return accessToken;
            }
            try {
                JSONObject response = refresh();
                String refreshed = response.getString("access_token");
                long seconds = Math.max(1, Math.min(86400, response.optLong("expires_in", 3600)) - 60);
                synchronized (tokenState) {
                    checkOpen();
                    accessToken = refreshed;
                    expiresAt = System.currentTimeMillis() + seconds * 1000;
                    return refreshed;
                }
            } catch (org.json.JSONException e) {
                throw new IOException("로그인 응답을 읽을 수 없어요", e);
            }
        }
    }

    private void checkOpen() throws IOException {
        if (closed) throw new IOException("클라우드 연결이 종료됐어요");
    }

    protected HttpURLConnection authed(String url, String method) throws IOException {
        return authed(url, method, token());
    }

    private static HttpURLConnection authed(String url, String method, String access) throws IOException {
        HttpURLConnection c = Http.open(url, method);
        c.setRequestProperty("Authorization", "Bearer " + access);
        return c;
    }

    protected String request(String url, String method, byte[] body, String contentType, boolean safe) throws IOException {
        for (int attempt = 0; ; attempt++) {
            String access = token();
            HttpURLConnection connection = authed(url, method, access);
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType);
            try {
                return Http.send(connection, body);
            } catch (Http.StatusException error) {
                if (!safe || attempt >= 2) throw error;
                if (error.code == 401) {
                    synchronized (tokenState) {
                        if (access.equals(accessToken)) accessToken = null;
                    }
                } else if (error.code == 429 || error.code == 503) {
                    try {
                        Thread.sleep(Math.min(5000, Math.max(error.retryAfterMillis, 500L << attempt)));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("클라우드 요청이 취소됐어요", interrupted);
                    }
                } else throw error;
            }
        }
    }

    protected static InputStream responseStream(HttpURLConnection connection, long offset) throws IOException {
        int status;
        try {
            status = connection.getResponseCode();
        } catch (IOException error) {
            connection.disconnect();
            throw error;
        }
        String range = connection.getHeaderField("Content-Range");
        if (status == 206
                && (range == null || !range.startsWith("bytes " + offset + "-"))) {
            connection.disconnect();
            throw new IOException("서버가 요청한 이어받기 위치와 다른 범위를 반환했어요");
        }
        InputStream source;
        try {
            source = connection.getInputStream();
        } catch (IOException error) {
            connection.disconnect();
            throw error;
        }
        try {
            if (status == 200 && offset > 0) DropboxClient.skip(source, offset);
            return new FilterInputStream(source) {
                @Override public void close() throws IOException {
                    try { super.close(); } finally { connection.disconnect(); }
                }
            };
        } catch (IOException error) {
            try { source.close(); } catch (IOException cleanup) { error.addSuppressed(cleanup); }
            connection.disconnect();
            throw error;
        }
    }

    @Override public void close() {
        synchronized (tokenState) {
            closed = true;
            accessToken = null;
        }
    }

    @Override public String home() {
        return "/";
    }
}
