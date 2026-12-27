package com.ferry.sftp;

import android.content.Context;
import android.content.SharedPreferences;

import com.ferry.sftp.net.Server;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class Store implements Server.HostKeys {
    static class Fav {
        String serverId, path, name;
    }

    private static Store instance;
    private final SharedPreferences sp;

    private Store(Context c) {
        sp = c.getApplicationContext().getSharedPreferences("ferry", Context.MODE_PRIVATE);
        recoverTransfers();
    }

    static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c);
        return instance;
    }

    // ---- servers ----

    private static final int SERVER_BACKUP_LIMIT = 1024 * 1024;
    private static final String SERVER_BACKUP_FORMAT = "ferry-server-list";

    synchronized byte[] exportServers() throws IOException, JSONException {
        JSONArray saved = new JSONArray(sp.getString("servers", "[]"));
        JSONArray profiles = new JSONArray();
        for (int i = 0; i < saved.length(); i++) profiles.put(portableProfile(saved.getJSONObject(i)));
        if (profiles.length() == 0) throw new IOException("내보낼 서버가 없어요.");
        byte[] data = new JSONObject().put("format", SERVER_BACKUP_FORMAT).put("version", 1)
                .put("servers", profiles).toString(2).getBytes(StandardCharsets.UTF_8);
        if (data.length > SERVER_BACKUP_LIMIT) throw new IOException("서버 목록이 너무 커요 (최대 1 MB).");
        return data;
    }

    int importServers(InputStream input) throws IOException, JSONException {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = input.read(buf)) != -1;) {
            if (data.size() + n > SERVER_BACKUP_LIMIT) throw new IOException("설정 파일이 너무 커요 (최대 1 MB).");
            data.write(buf, 0, n);
        }
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data.toByteArray())).toString();
        JSONObject backup = new JSONObject(text);
        if (!SERVER_BACKUP_FORMAT.equals(backup.opt("format")) || !Integer.valueOf(1).equals(backup.opt("version"))) {
            throw new IOException("지원하는 Ferry 서버 설정 파일이 아니에요.");
        }
        JSONArray profiles = backup.getJSONArray("servers");
        List<JSONObject> validated = new ArrayList<>();
        for (int i = 0; i < profiles.length(); i++) validated.add(portableProfile(profiles.getJSONObject(i)));
        return mergeServerProfiles(validated);
    }

    private synchronized int mergeServerProfiles(List<JSONObject> profiles) throws IOException, JSONException {
        JSONArray saved = new JSONArray(sp.getString("servers", "[]"));
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < saved.length(); i++) ids.add(saved.getJSONObject(i).getString("id"));
        int added = 0;
        for (JSONObject profile : profiles) {
            if (ids.add(profile.getString("id"))) {
                saved.put(profile);
                added++;
            }
        }
        if (added > 0 && !sp.edit().putString("servers", saved.toString()).commit()) {
            throw new IOException("서버 목록을 저장하지 못했어요.");
        }
        return added;
    }

    private static JSONObject portableProfile(JSONObject profile) throws IOException, JSONException {
        JSONObject out = new JSONObject();
        for (String field : new String[]{"id", "name", "protocol", "host", "user", "startPath"}) {
            Object value = profile.get(field);
            if (!(value instanceof String)) throw new IOException("서버 설정 항목이 올바르지 않아요.");
            out.put(field, value);
        }
        String id = out.getString("id");
        try {
            if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new IOException("서버 식별자가 올바르지 않아요.");
        }
        String protocol = out.getString("protocol");
        boolean cloud = Server.DROPBOX.equals(protocol) || Server.GDRIVE.equals(protocol);
        if (!cloud && !Server.SFTP.equals(protocol) && !Server.FTP.equals(protocol) && !Server.FTPS.equals(protocol)) {
            throw new IOException("지원하지 않는 서버 유형이 포함돼 있어요.");
        }
        Object port = profile.get("port");
        Object key = profile.get("useKey");
        if (!(port instanceof Integer) || !(key instanceof Boolean) || out.getString("host").trim().isEmpty()
                || (cloud ? (int) port != 0 : (int) port < 1 || (int) port > 65535)
                || ((boolean) key && !Server.SFTP.equals(protocol))) {
            throw new IOException("서버 연결 설정이 올바르지 않아요.");
        }
        return out.put("port", port).put("useKey", key);
    }

    synchronized List<Server> servers() {
        List<Server> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("servers", "[]"));
            boolean migrated = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Server s = new Server();
                s.id = o.getString("id");
                s.name = o.optString("name");
                s.protocol = o.optString("protocol", Server.SFTP);
                s.host = o.optString("host");
                s.port = o.optInt("port", 22);
                s.user = o.optString("user");
                s.useKey = o.optBoolean("useKey");
                try {
                    s.password = Crypto.decrypt(o.optString("password"));
                    s.keyText = Crypto.decrypt(o.optString("key"));
                    s.passphrase = Crypto.decrypt(o.optString("passphrase"));
                    if (Crypto.isLegacy(o.optString("password")) || Crypto.isLegacy(o.optString("key"))
                            || Crypto.isLegacy(o.optString("passphrase"))) {
                        JSONObject encrypted = new JSONObject(o.toString());
                        writeCredentials(encrypted, s);
                        a.put(i, encrypted);
                        migrated = true;
                    }
                } catch (IllegalStateException e) {
                    s.credentialsError = e.getMessage();
                    android.util.Log.w("Ferry", "Credential storage unavailable");
                }
                s.startPath = o.optString("startPath");
                out.add(s);
            }
            if (migrated) writeServers(a);
        } catch (JSONException e) {
            android.util.Log.w("Ferry", "Could not read server profiles", e);
        }
        return out;
    }

    synchronized Server server(String id) {
        if (Server.LOCAL_ID.equals(id)) return Server.local(android.os.Environment.getExternalStorageDirectory().getPath());
        for (Server s : servers()) if (s.id.equals(id)) return s;
        return null;
    }

    synchronized void saveServer(Server s) {
        try {
            JSONArray all = new JSONArray(sp.getString("servers", "[]"));
            JSONObject o = new JSONObject();
            o.put("id", s.id);
            o.put("name", s.name);
            o.put("protocol", s.protocol);
            o.put("host", s.host);
            o.put("port", s.port);
            o.put("user", s.user);
            o.put("useKey", s.useKey);
            o.put("startPath", s.startPath);
            writeCredentials(o, s);
            for (int i = 0; i < all.length(); i++) {
                if (all.getJSONObject(i).getString("id").equals(s.id)) {
                    all.put(i, o);
                    writeServers(all);
                    return;
                }
            }
            writeServers(all.put(o));
        } catch (JSONException e) {
            throw new IllegalStateException("서버 목록을 읽거나 저장할 수 없어요", e);
        }
    }

    synchronized void deleteServer(String id) {
        try {
            JSONArray all = new JSONArray(sp.getString("servers", "[]"));
            for (int i = all.length() - 1; i >= 0; i--) {
                if (all.getJSONObject(i).getString("id").equals(id)) all.remove(i);
            }
            writeServers(all);
        } catch (JSONException e) {
            throw new IllegalStateException("서버 정보를 삭제할 수 없어요", e);
        }
        List<Fav> favs = favorites();
        for (int i = favs.size() - 1; i >= 0; i--) if (favs.get(i).serverId.equals(id)) favs.remove(i);
        writeFavs(favs);
    }

    private static void writeCredentials(JSONObject o, Server s) throws JSONException {
        o.put("password", Crypto.encrypt(s.password));
        o.put("key", Crypto.encrypt(s.keyText));
        o.put("passphrase", Crypto.encrypt(s.passphrase));
    }

    private void writeServers(JSONArray servers) {
        sp.edit().putString("servers", servers.toString()).apply();
    }

    // ---- favorites ----

    synchronized List<Fav> favorites() {
        List<Fav> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString("favs", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Fav f = new Fav();
                f.serverId = o.getString("serverId");
                f.path = o.getString("path");
                f.name = o.optString("name");
                out.add(f);
            }
        } catch (JSONException ignored) {
            // corrupted -> empty
        }
        return out;
    }

    synchronized List<Fav> favorites(String serverId) {
        List<Fav> out = new ArrayList<>();
        for (Fav f : favorites()) if (f.serverId.equals(serverId)) out.add(f);
        return out;
    }

    synchronized boolean isFavorite(String serverId, String path) {
        for (Fav f : favorites()) if (f.serverId.equals(serverId) && f.path.equals(path)) return true;
        return false;
    }

    /** @return true when the path is a favorite after the call. */
    synchronized boolean toggleFavorite(String serverId, String path, String name) {
        List<Fav> all = favorites();
        for (int i = 0; i < all.size(); i++) {
            Fav f = all.get(i);
            if (f.serverId.equals(serverId) && f.path.equals(path)) {
                all.remove(i);
                writeFavs(all);
                return false;
            }
        }
        Fav f = new Fav();
        f.serverId = serverId;
        f.path = path;
        f.name = name;
        all.add(f);
        writeFavs(all);
        return true;
    }

    private void writeFavs(List<Fav> all) {
        JSONArray a = new JSONArray();
        try {
            for (Fav f : all) {
                JSONObject o = new JSONObject();
                o.put("serverId", f.serverId);
                o.put("path", f.path);
                o.put("name", f.name);
                a.put(o);
            }
        } catch (JSONException ignored) {
            // constant keys
        }
        sp.edit().putString("favs", a.toString()).apply();
    }

    // ---- transfer history ----

    static class Rec {
        static final String DONE = "done", FAILED = "failed", CANCELLED = "cancelled",
                INTERRUPTED = "interrupted", QUEUED = "queued", RUNNING = "running";
        String id = "", title = "", server = "", name = "", status = DONE, error = "";
        int count = 1;
        int fileCount;
        final List<String> files = new ArrayList<>();
        long bytes, time, duration;
    }

    private static final int HISTORY_MAX = 200;
    static final int TRANSFER_FILE_LIMIT = 500;
    private static final String HISTORY = "history", WORK = "transfer_work";
    private long historyRevision;

    synchronized List<Rec> history() {
        return readRecords(HISTORY);
    }

    synchronized long historyRevision() {
        return historyRevision;
    }

    private List<Rec> readRecords(String key) {
        List<Rec> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(sp.getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                Rec r = new Rec();
                r.id = o.optString("id");
                r.title = o.optString("title");
                r.server = o.optString("server");
                r.name = o.optString("name");
                r.status = o.optString("status", Rec.DONE);
                r.error = o.optString("error");
                r.count = o.optInt("count", 1);
                r.fileCount = o.optInt("fileCount");
                JSONArray files = o.optJSONArray("files");
                if (files != null) for (int j = 0; j < Math.min(files.length(), TRANSFER_FILE_LIMIT); j++) {
                    r.files.add(files.getString(j));
                }
                r.bytes = o.optLong("bytes");
                r.time = o.optLong("time");
                r.duration = o.optLong("duration");
                out.add(r);
            }
        } catch (JSONException e) {
            android.util.Log.w("Ferry", "Could not read transfer records", e);
        }
        return out;
    }

    private String encodeRecords(List<Rec> all) {
        JSONArray a = new JSONArray();
        try {
            for (Rec x : all) {
                JSONObject o = new JSONObject();
                if (!x.id.isEmpty()) o.put("id", x.id);
                o.put("title", x.title);
                o.put("server", x.server);
                o.put("name", x.name);
                o.put("status", x.status);
                o.put("error", x.error);
                o.put("count", x.count);
                if (x.fileCount > 0) {
                    o.put("fileCount", x.fileCount);
                    o.put("files", new JSONArray(x.files));
                }
                o.put("bytes", x.bytes);
                o.put("time", x.time);
                o.put("duration", x.duration);
                a.put(o);
            }
        } catch (JSONException ignored) {
            // constant keys
        }
        return a.toString();
    }

    synchronized boolean saveTransfer(Rec r) {
        List<Rec> work = readRecords(WORK);
        work.removeIf(x -> x.id.equals(r.id));
        work.add(r);
        return sp.edit().putString(WORK, encodeRecords(work)).commit();
    }

    /** Replace the in-flight marker and insert its result in one disk write. */
    synchronized boolean finishTransfer(Rec r) {
        List<Rec> work = readRecords(WORK);
        work.removeIf(x -> x.id.equals(r.id));
        List<Rec> all = history();
        all.add(0, r);
        historyRevision++;
        return sp.edit().putString(WORK, encodeRecords(work))
                .putString(HISTORY, encodeRecords(capped(all))).commit();
    }

    private void recoverTransfers() {
        List<Rec> work = readRecords(WORK);
        if (work.isEmpty()) return;
        List<Rec> all = history();
        for (Rec r : work) {
            r.error = Rec.RUNNING.equals(r.status)
                    ? "앱이 종료되어 결과를 확인할 수 없어요. 원본과 대상에 일부 변경이 남았을 수 있어요."
                    : "앱이 종료되어 대기 중이던 전송을 시작하지 못했어요.";
            r.status = Rec.INTERRUPTED;
            all.add(0, r);
        }
        if (!sp.edit().remove(WORK).putString(HISTORY, encodeRecords(capped(all))).commit()) {
            android.util.Log.w("Ferry", "Could not persist interrupted transfers");
        }
    }

    private static List<Rec> capped(List<Rec> all) {
        return all.subList(0, Math.min(HISTORY_MAX, all.size()));
    }

    synchronized void clearHistory() {
        historyRevision++;
        sp.edit().remove(HISTORY).apply();
    }

    // ---- host keys (trust on first use) ----

    @Override
    public synchronized String get(String hostPort) {
        return sp.getString("hk:" + hostPort, null);
    }

    @Override
    public synchronized void put(String hostPort, String fingerprint) {
        sp.edit().putString("hk:" + hostPort, fingerprint).apply();
    }

    synchronized boolean replaceHost(String hostPort, String expected, String offered) {
        if (!expected.equals(get(hostPort))) return false;
        put(hostPort, offered);
        return true;
    }

    // ---- view prefs ----

    int pref(String key, int def) {
        return sp.getInt("p:" + key, def);
    }

    void setPref(String key, int v) {
        sp.edit().putInt("p:" + key, v).apply();
    }

    int sortMode() {
        return sp.getInt("sort", 0);
    }

    void setSortMode(int m) {
        sp.edit().putInt("sort", m).apply();
    }

    boolean showHidden() {
        return sp.getBoolean("hidden", true);
    }

    void setShowHidden(boolean v) {
        sp.edit().putBoolean("hidden", v).apply();
    }
}
