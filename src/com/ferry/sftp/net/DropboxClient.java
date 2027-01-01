package com.ferry.sftp.net;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class DropboxClient extends CloudClient {
    static final int CHUNK = 8 << 20;
    private final String api, content;

    public DropboxClient(String appKey, String refreshToken) {
        this("https://api.dropboxapi.com", "https://content.dropboxapi.com", appKey, refreshToken);
    }

    DropboxClient(String api, String content, String appKey, String refreshToken) {
        super(api + "/oauth2/token", appKey, null, refreshToken);
        this.api = api;
        this.content = content;
    }

    private static String p(String path) {
        return path == null || path.equals("/") ? "" : path;
    }

    JSONObject rpc(String endpoint, JSONObject arg) throws IOException {
        boolean safe = endpoint.startsWith("/2/files/list_folder") || endpoint.equals("/2/files/get_metadata");
        return Http.json(request(api + endpoint, "POST", Http.bytes(arg.toString()), "application/json", safe));
    }

    private static String argHeader(JSONObject o) {
        String s = o.toString();
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 0x80) sb.append(ch);
            else sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
        }
        return sb.toString();
    }

    private static boolean notFound(Http.StatusException e) {
        return e.code == 409 && e.body != null && e.body.contains("not_found");
    }

    private static RemoteEntry entry(JSONObject o) throws IOException {
        boolean dir = "folder".equals(o.optString(".tag"));
        RemoteEntry e = new RemoteEntry(o.optString("name"), o.optString("path_display"), dir);
        e.size = o.optLong("size");
        e.mtime = CloudDates.millis(o.optString("server_modified"));
        e.identity = o.optString("id");
        e.revision = o.optString("rev");
        return e;
    }

    @Override public List<RemoteEntry> list(String dir) throws IOException {
        List<RemoteEntry> out = new ArrayList<>();
        try {
            JSONObject r = rpc("/2/files/list_folder", new JSONObject().put("path", p(dir)).put("limit", 2000));
            while (true) {
                JSONArray a = r.optJSONArray("entries");
                for (int i = 0; a != null && i < a.length(); i++) out.add(entry(a.getJSONObject(i)));
                if (!r.optBoolean("has_more")) break;
                r = rpc("/2/files/list_folder/continue", new JSONObject().put("cursor", r.getString("cursor")));
            }
        } catch (Http.StatusException e) {
            if (notFound(e)) throw new IOException("폴더를 찾을 수 없어요", e);
            throw e;
        } catch (JSONException e) {
            throw new IOException("서버 응답을 읽을 수 없어요", e);
        }
        return out;
    }

    @Override public RemoteEntry stat(String path) throws IOException {
        if (p(path).isEmpty()) return new RemoteEntry("", "/", true);
        try {
            RemoteEntry entry = entry(rpc("/2/files/get_metadata", new JSONObject().put("path", path)));
            entry.path = path;
            return entry;
        } catch (Http.StatusException e) {
            if (notFound(e)) return null;
            throw e;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    @Override public void mkdir(String path) throws IOException {
        try {
            rpc("/2/files/create_folder_v2", new JSONObject().put("path", path).put("autorename", false));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    @Override public void rename(String from, String to) throws IOException {
        try {
            rpc("/2/files/move_v2", new JSONObject().put("from_path", from).put("to_path", to).put("autorename", false));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private void remove(String path, String revision) throws IOException {
        try {
            JSONObject arg = new JSONObject().put("path", path);
            if (revision != null) arg.put("parent_rev", revision);
            rpc("/2/files/delete_v2", arg);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    @Override public void deleteFile(String path) throws IOException {
        RemoteEntry current = stat(path);
        if (current == null || current.dir || current.revision.isEmpty()) {
            throw new IOException("안전하게 삭제할 파일을 확인할 수 없어요: " + path);
        }
        remove(path, current.revision);
    }

    @Override public void deleteFile(RemoteEntry expected) throws IOException {
        RemoteEntry current = stat(expected.path);
        if (current == null || current.dir || current.revision.isEmpty() || !sameEntry(current, expected)) {
            throw new IOException("삭제할 파일이 변경됐어요: " + expected.path);
        }
        remove(expected.path, current.revision);
    }

    @Override public boolean supportsEmptyDirectoryDelete() { return false; }

    @Override public void deleteEmptyDir(String path) throws IOException {
        throw new IOException("Dropbox는 비어 있을 때만 폴더를 삭제하는 기능을 지원하지 않아요");
    }

    @Override public void delete(RemoteEntry e) throws IOException {
        if (!e.dir) {
            deleteFile(e);
            return;
        }
        if (!sameEntry(stat(e.path), e)) throw new IOException("삭제할 폴더가 변경됐어요: " + e.path);
        remove(e.identity.isEmpty() ? e.path : e.identity, null);
    }

    @Override public InputStream open(String path, long offset) throws IOException {
        HttpURLConnection c = authed(content + "/2/files/download", "POST");
        try {
            c.setRequestProperty("Dropbox-API-Arg", argHeader(new JSONObject().put("path", path)));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
        int code = c.getResponseCode();
        if (code == 200 || code == 206) {
            return responseStream(c, offset);
        }
        String body = Http.readAll(c.getErrorStream());
        c.disconnect();
        throw new Http.StatusException(code, body);
    }

    static void skip(InputStream in, long n) throws IOException {
        while (n > 0) {
            long s = in.skip(n);
            if (s <= 0) {
                if (in.read() < 0) throw new java.io.EOFException("이어받을 위치보다 파일이 짧아요");
                s = 1;
            }
            n -= s;
        }
    }

    private String post(String endpoint, JSONObject arg, byte[] data, int len, Progress progress) throws IOException {
        HttpURLConnection c = authed(content + endpoint, "POST");
        c.setRequestProperty("Dropbox-API-Arg", argHeader(arg));
        c.setRequestProperty("Content-Type", "application/octet-stream");
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(len);
        try {
            OutputStream out = c.getOutputStream();
            for (int off = 0; off < len; off += 65536) {
                int n = Math.min(65536, len - off);
                out.write(data, off, n);
                if (progress != null && !progress.update(n)) throw new Cancelled();
            }
            out.flush();
            int code = c.getResponseCode();
            if (code >= 200 && code < 300) return Http.readAll(c.getInputStream());
            throw new Http.StatusException(code, Http.readAll(c.getErrorStream()));
        } finally {
            c.disconnect();
        }
    }

    private static int fill(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    @Override public void upload(InputStream src, String path, Progress progress) throws IOException {
        PushbackInputStream in = new PushbackInputStream(src, 1);
        byte[] buf = new byte[CHUNK];
        try {
            int n = fill(in, buf);
            boolean more = more(in);
            JSONObject commit = new JSONObject().put("path", path).put("mode", "add")
                    .put("autorename", false).put("mute", true);
            if (!more) {
                post("/2/files/upload", commit, buf, n, progress);
                return;
            }
            String session = Http.json(post("/2/files/upload_session/start", new JSONObject().put("close", false), buf, n, progress))
                    .getString("session_id");
            long offset = n;
            while (true) {
                n = fill(in, buf);
                more = more(in);
                JSONObject cursor = new JSONObject().put("session_id", session).put("offset", offset);
                if (!more) {
                    post("/2/files/upload_session/finish", new JSONObject().put("cursor", cursor).put("commit", commit),
                            buf, n, progress);
                    return;
                }
                post("/2/files/upload_session/append_v2", new JSONObject().put("cursor", cursor).put("close", false),
                        buf, n, progress);
                offset += n;
            }
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static boolean more(PushbackInputStream in) throws IOException {
        int b = in.read();
        if (b < 0) return false;
        in.unread(b);
        return true;
    }
}
