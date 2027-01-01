package com.ferry.sftp;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.Server;

import java.util.HashMap;
import java.util.Map;

public class PlaybackHistoryActivity extends Activity {
    private PlaybackHistory history;
    private int tab;
    private static final String[] KINDS = {PlaybackHistory.VIDEO, PlaybackHistory.READ, PlaybackHistory.MANGA};
    private static final String[] NAMES = {"영상", "독서", "만화"};

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        tab = state == null ? 0 : state.getInt("tab");
        history = new PlaybackHistory(this, KINDS[tab]);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
    }

    @Override protected void onResume() {
        super.onResume();
        render();
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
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
        TextView title = Ui.text(this, "기록", 19, Ui.TEXT, true);
        title.setAccessibilityHeading(true);
        bar.addView(title, Ui.weight(1));
        bar.addView(Ui.iconButton(this, R.drawable.ic_delete, Ui.SUB, NAMES[tab] + " 기록 지우기", v ->
                Ui.confirm(this, NAMES[tab] + " 기록 삭제", tab == 1
                        ? "독서 기록만 지워요. 읽던 위치는 남으며 설정에서 따로 지울 수 있어요."
                        : NAMES[tab] + " 기록과 저장된 이어보기 위치를 모두 지울까요?", "삭제", true, () -> {
                    history.clear();
                    render();
                })));
        root.addView(bar);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(Ui.dp(16), Ui.dp(2), Ui.dp(16), Ui.dp(6));
        for (int i = 0; i < NAMES.length; i++) {
            final int t = i;
            TextView b = Ui.text(this, NAMES[i], 14, i == tab ? Ui.ON_PRIMARY : Ui.TEXT, true);
            b.setGravity(Gravity.CENTER);
            b.setMinHeight(Ui.dp(40));
            Ui.press(b, i == tab ? Ui.PRIMARY : Ui.SURFACE, 20, i == tab ? 0 : Ui.LINE);
            b.setOnClickListener(v -> {
                tab = t;
                history = new PlaybackHistory(this, KINDS[tab]);
                render();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
            lp.rightMargin = i < NAMES.length - 1 ? Ui.dp(8) : 0;
            tabs.addView(b, lp);
        }
        root.addView(tabs);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(32));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(AdaptiveLayout.centered(root, 720));

        Store store = Store.get(this);
        Map<String, Server> servers = new HashMap<>();
        servers.put(Server.LOCAL_ID, store.server(Server.LOCAL_ID));
        for (Server server : store.servers()) servers.put(server.id, server);
        for (PlaybackHistory.Entry entry : history.entries()) {
            Server server = servers.get(entry.serverId);
            if (server != null) addRow(list, server, entry);
        }
        if (list.getChildCount() == 0) {
            list.addView(Ui.text(this, (tab == 0 ? "앱에서 재생한 영상이" : tab == 1 ? "읽은 TXT·EPUB이" : "만화 모드로 본 파일이") + " 여기에 표시돼요.", 15, Ui.SUB, false));
        }
    }

    private void addRow(LinearLayout list, Server server, PlaybackHistory.Entry entry) {
        LinearLayout row = Ui.card(this);
        row.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(16), Ui.dp(12));
        Ui.press(row, Ui.SURFACE, 16, Ui.LINE);
        row.addView(Ui.text(this, server.label(), 12, Ui.SUB, false));
        row.addView(Ui.space(this, 4));
        boolean manga = tab == 2;
        row.addView(Ui.text(this, manga ? Paths.name(Paths.parent(entry.path)) : Paths.name(entry.path), 16, Ui.TEXT, true));
        row.addView(Ui.space(this, 4));
        row.addView(Ui.text(this, manga ? Paths.name(entry.path) : Paths.parent(entry.path), 12, Ui.SUB, false));
        row.addView(Ui.space(this, 6));
        String detail = tab == 0 ? (entry.position > 0 ? PlaybackHistory.time(entry.position) + "부터 이어보기" : "처음부터 재생")
                : tab == 1 ? entry.position + "% 읽음" : entry.position + "페이지";
        row.addView(Ui.text(this, detail, 13, Ui.ACCENT, true));
        row.setFocusable(true);
        row.setScreenReaderFocusable(true);
        row.setOnClickListener(v -> {
            if (server.isLocal() && !ServerListActivity.hasStorageAccess(this)) {
                Ui.toast(this, "서버 목록에서 내 휴대폰을 열고 파일 접근을 허용해 주세요");
            } else if (Server.FTP.equals(server.protocol) && Store.get(this).pref("ftp_warning:" + server.id, 0) != 1) {
                Ui.confirm(this, "암호화되지 않는 FTP", "FTP는 비밀번호와 파일을 암호화하지 않아요.",
                        "FTP로 연결", true, () -> {
                            Store.get(this).setPref("ftp_warning:" + server.id, 1);
                            openEntry(server, entry);
                        });
            } else {
                openEntry(server, entry);
            }
        });
        LinearLayout.LayoutParams params = Ui.lp(-1, -2);
        params.bottomMargin = Ui.dp(8);
        list.addView(row, params);
    }

    private void openEntry(Server server, PlaybackHistory.Entry entry) {
        if (tab == 0) {
            InAppStream.open(this, server, entry.path);
            return;
        }
        if (tab == 1) {
            boolean epub = "epub".equals(entry.reader) || (entry.reader.isEmpty()
                    && entry.path.toLowerCase(java.util.Locale.ROOT).endsWith(".epub"));
            startActivity(new android.content.Intent(this, epub ? EpubActivity.class : TextActivity.class)
                    .putExtra("id", server.id).putExtra("path", entry.path).putExtra("name", Paths.name(entry.path)));
            return;
        }
        startActivity(new android.content.Intent(this, GalleryActivity.class)
                .putExtra("id", server.id).putExtra("path", entry.path)
                .putExtra("manga", true).putExtra("half", entry.half).putExtra("split", entry.split));
    }
}
