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
    private static final int EXPORT_SERVERS = 31, IMPORT_SERVERS = 32, EXPORT_SETTINGS = 33, EXPORT_DIAGNOSTICS = 34;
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
        section("화면");
        String[] themes = {"시스템 설정", "밝게", "어둡게"};
        int theme = Math.max(0, Math.min(2, store.pref("theme", 0)));
        row("화면 테마", "뷰어의 독서 테마와는 별도로 적용해요.", themes[theme], () -> {
            Ui.Sheet sheet = new Ui.Sheet(this, "화면 테마", null);
            for (int i = 0; i < themes.length; i++) {
                int selected = i;
                sheet.item(R.drawable.ic_settings, themes[i], false, () -> {
                    store.setPref("theme", selected);
                    render();
                });
            }
            sheet.show();
        });

        section("서버 목록");
        String[] orders = {"저장 순서", "이름순", "그룹·프로토콜"};
        row("서버 정렬", "저장 순서에서는 서버 메뉴에서 위·아래로 이동할 수 있어요.",
                orders[Math.max(0, Math.min(2, store.pref("server_order", 0)))], () -> {
                    Ui.Sheet sheet = new Ui.Sheet(this, "서버 정렬", null);
                    for (int i = 0; i < orders.length; i++) {
                        int selected = i;
                        sheet.item(R.drawable.ic_server, orders[i], false, () -> {
                            store.setPref("server_order", selected);
                            render();
                        });
                    }
                    sheet.show();
                });
        row("서버 목록 내보내기", "연결 정보만 저장해요. 비밀번호·개인 키·로그인 토큰은 제외돼요.",
                "저장", () -> pickServerBackup(EXPORT_SERVERS));
        row("서버 목록 불러오기", "기존 서버는 그대로 두고 새 항목만 추가해요.",
                "불러오기", () -> pickServerBackup(IMPORT_SERVERS));
        row("전체 설정 내보내기", "서버·즐겨찾기·읽던 위치·책갈피·화면 설정. 인증 정보와 호스트 키는 제외돼요. "
                        + "서버 이름·파일 경로·메모가 포함되므로 안전한 곳에 보관하세요.",
                "저장", () -> pickServerBackup(EXPORT_SETTINGS));

        section("개인 정보 보호");
        row("앱 잠금", "생체 인증 또는 휴대폰 PIN·패턴·비밀번호. 앱을 떠나면 다시 잠기며 전송은 계속돼요.",
                Privacy.enabled(this) ? "켜짐" : "꺼짐", () -> {
                    Privacy.setEnabled(this, !Privacy.enabled(this));
                    render();
                });
        boolean privateNames = Privacy.hideNotificationNames(this);
        row("알림에서 이름 숨기기", "파일 이름과 서버 이름 대신 진행 상태만 표시해요.",
                privateNames ? "켜짐" : "꺼짐", () -> {
                    store.setPref("private_notifications", privateNames ? 0 : 1);
                    render();
                });
        boolean history = Privacy.recordHistory(this);
        row("완료·열람 기록 저장", "새로운 완료 전송·열람 기록에 적용해요. 기존 기록은 아래에서 지울 수 있어요. "
                        + "전송 관리에서 이어받을 수 있는 다운로드는 기록 설정과 별도로 표시돼요.",
                history ? "켜짐" : "꺼짐", () -> {
                    store.setPref("privacy_history", history ? 0 : 1);
                    render();
                });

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
        boolean verification = store.pref("verify_transfer", 0) == 1;
        row("전송 내용 검증", "지원되는 전송에서 원본과 대상의 해시를 비교해요. 시간·데이터 사용량이 늘 수 있어요.",
                verification ? "켜짐" : "꺼짐", () -> {
                    store.setPref("verify_transfer", verification ? 0 : 1);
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
                Ui.confirm(this, "전송 기록 삭제", "전송 기록을 지워요. 이어받을 부분 파일은 유지돼요.", "삭제", true, () -> {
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
        row("오픈소스 라이선스", "앱에 포함된 라이브러리의 라이선스와 고지", "보기", this::showLicenses);
        row("진단 정보 내보내기", "기기 내 오류 종류·코드 위치·버전만 저장해요. 인증 정보·파일 경로·서버 정보는 포함하지 않아요.",
                "저장", () -> pickServerBackup(EXPORT_DIAGNOSTICS));
        row("진단 정보 삭제", "기기에 저장된 오류 정보", "삭제", () -> {
            Diagnostics.clear(this);
            Ui.toast(this, "지웠어요");
        });
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        row("Ferry", "버전 " + version, "", null);
    }

    private void pickServerBackup(int request) {
        boolean export = request != IMPORT_SERVERS;
        if (request == EXPORT_SERVERS && Store.get(this).servers().isEmpty()) {
            Ui.toast(this, "내보낼 서버가 없어요.");
            return;
        }
        Intent intent = new Intent(export ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType(export ? "application/json" : "*/*");
        if (export) intent.putExtra(Intent.EXTRA_TITLE, request == EXPORT_SERVERS ? "Ferry-servers.json"
                : request == EXPORT_SETTINGS ? "Ferry-settings.json" : "Ferry-diagnostics.json");
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException e) {
            Ui.toast(this, "파일 선택기를 열 수 없어요.");
        }
    }

    private void showLicenses() {
        App.io(() -> {
            try {
                List<String> paths = ThirdPartyNotices.files(getAssets());
                App.ui(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    if (paths.isEmpty()) {
                        Ui.toast(this, "이 빌드에 포함된 라이선스 문서가 없어요.");
                        return;
                    }
                    String[] labels = new String[paths.size()];
                    for (int i = 0; i < labels.length; i++) labels[i] = paths.get(i).substring("third-party/".length());
                    new android.app.AlertDialog.Builder(this).setTitle("오픈소스 라이선스")
                            .setItems(labels, (dialog, index) -> showLicense(paths.get(index)))
                            .setNegativeButton("닫기", null).show();
                });
            } catch (IOException error) {
                App.ui(() -> Ui.toast(this, "라이선스 목록을 읽지 못했어요."));
            }
        });
    }

    private void showLicense(String path) {
        App.io(() -> {
            try {
                String text = ThirdPartyNotices.read(getAssets(), path);
                App.ui(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    ScrollView scroll = new ScrollView(this);
                    TextView notice = Ui.text(this, text, 13, Ui.TEXT, false);
                    notice.setTextIsSelectable(true);
                    notice.setPadding(Ui.dp(18), Ui.dp(12), Ui.dp(18), Ui.dp(12));
                    scroll.setBackgroundColor(Ui.BG);
                    scroll.addView(notice);
                    new android.app.AlertDialog.Builder(this).setTitle(path.substring("third-party/".length()))
                            .setView(scroll).setPositiveButton("닫기", null).show();
                });
            } catch (IOException error) {
                App.ui(() -> Ui.toast(this, "라이선스 문서를 읽지 못했어요."));
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (result != RESULT_OK || (request != EXPORT_SERVERS && request != IMPORT_SERVERS
                && request != EXPORT_SETTINGS && request != EXPORT_DIAGNOSTICS)) return;
        Uri uri = data == null ? null : data.getData();
        if (uri == null) {
            Ui.toast(this, "선택한 파일을 열 수 없어요.");
            return;
        }
        App.io(() -> {
            Store store = Store.get(this);
            String message;
            try {
                if (request != IMPORT_SERVERS) {
                    byte[] backup = request == EXPORT_SERVERS ? store.exportServers()
                            : request == EXPORT_SETTINGS ? store.exportSettings() : Diagnostics.export(this);
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException("선택한 파일에 쓸 수 없어요.");
                        out.write(backup);
                    }
                    message = request == EXPORT_SERVERS ? "서버 목록을 저장했어요."
                            : request == EXPORT_SETTINGS ? "전체 설정을 저장했어요." : "진단 정보를 저장했어요.";
                } else {
                    int added;
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in == null) throw new IOException("선택한 파일을 읽을 수 없어요.");
                        added = store.importServers(in);
                    }
                    message = "설정을 불러왔어요. 서버 " + added + "개 추가 · 필요한 로그인 정보를 다시 설정하세요.";
                }
            } catch (IOException e) {
                Diagnostics.event("SETTINGS_BACKUP_IO_FAILED");
                message = e.getMessage() == null ? "설정 파일을 읽거나 저장하지 못했어요." : e.getMessage();
            } catch (JSONException | SecurityException | IllegalArgumentException e) {
                Diagnostics.event("SETTINGS_BACKUP_INVALID");
                message = "설정 파일이 손상되었거나 형식이 올바르지 않아요. 기존 설정은 그대로예요.";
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
            b.setMinHeight(Ui.dp(48));
            b.setMinimumWidth(Ui.dp(48));
            b.setContentDescription(name + " · " + action);
            b.setFocusable(true);
            b.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
            b.setOnClickListener(v -> click.run());
            r.addView(b);
            r.setOnClickListener(v -> click.run());
            r.setFocusable(true);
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
        MediaPreview.trim();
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
