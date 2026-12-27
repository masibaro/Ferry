package com.ferry.sftp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.Html;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.function.IntConsumer;

final class ReaderTools {
    static final int MAX_RESULTS = 100;
    private static final int MAX_MARKS = 100;
    private static final int MAX_CHAPTER_SEARCH = 8 << 20;
    private static final Pattern NON_BODY_HTML = Pattern.compile(
            "(?is)<!--.*?-->|<(head|script|style|template|noscript)\\b[^>]*>.*?</\\1\\s*>");
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");

    private ReaderTools() {}

    static void show(Activity a, boolean ready, IntConsumer turn, Runnable bookmarks, Runnable search, Runnable go,
                     Runnable fullscreen) {
        if (!ready) {
            Ui.toast(a, "본문을 먼저 열어 주세요");
            return;
        }
        String[] actions = {"이전 페이지", "다음 페이지", "책갈피", "본문 검색", "위치로 이동", "전체화면"};
        new AlertDialog.Builder(a).setTitle("읽기 도구").setItems(actions, (d, i) -> {
            switch (i) {
                case 0: turn.accept(-1); break;
                case 1: turn.accept(1); break;
                case 2: bookmarks.run(); break;
                case 3: search.run(); break;
                case 4: go.run(); break;
                case 5: fullscreen.run(); break;
            }
        }).setNegativeButton("닫기", null).show();
    }

    static String bookmarkKey(String type, String server, String path) {
        return "marks:" + type + ":" + server.length() + ":" + server + path;
    }

    static void bookmarks(Activity a, SharedPreferences prefs, String key, String current, String currentLabel,
                          Ui.Text open) {
        List<String> positions = new ArrayList<>(), labels = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString(key, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                JSONArray mark = saved.optJSONArray(i);
                if (mark == null || mark.length() != 2) continue;
                positions.add(mark.getString(0));
                labels.add(mark.getString(1));
            }
        } catch (JSONException ignored) {
            // An unreadable preference is treated as an empty list.
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(a).setTitle("책갈피")
                .setNegativeButton("닫기", null)
                .setPositiveButton("현재 위치 추가", (d, i) -> {
                    if (positions.contains(current)) {
                        Ui.toast(a, "이미 추가된 책갈피예요");
                        return;
                    }
                    positions.add(0, current);
                    labels.add(0, currentLabel);
                    if (positions.size() > MAX_MARKS) {
                        positions.remove(MAX_MARKS);
                        labels.remove(MAX_MARKS);
                    }
                    saveMarks(prefs, key, positions, labels);
                });
        if (labels.isEmpty()) dialog.setMessage("저장된 책갈피가 없어요");
        else dialog.setItems(labels.toArray(new String[0]), (d, i) ->
                new AlertDialog.Builder(a).setTitle(labels.get(i))
                        .setPositiveButton("이동", (x, y) -> open.accept(positions.get(i)))
                        .setNeutralButton("삭제", (x, y) -> {
                            positions.remove(i);
                            labels.remove(i);
                            saveMarks(prefs, key, positions, labels);
                        }).setNegativeButton("취소", null).show());
        dialog.show();
    }

    private static void saveMarks(SharedPreferences prefs, String key, List<String> positions, List<String> labels) {
        JSONArray saved = new JSONArray();
        for (int i = 0; i < positions.size(); i++) {
            saved.put(new JSONArray().put(positions.get(i)).put(labels.get(i)));
        }
        prefs.edit().putString(key, saved.toString()).apply();
    }

    static void number(Activity a, String title, int current, int min, int max, IntConsumer go) {
        EditText field = Ui.field(a, min + "–" + max, InputType.TYPE_CLASS_NUMBER);
        field.setText(Integer.toString(current));
        field.setSelectAllOnFocus(true);
        LinearLayout box = new LinearLayout(a);
        box.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), 0);
        box.addView(field, Ui.lp(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(a).setTitle(title + " (" + min + "–" + max + ")")
                .setView(box).setNegativeButton("취소", null).setPositiveButton("이동", null).create();
        dialog.setOnShowListener(d -> {
            field.requestFocus();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                try {
                    int n = Integer.parseInt(field.getText().toString().trim());
                    if (n >= min && n <= max) {
                        dialog.dismiss();
                        go.accept(n);
                        return;
                    }
                } catch (NumberFormatException ignored) {
                    // Report the allowed range below.
                }
                field.setError(min + "–" + max + " 사이의 숫자를 입력해 주세요");
            });
        });
        dialog.show();
    }

    static void results(Activity a, String query, List<String> labels, boolean truncated, IntConsumer go,
                        Runnable searchAgain) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(a)
                .setTitle("검색: " + query + (truncated ? " (처음 " + MAX_RESULTS + "개)" : ""))
                .setNegativeButton("닫기", null).setNeutralButton("다시 검색", (d, i) -> searchAgain.run());
        if (labels.isEmpty()) dialog.setMessage("일치하는 본문이 없어요");
        else dialog.setItems(labels.toArray(new String[0]), (d, i) -> go.accept(i));
        dialog.show();
    }

    static String excerpt(String text, int start, int end) {
        int from = Math.max(0, start - 24), to = Math.min(text.length(), end + 32);
        return (from > 0 ? "…" : "") + SPACE.matcher(text.substring(from, to)).replaceAll(" ").trim()
                + (to < text.length() ? "…" : "");
    }

    static String epubText(File file) throws IOException {
        if (file.length() > MAX_CHAPTER_SEARCH) throw new IOException("Chapter exceeds search limit");
        try (FileInputStream in = new FileInputStream(file); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (data.size() + n > MAX_CHAPTER_SEARCH) throw new IOException("Chapter exceeds search limit");
                data.write(buf, 0, n);
            }
            String html = TextActivity.decode(data.toByteArray());
            Matcher hidden = NON_BODY_HTML.matcher(html);
            if (hidden.find()) html = hidden.replaceAll(" ");
            return SPACE.matcher(Html.fromHtml(html, Html.FROM_HTML_MODE_COMPACT)).replaceAll(" ");
        }
    }
}
