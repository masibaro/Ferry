package com.ferry.sftp;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** Typed, allowlisted preference backup; never copies the credential/pin preference namespace. */
final class SettingsBackup {
    private SettingsBackup() {}

    static JSONObject preferences(SharedPreferences preferences) throws JSONException, IOException {
        return encode(preferences.getAll(), false);
    }

    static JSONObject viewPreferences(SharedPreferences preferences) throws JSONException, IOException {
        return encode(preferences.getAll(), true);
    }

    private static boolean viewKey(String key) {
        return key.equals("sort") || key.equals("hidden") || key.equals("p:server_order")
                || key.equals("p:file_layout") || key.equals("p:search_deep")
                || key.equals("p:reader_volume_keys") || key.equals("p:theme")
                || key.equals("p:verify_transfer") || key.equals("p:private_notifications")
                || key.equals("p:privacy_history") || key.equals("p:player_view_mode")
                || key.equals("p:player_speed")
                || key.equals("p:sub_size") || key.equals("p:sub_bottom")
                || key.equals("p:sub_color") || key.equals("p:sub_bg");
    }

    private static JSONObject encode(Map<String, ?> values, boolean view) throws JSONException, IOException {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> entry : values.entrySet()) {
            String key = entry.getKey();
            if (view ? !viewKey(key) : readerType(key) == null) continue;
            Object value = entry.getValue();
            String type;
            if (value instanceof Integer) type = "int";
            else if (value instanceof Long) type = "long";
            else if (value instanceof Float) type = "float";
            else if (value instanceof Boolean) type = "boolean";
            else if (value instanceof String) type = "string";
            else if (value instanceof Set) {
                type = "set";
                value = new JSONArray((Set<?>) value);
            } else throw new IOException("지원하지 않는 읽기 설정이 있어요.");
            out.put(key, new JSONObject().put("type", type).put("value", value));
        }
        validate(out, view);
        return out;
    }

    static void validate(JSONObject data, boolean view) throws IOException, JSONException {
        if (data.length() > 10000) throw new IOException("설정 항목이 너무 많아요.");
        Iterator<String> keys = data.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.length() > 8192 || (view ? !viewKey(key) : readerType(key) == null))
                throw new IOException("지원하지 않는 설정 이름이 있어요.");
            JSONObject item = data.getJSONObject(key);
            String type = item.getString("type");
            Object value = item.get("value");
            boolean valid;
            switch (type) {
                case "int":
                    valid = value instanceof Number && ((Number) value).doubleValue() == ((Number) value).intValue();
                    break;
                case "long":
                    valid = value instanceof Integer || value instanceof Long;
                    break;
                case "float":
                    valid = value instanceof Number && !Float.isNaN(((Number) value).floatValue())
                            && !Float.isInfinite(((Number) value).floatValue());
                    break;
                case "boolean": valid = value instanceof Boolean; break;
                case "string": valid = value instanceof String; break;
                case "set":
                    valid = value instanceof JSONArray;
                    if (valid) {
                        JSONArray set = (JSONArray) value;
                        if (set.length() > 10000) valid = false;
                        for (int i = 0; valid && i < set.length(); i++) valid = set.get(i) instanceof String;
                    }
                    break;
                default: valid = false;
            }
            if (!valid) throw new IOException("설정 값이 손상되었거나 지원하지 않는 형식이에요.");
            if (!view) {
                String expected = readerType(key);
                if (!type.equals(expected))
                    throw new IOException("읽기 설정 값의 형식이 올바르지 않아요.");
            }
            if (view) {
                String expected = key.equals("hidden") ? "boolean" : "int";
                if (!type.equals(expected)) throw new IOException("화면 설정 값의 형식이 올바르지 않아요.");
            }
            validateRange(key, value, view);
        }
    }

    private static String readerType(String key) {
        if (key.startsWith("pos:") || key.startsWith("off:") || key.startsWith("pdfpos:")) return "int";
        if ((key.startsWith("epub:") && !key.endsWith(":estimate")) || key.matches("notes:[0-9a-f]{64}")) return "string";
        if (key.equals("text_size")) return "float";
        if (key.equals("text_paged") || key.equals("text_left_next") || key.equals("epub_paged")
                || key.equals("epub_left_next") || key.equals("epub_dark") || key.equals("pdf_single")
                || key.equals("pdf_left_next") || key.equals("gallery_manga") || key.equals("gallery_rtl")) return "boolean";
        switch (key) {
            case "text_fs": case "text_line": case "text_para": case "text_top": case "text_side": case "text_theme":
            case "epub_zoom": case "epub_line": case "epub_para": case "epub_top": case "epub_side": case "epub_theme":
            case "gallery_split": case "gallery_enhancement": return "int";
            default: return null;
        }
    }

    private static void validateRange(String key, Object value, boolean view) throws IOException, JSONException {
        if (value instanceof Boolean) return;
        if (value instanceof String) {
            String text = (String) value;
            if (key.startsWith("notes:")) {
                JSONArray notes = new JSONArray(text);
                if (notes.length() > 64) throw new IOException("문서 메모가 너무 많아요.");
                for (int i = 0; i < notes.length(); i++) {
                    JSONObject note = notes.getJSONObject(i);
                    for (String field : new String[]{"location", "label", "text"}) {
                        Object entry = note.get(field);
                        int max = field.equals("text") ? 2000 : 256;
                        if (!(entry instanceof String) || ((String) entry).length() > max)
                            throw new IOException("문서 메모가 손상되었어요.");
                    }
                    String location = note.getString("location");
                    validateLocation(location, true);
                }
            } else {
                if (text.length() > 8192) throw new IOException("읽던 위치 설정이 너무 커요.");
                validateLocation(text, false);
            }
            return;
        }
        double number = ((Number) value).doubleValue();
        int min = 0, max = Integer.MAX_VALUE;
        if (view) {
            switch (key) {
                case "sort": case "p:theme": case "p:server_order": case "p:file_layout": max = 2; break;
                case "p:player_view_mode": max = 3; break;
                case "p:player_speed": max = 5; break;
                case "p:sub_size": min = 10; max = 44; break;
                case "p:sub_bottom": max = 60; break;
                case "p:sub_color":
                    int color = ((Number) value).intValue();
                    if (color != 0xffffffff && color != 0xffffe066 && color != 0xff7de3ff
                            && color != 0xff8cf59b && color != 0xffff9fd0)
                        throw new IOException("자막 색상 설정이 올바르지 않아요.");
                    return;
                default: max = 1;
            }
        } else {
            switch (key) {
                case "text_fs": case "text_size": min = 11; max = 32; break;
                case "text_theme": case "epub_theme": case "gallery_split": case "gallery_enhancement": max = 2; break;
                case "text_line": min = 100; max = 250; break;
                case "epub_line":
                    if (number == 0) return;
                    min = 100; max = 250; break;
                case "text_para": case "epub_para": max = 200; break;
                case "text_top": case "epub_top": max = 96; break;
                case "text_side": case "epub_side": max = 80; break;
                case "epub_zoom": min = 60; max = 260; break;
                default: break;
            }
        }
        if (number < min || number > max) throw new IOException("설정 값이 허용 범위를 벗어났어요.");
    }

    private static void validateLocation(String location, boolean allowPdf) throws IOException {
        try {
            String[] parts = location.split(":", -1);
            if (parts.length != 2 && parts.length != 4 && !(allowPdf && parts.length == 1))
                throw new IllegalArgumentException();
            for (int i = 0; i < parts.length; i++) {
                if (i == 1) {
                    float fraction = Float.parseFloat(parts[i]);
                    if (Float.isNaN(fraction) || Float.isInfinite(fraction) || fraction < 0 || fraction > 1)
                        throw new IllegalArgumentException();
                } else {
                    if (!parts[i].matches("[0-9]{1,10}") || Long.parseLong(parts[i]) > Integer.MAX_VALUE)
                        throw new IllegalArgumentException();
                }
            }
        } catch (IllegalArgumentException error) {
            throw new IOException("문서 메모 또는 읽던 위치가 올바르지 않아요.");
        }
    }

    static SharedPreferences.Editor restore(SharedPreferences.Editor edit, JSONObject data) throws JSONException {
        Iterator<String> keys = data.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            JSONObject item = data.getJSONObject(key);
            switch (item.getString("type")) {
                case "int": edit.putInt(key, item.getInt("value")); break;
                case "long": edit.putLong(key, item.getLong("value")); break;
                case "float": edit.putFloat(key, (float) item.getDouble("value")); break;
                case "boolean": edit.putBoolean(key, item.getBoolean("value")); break;
                case "string": edit.putString(key, item.getString("value")); break;
                case "set":
                    Set<String> set = new HashSet<>();
                    JSONArray values = item.getJSONArray("value");
                    for (int i = 0; i < values.length(); i++) set.add(values.getString(i));
                    edit.putStringSet(key, set);
                    break;
                default: throw new JSONException("Invalid preference type");
            }
        }
        return edit;
    }
}
