package com.ferry.sftp;

import android.app.Activity;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

/** Active and pending transfers, and results from previous attempts. */
public class HistoryActivity extends Activity {
    private LinearLayout activeList, pendingList, historyList;
    private ActiveCard activeCard;
    private List<Transfers.Task> pending = Collections.emptyList();
    private long historyRevision = -1;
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
        build();
    }

    @Override
    protected void onResume() {
        super.onResume();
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
        bar.addView(Ui.iconButton(this, R.drawable.ic_delete, Ui.SUB, "전송 기록 지우기", v ->
                Ui.confirm(this, "기록 삭제", "전송 기록을 모두 지울까요?", "삭제", true, () -> {
                    Transfers.clearHistory(this);
                    render();
                })));
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout list = column();
        list.setPadding(Ui.dp(16), Ui.dp(4), Ui.dp(16), Ui.dp(32));
        list.addView(activeList = column());
        list.addView(pendingList = column());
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
            historyList.removeAllViews();
            historyList.addView(section("전송 기록"));
            List<Store.Rec> recs = store.history();
            if (recs.isEmpty()) {
                TextView e = Ui.text(this, "아직 전송 기록이 없어요", 15, Ui.SUB, false);
                e.setGravity(Gravity.CENTER);
                e.setPadding(0, Ui.dp(28), 0, Ui.dp(24));
                historyList.addView(e, new LinearLayout.LayoutParams(-1, -2));
            } else {
                for (Store.Rec r : recs) historyList.addView(row(r), card());
            }
        }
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
            row.setFocusable(true);
            row.setOnClickListener(v -> {
                String title = "처리된 파일 " + r.fileCount + "개";
                if (r.fileCount > r.files.size()) title += " · 처음 " + r.files.size() + "개 표시";
                new android.app.AlertDialog.Builder(this).setTitle(title)
                        .setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1, r.files), null)
                        .setPositiveButton("닫기", null).show();
            });
        }
        row.addView(col, cp);
        if (failed && Transfers.canRetry(r.id)) {
            row.addView(Ui.button(this, "다시 시도", false, v ->
                    Ui.confirm(this, "전송 다시 시도", "실패한 작업을 처음부터 다시 시도할까요?", "다시 시도", false, () -> {
                        if (!Transfers.retry(r.id)) Ui.toast(this, "이 작업은 다시 시도할 수 없어요.");
                        historyRevision = -1;
                        render();
                    })));
        }
        return row;
    }
}
