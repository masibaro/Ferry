package com.ferry.sftp;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONException;

/** App-wide settings: cache usage, browser defaults and clearing of stored history. */
public class SettingsActivity extends Activity {
    private static final int EXPORT_SERVERS = 31, IMPORT_SERVERS = 32;
    private LinearLayout list;
    private TextView cacheValue;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        render();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        render();
    }

    private void render() {
        Ui.window(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(14), Ui.dp(6));
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Ui.TEXT, "뒤로", v -> finish()));
        TextView title = Ui.text(this, "설정", 19, Ui.TEXT, true);
        title.setAccessibilityHeading(true);
        bar.addView(title, Ui.weight(1));
        root.addView(bar);

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(32));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(AdaptiveLayout.centered(root, 720));

        final Store store = Store.get(this);
        section("서버 목록");
        row("서버 목록 내보내기", "연결 정보만 저장해요. 비밀번호·개인 키·로그인 토큰은 제외돼요.",
                "저장", () -> pickServerBackup(EXPORT_SERVERS));
        row("서버 목록 불러오기", "기존 서버는 그대로 두고 새 항목만 추가해요.",
                "불러오기", () -> pickServerBackup(IMPORT_SERVERS));

        section("저장 공간");
        cacheValue = row("캐시", "영상·문서·미리보기 임시 파일", "삭제", () ->
                Ui.confirm(this, "캐시 삭제", "사용 중인 파일과 최근 공유한 파일은 남겨요.", "삭제", true, () ->
                        App.io(() -> {
                            long freed = clearCache();
                            App.ui(() -> {
                                if (isDestroyed()) return;
                                Ui.toast(this, freed == 0 ? "삭제할 수 있는 캐시가 없어요" : Ui.size(freed) + " 삭제했어요");
                                refreshCache();
                            });
                        })));
        refreshCache();

        section("파일 목록");
        row("숨김 파일 표시", "점(.)으로 시작하는 파일", store.showHidden() ? "켜짐" : "꺼짐", () -> {
            store.setShowHidden(!store.showHidden());
            render();
        });

        section("뷰어");
        boolean volumePages = store.pref("reader_volume_keys", 0) == 1;
        row("볼륨 키로 페이지 넘기기", "볼륨 − 다음 · 볼륨 + 이전 (블루투스 리모컨 포함)",
                volumePages ? "켜짐" : "꺼짐", () -> {
                    store.setPref("reader_volume_keys", volumePages ? 0 : 1);
                    render();
                });

        section("기록");
        row("전송 기록", "파일 전송 내역", "지우기", () ->
                Ui.confirm(this, "전송 기록 삭제", "전송 기록을 모두 지울까요?", "삭제", true, () -> {
                    Transfers.clearHistory(this);
                    Ui.toast(this, "지웠어요");
                }));
        row("재생·독서·만화 기록", "목록과 영상 이어보기 위치", "지우기", () ->
                Ui.confirm(this, "열람 기록 삭제", "목록과 영상 이어보기 위치를 지울까요? 문서의 읽던 위치는 별도로 지울 수 있어요.", "삭제", true, () -> {
                    PlaybackHistory.clearEverywhere(this);
                    Ui.toast(this, "지웠어요");
                }));
        row("읽던 위치", "PDF·TXT·EPUB 이어읽기 위치", "지우기", () ->
                Ui.confirm(this, "읽던 위치 삭제", "문서별로 저장된 읽던 위치를 지울까요? 글자 크기 등 서식은 그대로예요.", "삭제", true, () -> {
                    clearReadingPositions();
                    Ui.toast(this, "지웠어요");
                }));

        section("정보");
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        row("Ferry", "버전 " + version, "", null);
    }

    private void pickServerBackup(int request) {
        boolean export = request == EXPORT_SERVERS;
        if (export && Store.get(this).servers().isEmpty()) {
            Ui.toast(this, "내보낼 서버가 없어요.");
            return;
        }
        Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/json" : "*/*");
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "Ferry-servers.json");
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException e) {
            Ui.toast(this, "파일 선택기를 열 수 없어요.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || (request != EXPORT_SERVERS && request != IMPORT_SERVERS)) return;
        Uri uri = data == null ? null : data.getData();
        if (uri == null) {
            Ui.toast(this, "선택한 파일을 열 수 없어요.");
            return;
        }
        App.io(() -> {
            Store store = Store.get(this);
            String message;
            try {
                if (request == EXPORT_SERVERS) {
                    byte[] backup = store.exportServers();
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException("선택한 파일에 쓸 수 없어요.");
                        out.write(backup);
                    }
                    message = "서버 목록을 저장했어요.";
                } else {
                    int added;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("선택한 파일을 읽을 수 없어요.");
                        added = store.importServers(in);
                    }
                    message = added == 0 ? "추가할 새 서버가 없어요."
                            : "서버 " + added + "개를 추가했어요. 필요한 로그인 정보를 다시 설정하세요.";
                }
            } catch (IOException | JSONException | SecurityException | IllegalArgumentException e) {
                android.util.Log.w("Ferry", "Server backup failed: " + e.getClass().getSimpleName());
                message = request == EXPORT_SERVERS ? "서버 목록을 저장하지 못했어요."
                        : "서버 목록을 불러오지 못했어요. Ferry 설정 파일인지 확인해 주세요.";
            }
            String status = message;
            App.ui(() -> Ui.toast(getApplicationContext(), status));
        });
    }

    private void section(String name) {
        TextView t = Ui.text(this, name, 12, Ui.ACCENT, true);
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dp(4), Ui.dp(20), 0, Ui.dp(8));
        list.addView(t);
    }

    /** Adds a card row and returns its title-side subtitle view so callers can update it. */
    private TextView row(String name, String sub, String action, Runnable click) {
        LinearLayout r = new LinearLayout(this);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(12), Ui.dp(12));
        r.setBackground(Ui.rect(Ui.SURFACE, 14, Ui.LINE));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(Ui.text(this, name, 16, Ui.TEXT, true));
        TextView s = Ui.text(this, sub, 13, Ui.SUB, false);
        texts.addView(s);
        r.addView(texts, Ui.weight(1));
        if (!action.isEmpty() && click != null) {
            TextView b = Ui.text(this, action, 14, Ui.ACCENT, true);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(Ui.dp(44));
            b.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
            b.setOnClickListener(v -> click.run());
            r.addView(b);
            r.setOnClickListener(v -> click.run());
        }
        LinearLayout.LayoutParams lp = Ui.lp(-1, -2);
        lp.bottomMargin = Ui.dp(8);
        list.addView(r, lp);
        return s;
    }

    private void refreshCache() {
        cacheValue.setText("계산 중…");
        new Thread(() -> {
            final long n = cacheSize();
            runOnUiThread(() -> {
                if (!isDestroyed()) cacheValue.setText(Ui.size(n) + " 사용 중");
            });
        }).start();
    }

    private List<File> cacheRoots() {
        List<File> roots = new ArrayList<>();
        roots.add(getCacheDir());
        File ext = getExternalCacheDir();
        if (ext != null) roots.add(ext);
        return roots;
    }

    long cacheSize() {
        long n = 0;
        for (File f : cacheRoots()) n += size(f);
        return n;
    }

    long clearCache() {
        long removed = 0;
        for (File root : cacheRoots()) removed += CacheFiles.clear(root);
        return removed;
    }

    void clearReadingPositions() {
        SharedPreferences sp = getSharedPreferences("ferry_reader", MODE_PRIVATE);
        SharedPreferences.Editor ed = sp.edit();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("pos:") || k.startsWith("off:") || k.startsWith("pdfpos:") || k.startsWith("epub:")) ed.remove(k);
        }
        ed.apply();
    }

    private static long size(File f) {
        if (f.isFile()) return f.length();
        File[] kids = f.listFiles();
        long n = 0;
        if (kids != null) for (File k : kids) n += size(k);
        return n;
    }

}
