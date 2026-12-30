package com.ferry.sftp;

import android.app.Activity;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.view.Gravity;
import android.widget.EditText;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Local location notes are keyed to the exact book bytes, never written into the remote document. */
final class ReaderNotes {
    static final int COUNT_LIMIT = 64, TEXT_LIMIT = 2000;

    static final class Note {
        final String location, label, text;
        Note(String location, String label, String text) {
            this.location = location; this.label = label; this.text = text;
        }
    }

    private ReaderNotes() {}

    static String fingerprint(File file, BooleanSupplier cancelled) throws IOException {
        MessageDigest digest = digest();
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (cancelled.getAsBoolean()) throw new com.ferry.sftp.net.RemoteClient.Cancelled();
                digest.update(buffer, 0, n);
            }
        }
        return hex(digest.digest());
    }

    static String key(String kind, String server, String path, String fingerprint) {
        return "notes:" + hex(digest().digest((kind + '\0' + server + '\0' + path + '\0' + fingerprint)
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    static List<Note> read(SharedPreferences prefs, String key) throws IOException {
        try {
            String value = prefs.getString(key, "[]");
            if (value.length() > COUNT_LIMIT * (TEXT_LIMIT * 6 + 4096)) throw new IOException("메모 기록이 너무 커요");
            JSONArray array = new JSONArray(value);
            if (array.length() > COUNT_LIMIT) throw new IOException("메모 개수 한도를 넘었어요");
            List<Note> notes = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                JSONObject object = array.getJSONObject(i);
                String location = object.getString("location"), label = object.getString("label"), text = object.getString("text");
                if (location.length() > 256 || label.length() > 256 || text.length() > TEXT_LIMIT) {
                    throw new IOException("메모 기록의 길이가 올바르지 않아요");
                }
                notes.add(new Note(location, label, text));
            }
            return notes;
        } catch (JSONException | ClassCastException error) { throw new IOException("메모 기록을 읽을 수 없어요", error); }
    }

    static void write(SharedPreferences prefs, String key, List<Note> notes) throws IOException {
        if (notes.size() > COUNT_LIMIT) throw new IOException("문서당 메모는 64개까지 저장할 수 있어요");
        JSONArray array = new JSONArray();
        try {
            for (Note note : notes) {
                if (note.text.length() > TEXT_LIMIT || note.location.length() > 256 || note.label.length() > 256) {
                    throw new IOException("메모 기록의 길이가 너무 길어요");
                }
                array.put(new JSONObject().put("location", note.location).put("label", note.label).put("text", note.text));
            }
        } catch (JSONException impossible) { throw new IOException("메모를 저장할 수 없어요", impossible); }
        if (!prefs.edit().putString(key, array.toString()).commit()) throw new IOException("메모 저장에 실패했어요");
    }

    static void show(Activity activity, String key, String location, String label, Consumer<String> jump) {
        SharedPreferences prefs = activity.getSharedPreferences("ferry_reader", Activity.MODE_PRIVATE);
        try {
            List<Note> notes = read(prefs, key);
            String[] labels = new String[notes.size() + 1];
            labels[0] = "현재 위치에 메모 추가 (로컬 저장)";
            for (int i = 0; i < notes.size(); i++) labels[i + 1] = notes.get(i).label + " · "
                    + notes.get(i).text.replace('\n', ' ').substring(0, Math.min(60, notes.get(i).text.length()));
            new android.app.AlertDialog.Builder(activity).setTitle("문서 메모 · 파일에는 쓰지 않음")
                    .setItems(labels, (d, choice) -> {
                        if (choice == 0) edit(activity, prefs, key, notes, -1, new Note(location, label, ""));
                        else {
                            int index = choice - 1;
                            Note note = notes.get(index);
                            new android.app.AlertDialog.Builder(activity).setTitle(note.label).setMessage(note.text)
                                    .setPositiveButton("위치로 이동", (dialog, which) -> jump.accept(note.location))
                                    .setNeutralButton("편집", (dialog, which) -> edit(activity, prefs, key, notes, index, note))
                                    .setNegativeButton("삭제", (dialog, which) -> Ui.confirm(activity, "메모 삭제",
                                            "이 메모를 삭제할까요?", "삭제", true, () -> {
                                                notes.remove(index); persist(activity, prefs, key, notes);
                                            })).show();
                        }
                    }).setNegativeButton("닫기", null).show();
        } catch (IOException error) { Ui.toast(activity, error.getMessage()); }
    }

    private static void edit(Activity activity, SharedPreferences prefs, String key, List<Note> notes, int index, Note original) {
        EditText input = new EditText(activity);
        input.setGravity(Gravity.TOP);
        input.setMinLines(3);
        input.setMaxLines(8);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TEXT_LIMIT)});
        input.setText(original.text);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(activity).setTitle("메모 (최대 2000자)")
                .setView(input).setPositiveButton("저장", null).setNegativeButton("취소", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = input.getText().toString();
            if (text.trim().isEmpty()) { input.setError("메모 내용을 입력해 주세요"); return; }
            Note note = new Note(original.location, original.label, text);
            List<Note> next = new ArrayList<>(notes);
            if (index < 0) next.add(note); else next.set(index, note);
            if (persist(activity, prefs, key, next)) dialog.dismiss();
        }));
        dialog.show();
    }

    private static boolean persist(Activity activity, SharedPreferences prefs, String key, List<Note> notes) {
        try { write(prefs, key, notes); Ui.toast(activity, "메모 기록을 저장했어요"); return true; }
        catch (IOException error) { Ui.toast(activity, error.getMessage()); return false; }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(java.util.Locale.ROOT, "%02x", value & 255));
        return result.toString();
    }
}
