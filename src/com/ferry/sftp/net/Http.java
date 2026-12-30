package com.ferry.sftp.net;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Tiny HttpURLConnection helpers shared by the cloud clients. */
final class Http {
    private Http() {}

    static class StatusException extends IOException {
        final int code;
        final String body;
        long retryAfterMillis;

        StatusException(int code, String body) {
            super("서버 오류 " + code + summary(body));
            this.code = code;
            this.body = body;
        }

        private static String summary(String body) {
            if (body == null || body.isEmpty()) return "";
            return " · " + (body.length() > 160 ? body.substring(0, 160) : body);
        }
    }

    static HttpURLConnection open(String url, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(60000);
        c.setInstanceFollowRedirects(true);
        // HttpURLConnection rejects PATCH, so tunnel it through POST
        if ("PATCH".equals(method)) {
            c.setRequestMethod("POST");
            c.setRequestProperty("X-HTTP-Method-Override", "PATCH");
        } else {
            c.setRequestMethod(method);
        }
        return c;
    }

    static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream src = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = src.read(buf)) != -1) {
                if (out.size() + n > (4 << 20)) throw new IOException("클라우드 응답이 너무 커요");
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** Sends the optional body and returns the response body; throws StatusException on non-2xx. */
    static String send(HttpURLConnection c, byte[] body) throws IOException {
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(body.length);
                c.getOutputStream().write(body);
            }
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) return readAll(c.getInputStream());
            StatusException error = new StatusException(code, readAll(c.getErrorStream()));
            String delay = c.getHeaderField("Retry-After");
            if (delay != null) {
                try { error.retryAfterMillis = Math.max(0, Math.min(5, Long.parseLong(delay))) * 1000; }
                catch (NumberFormatException ignored) { /* HTTP-date falls back to bounded backoff. */ }
            }
            throw error;
        } finally {
            c.disconnect();
        }
    }

    static JSONObject json(String text) throws IOException {
        try {
            return text.isEmpty() ? new JSONObject() : new JSONObject(text);
        } catch (JSONException e) {
            throw new IOException("서버 응답을 읽을 수 없어요", e);
        }
    }

    static String form(String... kv) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] == null) continue;
            if (sb.length() > 0) sb.append('&');
            sb.append(enc(kv[i])).append('=').append(enc(kv[i + 1]));
        }
        return sb.toString();
    }

    static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }
}
