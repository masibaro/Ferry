package com.ferry.sftp;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ferry.sftp.net.Server;

import java.util.ArrayList;
import java.util.List;
import java.util.Comparator;
import java.util.Locale;

public class ServerListActivity extends Activity {
    private static final int REQUEST_STORAGE = 20;
    private LinearLayout list;
    private ScrollView scroll;
    private int layoutWidth;
    private boolean expanded;
    private ArrayList<Uri> incoming = new ArrayList<>();
    private String pendingLocalPath;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        App.initialize(this);
        Ui.window(this);
        if (b == null) readIncoming(getIntent());
        else {
            ArrayList<Uri> saved = b.getParcelableArrayList("incoming");
            if (saved != null) incoming = saved;
            pendingLocalPath = b.getString("pendingLocalPath");
        }
        build();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelableArrayList("incoming", incoming);
        state.putString("pendingLocalPath", pendingLocalPath);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        readIncoming(intent);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.window(this);
        render();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Ui.window(this);
        int position = scroll.getScrollY();
        build();
        render();
        scroll.post(() -> scroll.scrollTo(0, position));
    }

    private void readIncoming(Intent i) {
        incoming = new ArrayList<>();
        try {
            if (Intent.ACTION_VIEW.equals(i.getAction())) {
                if (!addIncoming(i.getData())) invalidShare();
            } else if (Intent.ACTION_SEND.equals(i.getAction())) {
                if (!addIncoming(i.getParcelableExtra(Intent.EXTRA_STREAM))) invalidShare();
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(i.getAction())) {
                ArrayList<?> items = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (items == null || items.isEmpty()) {
                    invalidShare();
                    return;
                }
                for (Object item : items) {
                    if (!addIncoming(item)) {
                        invalidShare();
                        return;
                    }
                }
            }
        } catch (android.os.BadParcelableException e) {
            invalidShare();
        }
    }

    private boolean addIncoming(Object item) {
        if (!(item instanceof Uri)) return false;
        Uri uri = (Uri) item;
        if (!"content".equals(uri.getScheme()) || ShareProvider.AUTHORITY.equals(uri.getAuthority())
                || checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
        incoming.add(uri);
        return true;
    }

    private void invalidShare() {
        incoming.clear();
        Ui.toast(this, "공유된 파일을 읽을 권한이 없거나 지원하지 않는 형식이에요");
    }

    private void build() {
        layoutWidth = getResources().getConfiguration().screenWidthDp;
        expanded = layoutWidth >= AdaptiveLayout.MEDIUM;
        scroll = new ScrollView(this);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(40));
        scroll.addView(list);
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol) return;
            int width = AdaptiveLayout.widthDp(v);
            boolean wasExpanded = expanded;
            boolean hadWideGutter = layoutWidth >= AdaptiveLayout.EXPANDED;
            layoutWidth = width;
            expanded = width >= AdaptiveLayout.MEDIUM;
            if (wasExpanded != expanded || hadWideGutter != (width >= AdaptiveLayout.EXPANDED)) v.post(this::render);
        });
        setContentView(AdaptiveLayout.centered(scroll, 1120));
    }

    private void render() {
        list.removeAllViews();
        final Store store = Store.get(this);
        final List<Server> stored = store.servers();
        final List<Store.Fav> favs = store.favorites();
        int order = store.pref("server_order", 0);
        if (order == 1) stored.sort(Comparator.comparing(Server::label, String.CASE_INSENSITIVE_ORDER));
        else if (order == 2) stored.sort(Comparator.comparing((Server s) -> s.group, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(s -> s.protocol).thenComparing(Server::label, String.CASE_INSENSITIVE_ORDER));
        final List<Server> servers = new ArrayList<>();
        servers.add(store.server(Server.LOCAL_ID));
        servers.addAll(stored);

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(0, Ui.dp(18), 0, Ui.dp(6));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView brand = Ui.text(this, "FERRY", 12, Ui.ACCENT, true);
        brand.setLetterSpacing(0.18f);
        titles.addView(brand);
        titles.addView(Ui.space(this, 6));
        titles.addView(Ui.text(this, "서버", 34, Ui.TEXT, true));
        head.addView(titles, Ui.weight(1));
        FrameLayout gear = Ui.iconButton(this, R.drawable.ic_settings, Ui.TEXT, "설정", v -> startActivity(new Intent(this, SettingsActivity.class)));
        LinearLayout.LayoutParams gp0 = Ui.lp(Ui.dp(48), Ui.dp(48));
        gp0.rightMargin = Ui.dp(8);
        head.addView(gear, gp0);
        FrameLayout hist = Ui.iconButton(this, R.drawable.ic_history, Ui.TEXT, "전송 관리", v -> startActivity(new Intent(this, HistoryActivity.class)));
        LinearLayout.LayoutParams hp0 = Ui.lp(Ui.dp(48), Ui.dp(48));
        hp0.rightMargin = Ui.dp(8);
        head.addView(hist, hp0);
        FrameLayout add = Ui.iconButton(this, R.drawable.ic_add, Ui.ON_PRIMARY, "서버 추가", v -> edit(null));
        add.setLayoutParams(Ui.lp(Ui.dp(52), Ui.dp(52)));
        Ui.press(add, Ui.PRIMARY, 26, 0);
        head.addView(add);
        list.addView(head);
        if (store.storageWarning() != null) {
            TextView warning = Ui.text(this, store.storageWarning(), 14, Ui.DANGER, true);
            warning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            warning.setPadding(Ui.dp(4), Ui.dp(12), Ui.dp(4), Ui.dp(12));
            list.addView(warning, Ui.lp(-1, -2));
        }

        if (!incoming.isEmpty()) {
            TextView banner = Ui.text(this, incoming.size() + "개 파일을 복사할 저장 위치를 선택하세요", 14, Ui.ACCENT, true);
            banner.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(16), Ui.dp(14));
            banner.setBackground(Ui.rect(Ui.SELECT, 14, 0));
            LinearLayout.LayoutParams bp = Ui.lp(-1, -2);
            bp.topMargin = Ui.dp(14);
            list.addView(banner, bp);
        }

        TextView sub = Ui.text(this, stored.isEmpty() ? "SFTP · FTP · Dropbox · Drive 를 추가해 시작하세요"
                : stored.size() + "개의 서버 · 내 휴대폰", 14, Ui.SUB, false);
        LinearLayout.LayoutParams sp = Ui.lp(-2, -2);
        sp.topMargin = Ui.dp(2);
        sp.bottomMargin = Ui.dp(18);
        list.addView(sub, sp);

        TextView playback = Ui.button(this, "재생 기록", false,
                v -> startActivity(new Intent(this, PlaybackHistoryActivity.class)));
        list.addView(playback, cardParams());

        LinearLayout connections = list;
        LinearLayout shortcuts = list;
        if (expanded) {
            LinearLayout columns = new LinearLayout(this);
            connections = new LinearLayout(this);
            connections.setOrientation(LinearLayout.VERTICAL);
            shortcuts = new LinearLayout(this);
            shortcuts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams main = new LinearLayout.LayoutParams(0, -2, 1.2f);
            main.setMarginEnd(Ui.dp(layoutWidth >= AdaptiveLayout.EXPANDED ? 32 : 20));
            columns.addView(connections, main);
            columns.addView(shortcuts, new LinearLayout.LayoutParams(0, -2, 1));
            list.addView(columns, Ui.lp(-1, -2));
        }
        String previousGroup = null;
        for (final Server s : servers) {
            if (order == 2 && !s.isLocal()) {
                String currentGroup = s.group.isEmpty() ? s.protocol.toUpperCase(Locale.ROOT) : s.group;
                if (!currentGroup.equals(previousGroup)) {
                    TextView heading = Ui.text(this, currentGroup, 14, Ui.ACCENT, true);
                    heading.setAccessibilityHeading(true);
                    heading.setPadding(Ui.dp(4), Ui.dp(16), Ui.dp(4), Ui.dp(10));
                    connections.addView(heading);
                    previousGroup = currentGroup;
                }
            }
            connections.addView(serverCard(s), cardParams());
        }
        if (stored.isEmpty()) {
            renderEmpty(expanded ? shortcuts : connections);
            return;
        }

        if (expanded || !favs.isEmpty()) {
            TextView h = Ui.text(this, "즐겨찾기", 13, Ui.SUB, true);
            h.setAccessibilityHeading(true);
            LinearLayout.LayoutParams hp = Ui.lp(-2, -2);
            hp.topMargin = Ui.dp(expanded ? 0 : 26);
            hp.bottomMargin = Ui.dp(10);
            hp.leftMargin = Ui.dp(2);
            shortcuts.addView(h, hp);
            if (favs.isEmpty()) shortcuts.addView(Ui.text(this, "파일 화면에서 폴더를 즐겨찾기에 추가할 수 있어요", 14, Ui.SUB, false));
            for (Store.Fav f : favs) {
                Server owner = null;
                for (Server s : servers) if (s.id.equals(f.serverId)) owner = s;
                if (owner != null) shortcuts.addView(favRow(f, owner), cardParams());
            }
        }
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams p = Ui.lp(-1, -2);
        p.bottomMargin = Ui.dp(10);
        return p;
    }

    private void renderEmpty(LinearLayout parent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Ui.dp(24), Ui.dp(72), Ui.dp(24), 0);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(Ui.rect(Ui.SURFACE, 28, Ui.LINE));
        badge.addView(Ui.icon(this, R.drawable.ic_server, Ui.SUB, 34), new FrameLayout.LayoutParams(Ui.dp(34), Ui.dp(34), Gravity.CENTER));
        box.addView(badge, Ui.lp(Ui.dp(84), Ui.dp(84)));
        box.addView(Ui.space(this, 22));
        TextView t = Ui.text(this, "아직 연결이 없어요", 19, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        box.addView(t);
        box.addView(Ui.space(this, 8));
        TextView d = Ui.text(this, "호스트와 계정만 입력하면 바로 파일을\n둘러보고 옮길 수 있어요.", 14.5f, Ui.SUB, false);
        d.setGravity(Gravity.CENTER);
        d.setLineSpacing(Ui.dp(3), 1f);
        box.addView(d);
        box.addView(Ui.space(this, 26));
        box.addView(Ui.button(this, "서버 추가", true, v -> edit(null)), Ui.lp(-2, -2));
        parent.addView(box, Ui.lp(-1, -2));
    }

    private View serverCard(final Server s) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(14), Ui.dp(14), Ui.dp(6), Ui.dp(14));
        Ui.press(row, Ui.SURFACE, 18, Ui.LINE);

        FrameLayout tile = new FrameLayout(this);
        tile.setBackground(Ui.rect(Ui.SELECT, 14, 0));
        tile.addView(Ui.icon(this, s.isLocal() ? R.drawable.ic_folder : R.drawable.ic_server, Ui.ACCENT, 24), new FrameLayout.LayoutParams(Ui.dp(24), Ui.dp(24), Gravity.CENTER));
        row.addView(tile, Ui.lp(Ui.dp(48), Ui.dp(48)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = Ui.weight(1);
        cp.leftMargin = Ui.dp(14);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(Ui.ellipsized(Ui.text(this, s.label(), 17, Ui.TEXT, true), TextUtils.TruncateAt.END), Ui.lp(-2, -2));
        TextView badge = Ui.text(this, Server.GDRIVE.equals(s.protocol) ? "DRIVE" : s.protocol.toUpperCase(), 10, Ui.SUB, true);
        badge.setPadding(Ui.dp(6), Ui.dp(3), Ui.dp(6), Ui.dp(3));
        badge.setBackground(Ui.rect(0, 6, Ui.LINE));
        LinearLayout.LayoutParams bp = Ui.lp(-2, -2);
        bp.leftMargin = Ui.dp(8);
        top.addView(badge, bp);
        if (s.useKey) {
            LinearLayout.LayoutParams kp = Ui.lp(Ui.dp(14), Ui.dp(14));
            kp.leftMargin = Ui.dp(6);
            top.addView(Ui.icon(this, R.drawable.ic_key, Ui.SUB, 14), kp);
        }
        col.addView(top);
        col.addView(Ui.space(this, 5));
        String who = s.isLocal() ? "내장 저장소 · " + s.startPath : s.isCloud() ? Server.providerName(s.protocol) : (s.user.isEmpty() ? "" : s.user + "@") + s.host + (s.port == Server.defaultPort(s.protocol) ? "" : ":" + s.port);
        col.addView(Ui.ellipsized(Ui.mono(this, who, 12.5f, Ui.SUB), TextUtils.TruncateAt.END));
        row.addView(col, cp);

        row.addView(Ui.iconButton(this, R.drawable.ic_more, Ui.SUB, s.label() + " 메뉴", v -> serverMenu(s)));
        row.setOnClickListener(v -> open(s, null));
        row.setOnLongClickListener(v -> {
            serverMenu(s);
            return true;
        });
        return row;
    }

    private View favRow(final Store.Fav f, final Server owner) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(10), Ui.dp(12));
        Ui.press(row, Ui.SURFACE, 16, Ui.LINE);
        row.addView(Ui.icon(this, R.drawable.ic_star_on, Ui.ACCENT, 20));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = Ui.weight(1);
        cp.leftMargin = Ui.dp(14);
        String nm = f.name == null || f.name.isEmpty() ? f.path : f.name;
        col.addView(Ui.ellipsized(Ui.text(this, nm, 15.5f, Ui.TEXT, true), TextUtils.TruncateAt.END));
        col.addView(Ui.space(this, 3));
        col.addView(Ui.ellipsized(Ui.mono(this, owner.label() + "  " + f.path, 12, Ui.SUB), TextUtils.TruncateAt.MIDDLE));
        row.addView(col, cp);
        row.addView(Ui.icon(this, R.drawable.ic_chevron, Ui.SUB, 20));
        row.setOnClickListener(v -> open(owner, f.path));
        row.setOnLongClickListener(v -> {
            Ui.confirm(this, "즐겨찾기 삭제", nm + " 항목을 목록에서 뺄까요?", "삭제", true, () -> {
                Store.get(this).toggleFavorite(f.serverId, f.path, f.name);
                render();
            });
            return true;
        });
        return row;
    }

    private void serverMenu(final Server s) {
        if (s.isLocal()) {
            open(s, null);
            return;
        }
        Ui.Sheet sheet = new Ui.Sheet(this, s.label(), s.isCloud() ? Server.providerName(s.protocol) : s.protocol.toUpperCase() + " · " + s.host)
                .item(R.drawable.ic_play, "연결", false, () -> open(s, null))
                .item(R.drawable.ic_edit, "편집", false, () -> edit(s))
                .item(R.drawable.ic_copy, "복제", false, () -> {
                    Server c = s.copy();
                    c.id = java.util.UUID.randomUUID().toString();
                    c.name = s.label() + " 복사본";
                    try {
                        if (c.credentialsError != null) throw new IllegalStateException(c.credentialsError);
                        Store.get(this).saveServer(c);
                        render();
                    } catch (IllegalStateException e) {
                        Ui.toast(this, e.getMessage());
                    }
                });
        if (Store.get(this).pref("server_order", 0) == 0) {
            sheet.item(R.drawable.ic_back, "위로 이동", false, () -> moveServer(s, -1))
                    .item(R.drawable.ic_chevron, "아래로 이동", false, () -> moveServer(s, 1));
        }
        sheet.divider()
                .item(R.drawable.ic_delete, "삭제", true, () ->
                        Ui.confirm(this, "서버 삭제", "'" + s.label() + "' 연결 정보와 즐겨찾기가 삭제돼요.", "삭제", true, () -> {
                            try {
                                Store.get(this).deleteServer(s.id);
                                PlaybackHistory.removeServerEverywhere(this, s.id);
                                App.drop(s.id);
                                render();
                            } catch (IllegalStateException e) {
                                Ui.toast(this, e.getMessage());
                            }
                        }))
                .show();
    }

    private void moveServer(Server server, int direction) {
        try {
            if (!Store.get(this).moveServer(server.id, direction))
                Ui.toast(this, direction < 0 ? "첫 번째 서버예요." : "마지막 서버예요.");
            render();
        } catch (IllegalStateException e) {
            Ui.toast(this, e.getMessage());
        }
    }

    private void edit(Server s) {
        Intent i = new Intent(this, ServerEditActivity.class);
        if (s != null) i.putExtra("id", s.id);
        startActivity(i);
    }

    static boolean hasStorageAccess(Activity activity) {
        return android.os.Build.VERSION.SDK_INT >= 30 ? android.os.Environment.isExternalStorageManager()
                : activity.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private void open(Server s, String path) {
        if (s.isLocal() && !hasStorageAccess(this)) {
            if (android.os.Build.VERSION.SDK_INT == 29) {
                pendingLocalPath = path;
                requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE);
                return;
            }
            Ui.confirm(this, "파일 접근 권한", "휴대폰 저장소를 탐색하려면 '모든 파일 접근' 권한이 필요해요. 설정에서 Ferry를 허용해 주세요.", "설정 열기", false, () -> {
                Intent i = new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            });
            return;
        }
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra("id", s.id);
        if (path != null) i.putExtra("path", path);
        if (!incoming.isEmpty()) {
            ClipData cd = ClipData.newRawUri("upload", incoming.get(0));
            for (int k = 1; k < incoming.size(); k++) cd.addItem(new ClipData.Item(incoming.get(k)));
            i.setClipData(cd);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.putExtra("upload", true);
            incoming = new ArrayList<>();
        }
        startActivity(i);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != REQUEST_STORAGE) return;
        if (hasStorageAccess(this)) open(Store.get(this).server(Server.LOCAL_ID), pendingLocalPath);
        else Ui.toast(this, "휴대폰 저장소를 열려면 파일 접근 권한이 필요해요");
        pendingLocalPath = null;
    }
}
