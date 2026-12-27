package com.ferry.sftp.net;

import org.json.JSONObject;

import java.io.IOException;
import java.net.HttpURLConnection;

/** Shared OAuth2 refresh-token handling for the cloud-storage clients. */
abstract class CloudClient extends RemoteClient {
    protected final String clientId, clientSecret, refreshToken;
    private final String tokenUrl;
    private String accessToken;
    private long expiresAt;

    CloudClient(String tokenUrl, String clientId, String clientSecret, String refreshToken) {
        this.tokenUrl = tokenUrl;
        this.clientId = clientId;
        this.clientSecret = clientSecret == null || clientSecret.isEmpty() ? null : clientSecret;
        this.refreshToken = refreshToken;
    }

    @Override public void connect() throws IOException {
        if (refreshToken == null || refreshToken.isEmpty()) {
            throw new IOException("계정이 연결되지 않았어요. 서버 편집에서 '계정 연결'을 눌러 주세요");
        }
        HttpURLConnection c = Http.open(tokenUrl, "POST");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        try {
            JSONObject o = Http.json(Http.send(c, Http.bytes(Http.form("grant_type", "refresh_token",
                    "refresh_token", refreshToken, "client_id", clientId, "client_secret", clientSecret))));
            accessToken = o.getString("access_token");
            expiresAt = System.currentTimeMillis() + Math.max(60, o.optLong("expires_in", 3600) - 60) * 1000;
        } catch (Http.StatusException e) {
            accessToken = null;
            if (e.code == 400 || e.code == 401) {
                throw new IOException("계정 연결이 만료됐어요. 서버 편집에서 '계정 연결'을 다시 눌러 주세요", e);
            }
            throw e;
        } catch (org.json.JSONException e) {
            throw new IOException("로그인 응답을 읽을 수 없어요", e);
        }
    }

    @Override public boolean isConnected() {
        return accessToken != null && System.currentTimeMillis() < expiresAt;
    }

    protected synchronized String token() throws IOException {
        if (!isConnected()) connect();
        return accessToken;
    }

    protected HttpURLConnection authed(String url, String method) throws IOException {
        HttpURLConnection c = Http.open(url, method);
        c.setRequestProperty("Authorization", "Bearer " + token());
        return c;
    }

    @Override public void close() {
        accessToken = null;
    }

    @Override public String home() {
        return "/";
    }
}
