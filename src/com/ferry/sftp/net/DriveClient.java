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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Google Drive exposed as a path tree. Mutations resolve the current name and parent chain. */
public class DriveClient extends CloudClient {
    static final int CHUNK = 8 << 20;
    static final String FOLDER = "application/vnd.google-apps.folder";
    private static final String FIELDS = "id,name,mimeType,size,modifiedTime,version,trashed";
    private final String api, upload;
    private static final Pattern ALIAS = Pattern.compile("^(.*) \\[Drive ([A-Za-z0-9_-]+)\\](\\.[^.]*)?$");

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

    JSONObject call(String method, String url, JSONObject body) throws IOException {
        byte[] data = null;
        if (body != null) {
            data = Http.bytes(body.toString());
        }
        return Http.json(request(url, method, data, body == null ? null : "application/json; charset=UTF-8",
                "GET".equals(method)));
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

    private JSONObject resolve(String path) throws IOException {
        String parent = "root";
        List<String> chain = Paths.chain(path);
        JSONObject entry = null;
        for (int i = 1; i < chain.size(); i++) {
            entry = resolveChild(parent, Paths.name(chain.get(i)));
            if (entry == null) return null;
            if (i < chain.size() - 1 && !FOLDER.equals(entry.optString("mimeType"))) return null;
            parent = id(entry);
        }
        return entry;
    }

    private JSONObject resolveChild(String parent, String name) throws IOException {
        Matcher alias = ALIAS.matcher(name);
        boolean mayBeAlias = alias.matches();
        String names = "name = " + quote(name);
        if (mayBeAlias) {
            String nativeName = alias.group(1) + (alias.group(3) == null ? "" : alias.group(3));
            names = "(" + names + " or name = " + quote(nativeName) + ")";
        }
        JSONObject match = null;
        for (JSONObject candidate : query(names + " and " + quote(parent) + " in parents and trashed = false")) {
            if (candidate.optBoolean("trashed")) continue;
            if (!name.equals(candidate.optString("name"))
                    && (!mayBeAlias || !name.equals(aliasName(candidate)))) continue;
            if (match != null) throw new IOException("같은 이름의 Drive 파일이 여러 개예요. 폴더를 새로고침해 구분된 항목을 선택하세요.");
            match = candidate;
        }
        return match;
    }

    private static String id(JSONObject entry) throws IOException {
        String value = entry.optString("id");
        if (!value.matches("[A-Za-z0-9_-]+")) throw new IOException("Drive 파일 식별자가 올바르지 않아요");
        return value;
    }

    private static String aliasName(JSONObject entry) throws IOException {
        String name = entry.optString("name");
        int dot = FOLDER.equals(entry.optString("mimeType")) ? -1 : name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        return stem + " [Drive " + id(entry) + "]" + extension;
    }

    private JSONObject need(String path) throws IOException {
        JSONObject entry = resolve(path);
        if (entry == null) throw new IOException("항목을 찾을 수 없어요: " + Paths.name(norm(path)));
        return entry;
    }

    private String directoryId(String path) throws IOException {
        if (norm(path).equals("/")) return "root";
        JSONObject entry = need(path);
        if (!FOLDER.equals(entry.optString("mimeType"))) throw new IOException("폴더를 찾을 수 없어요: " + path);
        return id(entry);
    }

    private RemoteEntry entry(JSONObject o, String dir) throws IOException {
        boolean folder = FOLDER.equals(o.optString("mimeType"));
        RemoteEntry e = new RemoteEntry(o.optString("name"), Paths.join(dir, o.optString("name")), folder);
        e.size = o.optLong("size");
        e.mtime = CloudDates.millis(o.optString("modifiedTime"));
        e.identity = id(o);
        e.revision = o.optString("version");
        return e;
    }

    @Override public List<RemoteEntry> list(String dir) throws IOException {
        String d = norm(dir);
        String id = directoryId(d);
        List<RemoteEntry> out = new ArrayList<>();
        Set<String> paths = new HashSet<>();
        List<JSONObject> items = query(quote(id) + " in parents and trashed = false");
        Map<String, Integer> names = new HashMap<>();
        for (JSONObject item : items) names.merge(item.optString("name"), 1, Integer::sum);
        for (JSONObject o : items) {
            if (o.optBoolean("trashed")) continue;
            RemoteEntry e = entry(o, d);
            if (Paths.isFileName(e.name)) {
                if (names.get(e.name) > 1) {
                    e.name = aliasName(o);
                    e.path = Paths.join(d, e.name);
                }
                if (!paths.add(e.path)) throw new IOException("Drive 파일의 표시 이름을 구분할 수 없어요. 파일 이름을 바꾼 뒤 다시 시도하세요.");
                out.add(e);
            }
        }
        return out;
    }

    @Override public RemoteEntry stat(String path) throws IOException {
        String p = norm(path);
        if (p.equals("/")) return new RemoteEntry("", "/", true);
        JSONObject item = resolve(p);
        return item == null ? null : entryAt(item, p);
    }

    private RemoteEntry entryAt(JSONObject item, String path) throws IOException {
        RemoteEntry entry = entry(item, Paths.parent(path));
        entry.path = path;
        entry.name = Paths.name(path);
        return entry;
    }

    @Override public void mkdir(String path) throws IOException {
        String p = norm(path);
        String parent = directoryId(Paths.parent(p)), name = Paths.name(p);
        if (resolveChild(parent, name) != null) throw new IOException("이미 있는 이름이에요: " + name);
        try {
            call("POST", api + "/drive/v3/files?supportsAllDrives=true&fields=id", new JSONObject()
                    .put("name", name).put("mimeType", FOLDER).put("parents", new JSONArray().put(parent)));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    @Override public void rename(String from, String to) throws IOException {
        renameToAbsent(from, to, null);
    }

    @Override public void renameToAbsent(String from, String to, RemoteEntry expected) throws IOException {
        String f = norm(from), t = norm(to);
        String sourceDirectory = Paths.parent(f), targetDirectory = Paths.parent(t);
        String oldParent = directoryId(sourceDirectory);
        String newParent = targetDirectory.equals(sourceDirectory) ? oldParent : directoryId(targetDirectory);
        if (resolveChild(newParent, Paths.name(t)) != null) throw new IOException("이미 있는 이름이에요: " + Paths.name(t));
        JSONObject source = resolveChild(oldParent, Paths.name(f));
        if (source == null) throw new IOException("이름을 바꿀 항목을 찾을 수 없어요: " + f);
        if (expected != null && !sameEntry(entryAt(source, f), expected)) {
            throw new IOException("이름을 바꿀 항목이 변경됐어요: " + f);
        }
        try {
            call("PATCH", api + "/drive/v3/files/" + id(source) + "?" + Http.form("supportsAllDrives", "true",
                    "addParents", newParent.equals(oldParent) ? null : newParent,
                    "removeParents", newParent.equals(oldParent) ? null : oldParent, "fields", "id"),
                    new JSONObject().put("name", Paths.name(t)));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private void remove(JSONObject item) throws IOException {
        call("DELETE", api + "/drive/v3/files/" + id(item) + "?supportsAllDrives=true", null);
    }

    @Override public void deleteFile(String path) throws IOException {
        JSONObject item = need(path);
        if (FOLDER.equals(item.optString("mimeType"))) throw new IOException("파일이 아닌 항목은 삭제하지 않았어요: " + path);
        remove(item);
    }

    @Override public void deleteFile(RemoteEntry expected) throws IOException {
        JSONObject item = need(expected.path);
        RemoteEntry current = entryAt(item, expected.path);
        if (current.dir || !sameEntry(current, expected)) throw new IOException("삭제할 파일이 변경됐어요: " + expected.path);
        remove(item);
    }

    @Override public boolean supportsEmptyDirectoryDelete() { return false; }

    @Override public void deleteEmptyDir(String path) throws IOException {
        throw new IOException("Drive는 비어 있을 때만 폴더를 삭제하는 기능을 지원하지 않아요");
    }

    @Override public void delete(RemoteEntry e) throws IOException {
        JSONObject item = need(e.path);
        if (!sameEntry(entryAt(item, e.path), e)) throw new IOException("삭제할 항목이 변경됐어요: " + e.path);
        remove(item);
    }

    @Override public InputStream open(String path, long offset) throws IOException {
        JSONObject item = need(path);
        if (FOLDER.equals(item.optString("mimeType"))) throw new IOException("폴더는 열 수 없어요");
        HttpURLConnection c = authed(api + "/drive/v3/files/" + id(item) + "?alt=media&supportsAllDrives=true", "GET");
        if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
        int code = c.getResponseCode();
        if (code == 200 || code == 206) {
            return responseStream(c, offset);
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
        String parent = directoryId(Paths.parent(p)), name = Paths.name(p);
        if (resolveChild(parent, name) != null) throw new IOException("이미 있는 이름이에요: " + name);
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
}
