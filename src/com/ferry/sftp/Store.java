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
    private final Context context;
    private String serverError, favoriteError;
    private static final String READER_RESTORE = "settings_reader_restore";

    private Store(Context c) {
        context = c.getApplicationContext();
        sp = context.getSharedPreferences("ferry", Context.MODE_PRIVATE);
        recoverSettings();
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

    synchronized byte[] exportSettings() throws IOException, JSONException {
        JSONArray saved = new JSONArray(sp.getString("servers", "[]"));
        JSONArray profiles = new JSONArray();
        for (int i = 0; i < saved.length(); i++) profiles.put(portableProfile(saved.getJSONObject(i)));
        JSONArray favs = validatedFavorites(new JSONArray(sp.getString("favs", "[]")));
        JSONObject views = SettingsBackup.viewPreferences(sp);
        JSONObject reader = SettingsBackup.preferences(context.getSharedPreferences("ferry_reader", Context.MODE_PRIVATE));
        byte[] data = new JSONObject().put("format", SERVER_BACKUP_FORMAT).put("version", 2)
                .put("servers", profiles).put("favorites", favs).put("reader", reader)
                .put("views", views).toString(2).getBytes(StandardCharsets.UTF_8);
        if (data.length > SERVER_BACKUP_LIMIT) throw new IOException("설정 파일이 너무 커요 (최대 1 MB).");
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
        Object version = backup.opt("version");
        if (!SERVER_BACKUP_FORMAT.equals(backup.opt("format"))
                || (!Integer.valueOf(1).equals(version) && !Integer.valueOf(2).equals(version))) {
            throw new IOException("지원하는 Ferry 서버 설정 파일이 아니에요.");
        }
        JSONArray profiles = backup.getJSONArray("servers");
        List<JSONObject> validated = new ArrayList<>();
        for (int i = 0; i < profiles.length(); i++) validated.add(portableProfile(profiles.getJSONObject(i)));
        Set<String> ids = new HashSet<>();
        for (JSONObject profile : validated) {
            if (!ids.add(profile.getString("id"))) throw new IOException("중복된 서버 식별자가 있어요.");
        }
        JSONArray favs = null;
        JSONObject reader = null, views = null;
        if (Integer.valueOf(2).equals(version)) {
            favs = validatedFavorites(backup.getJSONArray("favorites"));
            reader = backup.getJSONObject("reader");
            views = backup.getJSONObject("views");
            SettingsBackup.validate(reader, false);
            SettingsBackup.validate(views, true);
        }
        return mergeSettings(validated, favs, reader, views);
    }

    private synchronized int mergeSettings(List<JSONObject> profiles, JSONArray favs,
                                            JSONObject reader, JSONObject views) throws IOException, JSONException {
        if (!recoverSettings()) throw new IOException("이전 읽기 설정 복원을 마치지 못했어요. 다시 시도하세요.");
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
        SharedPreferences.Editor edit = sp.edit();
        if (added > 0) edit.putString("servers", saved.toString());
        if (favs != null) {
            JSONArray merged = validatedFavorites(new JSONArray(sp.getString("favs", "[]")));
            Set<String> paths = new HashSet<>();
            for (int i = 0; i < merged.length(); i++) {
                JSONObject f = merged.getJSONObject(i);
                paths.add(f.getString("serverId") + "\n" + f.getString("path"));
            }
            for (int i = 0; i < favs.length(); i++) {
                JSONObject f = favs.getJSONObject(i);
                if ((ids.contains(f.getString("serverId")) || Server.LOCAL_ID.equals(f.getString("serverId")))
                        && paths.add(f.getString("serverId") + "\n" + f.getString("path"))) merged.put(f);
            }
            edit.putString("favs", merged.toString());
            SettingsBackup.restore(edit, views);
        }
        if (reader != null) edit.putString(READER_RESTORE, reader.toString());
        if (!edit.commit()) throw new IOException("설정을 저장하지 못했어요.");
        if (!recoverSettings()) throw new IOException("서버 설정은 불러왔지만 읽기 설정 저장에 실패했어요. 다음 실행 때 다시 복원해요.");
        return added;
    }

    private boolean recoverSettings() {
        String pending = sp.getString(READER_RESTORE, null);
        if (pending == null) return true;
        try {
            JSONObject data = new JSONObject(pending);
            SettingsBackup.validate(data, false);
            if (!SettingsBackup.restore(context.getSharedPreferences("ferry_reader", Context.MODE_PRIVATE).edit(), data).commit())
                return false;
            return sp.edit().remove(READER_RESTORE).commit();
        } catch (JSONException | IOException error) {
            Diagnostics.event("SETTINGS_RESTORE_INTERRUPTED");
            return false;
        }
    }

    private static JSONArray validatedFavorites(JSONArray favs) throws IOException, JSONException {
        JSONArray out = new JSONArray();
        if (favs.length() > 10000) throw new IOException("즐겨찾기 항목이 너무 많아요.");
        for (int i = 0; i < favs.length(); i++) {
            JSONObject f = favs.getJSONObject(i), copy = new JSONObject();
            for (String key : new String[]{"serverId", "path", "name"}) {
                Object value = "name".equals(key) && !f.has(key) ? "" : f.get(key);
                if (!(value instanceof String) || ((String) value).length() > 8192)
                    throw new IOException("즐겨찾기 설정이 올바르지 않아요.");
                copy.put(key, value);
            }
            out.put(copy);
        }
        return out;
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
        out.put("port", port).put("useKey", key);
        for (String field : new String[]{"group", "ftpEncoding"}) {
            Object value = profile.has(field) ? profile.get(field) : ("group".equals(field) ? "" : "UTF-8");
            if (!(value instanceof String) || ((String) value).length() > 128)
                throw new IOException("서버 추가 설정이 올바르지 않아요.");
            out.put(field, value);
        }
        try {
            if (!java.nio.charset.Charset.isSupported(out.getString("ftpEncoding"))) throw new IllegalArgumentException();
        } catch (IllegalArgumentException e) {
            throw new IOException("지원하지 않는 FTP 문자 인코딩이에요.");
        }
        for (String field : new String[]{"connectTimeoutSeconds", "readTimeoutSeconds"}) {
            Object value = profile.has(field) ? profile.get(field) : ("connectTimeoutSeconds".equals(field) ? 15 : 30);
            int max = "connectTimeoutSeconds".equals(field) ? 120 : 600;
            if (!(value instanceof Integer) || (int) value < 5 || (int) value > max)
                throw new IOException("서버 시간 제한이 올바르지 않아요.");
            out.put(field, value);
        }
        for (String field : new String[]{"ftpPassive", "legacySshRsa"}) {
            Object value = profile.has(field) ? profile.get(field) : true;
            if (!(value instanceof Boolean)) throw new IOException("서버 추가 설정이 올바르지 않아요.");
            out.put(field, value);
        }
        return out;
    }

    synchronized List<Server> servers() {
        serverError = null;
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
                    Diagnostics.event("CREDENTIAL_STORAGE_UNAVAILABLE");
                }
                s.startPath = o.optString("startPath");
                s.group = o.optString("group");
                s.connectTimeoutSeconds = o.optInt("connectTimeoutSeconds", 15);
                s.readTimeoutSeconds = o.optInt("readTimeoutSeconds", 30);
                s.ftpEncoding = o.optString("ftpEncoding", "UTF-8");
                s.ftpPassive = o.optBoolean("ftpPassive", true);
                s.legacySshRsa = o.optBoolean("legacySshRsa", true);
                if (!o.has("legacySshRsa")) {
                    a.getJSONObject(i).put("legacySshRsa", true);
                    migrated = true;
                }
                out.add(s);
            }
            if (migrated) writeServers(a);
        } catch (JSONException e) {
            serverError = "서버 목록이 손상되어 읽지 못했어요. 저장된 원본은 변경하지 않았어요.";
            out.clear();
            Diagnostics.event("SERVER_PROFILES_INVALID");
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
            o.put("group", s.group);
            o.put("connectTimeoutSeconds", s.connectTimeoutSeconds);
            o.put("readTimeoutSeconds", s.readTimeoutSeconds);
            o.put("ftpEncoding", s.ftpEncoding);
            o.put("ftpPassive", s.ftpPassive);
            o.put("legacySshRsa", s.legacySshRsa);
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
        List<Fav> favs = favorites();
        if (favoriteError != null) throw new IllegalStateException(favoriteError);
        try {
            JSONArray all = new JSONArray(sp.getString("servers", "[]"));
            for (int i = all.length() - 1; i >= 0; i--) {
                if (all.getJSONObject(i).getString("id").equals(id)) all.remove(i);
            }
            writeServers(all);
        } catch (JSONException e) {
            throw new IllegalStateException("서버 정보를 삭제할 수 없어요", e);
        }
        for (int i = favs.size() - 1; i >= 0; i--) if (favs.get(i).serverId.equals(id)) favs.remove(i);
        writeFavs(favs);
    }

    synchronized boolean moveServer(String id, int direction) {
        if (direction != -1 && direction != 1) return false;
        try {
            JSONArray all = new JSONArray(sp.getString("servers", "[]"));
            for (int i = 0; i < all.length(); i++) {
                if (!id.equals(all.getJSONObject(i).getString("id"))) continue;
                int target = i + direction;
                if (target < 0 || target >= all.length()) return false;
                Object other = all.get(target);
                all.put(target, all.get(i));
                all.put(i, other);
                if (!sp.edit().putString("servers", all.toString()).commit())
                    throw new IllegalStateException("서버 순서를 저장하지 못했어요.");
                return true;
            }
            return false;
        } catch (JSONException e) {
            throw new IllegalStateException("서버 목록이 손상되어 순서를 변경하지 않았어요.", e);
        }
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
        favoriteError = null;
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
        } catch (JSONException error) {
            favoriteError = "즐겨찾기 목록이 손상되어 읽지 못했어요. 저장된 원본은 변경하지 않았어요.";
            out.clear();
            Diagnostics.event("FAVORITES_INVALID");
        }
        return out;
    }

    synchronized String storageWarning() {
        return serverError != null ? serverError : favoriteError;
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
        if (favoriteError != null) throw new IllegalStateException(favoriteError);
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
        String kind = "", serverId = "", path = "", destination = "";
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
                r.kind = o.optString("kind");
                r.serverId = o.optString("serverId");
                r.path = o.optString("path");
                r.destination = o.optString("destination");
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
            Diagnostics.event("TRANSFER_RECORDS_INVALID");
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
                o.put("kind", x.kind);
                o.put("serverId", x.serverId);
                o.put("path", x.path);
                o.put("destination", x.destination);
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
        if (Privacy.recordHistory(context)) all.add(0, r);
        historyRevision++;
        return sp.edit().putString(WORK, encodeRecords(work))
                .putString(HISTORY, encodeRecords(capped(all))).commit();
    }

    private void recoverTransfers() {
        List<Rec> work = readRecords(WORK);
        if (work.isEmpty()) return;
        List<Rec> all = history();
        boolean recordHistory = sp.getInt("p:privacy_history", 1) == 1;
        for (Rec r : work) {
            r.error = Rec.RUNNING.equals(r.status)
                    ? "앱이 종료되어 결과를 확인할 수 없어요. 원본과 대상에 일부 변경이 남았을 수 있어요."
                    : "앱이 종료되어 대기 중이던 전송을 시작하지 못했어요.";
            r.status = Rec.INTERRUPTED;
            if (recordHistory) all.add(0, r);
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

    synchronized boolean claimTransferRetry(String id, Rec replacement) {
        if (replacement == null || replacement.id.isEmpty() || replacement.id.equals(id)
                || !Rec.QUEUED.equals(replacement.status)) return false;
        List<Rec> all = history();
        List<Rec> work = readRecords(WORK);
        for (Rec r : work) if (r.id.equals(replacement.id)) return false;
        for (Rec r : all) if (r.id.equals(replacement.id)) return false;
        for (Rec r : all) {
            if (!r.id.equals(id) || !"download".equals(r.kind)
                    || (!Rec.FAILED.equals(r.status) && !Rec.INTERRUPTED.equals(r.status))) continue;
            if (!r.kind.equals(replacement.kind) || !r.serverId.equals(replacement.serverId)
                    || !r.path.equals(replacement.path) || !r.destination.equals(replacement.destination)) return false;
            r.kind = ""; r.serverId = ""; r.path = ""; r.destination = "";
            work.add(replacement);
            if (!sp.edit().putString(HISTORY, encodeRecords(all))
                    .putString(WORK, encodeRecords(work)).commit()) return false;
            historyRevision++;
            return true;
        }
        return false;
    }

    // ---- verified host keys ----

    @Override
    public synchronized String get(String hostPort) {
        return sp.getString("hk:" + hostPort, null);
    }

    @Override
    public synchronized void put(String hostPort, String fingerprint) {
        if (!sp.edit().putString("hk:" + hostPort, fingerprint).commit())
            throw new IllegalStateException("호스트 키를 안전하게 저장하지 못했어요.");
    }

    @Override public boolean confirm(String hostPort, String fingerprint) {
        return SecurityPrompts.confirmHost(hostPort, fingerprint);
    }

    @Override public String[] challenge(String hostPort, String name, String instruction,
                                        String[] prompts, boolean[] echo) {
        return SecurityPrompts.challenge(hostPort, name, instruction, prompts, echo);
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
