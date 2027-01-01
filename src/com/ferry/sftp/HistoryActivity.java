package com.ferry.sftp;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.io.IOException;
import java.io.OutputStream;

/** Active and pending transfers, and results from previous attempts. */
public class HistoryActivity extends Activity {
    private static final int REQ_EXPORT = 81;
    private LinearLayout activeList, pendingList, recoveryList, historyList;
    private ActiveCard activeCard;
    private List<Transfers.Task> pending = Collections.emptyList();
    private long historyRevision = -1;
    private String query = "", statusFilter = "", kindFilter = "";
    private byte[] pendingExport;
    private int recoveryGeneration;
    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            render();
            App.uiDelayed(this, 700);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.window(this);
        if (b != null) {
            query = b.getString("query", "");
            statusFilter = b.getString("status", "");
            kindFilter = b.getString("kind", "");
        }
        build();
    }

    @Override
    protected void onResume() {
        super.onResume();
        historyRevision = -1;
        refresh.run();
    }

    @Override
    protected void onPause() {
        App.cancelUi(refresh);
        super.onPause();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        Ui.window(this);
        build();
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("query", query);
        state.putString("status", statusFilter);
        state.putString("kind", kindFilter);
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(14), Ui.dp(6));
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Ui.TEXT, "뒤로", v -> finish()));
        TextView title = Ui.text(this, "전송 관리", 19, Ui.TEXT, true);
        title.setPadding(Ui.dp(4), 0, 0, 0);
        bar.addView(title, Ui.weight(1));
        bar.addView(Ui.iconButton(this, R.drawable.ic_sort, Ui.TEXT, "전송 기록 필터", v -> filters()));
        bar.addView(Ui.iconButton(this, R.drawable.ic_download, Ui.TEXT, "표시한 전송 기록 내보내기", v -> export()));
        bar.addView(Ui.iconButton(this, R.drawable.ic_delete, Ui.SUB, "전송 기록 지우기", v ->
                Ui.confirm(this, "기록 삭제", "전송 기록을 지워요. 이어받을 부분 파일은 유지돼요.", "삭제", true, () -> {
                    Transfers.clearHistory(this);
                    render();
                })));
        root.addView(bar);
        EditText search = Ui.field(this, "이름 · 파일 · 서버 · 원본/대상 경로 검색", InputType.TYPE_CLASS_TEXT);
        search.setSingleLine(true);
        search.setText(query);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString();
                historyRevision = -1;
                render();
            }
        });
        LinearLayout.LayoutParams searchParams = Ui.lp(-1, -2);
        searchParams.setMargins(Ui.dp(16), 0, Ui.dp(16), Ui.dp(8));
        root.addView(search, searchParams);

        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = column();
        list.setPadding(Ui.dp(16), Ui.dp(4), Ui.dp(16), Ui.dp(32));
        list.addView(activeList = column());
        list.addView(pendingList = column());
        list.addView(recoveryList = column());
        list.addView(historyList = column());
        activeCard = null;
        pending = Collections.emptyList();
        historyRevision = -1;
        sv.addView(list);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(AdaptiveLayout.centered(root, 840));
    }

    private void render() {
        if (activeList == null) return;
        Transfers.Task active = Transfers.active();
        if (active != (activeCard == null ? null : activeCard.task)) {
            activeList.removeAllViews();
            activeCard = active == null ? null : new ActiveCard(active);
            if (activeCard != null) {
                activeList.addView(section("전송 중"));
                activeList.addView(activeCard.box, card());
            }
        }
        if (activeCard != null) activeCard.update();

        List<Transfers.Task> waiting = Transfers.waiting();
        if (!waiting.equals(pending)) {
            pending = waiting;
            pendingList.removeAllViews();
            if (!pending.isEmpty()) pendingList.addView(section("대기 중 (" + pending.size() + ")"));
            for (Transfers.Task t : pending) pendingList.addView(pendingRow(t), card());
        }

        Store store = Store.get(this);
        long revision = store.historyRevision();
        if (revision != historyRevision) {
            historyRevision = revision;
            renderRecovery(revision);
            historyList.removeAllViews();
            List<Store.Rec> recs = filteredHistory();
            historyList.addView(section("전송 기록 · " + recs.size() + "개"
                    + (statusFilter.isEmpty() && kindFilter.isEmpty() ? "" : " · 필터 적용")));
            if (recs.isEmpty()) {
                TextView e = Ui.text(this, "표시할 전송 기록이 없어요", 15, Ui.SUB, false);
                e.setGravity(Gravity.CENTER);
                e.setPadding(0, Ui.dp(28), 0, Ui.dp(24));
                historyList.addView(e, new LinearLayout.LayoutParams(-1, -2));
            } else {
                for (Store.Rec r : recs) historyList.addView(row(r), card());
            }
        }
    }

    private void renderRecovery(long revision) {
        LinearLayout target = recoveryList;
        int request = ++recoveryGeneration;
        android.content.Context app = getApplicationContext();
        App.io(() -> {
            List<DownloadPlan> plans = Transfers.resumableDownloads(app);
            App.ui(() -> {
                if (isFinishing() || isDestroyed() || request != recoveryGeneration
                        || target != recoveryList || historyRevision != revision) return;
                target.removeAllViews();
                if (plans.isEmpty()) return;
                target.addView(section("이어받을 다운로드 · " + plans.size() + "개"));
                for (DownloadPlan plan : plans) {
                    LinearLayout box = Ui.card(this);
                    box.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
                    box.addView(Ui.text(this, plan.name, 15, Ui.TEXT, true));
                    box.addView(Ui.text(this, plan.path + " → " + LocalDestination.label(plan.destination), 12, Ui.SUB, false));
                    box.addView(Ui.text(this, Ui.size(plan.partial.length()) + " / " + Ui.size(plan.size), 12, Ui.SUB, false));
                    box.addView(Ui.button(this, "이어받기", true, v -> {
                        if (!Transfers.retryDownload(this, plan.id)) Ui.toast(this, "이어받을 수 있는 부분 파일이 없어요.");
                        historyRevision = -1;
                        render();
                    }));
                    target.addView(box, card());
                }
            });
        });
    }

    private List<Store.Rec> filteredHistory() {
        List<Store.Rec> out = new ArrayList<>();
        String needle = query.trim().toLowerCase(Locale.ROOT);
        for (Store.Rec record : Store.get(this).history()) {
            if (!statusFilter.isEmpty() && !statusFilter.equals(record.status)) continue;
            if (!kindFilter.isEmpty() && !kindFilter.equals(record.kind)) continue;
            String text = record.title + "\n" + record.name + "\n" + record.server + "\n" + record.path
                    + "\n" + record.destination + "\n" + record.error + "\n" + String.join("\n", record.files);
            if (!needle.isEmpty() && !text.toLowerCase(Locale.ROOT).contains(needle)) continue;
            out.add(record);
        }
        return out;
    }

    private void filters() {
        Ui.Sheet sheet = new Ui.Sheet(this, "전송 기록 필터", "검색어와 함께 적용돼요. 내보내기도 같은 필터를 사용해요.");
        sheet.item(R.drawable.ic_select, "모든 상태 · 작업", false, () -> {
            statusFilter = kindFilter = "";
            historyRevision = -1;
            render();
        });
        String[] states = {Store.Rec.DONE, Store.Rec.FAILED, Store.Rec.INTERRUPTED, Store.Rec.CANCELLED};
        String[] labels = {"완료", "실패", "중단됨", "취소됨"};
        for (int i = 0; i < states.length; i++) {
            String state = states[i], label = labels[i];
            sheet.item(R.drawable.ic_history, (state.equals(statusFilter) ? "✓ " : "") + label, false, () -> {
                statusFilter = state.equals(statusFilter) ? "" : state;
                historyRevision = -1;
                render();
            });
        }
        sheet.divider();
        java.util.Set<String> kinds = new java.util.LinkedHashSet<>();
        for (Store.Rec record : Store.get(this).history()) if (!record.kind.isEmpty()) kinds.add(record.kind);
        for (String kind : kinds) {
            sheet.item(R.drawable.ic_file, (kind.equals(kindFilter) ? "✓ " : "") + kind, false, () -> {
                kindFilter = kind.equals(kindFilter) ? "" : kind;
                historyRevision = -1;
                render();
            });
        }
        sheet.show();
    }

    private void export() {
        List<String[]> rows = new ArrayList<>();
        rows.add(new String[]{"상태", "작업 종류", "제목", "서버", "이름", "시각(ms)", "소요 시간(ms)", "항목 수",
                "바이트", "원본 경로", "대상 경로", "오류", "처리된 파일"});
        for (Store.Rec record : filteredHistory()) {
            rows.add(new String[]{record.status, record.kind, record.title, record.server, record.name,
                    Long.toString(record.time), Long.toString(record.duration), Integer.toString(record.count),
                    Long.toString(record.bytes), record.path, LocalDestination.label(record.destination), record.error,
                    String.join("\n", record.files)});
        }
        if (rows.size() == 1) {
            Ui.toast(this, "내보낼 기록이 없어요");
            return;
        }
        pendingExport = HistoryExport.csv(rows);
        try {
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/csv").putExtra(Intent.EXTRA_TITLE, "Ferry-history.csv"), REQ_EXPORT);
        } catch (RuntimeException error) {
            pendingExport = null;
            Ui.toast(this, "내보내기 파일 선택기를 열 수 없어요: " + error.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_EXPORT) return;
        byte[] bytes = pendingExport;
        pendingExport = null;
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        if (bytes == null) {
            Ui.toast(this, "화면이 다시 만들어져 내보내기를 다시 시작해야 해요");
            return;
        }
        Uri uri = data.getData();
        App.io(() -> {
            try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new IOException("내보내기 파일을 열 수 없어요");
                out.write(bytes);
                App.ui(() -> Ui.toast(this, "표시한 기록을 CSV로 저장했어요"));
            } catch (IOException | RuntimeException error) {
                App.ui(() -> Ui.toast(this, "기록을 저장하지 못했어요: " + error.getMessage()));
            }
        });
    }

    private LinearLayout column() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        return col;
    }

    private TextView section(String label) {
        TextView v = Ui.text(this, label, 13, Ui.SUB, true);
        v.setPadding(0, Ui.dp(12), 0, Ui.dp(8));
        return v;
    }

    private LinearLayout.LayoutParams card() {
        LinearLayout.LayoutParams p = Ui.lp(-1, -2);
        p.bottomMargin = Ui.dp(8);
        return p;
    }

    private final class ActiveCard {
        final Transfers.Task task;
        final LinearLayout box = column();
        final TextView title = Ui.ellipsized(Ui.text(HistoryActivity.this, "", 15, Ui.TEXT, true), TextUtils.TruncateAt.END);
        final TextView detail = Ui.text(HistoryActivity.this, "", 12, Ui.SUB, false);
        final TextView warning = Ui.text(HistoryActivity.this, "", 12, Ui.DANGER, false);
        final ProgressBar progress = new ProgressBar(HistoryActivity.this, null, android.R.attr.progressBarStyleHorizontal);
        final View cancel;
        final TextView pause;

        ActiveCard(Transfers.Task task) {
            this.task = task;
            box.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(8), Ui.dp(14));
            box.setBackground(Ui.rect(Ui.SELECT, 16, 0));

            LinearLayout top = new LinearLayout(HistoryActivity.this);
            top.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout col = column();
            col.addView(title);
            col.addView(Ui.space(HistoryActivity.this, 3));
            col.addView(detail);
            col.addView(warning);
            top.addView(col, Ui.weight(1));
            cancel = Ui.iconButton(HistoryActivity.this, R.drawable.ic_close, Ui.SUB, "전송 취소", v -> {
                Transfers.cancel(task);
                update();
            });
            top.addView(cancel);
            pause = Ui.button(HistoryActivity.this, "", false, v -> {
                if (task.paused) Transfers.resume(task);
                else Transfers.pause(task);
                update();
            });
            top.addView(pause);
            box.addView(top);

            progress.getProgressDrawable().setTint(Ui.ACCENT);
            progress.setMax(1000);
            LinearLayout.LayoutParams pp = Ui.lp(-1, Ui.dp(4));
            pp.topMargin = Ui.dp(10);
            pp.rightMargin = Ui.dp(8);
            box.addView(progress, pp);
        }

        void update() {
            title.setText(task.heading());
            String sub = task.detail();
            detail.setText(sub.isEmpty() ? task.server : task.server + "  ·  " + sub);
            warning.setText(task.warning);
            warning.setVisibility(task.warning.isEmpty() ? View.GONE : View.VISIBLE);
            cancel.setEnabled(!task.cancel);
            pause.setText(task.paused ? "계속" : "일시정지");
            pause.setEnabled(!task.cancel);
            int p = task.permille();
            progress.setIndeterminate(p < 0);
            if (p >= 0) progress.setProgress(p);
        }
    }

    private View pendingRow(Transfers.Task t) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(14), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        row.setBackground(Ui.rect(Ui.SURFACE, 16, Ui.LINE));
        LinearLayout col = column();
        col.addView(Ui.ellipsized(Ui.text(this, t.title, 15, Ui.TEXT, true), TextUtils.TruncateAt.END));
        String scope = t.name.isEmpty() ? t.server : t.server + "  ·  " + t.name;
        col.addView(Ui.ellipsized(Ui.text(this, scope, 12, Ui.SUB, false), TextUtils.TruncateAt.MIDDLE));
        row.addView(col, Ui.weight(1));
        row.addView(Ui.iconButton(this, R.drawable.ic_close, Ui.SUB, "대기 중인 " + t.title + " 취소", v -> {
            Transfers.cancelPending(t);
            render();
        }));
        return row;
    }

    private View row(Store.Rec r) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(14), Ui.dp(12), Ui.dp(14), Ui.dp(12));
        Ui.press(row, Ui.SURFACE, 16, Ui.LINE);

        boolean ok = Store.Rec.DONE.equals(r.status);
        boolean failed = Store.Rec.FAILED.equals(r.status);
        boolean interrupted = Store.Rec.INTERRUPTED.equals(r.status);
        boolean problem = failed || interrupted;
        int tint = ok ? Ui.ACCENT : problem ? Ui.DANGER : Ui.SUB;
        row.addView(Ui.icon(this, ok ? R.drawable.ic_check : problem ? R.drawable.ic_info : R.drawable.ic_close, tint, 20));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = Ui.weight(1);
        cp.leftMargin = Ui.dp(14);
        String name = r.name.isEmpty() ? r.title : r.name + (r.count > 1 ? " 외 " + (r.count - 1) + "개" : "");
        String state = ok ? "완료" : failed ? "실패" : interrupted ? "중단됨" : "취소됨";
        col.addView(Ui.ellipsized(Ui.text(this, r.title + " · " + state, 12.5f, tint, true), TextUtils.TruncateAt.END));
        col.addView(Ui.space(this, 3));
        col.addView(Ui.ellipsized(Ui.text(this, name, 15, Ui.TEXT, true), TextUtils.TruncateAt.MIDDLE));
        col.addView(Ui.space(this, 3));
        String meta = r.server + "  ·  " + Ui.date(r.time);
        if (r.bytes > 0) meta += "  ·  " + Ui.size(r.bytes);
        col.addView(Ui.ellipsized(Ui.text(this, meta, 12, Ui.SUB, false), TextUtils.TruncateAt.END));
        if (!r.path.isEmpty()) col.addView(Ui.ellipsized(Ui.text(this, "원본: " + r.path, 12, Ui.SUB, false),
                TextUtils.TruncateAt.MIDDLE));
        if (!r.destination.isEmpty()) col.addView(Ui.ellipsized(Ui.text(this,
                "대상: " + LocalDestination.label(r.destination), 12, Ui.SUB, false), TextUtils.TruncateAt.MIDDLE));
        if (problem && !r.error.isEmpty()) {
            col.addView(Ui.space(this, 3));
            TextView err = Ui.text(this, r.error, 12, Ui.DANGER, false);
            err.setMaxLines(2);
            err.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(err);
        }
        if (!r.files.isEmpty()) {
            col.addView(Ui.space(this, 4));
            col.addView(Ui.text(this, "파일 " + r.fileCount + "개 · 목록 보기", 12, Ui.ACCENT, true));
        }
        row.setFocusable(true);
        row.setOnClickListener(v -> detail(r));
        row.addView(col, cp);
        if ((failed || interrupted) && Transfers.canRetry(this, r.id)) {
            row.addView(Ui.button(this, "다시 시도", false, v ->
                    Ui.confirm(this, "전송 다시 시도", "안전한 다운로드는 원본을 확인한 뒤 부분 파일에서 이어받아요.\n이동·삭제는 자동 재시도하지 않아요.",
                            "다시 시도", false, () -> {
                        if (!Transfers.retry(this, r.id)) Ui.toast(this, "이 작업은 다시 시도할 수 없어요.");
                        historyRevision = -1;
                        render();
                    })));
        }
        return row;
    }

    private void detail(Store.Rec record) {
        LinearLayout box = column();
        box.setPadding(Ui.dp(20), Ui.dp(16), Ui.dp(20), Ui.dp(16));
        TextView text = Ui.text(this, record.title + " · " + record.status + "\n" + record.server
                + "\n원본: " + (record.path.isEmpty() ? "-" : record.path)
                + "\n대상: " + (record.destination.isEmpty() ? "-" : LocalDestination.label(record.destination))
                + "\n소요 시간: " + (record.duration / 1000) + "초"
                + "\n처리된 파일: " + record.fileCount + "개"
                + (record.fileCount > record.files.size() ? " · 처음 " + record.files.size() + "개 표시" : "")
                + (record.error.isEmpty() ? "" : "\n\n" + record.error)
                + (record.files.isEmpty() ? "" : "\n\n" + String.join("\n", record.files)), 14, Ui.TEXT, false);
        text.setTextIsSelectable(true);
        box.addView(text);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        new android.app.AlertDialog.Builder(this).setTitle(record.name.isEmpty() ? record.title : record.name)
                .setView(scroll).setPositiveButton("닫기", null).show();
    }
}
