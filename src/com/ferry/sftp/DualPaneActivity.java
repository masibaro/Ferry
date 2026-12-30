package com.ferry.sftp;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.SftpClient;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Independent folder panes; background jobs use immutable plans and their own connections. */
public class DualPaneActivity extends Activity {
    private static final int REQUEST_STORAGE = 92;
    private final Pane[] panes = {new Pane(0), new Pane(1)};
    private Store store;
    private LinearLayout body, tabs;
    private final TextView[] tabButtons = new TextView[2];
    private TextView taskText, pauseButton, cancelButton;
    private volatile boolean destroyed;
    private boolean checking, notificationAsked, wide, resumed, refreshWhenResumed;
    private int activePane;
    private volatile int previewToken;
    private volatile RemoteClient previewSource, previewDestination;
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateTransferBar();
            App.uiDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.window(this);
        store = Store.get(this);
        activePane = state == null ? 0 : state.getInt("active", 0);
        if (activePane < 0 || activePane > 1) activePane = 0;
        Server initial = store.server(getIntent().getStringExtra("id"));
        if (initial == null) initial = store.server(Server.LOCAL_ID);
        Server opposite = store.server(Server.LOCAL_ID);
        if (initial.isLocal() && !store.servers().isEmpty()) opposite = store.servers().get(0);
        for (int i = 0; i < panes.length; i++) {
            Pane pane = panes[i];
            Server fallback = i == 0 ? initial : opposite;
            pane.server = state == null ? fallback : store.server(state.getString("server" + i, fallback.id));
            if (pane.server == null) pane.server = fallback;
            pane.path = state == null ? (i == 0 ? getIntent().getStringExtra("path") : null) : state.getString("path" + i);
            if (state != null) {
                ArrayList<String> selected = state.getStringArrayList("selected" + i);
                if (selected != null) pane.selected.addAll(selected);
                pane.scroll = state.getInt("scroll" + i);
            }
        }
        build();
        for (Pane pane : panes) load(pane, pane.path, true);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        for (Pane pane : panes) if (pane.list != null) pane.scroll = pane.list.getFirstVisiblePosition();
        Ui.window(this);
        build();
    }

    private void build() {
        LinearLayout root = column();
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        toolbar.addView(Ui.iconButton(this, R.drawable.ic_back, Ui.TEXT, "두 창 닫기", v -> finish()));
        toolbar.addView(Ui.text(this, "두 창 파일 관리", 19, Ui.TEXT, true), Ui.weight(1));
        toolbar.addView(Ui.iconButton(this, R.drawable.ic_refresh, Ui.TEXT, "두 창 새로고침", v -> {
            invalidatePreview();
            for (Pane pane : panes) load(pane, pane.path, true);
        }));
        toolbar.addView(Ui.iconButton(this, R.drawable.ic_history, Ui.TEXT, "전송 관리", v ->
                startActivity(new Intent(this, HistoryActivity.class))));
        root.addView(toolbar);
        tabs = new LinearLayout(this);
        for (int i = 0; i < panes.length; i++) {
            final int index = i;
            tabButtons[i] = Ui.button(this, "", false, v -> {
                activePane = index;
                adapt();
            });
            tabButtons[i].setSingleLine(true);
            tabButtons[i].setEllipsize(TextUtils.TruncateAt.END);
            tabs.addView(tabButtons[i], new LinearLayout.LayoutParams(0, -2, 1));
        }
        root.addView(tabs);
        body = new LinearLayout(this);
        for (Pane pane : panes) {
            pane.build();
            body.addView(pane.box, new LinearLayout.LayoutParams(0, -1, 1));
        }
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout transfer = new LinearLayout(this);
        transfer.setGravity(Gravity.CENTER_VERTICAL);
        transfer.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        taskText = Ui.text(this, "", 12, Ui.SUB, false);
        taskText.setMaxLines(2);
        taskText.setEllipsize(TextUtils.TruncateAt.END);
        taskText.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));
        transfer.addView(taskText, Ui.weight(1));
        pauseButton = Ui.button(this, "일시정지", false, v -> {
            Transfers.Task task = Transfers.active();
            if (task != null) {
                if (task.paused) Transfers.resume(task);
                else Transfers.pause(task);
                updateTransferBar();
            }
        });
        transfer.addView(pauseButton);
        cancelButton = Ui.button(this, "취소", false, v -> {
            if (checking) {
                invalidatePreview();
                updatePanes();
                return;
            }
            Transfers.Task task = Transfers.active();
            List<Transfers.Task> waiting = Transfers.waiting();
            if (task == null && !waiting.isEmpty()) task = waiting.get(0);
            if (task != null) Transfers.cancel(task);
            updateTransferBar();
        });
        transfer.addView(cancelButton);
        root.addView(transfer);
        root.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) adapt();
        });
        setContentView(root);
        WindowInsetsSafety.install(this);
        adapt();
        updateTransferBar();
    }

    private LinearLayout column() {
        LinearLayout result = new LinearLayout(this);
        result.setOrientation(LinearLayout.VERTICAL);
        return result;
    }

    private void adapt() {
        if (body == null) return;
        int width = body.getWidth() == 0 ? getResources().getConfiguration().screenWidthDp : AdaptiveLayout.widthDp(body);
        wide = width >= 840 || width >= 700
                && getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        body.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        tabs.setVisibility(wide ? View.GONE : View.VISIBLE);
        for (Pane pane : panes) {
            pane.box.setVisibility(wide || pane.index == activePane ? View.VISIBLE : View.GONE);
            pane.box.setLayoutParams(wide ? new LinearLayout.LayoutParams(0, -1, 1)
                    : new LinearLayout.LayoutParams(-1, 0, 1));
            pane.render();
        }
    }

    private final class Pane {
        final int index;
        final Set<String> selected = new HashSet<>();
        final List<RemoteEntry> entries = new ArrayList<>();
        Server server;
        String path, error = "";
        volatile int generation, selectionRevision;
        volatile RemoteClient inFlight;
        boolean loading, loaded, permission, changedHost;
        int scroll;
        LinearLayout box;
        TextView serverButton, pathView, status, retry, selection, destination, copy, move;
        ProgressBar progress;
        ListView list;
        EntryAdapter adapter;

        Pane(int index) { this.index = index; }

        void build() {
            box = column();
            box.setPadding(Ui.dp(8), Ui.dp(4), Ui.dp(8), Ui.dp(8));
            box.setBackground(Ui.rect(Ui.SURFACE, 12, Ui.LINE));
            LinearLayout heading = new LinearLayout(DualPaneActivity.this);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            serverButton = Ui.button(DualPaneActivity.this, "", false, v -> chooseServer(this));
            serverButton.setSingleLine(true);
            serverButton.setEllipsize(TextUtils.TruncateAt.END);
            heading.addView(serverButton, Ui.weight(1));
            heading.addView(Ui.iconButton(DualPaneActivity.this, R.drawable.ic_back, Ui.TEXT, side() + " 상위 폴더", v -> up(this)));
            heading.addView(Ui.iconButton(DualPaneActivity.this, R.drawable.ic_more, Ui.TEXT, side() + " 선택 메뉴", v ->
                    new Ui.Sheet(DualPaneActivity.this, side() + " 선택", null)
                            .item(R.drawable.ic_select, "모두 선택", false, () -> {
                                invalidatePreview();
                                for (RemoteEntry e : entries) selected.add(e.path);
                                selectionRevision++;
                                activePane = index;
                                updatePanes();
                            })
                            .item(R.drawable.ic_close, "선택 해제", false, () -> {
                                invalidatePreview();
                                selected.clear();
                                selectionRevision++;
                                updatePanes();
                            })
                            .item(R.drawable.ic_file, "현재 폴더를 한 창으로 열기", false, () -> openBrowser(this))
                            .show()));
            box.addView(heading);
            pathView = Ui.ellipsized(Ui.mono(DualPaneActivity.this, "", 12, Ui.SUB), TextUtils.TruncateAt.MIDDLE);
            pathView.setPadding(Ui.dp(6), Ui.dp(5), Ui.dp(6), Ui.dp(8));
            pathView.setTextIsSelectable(true);
            box.addView(pathView);
            progress = new ProgressBar(DualPaneActivity.this, null, android.R.attr.progressBarStyleHorizontal);
            progress.setIndeterminate(true);
            box.addView(progress, Ui.lp(-1, Ui.dp(3)));
            status = Ui.text(DualPaneActivity.this, "", 13, Ui.SUB, false);
            status.setPadding(Ui.dp(6), Ui.dp(8), Ui.dp(6), Ui.dp(8));
            status.setMaxLines(5);
            box.addView(status);
            retry = Ui.button(DualPaneActivity.this, "다시 시도", false, v -> {
                activePane = index;
                if (permission) requestStorage();
                else if (changedHost) openBrowser(this);
                else load(this, path, true);
            });
            box.addView(retry);
            list = new ListView(DualPaneActivity.this);
            list.setDivider(null);
            list.setAdapter(adapter = new EntryAdapter(this));
            list.setOnItemClickListener((parent, view, position, id) -> {
                activePane = index;
                RemoteEntry e = entries.get(position);
                if (selected.isEmpty() && e.dir && !e.link) load(this, e.path, false);
                else toggle(this, e);
            });
            list.setOnItemLongClickListener((parent, view, position, id) -> {
                toggle(this, entries.get(position));
                return true;
            });
            box.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
            selection = Ui.text(DualPaneActivity.this, "", 12, Ui.TEXT, true);
            box.addView(selection);
            destination = Ui.ellipsized(Ui.text(DualPaneActivity.this, "", 12, Ui.SUB, false), TextUtils.TruncateAt.MIDDLE);
            destination.setPadding(0, Ui.dp(4), 0, Ui.dp(4));
            box.addView(destination);
            LinearLayout actions = new LinearLayout(DualPaneActivity.this);
            copy = Ui.button(DualPaneActivity.this, "반대 창으로 복사", true, v -> review(this, false));
            move = Ui.button(DualPaneActivity.this, "반대 창으로 이동", false, v -> review(this, true));
            actions.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            actions.addView(move, new LinearLayout.LayoutParams(0, -2, 1));
            box.addView(actions);
            list.setSelection(scroll);
        }

        String side() { return index == 0 ? "왼쪽" : "오른쪽"; }

        void render() {
            if (box == null) return;
            serverButton.setText(side() + " · " + server.label() + " ▾");
            pathView.setText(path == null ? "시작 폴더" : path);
            progress.setVisibility(loading ? View.VISIBLE : View.GONE);
            status.setText(loading ? "폴더 불러오는 중…" : !error.isEmpty() ? error : entries.isEmpty() ? "비어 있는 폴더예요" : "");
            status.setTextColor(error.isEmpty() ? Ui.SUB : Ui.DANGER);
            status.setVisibility(loading || !error.isEmpty() || entries.isEmpty() ? View.VISIBLE : View.GONE);
            retry.setVisibility(!loading && !error.isEmpty() ? View.VISIBLE : View.GONE);
            retry.setText(permission ? "휴대폰 파일 접근 권한" : changedHost ? "한 창에서 호스트 키 확인" : "다시 시도");
            list.setVisibility(loaded && !loading ? View.VISIBLE : View.INVISIBLE);
            selection.setText(selected.size() + "개 선택 · " + entries.size() + "개 항목");
            Pane other = panes[1 - index];
            destination.setText("대상: " + other.side() + " · " + other.server.label() + " · " + (other.path == null ? "폴더 선택 필요" : other.path));
            boolean enabled = !checking && loaded && !loading && !selected.isEmpty() && other.loaded && !other.loading;
            copy.setEnabled(enabled);
            move.setEnabled(enabled);
            tabButtons[index].setText(side() + " · " + server.label() + (selected.isEmpty() ? "" : " · " + selected.size()));
            tabButtons[index].setBackground(Ui.rect(index == activePane ? Ui.SELECT : Ui.SURFACE, 12, Ui.LINE));
            adapter.notifyDataSetChanged();
        }

        void cancelLoad() {
            generation++;
            RemoteClient previous = inFlight;
            inFlight = null;
            if (previous != null) App.io(previous::close);
        }
    }

    private final class EntryAdapter extends BaseAdapter {
        final Pane pane;
        EntryAdapter(Pane pane) { this.pane = pane; }
        @Override public int getCount() { return pane.entries.size(); }
        @Override public Object getItem(int position) { return pane.entries.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            RemoteEntry entry = pane.entries.get(position);
            LinearLayout row = new LinearLayout(DualPaneActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(4), Ui.dp(8));
            row.setBackground(Ui.rect(pane.selected.contains(entry.path) ? Ui.SELECT : Ui.SURFACE, 10, 0));
            row.addView(Ui.icon(DualPaneActivity.this, entry.dir ? R.drawable.ic_folder : R.drawable.ic_file, Ui.SUB, 20));
            LinearLayout names = column();
            names.setPadding(Ui.dp(8), 0, 0, 0);
            names.addView(Ui.ellipsized(Ui.text(DualPaneActivity.this, entry.name, 14, Ui.TEXT, true), TextUtils.TruncateAt.MIDDLE));
            names.addView(Ui.text(DualPaneActivity.this, (entry.dir ? "폴더" : Ui.size(entry.size))
                    + (entry.link ? " · 링크" : "") + (entry.mtime > 0 ? " · " + Ui.date(entry.mtime) : ""), 11, Ui.SUB, false));
            row.addView(names, Ui.weight(1));
            CheckBox check = new CheckBox(DualPaneActivity.this);
            check.setChecked(pane.selected.contains(entry.path));
            check.setContentDescription(entry.name + " 선택");
            check.setFocusable(false);
            check.setOnClickListener(v -> toggle(pane, entry));
            row.addView(check);
            return row;
        }
    }

    private void toggle(Pane pane, RemoteEntry entry) {
        invalidatePreview();
        activePane = pane.index;
        if (!pane.selected.remove(entry.path)) pane.selected.add(entry.path);
        pane.selectionRevision++;
        updatePanes();
    }

    private void chooseServer(Pane pane) {
        Ui.Sheet sheet = new Ui.Sheet(this, pane.side() + " 서버 선택", "각 창의 서버와 폴더를 따로 선택할 수 있어요.");
        List<Server> servers = new ArrayList<>();
        servers.add(store.server(Server.LOCAL_ID));
        servers.addAll(store.servers());
        for (Server server : servers) {
            sheet.item(server.isLocal() ? R.drawable.ic_folder : R.drawable.ic_server,
                    (pane.server.id.equals(server.id) ? "✓ " : "") + server.label(), false, () -> {
                        invalidatePreview();
                        pane.cancelLoad();
                        pane.server = server;
                        pane.path = null;
                        pane.entries.clear();
                        pane.selected.clear();
                        pane.selectionRevision++;
                        pane.loaded = false;
                        activePane = pane.index;
                        load(pane, null, false);
                    });
        }
        sheet.show();
    }

    private void up(Pane pane) {
        activePane = pane.index;
        if (pane.path == null || !pane.loaded || pane.loading) return;
        if (pane.path.equals("/") || pane.server.isLocal() && pane.path.equals(pane.server.startPath)) return;
        load(pane, Paths.parent(pane.path), false);
    }

    private void openBrowser(Pane pane) {
        if (!pane.loading) startActivity(new Intent(this, BrowserActivity.class)
                .putExtra("id", pane.server.id).putExtra("path", pane.path));
    }

    private void load(Pane pane, String requested, boolean retainSelection) {
        invalidatePreview();
        pane.cancelLoad();
        if (!retainSelection) {
            pane.selected.clear();
            pane.selectionRevision++;
            pane.scroll = 0;
        }
        if (requested != null) pane.path = requested;
        pane.loaded = false;
        pane.error = "";
        pane.changedHost = false;
        pane.permission = pane.server.isLocal() && !ServerListActivity.hasStorageAccess(this);
        if (pane.permission) {
            pane.loading = false;
            pane.error = "휴대폰 파일 접근 권한을 허용한 뒤 다시 시도하세요.";
            updatePanes();
            return;
        }
        if (Server.FTP.equals(pane.server.protocol) && store.pref("ftp_warning:" + pane.server.id, 0) != 1) {
            pane.loading = false;
            pane.error = "FTP 연결 전 보안 안내를 확인하세요.";
            updatePanes();
            Server offered = pane.server;
            Ui.confirm(this, "암호화되지 않는 FTP", "FTP는 비밀번호와 파일을 암호화하지 않아요. 가능하면 SFTP 또는 FTPS를 사용하세요.",
                    "FTP로 연결", true, () -> {
                        if (!pane.server.id.equals(offered.id) || destroyed) return;
                        store.setPref("ftp_warning:" + offered.id, 1);
                        load(pane, requested, retainSelection);
                    });
            return;
        }
        pane.loading = true;
        pane.entries.clear();
        updatePanes();
        final int token = pane.generation;
        Server profile = pane.server.copy();
        Context app = getApplicationContext();
        RemoteClient client = App.newClient(app, profile);
        pane.inFlight = client;
        App.io(() -> {
            String path = requested;
            List<RemoteEntry> listed = null;
            String failure = null;
            boolean hostChanged = false;
            try {
                if (profile.credentialsError != null) throw new IOException(profile.credentialsError);
                if (destroyed || token != pane.generation) throw new RemoteClient.Cancelled();
                client.connect();
                if (path == null || path.isEmpty()) path = profile.startPath.isEmpty() ? client.home() : profile.startPath;
                path = client.canonicalDirectory(path);
                RemoteEntry folder = client.stat(path);
                if (folder == null || !folder.dir || folder.link) throw new IOException("일반 폴더를 선택하세요");
                listed = new ArrayList<>();
                for (RemoteEntry entry : client.list(path)) if (store.showHidden() || !entry.name.startsWith(".")) listed.add(entry);
                FileOperations.sort(listed, store.sortMode());
            } catch (IOException | RuntimeException error) {
                failure = error.getMessage() == null ? error.toString() : error.getMessage();
                hostChanged = error instanceof SftpClient.HostKeyChanged;
            } finally {
                client.close();
                if (pane.inFlight == client) pane.inFlight = null;
            }
            final String resultPath = path, error = failure;
            final List<RemoteEntry> result = listed;
            final boolean changedHost = hostChanged;
            App.ui(() -> {
                if (destroyed || token != pane.generation) return;
                pane.loading = false;
                pane.error = error == null ? "" : error + (changedHost ? "\n한 창에서 키를 확인한 뒤 새로고침하세요." : "");
                pane.changedHost = changedHost;
                pane.loaded = error == null;
                if (error == null) {
                    pane.path = resultPath;
                    pane.entries.addAll(result);
                    Set<String> paths = new HashSet<>();
                    for (RemoteEntry entry : result) paths.add(entry.path);
                    pane.selected.retainAll(paths);
                    pane.list.setSelection(pane.scroll);
                }
                updatePanes();
            });
        });
    }

    private void requestStorage() {
        if (Build.VERSION.SDK_INT == 29) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQUEST_STORAGE);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException error) { Ui.toast(this, "파일 접근 설정을 열 수 없어요: " + error.getMessage()); }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == REQUEST_STORAGE && ServerListActivity.hasStorageAccess(this)) {
            for (Pane pane : panes) if (pane.permission) load(pane, pane.path, true);
        }
    }

    private void updatePanes() {
        for (Pane pane : panes) pane.render();
        updateTransferBar();
    }

    private void invalidatePreview() {
        previewToken++;
        checking = false;
        RemoteClient source = previewSource, destination = previewDestination;
        previewSource = previewDestination = null;
        if (source != null) App.io(source::close);
        if (destination != null && destination != source) App.io(destination::close);
    }

    private void review(Pane sourcePane, boolean move) {
        Pane destinationPane = panes[1 - sourcePane.index];
        if (checking || !sourcePane.loaded || !destinationPane.loaded || sourcePane.loading || destinationPane.loading) return;
        List<RemoteEntry> chosen = new ArrayList<>();
        for (RemoteEntry entry : sourcePane.entries) if (sourcePane.selected.contains(entry.path)) chosen.add(DualPaneTransfer.snapshot(entry));
        if (chosen.isEmpty()) return;
        final int sourceGeneration = sourcePane.generation, destinationGeneration = destinationPane.generation;
        final int selectionRevision = sourcePane.selectionRevision;
        final Server source = sourcePane.server.copy(), destination = destinationPane.server.copy();
        final String sourcePath = sourcePane.path, destinationPath = destinationPane.path;
        final int token = ++previewToken;
        checking = true;
        updatePanes();
        Context app = getApplicationContext();
        RemoteClient src = App.newClient(app, source);
        RemoteClient dst = source.id.equals(destination.id) ? src : App.newClient(app, destination);
        previewSource = src;
        previewDestination = dst;
        App.io(() -> {
            try {
                FileOperations.Check check = () -> {
                    if (destroyed || token != previewToken || sourceGeneration != sourcePane.generation
                            || destinationGeneration != destinationPane.generation || selectionRevision != sourcePane.selectionRevision) {
                        throw new RemoteClient.Cancelled();
                    }
                };
                check.run();
                if (source.credentialsError != null) throw new IOException(source.credentialsError);
                if (destination.credentialsError != null) throw new IOException(destination.credentialsError);
                src.connect();
                if (dst != src) dst.connect();
                DualPaneTransfer.Plan plan = DualPaneTransfer.inspect(src, dst, chosen, sourcePath, destinationPath,
                        src == dst, move, check);
                App.ui(() -> {
                    if (destroyed || token != previewToken) return;
                    checking = false;
                    updatePanes();
                    showReview(sourcePane, destinationPane, source, destination, plan, sourceGeneration,
                            destinationGeneration, selectionRevision);
                });
            } catch (IOException | RuntimeException error) {
                App.ui(() -> {
                    if (destroyed || token != previewToken) return;
                    checking = false;
                    updatePanes();
                    Ui.toast(this, "전송 대상을 확인할 수 없어요: " + error.getMessage());
                });
            } finally {
                src.close();
                if (dst != src) dst.close();
                if (previewSource == src) previewSource = null;
                if (previewDestination == dst) previewDestination = null;
            }
        });
    }

    private void showReview(Pane sourcePane, Pane destinationPane, Server source, Server destination,
                            DualPaneTransfer.Plan plan, int sourceGeneration, int destinationGeneration, int revision) {
        String label = plan.move ? "이동" : "복사";
        StringBuilder description = new StringBuilder(source.label() + ":" + plan.source + "\n→ "
                + destination.label() + ":" + plan.destination + "\n\n");
        for (int i = 0; i < Math.min(6, plan.entries.size()); i++) description.append(plan.entries.get(i).name).append('\n');
        if (plan.entries.size() > 6) description.append("외 ").append(plan.entries.size() - 6).append("개\n");
        description.append("\n같은 이름 ").append(plan.conflicts.size()).append("개");
        description.append("\n합치기는 기존 파일을 지우지 않아요. 건너뛴 이동 원본은 그대로 남아요.");
        if (plan.move && !plan.sameServer) description.append("\n이동은 저장본과 원본을 다시 읽어 비교한 뒤 삭제해요.");
        Ui.Sheet sheet = new Ui.Sheet(this, plan.entries.size() + "개 " + label + " · 확인", description.toString());
        sheet.item(R.drawable.ic_copy, plan.conflicts.isEmpty() ? label + " 시작 · 새 충돌 시 번호 붙이기" : "같은 이름에 번호 붙여 " + label,
                false, () -> enqueue(sourcePane, destinationPane, source, destination, plan,
                        FileOperations.Conflict.KEEP_BOTH, sourceGeneration, destinationGeneration, revision));
        if (!plan.conflicts.isEmpty()) {
            sheet.item(R.drawable.ic_select, "같은 이름 건너뛰기", false, () -> enqueue(sourcePane, destinationPane, source,
                    destination, plan, FileOperations.Conflict.SKIP, sourceGeneration, destinationGeneration, revision));
            sheet.item(R.drawable.ic_folder, "폴더 합치기 · 파일 충돌 시 번호 붙이기", false, () -> enqueue(sourcePane,
                    destinationPane, source, destination, plan, FileOperations.Conflict.MERGE_KEEP_BOTH,
                    sourceGeneration, destinationGeneration, revision));
            sheet.item(R.drawable.ic_folder, "폴더 합치기 · 파일 충돌 시 건너뛰기", false, () -> enqueue(sourcePane,
                    destinationPane, source, destination, plan, FileOperations.Conflict.MERGE_SKIP,
                    sourceGeneration, destinationGeneration, revision));
            sheet.item(R.drawable.ic_delete, "기존 항목 전체 교체", true, () -> Ui.confirm(this, "전체 교체 확인",
                    "같은 이름의 기존 항목을 교체해요. 기존 폴더의 다른 파일도 사라져요. 폴더 합치기와는 달라요.",
                    "전체 교체", true, () -> enqueue(sourcePane, destinationPane, source, destination, plan,
                            FileOperations.Conflict.REPLACE, sourceGeneration, destinationGeneration, revision)));
        }
        sheet.show();
    }

    private void enqueue(Pane sourcePane, Pane destinationPane, Server source, Server destination,
                         DualPaneTransfer.Plan plan, FileOperations.Conflict policy, int sourceGeneration,
                         int destinationGeneration, int revision) {
        if (sourceGeneration != sourcePane.generation || destinationGeneration != destinationPane.generation
                || revision != sourcePane.selectionRevision || !source.id.equals(sourcePane.server.id)
                || !destination.id.equals(destinationPane.server.id)) {
            Ui.toast(this, "서버·폴더·선택이 바뀌었어요. 다시 전송을 확인하세요.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && !notificationAsked
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notificationAsked = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 93);
        }
        Context app = getApplicationContext();
        WeakReference<DualPaneActivity> owner = new WeakReference<>(this);
        boolean verify = store.pref("verify_transfer", 0) == 1;
        boolean queued = Transfers.run(app, plan.move ? "두 창 이동" : "두 창 복사", source.label(),
                plan.entries.get(0).name, task -> runTransfer(app, source, destination, plan, policy, verify, task), () -> {
                    DualPaneActivity activity = owner.get();
                    if (activity == null || activity.destroyed) return;
                    if (activity.resumed) {
                        for (Pane pane : activity.panes) activity.load(pane, pane.path, true);
                    } else activity.refreshWhenResumed = true;
                });
        if (queued) {
            sourcePane.selected.clear();
            sourcePane.selectionRevision++;
            updatePanes();
        }
    }

    private static void runTransfer(Context app, Server source, Server destination, DualPaneTransfer.Plan plan,
                                    FileOperations.Conflict policy, boolean verify, Transfers.Task task) throws IOException {
        task.checkpoint();
        task.count = plan.entries.size();
        task.historyName = plan.entries.get(0).name;
        task.recovery(plan.move ? "move" : "copy", source.id, sourcePaths(plan), destination.label() + ":" + plan.destination);
        RemoteClient src = App.newClient(app, source);
        RemoteClient dst = plan.sameServer ? src : App.newClient(app, destination);
        try {
            if (source.credentialsError != null) throw new IOException(source.credentialsError);
            if (destination.credentialsError != null) throw new IOException(destination.credentialsError);
            src.connect();
            task.checkpoint();
            if (dst != src) dst.connect();
            if (!plan.move || !plan.sameServer) {
                task.current = "폴더 분석 중…";
                for (RemoteEntry entry : plan.entries) {
                    if (policy == FileOperations.Conflict.SKIP && plan.conflicts.containsKey(entry.name)) continue;
                    long size = FileOperations.size(src, entry, task::checkpoint);
                    if (Long.MAX_VALUE - task.total < size) throw new IOException("전송 크기의 합이 너무 커요");
                    task.total += size;
                }
            }
            DualPaneTransfer.Result result = DualPaneTransfer.execute(src, dst, plan, policy, task::checkpoint, task::progress,
                    new DualPaneTransfer.Events() {
                        @Override public void starting(RemoteEntry entry, int index) {
                            task.idx = index;
                            task.current = entry.name;
                        }
                        @Override public void writing(String path) { task.current = path; }
                        @Override public void published(String path) {
                            Transfers.Task.FileBatch batch = task.fileBatch();
                            batch.add(path);
                            task.completeFiles(batch);
                        }
                        @Override public void sourceStaged(String original, String temporary) throws IOException {
                            task.current = original + " · 이동 원본 검증 중…";
                            task.recovery("move", source.id, sourcePaths(plan)
                                    + "\n이동 원본 임시 경로(완료 시 삭제됨): " + temporary, destination.label() + ":" + plan.destination);
                        }
                        @Override public void refreshDestination(RemoteClient client, String target, FileOperations.Check check) throws IOException {
                            if (Server.GDRIVE.equals(destination.protocol)) {
                                for (String parent : Paths.chain(Paths.parent(target))) {
                                    check.run();
                                    client.list(parent);
                                }
                            }
                        }
                    }, verify);
            if (result.skipped > 0 || result.sourceRemainders) task.warning = "건너뛴 항목과 미이동 원본은 그대로 남아요.";
            App.ui(() -> Ui.toast(app, (plan.move ? "이동" : "복사") + " 완료 · " + result.transferred
                    + "개 처리 · " + result.skipped + "개 건너뜀" + (result.sourceRemainders ? " · 남은 원본 확인" : "")));
        } finally {
            src.close();
            if (dst != src) dst.close();
        }
    }

    private static String sourcePaths(DualPaneTransfer.Plan plan) {
        List<String> paths = new ArrayList<>();
        for (RemoteEntry entry : plan.entries) paths.add(entry.path);
        return String.join("\n", paths);
    }

    private void updateTransferBar() {
        if (taskText == null) return;
        Transfers.Task active = Transfers.active();
        List<Transfers.Task> waiting = Transfers.waiting();
        taskText.setText(checking ? "원본과 대상 충돌을 확인하는 중…"
                : active != null ? active.heading() + " · " + active.detail() + (waiting.isEmpty() ? "" : " · 대기 " + waiting.size())
                : waiting.isEmpty() ? "선택 → 반대 창으로 전송 · 좁은 화면에서는 탭으로 전환" : "전송 대기 " + waiting.size() + "개");
        pauseButton.setVisibility(active == null ? View.GONE : View.VISIBLE);
        pauseButton.setEnabled(active != null && !active.cancel);
        pauseButton.setText(active != null && active.paused ? "계속" : "일시정지");
        cancelButton.setText(checking ? "확인 취소" : "취소");
        cancelButton.setVisibility(!checking && active == null && waiting.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override public void onBackPressed() {
        Pane pane = panes[activePane];
        if (!pane.selected.isEmpty()) {
            pane.selected.clear();
            pane.selectionRevision++;
            invalidatePreview();
            updatePanes();
        } else if (pane.loaded && !pane.path.equals("/") && (!pane.server.isLocal() || !pane.path.equals(pane.server.startPath))) up(pane);
        else super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        App.cancelUi(ticker);
        ticker.run();
        if (refreshWhenResumed) {
            refreshWhenResumed = false;
            for (Pane pane : panes) load(pane, pane.path, true);
        }
        if (ServerListActivity.hasStorageAccess(this)) for (Pane pane : panes) if (pane.permission) load(pane, pane.path, true);
    }

    @Override protected void onPause() {
        resumed = false;
        App.cancelUi(ticker);
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("active", activePane);
        for (Pane pane : panes) {
            state.putString("server" + pane.index, pane.server.id);
            state.putString("path" + pane.index, pane.path);
            state.putStringArrayList("selected" + pane.index, new ArrayList<>(pane.selected));
            state.putInt("scroll" + pane.index, pane.list.getFirstVisiblePosition());
        }
    }

    @Override protected void onDestroy() {
        destroyed = true;
        invalidatePreview();
        for (Pane pane : panes) pane.cancelLoad();
        App.cancelUi(ticker);
        super.onDestroy();
    }
}
