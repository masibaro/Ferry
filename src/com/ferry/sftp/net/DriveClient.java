package com.ferry.sftp.net;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.HttpURLConnection;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** Google Drive exposed as a path tree. Drive is id-based, so paths are resolved name by name and cached. */
public class DriveClient extends CloudClient {
    static final int CHUNK = 8 << 20;
    static final String FOLDER = "application/vnd.google-apps.folder";
    private static final String FIELDS = "id,name,mimeType,size,modifiedTime";
    private final String api, upload;
    private final Map<String, String> ids = new HashMap<>();

    public DriveClient(String clientId, String clientSecret, String refreshToken) {
        this("https://www.googleapis.com", "https://oauth2.googleapis.com/token", clientId, clientSecret, refreshToken);
    }

    DriveClient(String api, String tokenUrl, String clientId, String clientSecret, String refreshToken) {
        super(tokenUrl, clientId, clientSecret, refreshToken);
        this.api = api;
        this.upload = api;
    }

    private static String norm(String path) {
        if (path == null || path.isEmpty()) return "/";
        String s = path.startsWith("/") ? path : "/" + path;
        while (s.length() > 1 && s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private JSONObject call(String method, String url, JSONObject body) throws IOException {
        HttpURLConnection c = authed(url, method);
        byte[] data = null;
        if (body != null) {
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            data = Http.bytes(body.toString());
        }
        return Http.json(Http.send(c, data));
    }

    private static String quote(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private List<JSONObject> query(String q) throws IOException {
        List<JSONObject> out = new ArrayList<>();
        String page = null;
        try {
            do {
                String url = api + "/drive/v3/files?" + Http.form("q", q, "pageSize", "1000",
                        "fields", "nextPageToken,files(" + FIELDS + ")", "pageToken", page,
                        "supportsAllDrives", "true", "includeItemsFromAllDrives", "true");
                JSONObject r = call("GET", url, null);
                JSONArray a = r.optJSONArray("files");
                for (int i = 0; a != null && i < a.length(); i++) out.add(a.getJSONObject(i));
                page = r.has("nextPageToken") ? r.getString("nextPageToken") : null;
            } while (page != null);
        } catch (JSONException e) {
            throw new IOException("서버 응답을 읽을 수 없어요", e);
        }
        return out;
    }

    /** Returns the file id for a path or null when missing. */
    private String resolve(String path) throws IOException {
        String p = norm(path);
        if (p.equals("/")) return "root";
        String cached = ids.get(p);
        if (cached != null) return cached;
        String parent = resolve(Paths.parent(p));
        if (parent == null) return null;
        List<JSONObject> found = query("name = " + quote(Paths.name(p)) + " and " + quote(parent)
                + " in parents and trashed = false");
        if (found.isEmpty()) return null;
        String id = found.get(0).optString("id");
        ids.put(p, id);
        return id;
    }

    private String need(String path) throws IOException {
        String id = resolve(path);
        if (id == null) throw new IOException("항목을 찾을 수 없어요: " + Paths.name(norm(path)));
        return id;
    }

    private void forget(String path) {
        String p = norm(path);
        for (Iterator<String> it = ids.keySet().iterator(); it.hasNext(); ) {
            String k = it.next();
            if (k.equals(p) || k.startsWith(p + "/")) it.remove();
        }
    }

    private RemoteEntry entry(JSONObject o, String dir) {
        boolean folder = FOLDER.equals(o.optString("mimeType"));
        RemoteEntry e = new RemoteEntry(o.optString("name"), Paths.join(dir, o.optString("name")), folder);
        e.size = o.optLong("size");
        String when = o.optString("modifiedTime");
        if (when.length() >= 19) {
            try {
                SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
                f.setTimeZone(TimeZone.getTimeZone("UTC"));
                e.mtime = f.parse(when.substring(0, 19)).getTime() / 1000;
            } catch (ParseException ignored) {
                e.mtime = 0;
            }
        }
        return e;
    }

    @Override public List<RemoteEntry> list(String dir) throws IOException {
        String d = norm(dir);
        String id = need(d);
        List<RemoteEntry> out = new ArrayList<>();
        for (JSONObject o : query(quote(id) + " in parents and trashed = false")) {
            RemoteEntry e = entry(o, d);
            if (!e.name.isEmpty() && e.name.indexOf('/') < 0) {
                out.add(e);
                ids.put(norm(e.path), o.optString("id"));
            }
        }
        return out;
    }

    @Override public RemoteEntry stat(String path) throws IOException {
        String p = norm(path);
        if (p.equals("/")) return new RemoteEntry("", "/", true);
        String id = resolve(p);
        if (id == null) return null;
        try {
            return entry(call("GET", api + "/drive/v3/files/" + id + "?" + Http.form("fields", FIELDS,
                    "supportsAllDrives", "true"), null), Paths.parent(p));
        } catch (Http.StatusException e) {
            if (e.code == 404) {
                forget(p);
                return null;
            }
            throw e;
        }
    }

    @Override public void mkdir(String path) throws IOException {
        String p = norm(path);
        if (resolve(p) != null) throw new IOException("이미 있는 이름이에요: " + Paths.name(p));
        try {
            JSONObject o = call("POST", api + "/drive/v3/files?supportsAllDrives=true&fields=id", new JSONObject()
                    .put("name", Paths.name(p)).put("mimeType", FOLDER)
                    .put("parents", new JSONArray().put(need(Paths.parent(p)))));
            ids.put(p, o.optString("id"));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    @Override public void rename(String from, String to) throws IOException {
        String f = norm(from), t = norm(to);
        String id = need(f);
        if (resolve(t) != null) throw new IOException("이미 있는 이름이에요: " + Paths.name(t));
        String oldParent = need(Paths.parent(f)), newParent = need(Paths.parent(t));
        try {
            call("PATCH", api + "/drive/v3/files/" + id + "?" + Http.form("supportsAllDrives", "true",
                    "addParents", newParent.equals(oldParent) ? null : newParent,
                    "removeParents", newParent.equals(oldParent) ? null : oldParent, "fields", "id"),
                    new JSONObject().put("name", Paths.name(t)));
        } catch (JSONException e) {
            throw new IOException(e);
        }
        forget(f);
        forget(t);
    }

    private void remove(String path) throws IOException {
        String id = need(path);
        HttpURLConnection c = authed(api + "/drive/v3/files/" + id + "?supportsAllDrives=true", "DELETE");
        Http.send(c, null);
        forget(path);
    }

    @Override public void deleteFile(String path) throws IOException { remove(path); }

    @Override public void deleteEmptyDir(String path) throws IOException { remove(path); }

    @Override public void delete(RemoteEntry e) throws IOException { remove(e.path); }

    @Override public InputStream open(String path, long offset) throws IOException {
        String id = need(path);
        RemoteEntry e = stat(path);
        if (e != null && e.dir) throw new IOException("폴더는 열 수 없어요");
        HttpURLConnection c = authed(api + "/drive/v3/files/" + id + "?alt=media&supportsAllDrives=true", "GET");
        if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
        int code = c.getResponseCode();
        if (code == 200 || code == 206) {
            InputStream in = c.getInputStream();
            if (code == 200 && offset > 0) DropboxClient.skip(in, offset);
            return in;
        }
        String body = Http.readAll(c.getErrorStream());
        c.disconnect();
        if (code == 403 && body.contains("fileNotDownloadable")) {
            throw new IOException("Google 문서·스프레드시트는 내려받을 수 없어요 (PDF 등으로 내보낸 파일만 가능)");
        }
        throw new Http.StatusException(code, body);
    }

    @Override public void upload(InputStream src, String path, Progress progress) throws IOException {
        String p = norm(path);
        if (resolve(p) != null) throw new IOException("이미 있는 이름이에요: " + Paths.name(p));
        String parent = need(Paths.parent(p));
        String session;
        try {
            HttpURLConnection c = authed(upload + "/upload/drive/v3/files?uploadType=resumable&supportsAllDrives=true&fields=id", "POST");
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            c.setRequestProperty("X-Upload-Content-Type", Paths.mime(Paths.name(p)));
            c.setDoOutput(true);
            byte[] meta = Http.bytes(new JSONObject().put("name", Paths.name(p))
                    .put("parents", new JSONArray().put(parent)).toString());
            c.setFixedLengthStreamingMode(meta.length);
            c.getOutputStream().write(meta);
            int code = c.getResponseCode();
            if (code != 200) throw new Http.StatusException(code, Http.readAll(c.getErrorStream()));
            session = c.getHeaderField("Location");
            c.disconnect();
            if (session == null) throw new IOException("업로드 위치를 받지 못했어요");
        } catch (JSONException e) {
            throw new IOException(e);
        }
        PushbackInputStream in = new PushbackInputStream(src, 1);
        byte[] buf = new byte[CHUNK];
        long start = 0;
        while (true) {
            int n = 0;
            while (n < buf.length) {
                int r = in.read(buf, n, buf.length - n);
                if (r < 0) break;
                n += r;
            }
            boolean last = true;
            int b = in.read();
            if (b >= 0) {
                in.unread(b);
                last = false;
            }
            HttpURLConnection c = authed(session, "PUT");
            String range = n == 0 ? "bytes */" + start
                    : "bytes " + start + "-" + (start + n - 1) + "/" + (last ? String.valueOf(start + n) : "*");
            c.setRequestProperty("Content-Range", range);
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(n);
            try {
                OutputStream out = c.getOutputStream();
                for (int off = 0; off < n; off += 65536) {
                    int len = Math.min(65536, n - off);
                    out.write(buf, off, len);
                    if (progress != null && !progress.update(len)) throw new Cancelled();
                }
                out.flush();
                int code = c.getResponseCode();
                if (last) {
                    if (code != 200 && code != 201) throw new Http.StatusException(code, Http.readAll(c.getErrorStream()));
                    return;
                }
                if (code != 308) throw new Http.StatusException(code, Http.readAll(c.getErrorStream()));
            } finally {
                c.disconnect();
            }
            start += n;
        }
    }

    @Override public void close() {
        super.close();
        ids.clear();
    }
}
