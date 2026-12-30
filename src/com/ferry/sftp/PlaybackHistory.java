package com.ferry.sftp;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class PlaybackHistory {
    static final String VIDEO = "", READ = "read", MANGA = "manga";
    private static final String[] KINDS = {VIDEO, READ, MANGA};
    private static final int LIMIT = 100;

    static final class Entry {
        final String serverId, path;
        final int position;
        final String reader;
        final int half, split;

        Entry(String serverId, String path, int position) {
            this(serverId, path, position, "", 0, -1);
        }

        Entry(String serverId, String path, int position, String reader, int half, int split) {
            this.serverId = serverId;
            this.path = path;
            this.position = position;
            this.reader = reader;
            this.half = half;
            this.split = split;
        }

        boolean matches(String serverId, String path) {
            return this.serverId.equals(serverId) && this.path.equals(path);
        }
    }

    private final SharedPreferences preferences;
    private final String key;
    private final Context context;

    PlaybackHistory(Context context) {
        this(context, VIDEO);
    }

    PlaybackHistory(Context context, String kind) {
        this.context = context.getApplicationContext();
        preferences = this.context.getSharedPreferences("ferry_playback", Context.MODE_PRIVATE);
        key = kind.isEmpty() ? "recent" : "recent_" + kind;
    }

    static void removeServerEverywhere(Context context, String serverId) {
        for (String kind : KINDS) new PlaybackHistory(context, kind).removeServer(serverId);
    }

    static void clearEverywhere(Context context) {
        for (String kind : KINDS) new PlaybackHistory(context, kind).clear();
    }

    /** Keeps one entry per folder (a manga volume), pointing at the page read last. */
    void startFolder(String serverId, String path, int position) {
        startFolder(serverId, path, position, 0);
    }

    void startFolder(String serverId, String path, int position, int half) {
        startFolder(serverId, path, position, half, -1);
    }

    void startFolder(String serverId, String path, int position, int half, int split) {
        if (!Privacy.recordHistory(context)) return;
        List<Entry> entries = entries();
        if (!entries.isEmpty()) {
            Entry latest = entries.get(0);
            if (latest.matches(serverId, path) && latest.position == position && latest.half == half
                    && latest.split == split) return;
        }
        String folder = com.ferry.sftp.net.Paths.parent(path);
        entries.removeIf(e -> e.serverId.equals(serverId) && com.ferry.sftp.net.Paths.parent(e.path).equals(folder));
        entries.add(0, new Entry(serverId, path, position, "", half, split));
        write(entries);
    }

    List<Entry> entries() {
        List<Entry> entries = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences.getString(key, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                entries.add(new Entry(item.getString("server"), item.getString("path"), item.getInt("position"),
                        item.optString("reader"), item.optInt("half"), item.optInt("split", -1)));
            }
        } catch (JSONException e) {
            Log.w("Ferry", "Unable to read playback history", e);
        }
        return entries;
    }

    int position(String serverId, String path) {
        for (Entry entry : entries()) if (entry.matches(serverId, path)) return entry.position;
        return 0;
    }

    void start(String serverId, String path, int position) {
        startReading(serverId, path, position, "");
    }

    void startReading(String serverId, String path, int position, String reader) {
        if (!Privacy.recordHistory(context)) return;
        List<Entry> entries = entries();
        entries.removeIf(entry -> entry.matches(serverId, path));
        entries.add(0, new Entry(serverId, path, position, reader, 0, -1));
        write(entries);
    }

    void checkpoint(String serverId, String path, int position) {
        if (!Privacy.recordHistory(context)) return;
        List<Entry> entries = entries();
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.matches(serverId, path)) {
                if (entry.position == position) return;
                entries.set(i, new Entry(serverId, path, position, entry.reader, entry.half, entry.split));
                write(entries);
                return;
            }
        }
    }

    void removeServer(String serverId) {
        List<Entry> entries = entries();
        if (entries.removeIf(entry -> entry.serverId.equals(serverId))) write(entries);
    }

    void clear() {
        preferences.edit().remove(key).apply();
    }

    private void write(List<Entry> entries) {
        JSONArray array = new JSONArray();
        try {
            for (int i = 0; i < Math.min(entries.size(), LIMIT); i++) {
                Entry entry = entries.get(i);
                JSONObject item = new JSONObject();
                item.put("server", entry.serverId);
                item.put("path", entry.path);
                item.put("position", entry.position);
                if (!entry.reader.isEmpty()) item.put("reader", entry.reader);
                if (entry.half != 0) item.put("half", entry.half);
                if (entry.split >= 0) item.put("split", entry.split);
                array.put(item);
            }
            preferences.edit().putString(key, array.toString()).apply();
        } catch (JSONException e) {
            Log.e("Ferry", "Unable to write playback history", e);
        }
    }

    static String time(int position) {
        int seconds = position / 1000;
        int hours = seconds / 3600;
        return hours > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
