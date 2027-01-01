package com.ferry.sftp;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.AbsListView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.ferry.sftp.Transfers.Body;
import com.ferry.sftp.Transfers.Task;
import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.SftpClient;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public class BrowserActivity extends Activity {
    private static final int REQ_UPLOAD = 51;
    private static final int REQ_DESTINATION = 52;
    private FileOperations.Search searchFilter;
    private String filterExtensions = "", filterMin = "", filterMax = "", filterAfter = "", filterBefore = "";

    private Server server;
    private Store store;
    private RemoteClient client;

    private String cwd;
    private final Deque<String> history = new ArrayDeque<>();
    private List<RemoteEntry> entries = new ArrayList<>();
    private final List<RemoteEntry> shown = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private boolean selecting;
    private String query = "";
    private final List<RemoteEntry> deepResults = new ArrayList<>();
    private volatile int deepGen;
    private int deepFolders;
    private RemoteClient deepClient;
    private boolean deepRunning, deepDone;
    private long deepPaint;
    private LinearLayout searchOptions;
    private TextView deepToggle, deepStatus, deepStop;
    private final Runnable deepStart = this::startDeepSearch;
    private int gen;
    private boolean notifAsked;
    private final List<Uri> pendingUploads = new ArrayList<>();
    private boolean checkingUpload;
    private String uploadPickerDirectory;
    private Bundle restoredFolder;
    private int nightMode;

    private TextView titleView, subtitleView, countView, stateText, stateButton, stateButton2;
    private LinearLayout normalBar, selBar, crumbs, favChips, stateBox, pendingBar, taskBar;
    private LinearLayout navigationPane;
    private View navigationDivider, drawerButton, addButton;
    private FrameLayout starButton;
    private HorizontalScrollView crumbScroll, favScroll;
    private EditText searchField;
    private AbsListView listView;
    private ProgressBar loading;
    private Adapter adapter;
    private TextView pendingText, taskTitle, taskSub;
    private ProgressBar taskProgress;
    private Task displayedTask;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.window(this);
        nightMode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        store = Store.get(this);
        server = store.server(getIntent().getStringExtra("id"));
        if (server == null) {
            finish();
            return;
        }
        ClipData cd = getIntent().getClipData();
        if (b != null) {
            ArrayList<Uri> saved = b.getParcelableArrayList("pendingUploads");
            if (saved != null) pendingUploads.addAll(saved);
            restoredFolder = b;
            ArrayList<String> back = b.getStringArrayList("folderHistory");
            if (back != null) history.addAll(back);
        } else if (getIntent().getBooleanExtra("upload", false) && cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) {
                Uri u = cd.getItemAt(i).getUri();
                if (u != null) pendingUploads.add(u);
            }
        }
        build();
        String path = b == null ? getIntent().getStringExtra("path")
                : b.getString("folder", getIntent().getStringExtra("path"));
        if (Server.FTP.equals(server.protocol) && store.pref("ftp_warning:" + server.id, 0) != 1) {
            Runnable warning = () -> Ui.confirm(this, "암호화되지 않는 FTP",
                    "FTP는 비밀번호와 파일을 암호화하지 않아요. 가능하면 SFTP 또는 FTPS를 사용하세요.",
                    "FTP로 연결", true, () -> {
                        store.setPref("ftp_warning:" + server.id, 1);
                        start(path);
                    });
            showError(new IOException("연결하려면 FTP 보안 안내를 확인해 주세요"));
            stateButton.setText("FTP 보안 안내");
            stateButton.setOnClickListener(v -> warning.run());
            stateButton2.setVisibility(View.GONE);
            warning.run();
        } else {
            start(path);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if ((c.uiMode & Configuration.UI_MODE_NIGHT_MASK) != nightMode) {
            recreate();
            return;
        }
        Ui.window(this);
        stopDrag();
        adaptBrowser(c.screenWidthDp);
    }

    // ------------------------------------------------------------------ UI

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        FrameLayout barHost = new FrameLayout(this);
        normalBar = new LinearLayout(this);
        normalBar.setGravity(Gravity.CENTER_VERTICAL);
        normalBar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        drawerButton = Ui.iconButton(this, R.drawable.ic_menu, Ui.TEXT, "서버 및 즐겨찾기 열기", v -> showDrawer());
        normalBar.addView(drawerButton);
        normalBar.addView(Ui.iconButton(this, R.drawable.ic_back, Ui.TEXT, "뒤로", v -> onBackPressed()));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
        subtitleView = Ui.ellipsized(Ui.text(this, server.label(), 12, Ui.SUB, false), TextUtils.TruncateAt.END);
        titleView = Ui.ellipsized(Ui.text(this, "", 19, Ui.TEXT, true), TextUtils.TruncateAt.MIDDLE);
        titles.addView(subtitleView);
        titles.addView(Ui.space(this, 3));
        titles.addView(titleView);
        normalBar.addView(titles, Ui.weight(1));
        normalBar.addView(Ui.iconButton(this, R.drawable.ic_search, Ui.TEXT, "파일 검색", v -> toggleSearch()));
        starButton = Ui.iconButton(this, R.drawable.ic_star, Ui.TEXT, "즐겨찾기 추가", v -> toggleFavorite());
        normalBar.addView(starButton);
        addButton = Ui.iconButton(this, R.drawable.ic_add, Ui.TEXT, "파일 또는 폴더 추가", v -> addMenu());
        normalBar.addView(addButton);
        normalBar.addView(Ui.iconButton(this, R.drawable.ic_more, Ui.TEXT, "파일 화면 메뉴", v -> moreMenu()));
        barHost.addView(normalBar, new FrameLayout.LayoutParams(-1, -2));

        selBar = new LinearLayout(this);
        selBar.setGravity(Gravity.CENTER_VERTICAL);
        selBar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
        selBar.setBackgroundColor(Ui.SELECT);
        selBar.addView(Ui.iconButton(this, R.drawable.ic_close, Ui.TEXT, "선택 해제", v -> clearSelection()));
        countView = Ui.text(this, "", 18, Ui.TEXT, true);
        countView.setPadding(Ui.dp(6), 0, 0, 0);
        selBar.addView(countView, Ui.weight(1));
        selBar.addView(Ui.iconButton(this, R.drawable.ic_copy, Ui.TEXT, "선택 항목 복사", v -> copySelection(false)));
        selBar.addView(Ui.iconButton(this, R.drawable.ic_cut, Ui.TEXT, "선택 항목 잘라내기", v -> copySelection(true)));
        selBar.addView(Ui.iconButton(this, R.drawable.ic_share, Ui.TEXT, "선택 항목 공유", v -> shareSheet(selectedEntries())));
        selBar.addView(Ui.iconButton(this, R.drawable.ic_delete, Ui.DANGER, "선택 항목 삭제", v -> deleteEntries(selectedEntries())));
        selBar.addView(Ui.iconButton(this, R.drawable.ic_more, Ui.TEXT, "선택 항목 메뉴", v -> selectionMore()));
        selBar.setVisibility(View.GONE);
        barHost.addView(selBar, new FrameLayout.LayoutParams(-1, -2));
        root.addView(barHost);

        crumbScroll = new HorizontalScrollView(this);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbs = new LinearLayout(this);
        crumbs.setGravity(Gravity.CENTER_VERTICAL);
        crumbs.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        crumbScroll.addView(crumbs);
        root.addView(crumbScroll, Ui.lp(-1, Ui.dp(38)));

        favScroll = new HorizontalScrollView(this);
        favScroll.setHorizontalScrollBarEnabled(false);
        favChips = new LinearLayout(this);
        favChips.setGravity(Gravity.CENTER_VERTICAL);
        favChips.setPadding(Ui.dp(16), 0, Ui.dp(16), Ui.dp(8));
        favScroll.addView(favChips);
        root.addView(favScroll, Ui.lp(-1, -2));

        searchField = Ui.field(this, "이름으로 검색", InputType.TYPE_CLASS_TEXT);
        searchField.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
        searchField.setVisibility(View.GONE);
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                App.cancelUi(deepStart);
                stopDeepSearch(false);
                if (deepEnabled() && hasSearch()) App.uiDelayed(deepStart, 500);
                applyFilter();
            }
        });
        searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchField.setSingleLine(true);
        searchField.setOnEditorActionListener((v, action, event) -> {
            App.cancelUi(deepStart);
            if (deepEnabled() && hasSearch()) startDeepSearch();
            Ui.hideKeyboard(searchField);
            return true;
        });
        LinearLayout.LayoutParams sfp = Ui.lp(-1, -2);
        sfp.setMargins(Ui.dp(16), 0, Ui.dp(16), Ui.dp(8));
        root.addView(searchField, sfp);

        searchOptions = new LinearLayout(this);
        searchOptions.setGravity(Gravity.CENTER_VERTICAL);
        searchOptions.setVisibility(View.GONE);
        deepToggle = Ui.text(this, "", 13, Ui.TEXT, true);
        deepToggle.setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        deepToggle.setOnClickListener(v -> {
            store.setPref("search_deep", deepEnabled() ? 0 : 1);
            App.cancelUi(deepStart);
            stopDeepSearch(false);
            updateDeepToggle();
            if (deepEnabled() && hasSearch()) startDeepSearch();
            applyFilter();
        });
        searchOptions.addView(deepToggle);
        TextView filterButton = Ui.text(this, "필터", 13, Ui.ACCENT, true);
        filterButton.setPadding(Ui.dp(10), Ui.dp(7), Ui.dp(10), Ui.dp(7));
        filterButton.setOnClickListener(v -> advancedSearch());
        searchOptions.addView(filterButton);
        deepStatus = Ui.ellipsized(Ui.text(this, "", 12.5f, Ui.SUB, false), TextUtils.TruncateAt.END);
        deepStatus.setPadding(Ui.dp(10), 0, Ui.dp(8), 0);
        deepStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        searchOptions.addView(deepStatus, Ui.weight(1));
        deepStop = Ui.text(this, "중지", 13, Ui.DANGER, true);
        deepStop.setPadding(Ui.dp(12), Ui.dp(7), Ui.dp(12), Ui.dp(7));
        deepStop.setBackground(Ui.rect(Ui.SURFACE, 16, Ui.LINE));
        deepStop.setVisibility(View.GONE);
        deepStop.setOnClickListener(v -> stopDeepSearch(true));
        searchOptions.addView(deepStop);
        LinearLayout.LayoutParams sop = Ui.lp(-1, -2);
        sop.setMargins(Ui.dp(16), 0, Ui.dp(16), Ui.dp(8));
        root.addView(searchOptions, sop);
        updateDeepToggle();

        root.addView(Ui.hairline(this));

        TextView pullHint = Ui.text(this, "", 13, Ui.TEXT, true);
        pullHint.setPadding(Ui.dp(14), Ui.dp(9), Ui.dp(14), Ui.dp(9));
        pullHint.setBackground(Ui.rect(Ui.SURFACE, 18, Ui.LINE));
        pullHint.setVisibility(View.GONE);
        pullHint.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout content = new PullRefreshLayout(this, new PullRefreshLayout.Listener() {
            @Override public boolean canPull() {
                return cwd != null && !selecting && listView.getVisibility() == View.VISIBLE
                        && loading.getVisibility() != View.VISIBLE && !listView.canScrollVertically(-1);
            }

            @Override public void showPull(boolean visible, boolean ready) {
                pullHint.setText(ready ? "놓으면 새로고침" : "당겨서 새로고침");
                pullHint.setVisibility(visible ? View.VISIBLE : View.GONE);
            }

            @Override public void refresh() {
                load(cwd);
            }
        });
        installList(content, store.pref("file_layout", 0));

        loading = new ProgressBar(this);
        loading.setIndeterminate(true);
        loading.getIndeterminateDrawable().setTint(Ui.ACCENT);
        content.addView(loading, new FrameLayout.LayoutParams(Ui.dp(32), Ui.dp(32), Gravity.CENTER));

        stateBox = new LinearLayout(this);
        stateBox.setOrientation(LinearLayout.VERTICAL);
        stateBox.setGravity(Gravity.CENTER_HORIZONTAL);
        stateBox.setPadding(Ui.dp(32), 0, Ui.dp(32), Ui.dp(60));
        stateText = Ui.text(this, "", 15, Ui.SUB, false);
        stateText.setGravity(Gravity.CENTER);
        stateText.setLineSpacing(Ui.dp(3), 1f);
        stateBox.addView(stateText);
        stateButton = Ui.button(this, "다시 시도", true, v -> load(cwd == null ? null : cwd));
        stateButton2 = Ui.button(this, "홈 폴더로", false, v -> {
            history.clear();
            start(null);
        });
        LinearLayout.LayoutParams bp = Ui.lp(-2, -2);
        bp.topMargin = Ui.dp(18);
        stateBox.addView(stateButton, bp);
        LinearLayout.LayoutParams bp2 = Ui.lp(-2, -2);
        bp2.topMargin = Ui.dp(8);
        stateBox.addView(stateButton2, bp2);
        stateBox.setVisibility(View.GONE);
        content.addView(stateBox, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        FrameLayout.LayoutParams pullParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        pullParams.topMargin = Ui.dp(8);
        content.addView(pullHint, pullParams);
        root.addView(content, Ui.lp(-1, 0));
        ((LinearLayout.LayoutParams) content.getLayoutParams()).weight = 1;

        pendingBar = new LinearLayout(this);
        pendingBar.setGravity(Gravity.CENTER_VERTICAL);
        pendingBar.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(8), Ui.dp(10));
        pendingBar.setBackground(Ui.rect(Ui.SURFACE, 20, Ui.LINE));
        pendingText = Ui.ellipsized(Ui.text(this, "", 14, Ui.TEXT, true), TextUtils.TruncateAt.END);
        pendingBar.addView(pendingText, Ui.weight(1));
        TextView go = Ui.button(this, "붙여넣기", true, v -> onPendingAction());
        go.setMinHeight(Ui.dp(40));
        go.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
        go.setTag("go");
        pendingBar.addView(go);
        pendingBar.addView(Ui.iconButton(this, R.drawable.ic_close, Ui.SUB, "붙여넣기 또는 업로드 취소", v -> {
            pendingUploads.clear();
            App.Clip.clear();
            updatePending();
        }));
        pendingBar.setVisibility(View.GONE);

        taskBar = new LinearLayout(this);
        taskBar.setGravity(Gravity.CENTER_VERTICAL);
        taskBar.setPadding(Ui.dp(18), Ui.dp(12), Ui.dp(8), Ui.dp(12));
        taskBar.setBackground(Ui.rect(Ui.SURFACE, 20, Ui.LINE));
        LinearLayout tcol = new LinearLayout(this);
        tcol.setOrientation(LinearLayout.VERTICAL);
        taskTitle = Ui.ellipsized(Ui.text(this, "", 14, Ui.TEXT, true), TextUtils.TruncateAt.END);
        taskSub = Ui.ellipsized(Ui.text(this, "", 12, Ui.SUB, false), TextUtils.TruncateAt.MIDDLE);
        taskProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        taskProgress.getProgressDrawable().setTint(Ui.ACCENT);
        taskProgress.setMax(1000);
        tcol.addView(taskTitle);
        tcol.addView(Ui.space(this, 3));
        tcol.addView(taskSub);
        tcol.addView(Ui.space(this, 6));
        tcol.addView(taskProgress, Ui.lp(-1, Ui.dp(4)));
        taskBar.addView(tcol, Ui.weight(1));
        taskBar.addView(Ui.iconButton(this, R.drawable.ic_close, Ui.SUB, "전송 취소", v -> {
            if (displayedTask != null) Transfers.cancel(displayedTask);
        }));
        taskBar.setVisibility(View.GONE);
        taskBar.setOnClickListener(v -> startActivity(new Intent(this, HistoryActivity.class)));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(Ui.dp(12), 0, Ui.dp(12), Ui.dp(10));
        LinearLayout.LayoutParams barP = Ui.lp(-1, -2);
        barP.topMargin = Ui.dp(6);
        bottom.addView(taskBar, barP);
        LinearLayout.LayoutParams barP2 = Ui.lp(-1, -2);
        barP2.topMargin = Ui.dp(6);
        bottom.addView(pendingBar, barP2);
        root.addView(bottom);

        LinearLayout panes = new LinearLayout(this);
        navigationPane = new LinearLayout(this);
        navigationPane.setOrientation(LinearLayout.VERTICAL);
        navigationPane.setBackgroundColor(Ui.SURFACE);
        navigationPane.setPadding(Ui.dp(12), Ui.dp(20), Ui.dp(12), Ui.dp(12));
        navigationPane.setAccessibilityPaneTitle("서버 및 즐겨찾기");
        navigationPane.setVisibility(View.GONE);
        panes.addView(navigationPane, new LinearLayout.LayoutParams(Ui.dp(240), -1));
        navigationDivider = new View(this);
        navigationDivider.setBackgroundColor(Ui.LINE);
        panes.addView(navigationDivider, new LinearLayout.LayoutParams(Ui.dp(1), -1));
        panes.addView(root, new LinearLayout.LayoutParams(0, -1, 1));
        panes.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) adaptBrowser(AdaptiveLayout.widthDp(v));
        });
        adaptBrowser(getResources().getConfiguration().screenWidthDp);
        setContentView(panes);
        updatePending();
    }

    private void adaptBrowser(int widthDp) {
        boolean wide = widthDp >= AdaptiveLayout.MEDIUM;
        if (navigationPane.getVisibility() != View.VISIBLE && wide) renderNavigation();
        navigationPane.setVisibility(wide ? View.VISIBLE : View.GONE);
        navigationDivider.setVisibility(wide ? View.VISIBLE : View.GONE);
        drawerButton.setVisibility(wide ? View.GONE : View.VISIBLE);
        addButton.setVisibility(widthDp >= 400 ? View.VISIBLE : View.GONE);
        updateFavoriteVisibility();
    }

    private void updateFavoriteVisibility() {
        favScroll.setVisibility(navigationPane.getVisibility() == View.VISIBLE || favChips.getChildCount() == 0
                ? View.GONE : View.VISIBLE);
    }

    private void installList(FrameLayout content, int layout) {
        stopDrag();
        if (layout == 0) {
            ListView list = new ListView(this);
            list.setDivider(null);
            listView = list;
        } else {
            GridView grid = new GridView(this);
            grid.setColumnWidth(Ui.dp(layout == 1 ? 94 : 150));
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            grid.setHorizontalSpacing(Ui.dp(6));
            grid.setVerticalSpacing(Ui.dp(6));
            listView = grid;
        }
        listView.setSelector(new android.graphics.drawable.ColorDrawable(0));
        listView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        listView.setPadding(Ui.dp(8), Ui.dp(6), Ui.dp(8), Ui.dp(12));
        listView.setClipToPadding(false);
        adapter = new Adapter(layout);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((p, v, pos, id) -> onRowClick(shown.get(pos)));
        listView.setOnItemLongClickListener((p, v, pos, id) -> {
            onRowLong(shown.get(pos));
            return true;
        });
        listView.setOnTouchListener(this::dragSelect);
        content.addView(listView, 0, new FrameLayout.LayoutParams(-1, -1));
    }

    private boolean dragging, dragTarget, dragMoved;
    private int dragLast = -1;
    private float dragX, dragY, dragStartX, dragStartY;
    private final Runnable dragScroll = new Runnable() {
        @Override public void run() {
            if (!dragging) return;
            int h = listView.getHeight(), edge = Math.max(1, Math.min(Ui.dp(72), h / 3));
            float y = dragY;
            int speed = y < edge ? -Math.round(Math.min(1, (edge - y) / edge) * Ui.dp(18)) - 2
                    : y > h - edge ? Math.round(Math.min(1, (y - (h - edge)) / edge) * Ui.dp(18)) + 2 : 0;
            if (speed != 0) {
                listView.scrollListBy(speed);
                dragApply(dragPosition(dragX, y));
            }
            listView.postOnAnimation(this);
        }
    };

    // In selection mode, pressing a row's check circle and dragging up or down selects (or unselects) every row passed.
    private boolean dragSelect(View v, android.view.MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN: {
                if (!selecting) return false;
                int pos = listView.pointToPosition((int) ev.getX(), (int) ev.getY());
                if (pos < 0 || pos >= shown.size()) return false;
                View child = listView.getChildAt(pos - listView.getFirstVisiblePosition());
                if (!(child instanceof Row)) return false;
                android.graphics.Rect r = new android.graphics.Rect();
                Row row = (Row) child;
                row.check.getHitRect(r);
                View parent = (View) row.check.getParent();
                int ox = child.getLeft() + (parent == child ? 0 : parent.getLeft());
                int oy = child.getTop() + (parent == child ? 0 : parent.getTop());
                r.offset(ox, oy);
                r.inset(-Ui.dp(14), -Ui.dp(14));
                if (!r.contains((int) ev.getX(), (int) ev.getY())) return false;
                dragging = true;
                dragMoved = false;
                dragTarget = !selected.contains(shown.get(pos).path);
                dragLast = -1;
                dragStartX = ev.getX();
                dragStartY = ev.getY();
                listView.requestDisallowInterceptTouchEvent(true);
                dragApply(pos);
                return true;
            }
            case android.view.MotionEvent.ACTION_MOVE:
                if (!dragging) return false;
                dragX = ev.getX();
                dragY = ev.getY();
                if (!dragMoved) {
                    int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
                    if (Math.hypot(dragX - dragStartX, dragY - dragStartY) < slop) return true;
                    dragMoved = true;
                    listView.postOnAnimation(dragScroll);
                }
                dragApply(dragPosition(dragX, dragY));
                return true;
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL:
                if (!dragging) return false;
                stopDrag();
                if (selected.isEmpty()) selecting = false;
                refreshSelection();
                return true;
            default:
                return dragging;
        }
    }

    private int dragPosition(float x, float y) {
        int pos = listView.pointToPosition((int) x, (int) y);
        if (pos != AbsListView.INVALID_POSITION) return pos;
        float distance = Float.MAX_VALUE;
        for (int i = 0; i < listView.getChildCount(); i++) {
            View child = listView.getChildAt(i);
            if (x < child.getLeft() || x >= child.getRight()) continue;
            float dy = Math.max(child.getTop() - y, y - child.getBottom());
            if (dy < distance) {
                pos = listView.getFirstVisiblePosition() + i;
                distance = dy;
            }
        }
        return pos;
    }

    private void stopDrag() {
        if (!dragging) return;
        dragging = false;
        listView.removeCallbacks(dragScroll);
        listView.requestDisallowInterceptTouchEvent(false);
    }

    private void dragApply(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        int from = dragLast < 0 ? pos : dragLast;
        dragLast = pos;
        boolean changed = false;
        for (int i = Math.min(from, pos); i <= Math.max(from, pos); i++) {
            String path = shown.get(i).path;
            changed |= dragTarget ? selected.add(path) : selected.remove(path);
        }
        if (changed) {
            countView.setText(selected.size() + "개 선택됨");
            adapter.notifyDataSetChanged();
        }
    }

    private class Adapter extends BaseAdapter {
        private final int layout;

        Adapter(int layout) { this.layout = layout; }

        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            Row r = convert instanceof Row ? (Row) convert : new Row(BrowserActivity.this, layout);
            r.bind(shown.get(pos));
            return r;
        }
    }

    private class Row extends LinearLayout {
        final FrameLayout tile, check;
        final ImageView ico, tick, thumbnail;
        final TextView ext, name, meta;

        Row(Context c, int layout) {
            super(c);
            boolean grid = layout != 0;
            setOrientation(grid ? VERTICAL : HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(Ui.dp(grid ? 5 : 10), Ui.dp(grid ? 5 : 9), Ui.dp(grid ? 5 : 12), Ui.dp(grid ? 5 : 9));
            tile = new FrameLayout(c);
            ico = new ImageView(c);
            tile.addView(ico, new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.CENTER));
            ext = Ui.text(c, "", 10, Ui.SUB, true);
            ext.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            ext.setGravity(Gravity.CENTER);
            tile.addView(ext, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            thumbnail = new ImageView(c);
            thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
            thumbnail.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            tile.addView(thumbnail, new FrameLayout.LayoutParams(-1, -1));
            addView(tile, Ui.lp(grid ? -1 : Ui.dp(44), Ui.dp(layout == 2 ? 136 : grid ? 86 : 44)));
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(VERTICAL);
            LinearLayout.LayoutParams cp = grid ? Ui.lp(-1, -2) : Ui.weight(1);
            if (grid) cp.topMargin = Ui.dp(5);
            else cp.leftMargin = Ui.dp(14);
            name = Ui.ellipsized(Ui.text(c, "", grid ? 13 : 16, Ui.TEXT, false), TextUtils.TruncateAt.MIDDLE);
            meta = Ui.ellipsized(Ui.text(c, "", 12.5f, Ui.SUB, false), TextUtils.TruncateAt.END);
            col.addView(name);
            col.addView(Ui.space(c, 4));
            col.addView(meta);
            addView(col, cp);
            check = new FrameLayout(c);
            tick = new ImageView(c);
            tick.setImageResource(R.drawable.ic_check);
            tick.setColorFilter(Ui.ON_PRIMARY);
            check.addView(tick, new FrameLayout.LayoutParams(Ui.dp(14), Ui.dp(14), Gravity.CENTER));
            if (grid) {
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Ui.dp(22), Ui.dp(22), Gravity.TOP | Gravity.END);
                p.setMargins(0, Ui.dp(4), Ui.dp(4), 0);
                tile.addView(check, p);
            } else {
                addView(check, Ui.lp(Ui.dp(22), Ui.dp(22)));
            }
        }

        void bind(RemoteEntry e) {
            boolean sel = selected.contains(e.path);
            setBackground(Ui.ripple(sel ? Ui.rect(Ui.SELECT, 14, 0) : null, 14));
            tile.setBackground(Ui.rect(Ui.dark ? 0xFF1F1F1D : 0xFFF1EFEA, 12, 0));
            if (e.dir) {
                ico.setVisibility(VISIBLE);
                ico.setImageResource(R.drawable.ic_folder);
                ico.setColorFilter(Ui.ACCENT);
                ext.setVisibility(GONE);
            } else {
                ico.setVisibility(GONE);
                ext.setVisibility(VISIBLE);
                ext.setText(extOf(e.name));
            }
            name.setText(e.name);
            String d = Ui.date(e.mtime);
            String m = e.dir ? (d.isEmpty() ? "폴더" : "폴더  ·  " + d)
                    : Ui.size(e.size) + (d.isEmpty() ? "" : "  ·  " + d);
            if (e.link) m += "  ·  링크";
            String where = deepActive() ? relativeDir(e) : "";
            meta.setText(where.isEmpty() ? m : "↳ " + where + "  ·  " + m);
            MediaPreview.thumbnail(thumbnail, server, e);
            check.setVisibility(selecting ? VISIBLE : GONE);
            check.setBackground(sel ? Ui.rect(Ui.ACCENT, 11, 0) : Ui.rect(0, 11, Ui.SUB));
            tick.setVisibility(sel ? VISIBLE : INVISIBLE);
            tick.setColorFilter(Ui.dark ? 0xFF0F0F0E : 0xFFFFFFFF);
        }
    }

    private static String extOf(String n) {
        int i = n.lastIndexOf('.');
        if (i <= 0 || i == n.length() - 1) return "·";
        String e = n.substring(i + 1).toUpperCase(Locale.ROOT);
        return e.length() > 4 ? e.substring(0, 4) : e;
    }

    // ------------------------------------------------------------ navigation

    private void start(final String path) {
        showLoading();
        final int my = ++gen;
        App.io(() -> {
            try {
                client = App.connected(this, server);
                String target = path;
                if (target == null || target.isEmpty()) target = server.startPath;
                if (target == null || target.isEmpty()) target = client.home();
                if (target.startsWith("~")) target = client.home() + target.substring(1);
                final String t = target;
                List<RemoteEntry> l = client.list(t);
                App.ui(() -> {
                    if (my != gen) return;
                    cwd = t;
                    entries = l;
                    afterLoad();
                });
            } catch (Exception e) {
                App.ui(() -> {
                    if (my == gen) showError(e);
                });
            }
        });
    }

    private void go(String path) {
        if (cwd != null && !cwd.equals(path)) history.push(cwd);
        load(path);
    }

    private void load(final String path) {
        if (path == null) {
            start(null);
            return;
        }
        showLoading();
        final int my = ++gen;
        App.io(() -> {
            try {
                client = App.connected(this, server);
                List<RemoteEntry> l = client.list(path);
                App.ui(() -> {
                    if (my != gen) return;
                    cwd = path;
                    entries = l;
                    afterLoad();
                });
            } catch (Exception e) {
                App.ui(() -> {
                    if (my == gen) showError(e);
                });
            }
        });
    }

    private void afterLoad() {
        selected.clear();
        selecting = false;
        closeSearch();
        Bundle restored = restoredFolder;
        restoredFolder = null;
        if (restored != null && !cwd.equals(restored.getString("folder"))) restored = null;
        if (restored != null) {
            ArrayList<String> selection = restored.getStringArrayList("selection");
            if (selection != null) {
                selected.addAll(selection);
                selecting = !selected.isEmpty();
            }
            if (restored.getBoolean("searchOpen")) {
                searchField.setVisibility(View.VISIBLE);
                searchOptions.setVisibility(View.VISIBLE);
                searchField.setText(restored.getString("search", ""));
            }
        }
        applyFilter();
        updateChrome();
        loading.setVisibility(View.GONE);
        int position = restored == null ? 0 : restored.getInt("firstFile");
        if (listView instanceof ListView && restored != null) {
            ((ListView) listView).setSelectionFromTop(position, restored.getInt("firstFileTop"));
        } else listView.setSelection(position);
    }

    private void showLoading() {
        loading.setVisibility(View.VISIBLE);
        stateBox.setVisibility(View.GONE);
        listView.setVisibility(View.INVISIBLE);
    }

    private void showError(Exception e) {
        loading.setVisibility(View.GONE);
        listView.setVisibility(View.GONE);
        stateBox.setVisibility(View.VISIBLE);
        String m = e.getMessage() == null ? e.toString() : e.getMessage();
        stateText.setText(m);
        stateText.setTextColor(Ui.DANGER);
        stateButton.setVisibility(View.VISIBLE);
        if (e instanceof SftpClient.HostKeyChanged) {
            SftpClient.HostKeyChanged key = (SftpClient.HostKeyChanged) e;
            stateButton.setText("새 호스트 키 확인");
            stateButton.setOnClickListener(v -> Ui.confirm(this, "호스트 키 변경",
                    "서버 관리자에게 확인한 지문과 아래 지문이 일치할 때만 승인하세요.\n\n" + key.offered,
                    "확인한 키로 연결", true, () -> {
                        if (!store.replaceHost(key.endpoint, key.previous, key.offered)) {
                            Ui.toast(this, "저장된 키가 변경됐어요. 다시 연결해 주세요");
                        }
                        App.drop(server.id);
                        retryLoad();
                    }));
        } else if (e instanceof SftpClient.HostKeyUnconfirmed) {
            SftpClient.HostKeyUnconfirmed key = (SftpClient.HostKeyUnconfirmed) e;
            stateText.setText("첫 연결의 호스트 키가 승인되지 않았어요. 자격 증명은 보내지 않았어요.\n"
                    + key.endpoint + "\n" + key.offered + "\n\n관리자에게 지문을 확인한 뒤 아래 버튼으로 다시 연결하세요.");
            stateButton.setText("첫 호스트 키 다시 확인");
            stateButton.setOnClickListener(v -> retryLoad());
        } else {
            stateButton.setText("다시 시도");
            stateButton.setOnClickListener(v -> retryLoad());
        }
        stateButton2.setVisibility(e instanceof SftpClient.HostKeyChanged ? View.GONE : View.VISIBLE);
        if (cwd != null) updateChrome();
        else titleView.setText("연결 실패");
    }

    private void retryLoad() {
        if (cwd == null) start(getIntent().getStringExtra("path"));
        else load(cwd);
    }

    private void applyFilter() {
        stopDrag();
        shown.clear();
        boolean hidden = store.showHidden();
        boolean deep = deepActive();
        for (RemoteEntry e : deep ? deepResults : entries) {
            if (!hidden && e.name.startsWith(".")) continue;
            if (!matchesSearch(e, query)) continue;
            shown.add(e);
        }
        sortEntries(shown, store.sortMode());
        adapter.notifyDataSetChanged();
        listView.setVisibility(View.VISIBLE);
        if (shown.isEmpty()) {
            stateBox.setVisibility(View.VISIBLE);
            stateText.setTextColor(Ui.SUB);
            stateText.setText(!hasSearch() ? "비어 있는 폴더예요"
                    : deepRunning ? "하위 폴더까지 찾는 중이에요…" : "'" + query + "'와 일치하는 항목이 없어요");
            stateButton.setVisibility(View.GONE);
            stateButton2.setVisibility(View.GONE);
        } else {
            stateBox.setVisibility(View.GONE);
            stateButton.setVisibility(View.VISIBLE);
            stateButton2.setVisibility(View.VISIBLE);
        }

    }

    static void sortEntries(List<RemoteEntry> files, int mode) {
        FileOperations.sort(files, mode);
    }

    private void updateChrome() {
        if (cwd == null) return;
        titleView.setText(cwd.equals("/") ? "/" : Paths.name(cwd));
        crumbs.removeAllViews();
        List<String> chain = Paths.chain(cwd);
        int first = server.isLocal() ? Math.max(0, chain.indexOf(server.startPath)) : 0;
        for (int i = first; i < chain.size(); i++) {
            final String p = chain.get(i);
            boolean last = i == chain.size() - 1;
            if (i > first) crumbs.addView(Ui.text(this, "›", 13, Ui.SUB, false), Ui.lp(-2, -2));
            TextView t = Ui.mono(this, i == first && server.isLocal() ? "내 휴대폰" : i == 0 ? "/" : Paths.name(p),
                    13, last ? Ui.TEXT : Ui.SUB);
            if (last) t.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
            t.setPadding(Ui.dp(7), Ui.dp(8), Ui.dp(7), Ui.dp(8));
            t.setOnClickListener(v -> {
                if (!p.equals(cwd)) go(p);
            });
            crumbs.addView(t);
        }
        crumbScroll.post(() -> crumbScroll.fullScroll(View.FOCUS_RIGHT));

        boolean fav = store.isFavorite(server.id, cwd);
        Ui.setIcon(starButton, fav ? R.drawable.ic_star_on : R.drawable.ic_star, fav ? Ui.ACCENT : Ui.TEXT);
        starButton.setContentDescription(fav ? "즐겨찾기 해제" : "즐겨찾기 추가");
        renderFavChips();
        if (navigationPane.getVisibility() == View.VISIBLE) renderNavigation();
        normalBar.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        countView.setText(selected.size() + "개 선택됨");
        updatePending();
    }

    private void renderFavChips() {
        favChips.removeAllViews();
        List<Store.Fav> favs = store.favorites(server.id);
        for (final Store.Fav f : favs) {
            boolean here = f.path.equals(cwd);
            LinearLayout chip = new LinearLayout(this);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(Ui.dp(10), Ui.dp(7), Ui.dp(14), Ui.dp(7));
            Ui.press(chip, here ? Ui.SELECT : Ui.SURFACE, 16, here ? Ui.ACCENT : Ui.LINE);
            chip.addView(Ui.icon(this, R.drawable.ic_star_on, Ui.ACCENT, 14), Ui.lp(Ui.dp(14), Ui.dp(14)));
            TextView t = Ui.text(this, f.name == null || f.name.isEmpty() ? f.path : f.name, 13, Ui.TEXT, true);
            t.setPadding(Ui.dp(6), 0, 0, 0);
            chip.addView(t);
            chip.setOnClickListener(v -> {
                if (!f.path.equals(cwd)) go(f.path);
            });
            chip.setOnLongClickListener(v -> {
                Ui.confirm(this, "즐겨찾기 삭제", f.path, "삭제", true, () -> {
                    store.toggleFavorite(f.serverId, f.path, f.name);
                    updateChrome();
                });
                return true;
            });
            LinearLayout.LayoutParams lp = Ui.lp(-2, -2);
            lp.rightMargin = Ui.dp(8);
            favChips.addView(chip, lp);
        }
        updateFavoriteVisibility();
    }

    private void toggleFavorite() {
        if (cwd == null) return;
        boolean on = store.toggleFavorite(server.id, cwd, cwd.equals("/") ? server.label() : Paths.name(cwd));
        Ui.toast(this, on ? "즐겨찾기에 추가했어요" : "즐겨찾기에서 뺐어요");
        updateChrome();
    }

    private void toggleSearch() {
        if (searchField.getVisibility() == View.VISIBLE) {
            closeSearch();
            applyFilter();
        } else {
            searchField.setVisibility(View.VISIBLE);
            searchOptions.setVisibility(View.VISIBLE);
            searchField.requestFocus();
            ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .showSoftInput(searchField, 0);
        }
    }

    private boolean deepEnabled() {
        return !server.isCloud() && store.pref("search_deep", 0) == 1;
    }

    private boolean deepActive() {
        return deepEnabled() && hasSearch() && (deepRunning || deepDone);
    }

    private boolean hasSearch() {
        return !query.isEmpty() || searchFilter != null && searchFilter.hasOptions();
    }

    private boolean matchesSearch(RemoteEntry entry, String needle) {
        return searchFilter == null ? entry.name.toLowerCase(Locale.ROOT).contains(needle)
                : searchFilter.matches(entry, needle);
    }

    private void advancedSearch() {
        LinearLayout box = Ui.card(this);
        box.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(14));
        box.addView(Ui.text(this, "파일 검색 필터", 18, Ui.TEXT, true));
        box.addView(Ui.text(this, "이름 검색과 함께 적용돼요. 빈 칸은 제한하지 않아요.", 13, Ui.SUB, false));
        EditText ext = operationField(box, "확장자 (jpg, png, pdf)", filterExtensions, false);
        EditText min = operationField(box, "최소 크기 (10 MB)", filterMin, false);
        EditText max = operationField(box, "최대 크기 (1 GB)", filterMax, false);
        EditText after = operationField(box, "수정일 시작 (YYYY-MM-DD)", filterAfter, false);
        EditText before = operationField(box, "수정일 끝 (YYYY-MM-DD, 포함)", filterBefore, false);
        final android.app.Dialog dialog = Ui.dialog(this, box, false);
        box.addView(Ui.button(this, "필터 적용", true, v -> {
            try {
                FileOperations.Search next = new FileOperations.Search("", ext.getText().toString(),
                        min.getText().toString(), max.getText().toString(), after.getText().toString(), before.getText().toString());
                filterExtensions = ext.getText().toString();
                filterMin = min.getText().toString();
                filterMax = max.getText().toString();
                filterAfter = after.getText().toString();
                filterBefore = before.getText().toString();
                searchFilter = next.hasOptions() ? next : null;
                dialog.dismiss();
                restartSearch();
            } catch (IOException error) {
                Ui.toast(this, error.getMessage());
            }
        }), Ui.lp(-1, -2));
        box.addView(Ui.button(this, "필터 지우기", false, v -> {
            searchFilter = null;
            filterExtensions = filterMin = filterMax = filterAfter = filterBefore = "";
            dialog.dismiss();
            restartSearch();
        }), Ui.lp(-1, -2));
        dialog.show();
    }

    private EditText operationField(LinearLayout box, String hint, String text, boolean number) {
        EditText field = Ui.field(this, hint, number ? InputType.TYPE_CLASS_NUMBER : InputType.TYPE_CLASS_TEXT);
        field.setSingleLine(true);
        field.setText(text);
        LinearLayout.LayoutParams params = Ui.lp(-1, -2);
        params.topMargin = Ui.dp(6);
        box.addView(field, params);
        return field;
    }

    private void restartSearch() {
        App.cancelUi(deepStart);
        stopDeepSearch(false);
        if (deepEnabled() && hasSearch()) startDeepSearch();
        else {
            deepStatus.setText(searchFilter == null ? "" : "필터 적용됨");
            applyFilter();
        }
    }

    private void updateDeepToggle() {
        deepToggle.setVisibility(server.isCloud() ? View.GONE : View.VISIBLE);
        boolean on = deepEnabled();
        deepToggle.setText(on ? "✓ 하위 폴더 포함" : "하위 폴더 포함");
        deepToggle.setTextColor(on ? Ui.ACCENT : Ui.TEXT);
        deepToggle.setBackground(Ui.rect(on ? Ui.SELECT : Ui.SURFACE, 16, on ? Ui.ACCENT : Ui.LINE));
        deepToggle.setContentDescription("하위 폴더까지 검색 " + (on ? "켜짐" : "꺼짐"));
    }

    private void stopDeepSearch(boolean keepResults) {
        deepGen++;
        RemoteClient previous = deepClient;
        deepClient = null;
        if (previous != null) App.io(previous::close);
        boolean wasRunning = deepRunning;
        deepRunning = false;
        deepStop.setVisibility(View.GONE);
        if (keepResults && wasRunning) {
            deepDone = true;
            deepStatus.setText("중지됨 · " + deepResults.size() + "개 · 폴더 " + deepFolders + "개 확인");
            applyFilter();
            return;
        }
        deepDone = false;
        deepResults.clear();
        deepFolders = 0;
        deepStatus.setText("");
    }

    private void startDeepSearch() {
        if (cwd == null || !hasSearch() || !deepEnabled()) return;
        stopDeepSearch(false);
        final int my = deepGen;
        final String root = cwd, needle = query;
        final FileOperations.Search filter = searchFilter;
        final boolean hidden = store.showHidden();
        final RemoteClient c = App.newClient(this, server);
        deepClient = c;
        deepRunning = true;
        deepDone = true;
        deepStop.setVisibility(View.VISIBLE);
        deepStatus.setText("하위 폴더까지 찾는 중…");
        applyFilter();
        App.io(() -> {
            if (my != deepGen) return;
            java.util.ArrayDeque<String[]> queue = new java.util.ArrayDeque<>();
            queue.add(new String[]{root, "0"});
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            seen.add(root);
            List<RemoteEntry> batch = new ArrayList<>();
            int folders = 0, found = 0, skipped = 0;
            boolean depthLimited = false;
            String failure = null;
            try {
                if (server.credentialsError != null) throw new IOException(server.credentialsError);
                c.connect();
                while (!queue.isEmpty() && my == deepGen && found < 5000) {
                    String[] item = queue.poll();
                    int depth = Integer.parseInt(item[1]);
                    List<RemoteEntry> list;
                    try {
                        list = c.list(item[0]);
                    } catch (IOException e) {
                        if (item[0].equals(root)) throw e;
                        skipped++;
                        continue;
                    }
                    if (my != deepGen) break;
                    folders++;
                    for (RemoteEntry e : list) {
                        if (my != deepGen || found >= 5000) break;
                        if (!hidden && e.name.startsWith(".")) continue;
                        if (filter == null ? e.name.toLowerCase(Locale.ROOT).contains(needle) : filter.matches(e, needle)) {
                            batch.add(e);
                            found++;
                        }
                        if (e.dir && !e.link && seen.add(e.path)) {
                            if (depth < 15) queue.add(new String[]{e.path, String.valueOf(depth + 1)});
                            else depthLimited = true;
                        }
                    }
                    final List<RemoteEntry> out = batch.isEmpty() ? null : new ArrayList<>(batch);
                    batch.clear();
                    final int scanned = folders;
                    final String where = item[0];
                    App.ui(() -> {
                        if (my != deepGen) return;
                        deepFolders = scanned;
                        if (out != null) deepResults.addAll(out);
                        deepStatus.setText(deepResults.size() + "개 찾음 · 폴더 " + scanned + "개 확인 중 · " + Paths.name(where));
                        long now = android.os.SystemClock.uptimeMillis();
                        if (out != null && now - deepPaint > 300) {
                            deepPaint = now;
                            applyFilter();
                        }
                    });
                }
            } catch (IOException | RuntimeException e) {
                failure = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            } finally {
                c.close();
            }
            final String error = failure;
            final int total = folders;
            final boolean capped = found >= 5000;
            final int skippedCount = skipped;
            final boolean depthCapped = depthLimited;
            App.ui(() -> {
                if (my != deepGen) return;
                deepClient = null;
                deepRunning = false;
                deepStop.setVisibility(View.GONE);
                deepStatus.setText(error != null ? "검색할 수 없어요: " + error
                        : deepResults.size() + "개 · 폴더 " + total + "개 확인" + (capped ? " · 최대 5,000개" : "")
                        + (depthCapped ? " · 깊이 제한" : "") + (skippedCount > 0 ? " · 열지 못한 폴더 " + skippedCount + "개" : ""));
                applyFilter();
            });
        });
    }

    private String relativeDir(RemoteEntry e) {
        String parent = Paths.parent(e.path);
        if (parent == null || parent.equals(cwd)) return "";
        String base = cwd == null || cwd.equals("/") ? "" : cwd;
        return parent.startsWith(base + "/") ? parent.substring(base.length() + 1) : parent;
    }

    private void closeSearch() {
        App.cancelUi(deepStart);
        stopDeepSearch(false);
        searchFilter = null;
        filterExtensions = filterMin = filterMax = filterAfter = filterBefore = "";
        if (searchField.getVisibility() == View.VISIBLE || !query.isEmpty()) {
            searchOptions.setVisibility(View.GONE);
            query = "";
            searchField.setText("");
            searchField.setVisibility(View.GONE);
            Ui.hideKeyboard(searchField);
        }
    }

    private void showDrawer() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Ui.SURFACE);
        panel.setPadding(Ui.dp(12), Ui.dp(40), Ui.dp(12), Ui.dp(16));
        panel.setClickable(true);
        final android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
        d.getWindow().setDimAmount(0.45f);
        d.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        populateNavigation(panel, d::dismiss);

        FrameLayout wrap = new FrameLayout(this);
        int width = normalBar.getWidth();
        if (width == 0) width = getResources().getDisplayMetrics().widthPixels;
        wrap.addView(panel, new FrameLayout.LayoutParams(Math.min(Ui.dp(300), width * 4 / 5), -1, Gravity.START));
        wrap.setOnClickListener(v -> d.dismiss());
        d.setContentView(wrap);
        d.getWindow().setLayout(-1, -1);
        d.getWindow().setGravity(Gravity.START);
        d.show();
    }

    private void renderNavigation() {
        navigationPane.removeAllViews();
        populateNavigation(navigationPane, () -> {});
    }

    private void populateNavigation(LinearLayout panel, Runnable close) {
        TextView head = Ui.text(this, "서버", 12, Ui.SUB, true);
        head.setAccessibilityHeading(true);
        head.setPadding(Ui.dp(10), 0, 0, Ui.dp(8));
        panel.addView(head);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        List<Server> all = new ArrayList<>();
        all.add(store.server(Server.LOCAL_ID));
        all.addAll(store.servers());
        for (final Server sv : all) {
            boolean cur = sv.id.equals(server.id);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(Ui.dp(48));
            row.setSelected(cur);
            row.setPadding(Ui.dp(10), Ui.dp(12), Ui.dp(10), Ui.dp(12));
            Ui.press(row, cur ? Ui.SELECT : android.graphics.Color.TRANSPARENT, 12, 0);
            row.addView(Ui.icon(this, sv.isLocal() ? R.drawable.ic_folder : R.drawable.ic_server, cur ? Ui.ACCENT : Ui.SUB, 20));
            TextView t = Ui.ellipsized(Ui.text(this, sv.isLocal() ? "내 휴대폰" : sv.label(), 15, Ui.TEXT, cur),
                    TextUtils.TruncateAt.END);
            t.setPadding(Ui.dp(12), 0, 0, 0);
            row.addView(t, Ui.weight(1));
            row.setOnClickListener(v -> {
                close.run();
                if (sv.id.equals(server.id)) return;
                switchServer(sv, null);
            });
            list.addView(row);
        }
        List<Store.Fav> favs = store.favorites();
        if (!favs.isEmpty()) {
            TextView fh = Ui.text(this, "즐겨찾기", 12, Ui.SUB, true);
            fh.setAccessibilityHeading(true);
            fh.setPadding(Ui.dp(10), Ui.dp(18), 0, Ui.dp(8));
            list.addView(fh);
        }
        for (final Store.Fav f : favs) {
            final Server owner = store.server(f.serverId);
            if (owner == null) continue;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(Ui.dp(48));
            row.setPadding(Ui.dp(10), Ui.dp(10), Ui.dp(10), Ui.dp(10));
            Ui.press(row, android.graphics.Color.TRANSPARENT, 12, 0);
            row.addView(Ui.icon(this, R.drawable.ic_star_on, Ui.ACCENT, 20));
            LinearLayout col = new LinearLayout(this);
            col.setOrientation(LinearLayout.VERTICAL);
            col.setPadding(Ui.dp(12), 0, 0, 0);
            col.addView(Ui.ellipsized(Ui.text(this, owner.isLocal() ? "내 휴대폰" : owner.label(), 11.5f, Ui.SUB, false),
                    TextUtils.TruncateAt.END));
            col.addView(Ui.space(this, 2));
            col.addView(Ui.ellipsized(Ui.text(this, f.path, 14, Ui.TEXT, true), TextUtils.TruncateAt.MIDDLE));
            row.addView(col, Ui.weight(1));
            row.setOnClickListener(v -> {
                close.run();
                if (owner.id.equals(server.id)) {
                    if (!f.path.equals(cwd)) go(f.path);
                    return;
                }
                switchServer(owner, f.path);
            });
            list.addView(row);
        }
        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        sc.addView(list);
        panel.addView(sc, new LinearLayout.LayoutParams(-1, 0, 1));
        panel.addView(Ui.hairline(this));
        panel.addView(Ui.button(this, "재생 기록", false, v -> {
            close.run();
            startActivity(new Intent(this, PlaybackHistoryActivity.class));
        }), Ui.lp(-1, -2));
        LinearLayout home = new LinearLayout(this);
        home.setGravity(Gravity.CENTER_VERTICAL);
        home.setMinimumHeight(Ui.dp(48));
        home.setPadding(Ui.dp(10), Ui.dp(14), Ui.dp(10), Ui.dp(6));
        home.addView(Ui.icon(this, R.drawable.ic_server, Ui.ACCENT, 20));
        TextView ht = Ui.text(this, "서버 목록으로", 15, Ui.ACCENT, true);
        ht.setPadding(Ui.dp(12), 0, 0, 0);
        home.addView(ht);
        home.setOnClickListener(v -> {
            close.run();
            startActivity(new Intent(this, ServerListActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
            finish();
        });
        panel.addView(home);
    }

    private void switchServer(Server target, String path) {
        if (target.isLocal() && !ServerListActivity.hasStorageAccess(this)) {
            if (!pendingUploads.isEmpty()) {
                Ui.toast(this, "휴대폰 저장소는 서버 목록에서 파일 접근 권한을 허용한 뒤 열어 주세요");
                return;
            }
            startActivity(new Intent(this, ServerListActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        } else {
            Intent intent = new Intent(this, BrowserActivity.class).putExtra("id", target.id).putExtra("path", path);
            if (!pendingUploads.isEmpty()) {
                ClipData clip = ClipData.newRawUri("upload", pendingUploads.get(0));
                for (int i = 1; i < pendingUploads.size(); i++) clip.addItem(new ClipData.Item(pendingUploads.get(i)));
                intent.setClipData(clip);
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("upload", true);
            }
            startActivity(intent);
        }
        finish();
    }

    @Override
    public void onBackPressed() {
        if (selecting) {
            clearSelection();
        } else if (searchField.getVisibility() == View.VISIBLE) {
            closeSearch();
            applyFilter();
        } else if (!history.isEmpty()) {
            load(history.pop());
        } else {
            finish();
        }
    }

    // ------------------------------------------------------------- selection

    private void onRowClick(RemoteEntry e) {
        if (selecting) {
            toggle(e);
        } else if (e.dir) {
            go(e.path);
        } else if (e.name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            sendToApps(java.util.Collections.singletonList(e), true);
        } else if (MediaPreview.supports(e)) {
            GalleryActivity.open(this, server, e, query, shown);
        } else if (isPdf(e)) {
            openPdf(e);
        } else if (isText(e) || isEpub(e)) {
            openReader(e);
        } else {
            fileSheet(e);
        }
    }

    private void onRowLong(RemoteEntry e) {
        if (!selecting) {
            selecting = true;
            selected.add(e.path);
            refreshSelection();
        } else {
            toggle(e);
        }
    }

    private void toggle(RemoteEntry e) {
        if (!selected.remove(e.path)) selected.add(e.path);
        if (selected.isEmpty()) selecting = false;
        refreshSelection();
    }

    private void refreshSelection() {
        normalBar.setVisibility(selecting ? View.GONE : View.VISIBLE);
        selBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        countView.setText(selected.size() + "개 선택됨");
        adapter.notifyDataSetChanged();
    }

    private void clearSelection() {
        selected.clear();
        selecting = false;
        refreshSelection();
    }

    private List<RemoteEntry> selectedEntries() {
        List<RemoteEntry> out = new ArrayList<>();
        Set<String> done = new HashSet<>();
        for (RemoteEntry e : entries) if (selected.contains(e.path) && done.add(e.path)) out.add(e);
        for (RemoteEntry e : deepResults) if (selected.contains(e.path) && done.add(e.path)) out.add(e);
        return out;
    }

    private void selectionMore() {
        final List<RemoteEntry> sel = selectedEntries();
        Ui.Sheet s = new Ui.Sheet(this, sel.size() + "개 선택됨", null);
        s.item(R.drawable.ic_select, "모두 선택", false, () -> {
            for (RemoteEntry e : shown) selected.add(e.path);
            selecting = true;
            refreshSelection();
        });
        if (!sel.isEmpty() && cwd != null) {
            s.item(R.drawable.ic_file, "ZIP으로 압축하기", false, () -> promptZip(sel));
            s.item(R.drawable.ic_download, "기기에 저장", false, () -> saveLocal(sel));
            s.item(R.drawable.ic_edit, "일괄 이름 변경 · 미리보기", false, () -> batchRename(sel));
        }
        if (sel.size() == 1) {
            final RemoteEntry e = sel.get(0);
            if (MediaPreview.supports(e)) s.item(R.drawable.ic_file, "파일 작업", false, () -> fileSheet(e));
            s.item(R.drawable.ic_edit, "이름 변경", false, () -> rename(e));
            s.item(R.drawable.ic_info, "정보", false, () -> info(e));
        }
        s.show();
    }

    // ----------------------------------------------------------------- menus

    private void addMenu() {
        new Ui.Sheet(this, "추가", null)
                .item(R.drawable.ic_new_folder, "새 폴더", false, this::newFolder)
                .item(R.drawable.ic_upload, "기기에서 파일 업로드", false, () -> {
                    if (cwd == null || checkingUpload) return;
                    uploadPickerDirectory = cwd;
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try {
                        startActivityForResult(i, REQ_UPLOAD);
                    } catch (ActivityNotFoundException error) {
                        uploadPickerDirectory = null;
                        fail("파일 선택기를 열 수 없어요", error);
                    }
                })
                .show();
    }

    private void moreMenu() {
        int mode = store.sortMode();
        Ui.Sheet menu = new Ui.Sheet(this, "파일 화면 메뉴", null);
        String path = cwd;
        if (path != null) {
            menu.item(R.drawable.ic_copy, "현재 경로 복사", false, () -> copyFolderPath(path)).divider();
        }
        if (getResources().getConfiguration().screenWidthDp < 400) {
            menu.item(R.drawable.ic_add, "파일 또는 폴더 추가", false, this::addMenu).divider();
        }
        menu
                .item(R.drawable.ic_file, "파일 보기 방식", false, this::layoutMenu)
                .item(R.drawable.ic_sort, (mode == 0 ? "✓ " : "") + "이름순", false, () -> sort(0))
                .item(R.drawable.ic_sort, (mode == 1 ? "✓ " : "") + "최신순", false, () -> sort(1))
                .item(R.drawable.ic_sort, (mode == 2 ? "✓ " : "") + "크기순", false, () -> sort(2))
                .divider()
                .item(R.drawable.ic_file, store.showHidden() ? "숨김 파일 감추기" : "숨김 파일 표시", false, () -> {
                    store.setShowHidden(!store.showHidden());
                    applyFilter();
                })
                .item(R.drawable.ic_refresh, "새로고침", false, () -> load(cwd))
                .item(R.drawable.ic_history, "전송 관리", false, () -> startActivity(new Intent(this, HistoryActivity.class)))
                .item(R.drawable.ic_folder, "두 창 파일 관리", false, () -> startActivity(new Intent(this, DualPaneActivity.class)
                        .putExtra("id", server.id).putExtra("path", cwd)))
                .item(R.drawable.ic_folder, "기기에 저장할 위치", false, this::destinationMenu)
                .item(R.drawable.ic_delete, "휴지통 · 복원", false, this::showTrash)
                .item(R.drawable.ic_select, "모두 선택", false, () -> {
                    for (RemoteEntry e : shown) selected.add(e.path);
                    selecting = !selected.isEmpty();
                    refreshSelection();
                })
                .divider()
                .item(R.drawable.ic_close, "연결 끊기", true, () -> {
                    App.drop(server.id);
                    finish();
                })
                .show();
    }

    private void copyFolderPath(String path) {
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) {
            Ui.toast(this, "클립보드를 사용할 수 없어요");
            return;
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("폴더 경로", path));
        if (Build.VERSION.SDK_INT < 33) Ui.toast(this, "현재 경로를 복사했어요");
    }

    private void layoutMenu() {
        int current = store.pref("file_layout", 0);
        String[] labels = {"목록", "작은 썸네일", "큰 썸네일"};
        Ui.Sheet sheet = new Ui.Sheet(this, "파일 보기 방식", null);
        for (int i = 0; i < labels.length; i++) {
            final int mode = i;
            sheet.item(i == current ? R.drawable.ic_check : R.drawable.ic_file, labels[i], false, () -> {
                if (mode == current) return;
                store.setPref("file_layout", mode);
                FrameLayout content = (FrameLayout) listView.getParent();
                int position = listView.getFirstVisiblePosition();
                int visibility = listView.getVisibility();
                content.removeView(listView);
                installList(content, mode);
                listView.setVisibility(visibility);
                listView.setSelection(position);
            });
        }
        sheet.show();
    }

    private void sort(int m) {
        store.setSortMode(m);
        applyFilter();
    }

    private void fileSheet(final RemoteEntry e) {
        Ui.Sheet s = new Ui.Sheet(this, e.name, Ui.size(e.size) + (e.mtime > 0 ? "  ·  " + Ui.date(e.mtime) : ""));
        final List<RemoteEntry> one = Collections.singletonList(e);
        if (isPdf(e)) s.item(R.drawable.ic_file, "PDF 열기", false, () -> openPdf(e));
        if (isText(e) || isEpub(e)) s.item(R.drawable.ic_file, isEpub(e) ? "EPUB 읽기" : "텍스트 열기", false, () -> openReader(e));
        if (!e.dir && !isText(e) && !isEpub(e)) s.item(R.drawable.ic_file, "텍스트 파일로 열기", false, () -> openAsText(e));
        if (!e.dir && !ArchiveFiles.suffix(e.name).isEmpty()) {
            s.item(R.drawable.ic_download, "압축 풀기", false, () -> confirmUnzip(e));
        }
        String lowerName = e.name.toLowerCase(Locale.ROOT);
        if (!e.dir && (lowerName.endsWith(".cbz") || lowerName.endsWith(".zip"))) {
            s.item(R.drawable.ic_file, "CBZ 이미지 읽기 (임시 캐시)", false, () -> ArchivePreview.open(this, server, e));
        }
        if (Paths.isMedia(e.name)) s.item(R.drawable.ic_play, "앱에서 바로 재생", false, () -> stream(e, true));
        s.item(R.drawable.ic_link, "다른 앱으로 스트리밍", false, () -> stream(e, false));
        s.item(R.drawable.ic_share, "공유", false, () -> shareSheet(one));
        s.item(R.drawable.ic_download, "기기에 저장", false, () -> saveLocal(one));
        s.divider();
        s.item(R.drawable.ic_copy, "복사", false, () -> {
            App.Clip.set(server, one, false);
            updatePending();
            Ui.toast(this, "복사했어요. 폴더를 열고 붙여넣기 하세요");
        });
        s.item(R.drawable.ic_cut, "잘라내기", false, () -> {
            App.Clip.set(server, one, true);
            updatePending();
            Ui.toast(this, "잘라냈어요. 폴더를 열고 붙여넣기 하세요");
        });
        s.item(R.drawable.ic_edit, "이름 변경", false, () -> rename(e));
        s.item(R.drawable.ic_info, "정보", false, () -> info(e));
        s.divider();
        s.item(R.drawable.ic_delete, "삭제", true, () -> deleteEntries(one));
        s.show();
    }

    private static boolean isPdf(RemoteEntry e) {
        return !e.dir && e.name.toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    private static boolean isText(RemoteEntry e) {
        return !e.dir && (e.name.toLowerCase(Locale.ROOT).endsWith(".txt") || Paths.mime(e.name).startsWith("text/"));
    }

    private static boolean isEpub(RemoteEntry e) {
        return !e.dir && e.name.toLowerCase(Locale.ROOT).endsWith(".epub");
    }

    private void openReader(RemoteEntry e) {
        startActivity(new Intent(this, isEpub(e) ? EpubActivity.class : TextActivity.class).putExtra("id", server.id)
                .putExtra("path", e.path).putExtra("name", e.name).putExtra("size", e.size));
    }

    private void openAsText(RemoteEntry e) {
        startActivity(new Intent(this, TextActivity.class).putExtra("id", server.id)
                .putExtra("path", e.path).putExtra("name", e.name).putExtra("size", e.size));
    }

    private void openPdf(RemoteEntry e) {
        startActivity(new Intent(this, PdfActivity.class).putExtra("id", server.id)
                .putExtra("path", e.path).putExtra("name", e.name).putExtra("size", e.size));
    }

    private void promptZip(List<RemoteEntry> items) {
        final String dest = cwd;
        String suggestion = items.size() == 1 ? items.get(0).name + ".zip" : "압축 파일.zip";
        Ui.prompt(this, "ZIP 파일 이름", suggestion, "압축하기", name -> {
            if (!Paths.isFileName(name) || name.indexOf('\\') >= 0) {
                Ui.toast(this, "사용할 수 없는 파일 이름이에요");
                return;
            }
            String zipName = name.toLowerCase(Locale.ROOT).endsWith(".zip") ? name : name + ".zip";
            if (runTask("ZIP 압축", zipName, t -> {
                t.historyName = zipName;
                RemoteClient client = App.connected(this, server);
                File tmp = CacheFiles.temp(this, "zip-create-", ".zip");
                try {
                    t.recovery("zip", server.id, entryPaths(items), dest);
                    RemoteClient.Progress progress = t::progress;
                    ArchiveFiles.writeZip(tmp, client, items, analysisProgress(t), path -> t.current = path);
                    String target = unique(client, dest, zipName);
                    t.historyName = Paths.name(target);
                    t.current = t.historyName;
                    t.done = 0;
                    t.total = tmp.length();
                    try (InputStream input = new java.io.FileInputStream(tmp)) {
                        RemoteClient.uploadEntry(input, client, target, null, progress,
                                Store.get(this).pref("verify_transfer", 0) == 1);
                    }
                } finally {
                    CacheFiles.remove(tmp);
                }
            }, true)) clearSelection();
        });
    }

    private void confirmUnzip(final RemoteEntry e) {
        if (cwd != null) unzipOptions(e, cwd);
    }

    private void unzipOptions(RemoteEntry entry, String destination) {
        new Ui.Sheet(this, "압축 풀기", destination)
                .item(R.drawable.ic_new_folder, "새 폴더에 풀기", false, () ->
                        Ui.prompt(this, "새 폴더 이름", ArchiveFiles.folderName(entry.name), "압축 풀기", name -> {
                            if (!Paths.isFileName(name) || name.indexOf('\\') >= 0) {
                                Ui.toast(this, "사용할 수 없는 폴더 이름이에요");
                                return;
                            }
                            unzip(entry, destination, name);
                        }))
                .item(R.drawable.ic_download, "이 폴더에 바로 풀기", false, () ->
                        Ui.confirm(this, "이 폴더에 바로 풀기",
                                destination + "\n같은 이름에는 번호를 붙이고, 기존 폴더와 합치지 않아요.",
                                "압축 풀기", false, () -> unzip(entry, destination, null)))
                .item(R.drawable.ic_folder, "다른 폴더 선택", false, () -> new UnzipFolderPicker(entry).show(destination))
                .show();
    }

    private final class UnzipFolderPicker {
        final RemoteEntry entry;
        final List<RemoteEntry> folders = new ArrayList<>();
        final android.widget.ArrayAdapter<String> labels = new android.widget.ArrayAdapter<>(BrowserActivity.this,
                android.R.layout.simple_list_item_1);
        android.app.AlertDialog dialog;
        String path;
        int request;

        UnzipFolderPicker(RemoteEntry entry) { this.entry = entry; }

        void show(String destination) {
            dialog = new android.app.AlertDialog.Builder(BrowserActivity.this)
                    .setAdapter(labels, (d, index) -> {})
                    .setNegativeButton("취소", null)
                    .setNeutralButton("상위 폴더", null)
                    .setPositiveButton("이 폴더 선택", (d, which) -> unzipOptions(entry, path))
                    .create();
            dialog.show();
            dialog.getListView().setOnItemClickListener((parent, view, position, id) -> loadFolder(folders.get(position).path));
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> loadFolder(Paths.parent(path)));
            loadFolder(destination);
        }

        private void loadFolder(String destination) {
            int token = ++request;
            path = destination;
            dialog.setTitle(path + " · 불러오는 중…");
            folders.clear();
            labels.clear();
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            boolean up = !Paths.parent(path).equals(path) && (!server.isLocal() || !path.equals(server.startPath));
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setEnabled(up);
            App.io(() -> {
                try {
                    List<RemoteEntry> listed = App.connected(BrowserActivity.this, server).list(destination);
                    App.ui(() -> {
                        if (!dialog.isShowing() || isDestroyed() || token != request) return;
                        dialog.setTitle(path);
                        folders.clear();
                        labels.clear();
                        for (RemoteEntry item : listed) if (item.dir && !item.link) folders.add(item);
                        sortEntries(folders, 0);
                        for (RemoteEntry folder : folders) labels.add(folder.name);
                        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    });
                } catch (IOException | SecurityException error) {
                    App.ui(() -> {
                        if (!dialog.isShowing() || isDestroyed() || token != request) return;
                        dialog.setTitle(path);
                        Ui.toast(BrowserActivity.this, "폴더를 열 수 없어요: " + error.getMessage());
                    });
                }
            });
        }
    }

    private void unzip(final RemoteEntry e, String dest, String folder) {
        runTask("압축 풀기", e.name, t -> {
            t.historyName = e.name;
            if (e.size > ArchiveFiles.BYTE_LIMIT) throw new IOException("압축 파일이 너무 커요");
            RemoteClient c = App.connected(this, server);
            File tmp = CacheFiles.temp(this, "archive-", ".tmp");
            try {
                t.current = e.name;
                t.total = e.size;
                try (InputStream in = c.open(e.path, 0); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[64 * 1024];
                    for (int n; (n = in.read(buf)) != -1;) {
                        t.checkpoint();
                        if (n > ArchiveFiles.BYTE_LIMIT - t.done) throw new IOException("압축 파일이 너무 커요");
                        out.write(buf, 0, n);
                        t.done += n;
                    }
                }
                t.total = 0;
                t.done = 0;
                t.recovery("unzip", server.id, e.path, dest);
                RemoteClient.Progress prog = t::progress;
                RemoteClient.Stage extract = root -> {
                    Set<String> made = new HashSet<>();
                    made.add(root);
                    ArchiveFiles.read(tmp, e.name, analysisProgress(t), (parts, directory, data) -> {
                        t.current = String.join("/", parts);
                        String dir = root;
                        int folders = directory ? parts.size() : parts.size() - 1;
                        for (int k = 0; k < folders; k++) {
                            dir = Paths.join(dir, parts.get(k));
                            if (made.add(dir)) {
                                if (made.size() > 100_001) throw new IOException("압축 파일에 폴더가 너무 많아요");
                                c.mkdir(dir);
                            }
                        }
                        if (!directory) c.upload(data, unique(c, dir, parts.get(parts.size() - 1)), prog);
                    });
                };
                if (folder != null) {
                    RemoteClient.publishDirectory(c, unique(c, dest, folder), prog, extract);
                } else {
                    String remaining = RemoteClient.withTemporaryDirectory(c, dest, root -> {
                        extract.write(root);
                        for (RemoteEntry item : c.list(root)) {
                            if (!prog.update(0)) throw new RemoteClient.Cancelled();
                            RemoteClient.pasteEntry(c, item, c, unique(c, dest, item.name), true, null, prog);
                        }
                    });
                    if (remaining != null) t.warning = "정리할 수 없는 임시 폴더가 남아 있어요: " + remaining;
                }
                App.ui(() -> Ui.toast(this, "압축을 풀었어요"));
            } finally {
                CacheFiles.remove(tmp);
            }
        }, true);
    }

    private void shareSheet(final List<RemoteEntry> items) {
        if (items.isEmpty()) return;
        boolean single = items.size() == 1 && !items.get(0).dir;
        boolean anyDir = false;
        for (RemoteEntry e : items) anyDir |= e.dir;
        final boolean hasDir = anyDir;
        String title = items.size() == 1 ? items.get(0).name : items.size() + "개 항목";
        Ui.Sheet s = new Ui.Sheet(this, "공유", title);
        s.item(R.drawable.ic_download, "기기에 저장 · " + LocalDestination.label(LocalDestination.root(this, server.label())),
                false, () -> saveLocal(items));
        s.item(R.drawable.ic_share, "다른 앱으로 파일 보내기", false, () -> {
            if (hasDir) Ui.toast(this, "폴더는 '기기에 저장'을 사용하세요");
            else sendToApps(items);
        });
        if (single) {
            final RemoteEntry e = items.get(0);
            s.divider();
            if (Paths.isMedia(e.name)) s.item(R.drawable.ic_play, "스트리밍 재생 (앱 내)", false, () -> stream(e, true));
            s.item(R.drawable.ic_link, "다른 앱으로 스트리밍", false, () -> stream(e, false));
            s.item(R.drawable.ic_copy, "스트리밍 주소 복사", false, () -> copyStreamUrl(e));
        }
        s.show();
    }

    private void info(RemoteEntry e) {
        LinearLayout box = Ui.card(this);
        box.setPadding(Ui.dp(20), Ui.dp(22), Ui.dp(20), Ui.dp(18));
        box.addView(Ui.text(this, e.name, 18, Ui.TEXT, true));
        box.addView(Ui.space(this, 14));
        infoRow(box, "경로", e.path);
        infoRow(box, "종류", e.dir ? "폴더" : Paths.mime(e.name));
        if (!e.dir) infoRow(box, "크기", Ui.size(e.size) + " (" + e.size + " B)");
        infoRow(box, "수정일", e.mtime > 0 ? Ui.date(e.mtime) : "-");
        if (!e.perms.isEmpty()) infoRow(box, "권한", e.perms);
        android.app.Dialog d = Ui.dialog(this, box, false);
        d.show();
    }

    private void infoRow(LinearLayout box, String k, String v) {
        TextView kt = Ui.text(this, k, 12, Ui.SUB, true);
        TextView vt = Ui.text(this, v, 14, Ui.TEXT, false);
        vt.setTextIsSelectable(true);
        box.addView(kt);
        box.addView(Ui.space(this, 3));
        box.addView(vt);
        box.addView(Ui.space(this, 12));
    }

    // ------------------------------------------------------------ file ops

    private void newFolder() {
        final String dir = cwd;
        if (dir == null) return;
        Ui.prompt(this, "새 폴더", "", "만들기", name -> App.io(() -> {
            try {
                client.mkdir(Paths.child(dir, name));
                App.ui(() -> load(cwd));
            } catch (Exception e) {
                fail("폴더를 만들 수 없어요", e);
            }
        }));
    }

    private void rename(final RemoteEntry e) {
        Ui.prompt(this, "이름 변경", e.name, "변경", name -> {
            if (name.equals(e.name)) return;
            App.io(() -> {
                try {
                    String target = Paths.child(Paths.parent(e.path), name);
                    client.renameToAbsent(e.path, target, e);
                    App.ui(() -> load(cwd));
                } catch (Exception x) {
                    fail("이름을 바꿀 수 없어요", x);
                }
            });
        });
    }

    private void batchRename(List<RemoteEntry> selected) {
        final List<RemoteEntry> items = new ArrayList<>(selected);
        sortEntries(items, 0);
        LinearLayout box = Ui.card(this);
        box.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(14));
        box.addView(Ui.text(this, "일괄 이름 변경 · " + items.size() + "개", 18, Ui.TEXT, true));
        box.addView(Ui.text(this, "이름순으로 번호를 붙여요. 확장자는 유지하고 기존 파일은 덮어쓰지 않아요.", 13, Ui.SUB, false));
        EditText find = operationField(box, "찾을 문자열 (빈 칸: 바꾸지 않음)", "", false);
        EditText replace = operationField(box, "바꿀 문자열", "", false);
        EditText prefix = operationField(box, "앞에 붙일 문자열", "", false);
        EditText suffix = operationField(box, "뒤에 붙일 문자열 (확장자 앞)", "", false);
        EditText start = operationField(box, "시작 번호", "1", true);
        EditText digits = operationField(box, "번호 자릿수 (0: 번호 없음, 최대 12)", "0", true);
        TextView preview = Ui.text(this, "", 13, Ui.SUB, false);
        preview.setMaxLines(8);
        box.addView(preview);
        final android.app.Dialog dialog = Ui.dialog(this, box, false);
        final TextView execute = Ui.button(this, "미리보기 확인 · 변경", true, v -> {});
        box.addView(execute, Ui.lp(-1, -2));
        Runnable update = () -> {
            try {
                List<FileOperations.Rename> plan = FileOperations.renamePlan(items, find.getText().toString(),
                        replace.getText().toString(), prefix.getText().toString(), suffix.getText().toString(),
                        Long.parseLong(start.getText().toString()), Integer.parseInt(digits.getText().toString()));
                StringBuilder text = new StringBuilder();
                boolean changed = false;
                for (FileOperations.Rename item : plan) {
                    changed |= !item.source.path.equals(item.target);
                    if (text.length() < 1500) text.append(item.source.name).append(" → ").append(Paths.name(item.target)).append('\n');
                }
                preview.setText(text);
                preview.setTextColor(Ui.SUB);
                execute.setEnabled(changed);
            } catch (IOException | NumberFormatException error) {
                preview.setText(error.getMessage() == null ? "번호를 확인하세요" : error.getMessage());
                preview.setTextColor(Ui.DANGER);
                execute.setEnabled(false);
            }
        };
        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) { update.run(); }
        };
        for (EditText field : new EditText[]{find, replace, prefix, suffix, start, digits}) field.addTextChangedListener(watcher);
        execute.setOnClickListener(v -> {
            try {
                List<FileOperations.Rename> plan = FileOperations.renamePlan(items, find.getText().toString(),
                        replace.getText().toString(), prefix.getText().toString(), suffix.getText().toString(),
                        Long.parseLong(start.getText().toString()), Integer.parseInt(digits.getText().toString()));
                Ui.confirm(this, "미리본 이름으로 변경",
                        "기존 이름이 사용 중이면 중단해요. 취소하면 이미 변경된 항목은 그대로 남으며 기록에서 확인할 수 있어요.",
                        "변경", false, () -> {
                            if (runTask("일괄 이름 변경", items.get(0).name, task -> {
                                RemoteClient connection = App.connected(this, server);
                                task.recovery("rename", server.id, entryPaths(items), Paths.parent(items.get(0).path));
                                task.count = plan.size();
                                FileOperations.validateRenames(connection, plan, task::checkpoint);
                                int index = 0;
                                for (FileOperations.Rename item : plan) {
                                    task.checkpoint();
                                    task.idx = ++index;
                                    task.current = item.source.name + " → " + Paths.name(item.target);
                                    if (item.source.path.equals(item.target)) continue;
                                    connection.renameToAbsent(item.source.path, item.target, item.source);
                                    Task.FileBatch batch = task.fileBatch();
                                    batch.add(item.source.path + " → " + item.target);
                                    task.completeFiles(batch);
                                }
                            }, true)) {
                                dialog.dismiss();
                                clearSelection();
                            }
                        });
            } catch (IOException | NumberFormatException error) {
                Ui.toast(this, "이름 변경 계획을 확인하세요: " + error.getMessage());
            }
        });
        update.run();
        dialog.show();
    }

    private static String entryPaths(List<RemoteEntry> items) {
        StringBuilder paths = new StringBuilder();
        for (RemoteEntry item : items) {
            if (paths.length() > 0) paths.append('\n');
            paths.append(item.path);
        }
        return paths.toString();
    }

    private void deleteEntries(final List<RemoteEntry> items) {
        if (items.isEmpty()) return;
        boolean supported = true;
        for (RemoteEntry item : items) supported &= TrashFiles.eligible(server, item);
        String what = items.size() == 1 ? "'" + items.get(0).name + "'" : items.size() + "개 항목";
        Ui.Sheet sheet = new Ui.Sheet(this, "삭제 방식 선택", what
                + "\n휴지통은 원래 폴더 안의 .Ferry-trash에 보관해요. 이동 권한이 없으면 원본을 유지해요.");
        if (supported) sheet.item(R.drawable.ic_delete, "휴지통으로 이동 · 복원 가능", false, () ->
                runTask("휴지통 이동", items.get(0).name, task -> {
                    RemoteClient connection = App.connected(this, server);
                    task.recovery("trash", server.id, entryPaths(items), "원래 폴더/" + TrashFiles.DIRECTORY);
                    task.count = items.size();
                    int index = 0;
                    for (RemoteEntry item : items) {
                        task.checkpoint();
                        task.idx = ++index;
                        task.current = item.name;
                        TrashFiles.Item trashed = TrashFiles.move(this, server, connection, item, task::checkpoint);
                        Task.FileBatch batch = task.fileBatch();
                        batch.add(item.path + " → " + trashed.stored);
                        task.completeFiles(batch);
                    }
                }, true));
        sheet.item(R.drawable.ic_delete, "영구 삭제 · 복원 불가", true, () -> permanentDelete(items));
        if (!supported) sheet.item(R.drawable.ic_info, "이 서버/경로는 안전한 휴지통 이동을 지원하지 않아요", false,
                () -> Ui.toast(this, "영구 삭제는 별도의 확인을 거쳐야 해요"));
        sheet.show();
    }

    private void permanentDelete(List<RemoteEntry> items) {
        String what = items.size() == 1 ? "'" + items.get(0).name + "'" : items.size() + "개 항목";
        Ui.confirm(this, "영구 삭제", what + "을(를) 영구 삭제할까요?\n휴지통에 보관하지 않으며 되돌릴 수 없어요.", "영구 삭제", true, () ->
                runTask("삭제", t -> {
                    RemoteClient connection = App.connected(this, server);
                    t.recovery("delete", server.id, entryPaths(items), "");
                    t.count = items.size();
                    int i = 0;
                    for (RemoteEntry e : items) {
                        t.checkpoint();
                        t.idx = ++i;
                        t.current = e.name;
                        Task.FileBatch batch = t.fileBatch();
                        FileOperations.delete(connection, e, t::checkpoint, batch::add);
                        t.completeFiles(batch);
                    }
                }, true));
    }

    private void showTrash() {
        App.io(() -> {
            try {
                List<TrashFiles.Item> items = TrashFiles.list(this, server.id);
                App.ui(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    List<String> labels = new ArrayList<>();
                    for (TrashFiles.Item item : items) labels.add(item.name + "\n" + item.original + "\n" + Ui.date(item.time));
                    if (items.isEmpty()) {
                        Ui.toast(this, "복원할 휴지통 기록이 없어요");
                        return;
                    }
                    new android.app.AlertDialog.Builder(this).setTitle("휴지통 · 복원")
                            .setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels),
                                    (dialog, index) -> trashActions(items.get(index)))
                            .setNegativeButton("닫기", null).show();
                });
            } catch (IOException error) {
                fail("휴지통 기록을 읽을 수 없어요", error);
            }
        });
    }

    private void trashActions(TrashFiles.Item item) {
        new Ui.Sheet(this, item.name, "원래 경로: " + item.original + "\n보관 경로: " + item.stored)
                .item(R.drawable.ic_folder, "원래 경로로 복원 · 충돌 시 중단", false, () -> restoreTrash(item, false))
                .item(R.drawable.ic_copy, "원래 폴더로 복원 · 충돌 시 번호 붙이기", false, () -> restoreTrash(item, true))
                .item(R.drawable.ic_delete, "휴지통에서 영구 삭제", true, () -> Ui.confirm(this, "휴지통 영구 삭제",
                        item.original + "\n복원할 수 없어요.", "영구 삭제", true, () ->
                                runTask("휴지통 영구 삭제", item.name, task -> {
                                    task.recovery("delete", server.id, item.stored, "");
                                    TrashFiles.remove(App.connected(this, server), item, task::checkpoint);
                                }, true)))
                .show();
    }

    private void restoreTrash(TrashFiles.Item item, boolean keepBoth) {
        runTask("휴지통 복원", item.name, task -> {
            task.recovery("restore", server.id, item.stored, item.original);
            task.current = item.name;
            String target = TrashFiles.restore(App.connected(this, server), item, keepBoth, task::checkpoint);
            Task.FileBatch batch = task.fileBatch();
            batch.add(item.stored + " → " + target);
            task.completeFiles(batch);
        }, true);
    }

    private void destinationMenu() {
        new Ui.Sheet(this, "기기에 저장할 위치", LocalDestination.label(LocalDestination.root(this, server.label())))
                .item(R.drawable.ic_download, "기본 Download/Ferry 폴더", false, () -> {
                    try {
                        LocalDestination.useDownloads(this);
                        Ui.toast(this, "Download/Ferry 폴더에 저장해요");
                    } catch (IllegalStateException error) { fail("저장 위치를 바꿀 수 없어요", error); }
                })
                .item(R.drawable.ic_folder, "다른 폴더 선택 · SD/USB 포함", false, () -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
                    try { startActivityForResult(intent, REQ_DESTINATION); }
                    catch (RuntimeException error) { fail("폴더 선택기를 열 수 없어요", error); }
                })
                .item(R.drawable.ic_delete, "앱의 미완료 다운로드 부분 파일 정리", true, () -> {
                    if (Transfers.queued() > 0) {
                        Ui.toast(this, "실행·대기 중인 전송을 먼저 완료하거나 취소하세요");
                        return;
                    }
                    Ui.confirm(this, "부분 다운로드 정리", "이어받기용 부분 파일을 지워요. 이미 저장한 파일은 유지돼요.",
                            "부분 파일 지우기", true, () -> App.io(() -> {
                                try {
                                    Transfers.clearPartials(this);
                                    App.ui(() -> Ui.toast(this, "부분 파일을 정리했어요"));
                                } catch (IOException error) { fail("부분 파일을 지울 수 없어요", error); }
                            }));
                })
                .show();
    }

    private void copySelection(boolean cut) {
        List<RemoteEntry> sel = selectedEntries();
        if (sel.isEmpty()) return;
        App.Clip.set(server, sel, cut);
        clearSelection();
        updatePending();
        Ui.toast(this, (cut ? "잘라냄 " : "복사함 ") + sel.size() + "개 · 대상 폴더에서 붙여넣기");
    }

    private void onPendingAction() {
        if (!pendingUploads.isEmpty()) {
            if (cwd != null && !checkingUpload) uploadUris(new ArrayList<>(pendingUploads));
        } else if (App.Clip.has()) paste();
    }

    private void updatePending() {
        if (pendingBar == null) return;
        TextView go = (TextView) pendingBar.findViewWithTag("go");
        go.setEnabled(!checkingUpload);
        if (!pendingUploads.isEmpty()) {
            pendingText.setText(pendingUploads.size() + "개 파일 복사 대기 중");
            go.setText("여기에 복사");
            pendingBar.setVisibility(View.VISIBLE);
        } else if (App.Clip.has()) {
            String where = App.Clip.server.id.equals(server.id) ? "" : " · " + App.Clip.server.label();
            pendingText.setText((App.Clip.cut ? "이동 " : "복사 ") + App.Clip.items.size() + "개" + where);
            go.setText("붙여넣기");
            pendingBar.setVisibility(View.VISIBLE);
        } else {
            pendingBar.setVisibility(View.GONE);
        }
    }

    private String unique(RemoteClient c, String dir, String name) throws IOException {
        return FileOperations.unique(c, dir, name);
    }

    private long sizeOf(RemoteClient c, RemoteEntry e, Task task) throws IOException {
        return FileOperations.size(c, e, task::checkpoint);
    }

    private static RemoteClient.Progress analysisProgress(Task task) {
        return bytes -> {
            try {
                task.checkpoint();
                task.done += bytes;
                return true;
            } catch (RemoteClient.Cancelled cancelled) {
                return false;
            }
        };
    }

    private void paste() {
        final List<RemoteEntry> items = new ArrayList<>();
        for (RemoteEntry item : App.Clip.items) items.add(DualPaneTransfer.snapshot(item));
        final Server src = App.Clip.server;
        final boolean cut = App.Clip.cut;
        final int clipRevision = App.Clip.revision;
        if (src == null || cwd == null || items.isEmpty()) return;
        final boolean same = src.id.equals(server.id);
        final String dest = cwd;
        for (RemoteEntry e : items) {
            if (same && e.dir && (dest.equals(e.path) || dest.startsWith(e.path + "/"))) {
                Ui.toast(this, "폴더를 자기 자신 안으로 옮길 수 없어요");
                return;
            }
        }
        final int request = gen;
        App.io(() -> {
            try {
                RemoteClient dst = App.connected(this, server);
                Map<String, RemoteEntry> conflicts = new LinkedHashMap<>();
                for (RemoteEntry e : items) {
                    if (same && cut && Paths.parent(e.path).equals(dest)) continue;
                    RemoteEntry existing = dst.stat(Paths.child(dest, e.name));
                    if (existing != null) conflicts.put(e.name, existing);
                }
                App.ui(() -> {
                    if (isFinishing() || isDestroyed() || gen != request || !dest.equals(cwd)
                            || clipRevision != App.Clip.revision) return;
                    if (conflicts.isEmpty()) doPaste(items, src, cut, dest, Collections.emptyMap(), clipRevision);
                    else confirmPaste(items, src, cut, dest, conflicts, clipRevision);
                });
            } catch (IOException e) {
                fail("붙여넣기 대상을 확인할 수 없어요", e);
            }
        });
    }

    private void confirmPaste(List<RemoteEntry> items, Server src, boolean cut, String dest,
                              Map<String, RemoteEntry> conflicts, int clipRevision) {
        LinearLayout box = Ui.card(this);
        box.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(14));
        final android.app.Dialog d = Ui.dialog(this, box, false);
        box.addView(Ui.text(this, "같은 이름이 있어요", 18, Ui.TEXT, true));
        String first = conflicts.keySet().iterator().next();
        String names = conflicts.size() == 1 ? first : first + " 외 " + (conflicts.size() - 1) + "개";
        TextView msg = Ui.text(this, "'" + names + "' 항목이 이미 있어요. 건너뛰기 또는 폴더 합치기는 기존 항목을 지우지 않아요.", 14, Ui.SUB, false);
        msg.setPadding(0, Ui.dp(8), 0, Ui.dp(16));
        box.addView(msg);
        box.addView(Ui.button(this, "이름 뒤에 숫자 붙여서 저장", true, v -> {
            d.dismiss();
            doPaste(items, src, cut, dest, Collections.emptyMap(), clipRevision);
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "같은 이름 건너뛰기", false, v -> {
            d.dismiss();
            doPaste(items, src, cut, dest, conflicts, clipRevision, FileOperations.Conflict.SKIP);
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "폴더 합치기 · 파일 충돌 방식 선택", false, v -> {
            d.dismiss();
            new Ui.Sheet(this, "폴더 합치기", "기존 폴더를 유지해요. 충돌하는 파일은 덮어쓰지 않아요.\n이동에서 건너뛴 항목은 원본에 남아요.")
                    .item(R.drawable.ic_copy, "파일 충돌 시 번호 붙이기", false, () ->
                            doPaste(items, src, cut, dest, conflicts, clipRevision, FileOperations.Conflict.MERGE_KEEP_BOTH))
                    .item(R.drawable.ic_select, "파일 충돌 시 건너뛰기", false, () ->
                            doPaste(items, src, cut, dest, conflicts, clipRevision, FileOperations.Conflict.MERGE_SKIP))
                    .show();
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "덮어쓰기", false, v -> {
            boolean folder = false;
            for (RemoteEntry item : conflicts.values()) folder |= item.dir;
            if (!folder) {
                d.dismiss();
                doPaste(items, src, cut, dest, conflicts, clipRevision, FileOperations.Conflict.REPLACE);
                return;
            }
            Ui.confirm(this, "기존 항목 교체",
                    "선택한 같은 이름의 항목 전체를 교체해요. 기존 폴더 안의 다른 파일도 사라져요.\n폴더 합치기와는 달라요.",
                    "전체 교체", true, () -> {
                        d.dismiss();
                        doPaste(items, src, cut, dest, conflicts, clipRevision, FileOperations.Conflict.REPLACE);
                    });
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "취소", false, v -> d.dismiss()), Ui.lp(-1, -2));
        d.show();
    }

    private void doPaste(final List<RemoteEntry> items, final Server src, final boolean cut, final String dest,
                         final Map<String, RemoteEntry> approved, final int clipRevision) {
        doPaste(items, src, cut, dest, approved, clipRevision,
                approved.isEmpty() ? FileOperations.Conflict.KEEP_BOTH : FileOperations.Conflict.REPLACE);
    }

    private void doPaste(final List<RemoteEntry> items, final Server src, final boolean cut, final String dest,
                         final Map<String, RemoteEntry> approved, final int clipRevision, FileOperations.Conflict policy) {
        if (clipRevision != App.Clip.revision || !dest.equals(cwd)) return;
        final boolean same = src.id.equals(server.id);
        boolean queued = runTask(cut ? "이동" : "복사", items.get(0).name, t -> {
            t.historyName = t.name;
            t.recovery(cut ? "move" : "copy", src.id, entryPaths(items), server.label() + ":" + dest);
            t.count = items.size();
            RemoteClient dst = App.connected(this, server);
            RemoteClient sc = same ? dst : App.connected(this, src);
            String destCanonical = same ? dst.canonicalDirectory(dest) : dest;
            boolean rename = cut && same;
            if (!cut) {
                t.total = FileOperations.knownCopySize(items,
                        e -> policy == FileOperations.Conflict.SKIP && approved.containsKey(e.name), t::checkpoint);
            } else if (!rename) {
                t.current = "분석 중…";
                for (RemoteEntry e : items) t.total += sizeOf(sc, e, t);
            }
            RemoteClient.Progress prog = t::progress;
            boolean verify = Store.get(this).pref("verify_transfer", 0) == 1;
            VerifiedMove.Journal journal = (original, temporary) -> t.recovery("move", src.id,
                    entryPaths(items) + "\n이동 원본 임시 경로: " + temporary, server.label() + ":" + dest);
            int i = 0;
            for (RemoteEntry e : items) {
                t.checkpoint();
                t.idx = ++i;
                t.current = e.name;
                String source = same ? Paths.join(sc.canonicalDirectory(Paths.parent(e.path)), e.name) : e.path;
                if (rename && Paths.parent(source).equals(destCanonical)) continue;
                if (same && e.dir && (destCanonical.equals(source) || destCanonical.startsWith(source + "/"))) {
                    throw new IOException("폴더를 자기 자신 안으로 옮길 수 없어요");
                }
                String original = Paths.child(dest, e.name);
                RemoteEntry replace = approved.get(e.name);
                if (policy == FileOperations.Conflict.SKIP && (replace != null || dst.exists(original))) {
                    t.warning = "같은 이름의 항목을 건너뛰었어요. 이동 원본은 그대로 남아요.";
                    continue;
                }
                String canonicalTarget = Paths.join(destCanonical, e.name);
                if (same && (source.equals(canonicalTarget) || source.startsWith(canonicalTarget + "/"))) replace = null;
                if (policy == FileOperations.Conflict.MERGE_KEEP_BOTH || policy == FileOperations.Conflict.MERGE_SKIP) {
                    if (same && (source.equals(canonicalTarget) || source.startsWith(canonicalTarget + "/"))) {
                        throw new IOException("원본과 겹치는 대상에는 폴더를 합칠 수 없어요");
                    }
                    if (replace != null && !FileOperations.same(dst.stat(original), replace)) {
                        throw new IOException("합칠 폴더가 변경됐어요: " + original);
                    }
                    FileOperations.merge(sc, e, dst, original, cut, same, policy, t::checkpoint, prog, path -> {
                        Task.FileBatch batch = t.fileBatch();
                        batch.add(path);
                        t.completeFiles(batch);
                    }, verify, journal);
                    if (cut && sc.stat(e.path) != null) t.warning = "건너뛴 항목과 정리할 수 없는 폴더는 원래 위치에 남아 있어요.";
                    continue;
                }
                String target = replace == null ? unique(dst, dest, e.name) : original;
                Task.FileBatch batch = t.fileBatch();
                if (rename) collectMovedFiles(sc, e, Paths.name(target), t, batch);
                java.util.function.Consumer<String> writing = file -> {
                    t.current = file;
                    batch.add(file);
                };
                Runnable published = () -> t.completeFiles(batch);
                if (cut && !rename) {
                    VerifiedMove.copyAndRemove(sc, e, dst, target, original, replace, t::checkpoint, prog, writing,
                            published, journal);
                    if (sc.stat(e.path) != null) t.warning = "정리할 수 없는 폴더는 원래 위치에 남아 있어요.";
                } else {
                    RemoteClient.pasteEntry(rename ? sc : FileOperations.checkedSource(sc, e, t::checkpoint), e, dst, target,
                            rename, replace, prog, writing, published, verify);
                }
            }
        }, true);
        if (queued) {
            App.Clip.clear();
            updatePending();
            App.cancelUi(ticker);
            ticker.run();
        }
    }

    private static void collectMovedFiles(RemoteClient client, RemoteEntry entry, String path,
                                          Task task, Task.FileBatch batch) throws IOException {
        collectMovedFiles(client, entry, path, task, batch, new HashSet<>(), 0);
    }

    private static void collectMovedFiles(RemoteClient client, RemoteEntry entry, String path,
                                          Task task, Task.FileBatch batch, Set<String> seen, int depth) throws IOException {
        task.checkpoint();
        if (depth > 64 || !seen.add(entry.path) || seen.size() > 100_000) throw new IOException("폴더가 너무 깊거나 반복돼요");
        if (entry.dir && !entry.link) {
            for (RemoteEntry child : client.list(entry.path)) {
                collectMovedFiles(client, child, path + "/" + child.name, task, batch, seen, depth + 1);
            }
        } else {
            task.current = path;
            batch.add(path);
        }
    }

    private void uploadUris(final List<Uri> uris) {
        final String dest = cwd;
        if (dest == null || uris.isEmpty() || checkingUpload) return;
        final int request = gen;
        final List<Uri> chosen = new ArrayList<>(uris);
        final boolean pending = pendingUploads.equals(chosen);
        checkingUpload = true;
        updatePending();
        App.io(() -> {
            try {
                RemoteClient c = App.connected(this, server);
                FileOperations.UploadTarget folder = FileOperations.UploadTarget.inspect(c, dest);
                List<String> names = new ArrayList<>();
                Map<String, RemoteEntry> conflicts = new LinkedHashMap<>();
                for (Uri u : chosen) {
                    String name = queryName(u);
                    names.add(name);
                    RemoteEntry existing = c.stat(Paths.child(folder.directory, name));
                    if (existing != null) conflicts.put(name, DualPaneTransfer.snapshot(existing));
                }
                UploadReview review = new UploadReview(chosen, names, conflicts, folder, request, pending);
                App.ui(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    checkingUpload = false;
                    updatePending();
                    if (!isCurrentUpload(review)) return;
                    if (conflicts.isEmpty()) doUpload(review, FileOperations.Conflict.KEEP_BOTH);
                    else confirmUpload(review);
                });
            } catch (IOException | IllegalArgumentException e) {
                App.ui(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    checkingUpload = false;
                    updatePending();
                    fail("복사할 위치를 확인할 수 없어요", e);
                });
            }
        });
    }

    private static final class UploadReview {
        final List<Uri> uris;
        final List<String> names;
        final Map<String, RemoteEntry> conflicts;
        final FileOperations.UploadTarget folder;
        final int generation;
        final boolean pending;

        UploadReview(List<Uri> uris, List<String> names, Map<String, RemoteEntry> conflicts,
                     FileOperations.UploadTarget folder, int generation, boolean pending) {
            this.uris = uris;
            this.names = names;
            this.conflicts = conflicts;
            this.folder = folder;
            this.generation = generation;
            this.pending = pending;
        }
    }

    private boolean isCurrentUpload(UploadReview review) {
        return !isFinishing() && !isDestroyed() && gen == review.generation && review.folder.requested.equals(cwd)
                && (!review.pending || pendingUploads.equals(review.uris));
    }

    private void confirmUpload(UploadReview review) {
        Map<String, RemoteEntry> conflicts = review.conflicts;
        LinearLayout box = Ui.card(this);
        box.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(14));
        final android.app.Dialog d = Ui.dialog(this, box, false);
        box.addView(Ui.text(this, "같은 이름이 있어요", 18, Ui.TEXT, true));
        String first = conflicts.keySet().iterator().next();
        String names = conflicts.size() == 1 ? first : first + " 외 " + (conflicts.size() - 1) + "개";
        TextView msg = Ui.text(this, "'" + names + "' 파일이 이미 있어요.", 14, Ui.SUB, false);
        msg.setPadding(0, Ui.dp(8), 0, Ui.dp(16));
        box.addView(msg);
        box.addView(Ui.button(this, "이름 뒤에 숫자 붙여서 저장", true, v -> {
            d.dismiss();
            doUpload(review, FileOperations.Conflict.KEEP_BOTH);
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "같은 이름 건너뛰기", false, v -> {
            d.dismiss();
            doUpload(review, FileOperations.Conflict.SKIP);
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "덮어쓰기", false, v -> {
            for (RemoteEntry item : conflicts.values()) {
                if (item.dir || item.link) {
                    Ui.toast(this, "폴더나 링크는 업로드 파일로 교체하지 않아요. 번호 붙이기 또는 건너뛰기를 선택하세요.");
                    return;
                }
            }
            d.dismiss();
            doUpload(review, FileOperations.Conflict.REPLACE);
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));
        box.addView(Ui.button(this, "취소", false, v -> d.dismiss()), Ui.lp(-1, -2));
        d.show();
    }

    private void doUpload(UploadReview review, FileOperations.Conflict policy) {
        if (!isCurrentUpload(review)) return;
        String dest = review.folder.directory;
        boolean queued = runTask("업로드", t -> {
            RemoteClient c = App.connected(this, server);
            review.folder.check(c);
            StringBuilder source = new StringBuilder();
            for (Uri uri : review.uris) source.append(uri).append('\n');
            t.recovery("upload", server.id, source.toString(), dest);
            t.count = review.uris.size();
            for (Uri u : review.uris) t.total += querySize(u);
            RemoteClient.Progress prog = t::progress;
            Set<String> replaced = new HashSet<>();
            for (int i = 0; i < review.uris.size(); i++) {
                t.checkpoint();
                review.folder.check(c);
                t.idx = i + 1;
                Uri u = review.uris.get(i);
                String name = review.names.get(i);
                if (policy == FileOperations.Conflict.SKIP
                        && (review.conflicts.containsKey(name) || c.exists(Paths.child(dest, name)))) {
                    t.warning = "같은 이름의 업로드 항목을 건너뛰었어요.";
                    continue;
                }
                t.current = name;
                try (InputStream in = getContentResolver().openInputStream(u)) {
                    if (in == null) throw new IOException("공유 파일을 열 수 없어요");
                    RemoteEntry existing = policy == FileOperations.Conflict.REPLACE && replaced.add(name)
                            ? review.conflicts.get(name) : null;
                    String target = existing != null ? Paths.child(dest, name) : unique(c, dest, name);
                    RemoteClient.uploadEntry(in, c, target, existing, prog,
                            path -> review.folder.check(c), path -> review.folder.check(c),
                            Store.get(this).pref("verify_transfer", 0) == 1);
                    Task.FileBatch batch = t.fileBatch();
                    batch.add(u + " → " + target);
                    t.completeFiles(batch);
                }
            }
        }, true);
        if (queued) {
            pendingUploads.removeAll(review.uris);
            updatePending();
        }
    }

    private String queryName(Uri u) {
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && c.getString(i) != null) return c.getString(i);
            }
        } catch (RuntimeException ignored) {
            // fall through to last path segment
        }
        String s = u.getLastPathSegment();
        return s == null ? "file" : Paths.name(s);
    }

    private long querySize(Uri u) {
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.SIZE);
                if (i >= 0 && !c.isNull(i)) return c.getLong(i);
            }
        } catch (RuntimeException ignored) {
            // unknown size
        }
        return 0;
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DESTINATION) {
            if (res == RESULT_OK && data != null) {
                try {
                    LocalDestination.choose(this, data);
                    Ui.toast(this, "선택한 폴더에 저장해요. SD/USB를 연결한 상태로 유지하세요.");
                } catch (IOException error) { fail("저장 위치를 사용할 수 없어요", error); }
            }
            return;
        }
        if (req != REQ_UPLOAD) return;
        String requested = uploadPickerDirectory;
        uploadPickerDirectory = null;
        if (res != RESULT_OK || data == null) return;
        if (requested == null || !requested.equals(cwd)) {
            Ui.toast(this, "업로드 대상 폴더를 다시 선택해 주세요.");
            return;
        }
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                Uri uri = data.getClipData().getItemAt(i).getUri();
                if (uri != null) uris.add(uri);
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (!uris.isEmpty()) uploadUris(uris);
    }

    // ------------------------------------------------- share / save / stream

    private void saveLocal(final List<RemoteEntry> items) {
        if (items.isEmpty()) return;
        final Server profile = server;
        final android.content.Context app = getApplicationContext();
        final String root = LocalDestination.root(app, profile.label());
        final String name = items.size() == 1 ? items.get(0).name : items.size() + "개 항목";
        RemoteEntry single = items.size() == 1 ? items.get(0) : null;
        if (single != null && !single.dir && !single.link) {
            try {
                DownloadPlan plan = DownloadPlan.create(downloadBase(app), profile.id, single, root);
                requestTransferNotifications();
                java.lang.ref.WeakReference<BrowserActivity> owner = new java.lang.ref.WeakReference<>(this);
                boolean queued = Transfers.runRecoverable(app, "기기에 저장", profile.label(), name, "download",
                        profile.id, plan.path, plan.historyDestination(),
                        task -> executeDownload(app, profile, plan, task), () -> {
                            BrowserActivity browser = owner.get();
                            if (browser != null && !browser.isFinishing() && !browser.isDestroyed()) {
                                App.cancelUi(browser.ticker);
                                browser.ticker.run();
                            }
                        });
                if (queued) {
                    App.cancelUi(ticker);
                    ticker.run();
                } else plan.discard();
            } catch (IOException error) {
                fail("다운로드를 준비할 수 없어요", error);
            }
            return;
        }
        runTask("기기에 저장", name, t -> {
            RemoteClient c = App.connected(app, profile);
            t.recovery("download-batch", profile.id, entryPaths(items), root);
            t.count = items.size();
            t.current = "분석 중…";
            for (RemoteEntry e : items) t.total += sizeOf(c, e, t);
            int i = 0;
            for (RemoteEntry e : items) {
                t.checkpoint();
                t.idx = ++i;
                saveEntry(app, c, e, root, t);
            }
            App.ui(() -> Ui.toast(app, LocalDestination.label(root) + "에 저장했어요"));
        }, false);
    }

    static File downloadBase(Context app) {
        return new File(app.getFilesDir(), "downloads");
    }

    static Body downloadRetry(Context app, Server profile, String planId) {
        return task -> {
            Server saved = Store.get(app).server(profile.id);
            if (saved == null) {
                task.retryWith(null);
                throw new IOException("서버 목록에서 삭제된 항목이에요");
            }
            executeDownload(app, saved, DownloadPlan.load(downloadBase(app), planId), task);
        };
    }

    static Body recoverDownload(Context context, Store.Rec record) {
        if (!"download".equals(record.kind) || record.serverId == null || record.serverId.isEmpty()) return null;
        Context app = context.getApplicationContext();
        Server profile = Store.get(app).server(record.serverId);
        if (profile == null) return null;
        try {
            DownloadPlan plan = DownloadPlan.load(downloadBase(app), DownloadPlan.recoveryId(record.destination));
            if (!plan.serverId.equals(profile.id) || !plan.path.equals(record.path)
                    || !plan.historyDestination().equals(record.destination)) return null;
            return downloadRetry(app, profile, plan.id);
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    private static void executeDownload(Context app, Server profile, DownloadPlan plan, Task task) throws IOException {
        task.current = task.historyName = plan.name;
        task.idx = task.count = 1;
        task.total = Math.max(0, plan.size);
        task.checkpoint();
        task.recovery("download", profile.id, plan.path, plan.historyDestination());
        task.retryWith(downloadRetry(app, profile, plan.id));
        plan.read(App.connected(app, profile), task::checkpoint, bytes -> task.done = bytes);
        task.checkpoint();
        plan.publishing();
        task.clearRecovery();
        task.recovery("download-published", profile.id, plan.path, plan.destination);
        String target = LocalDestination.publish(app, plan.partial, plan.name, plan.destination, task::checkpoint);
        Task.FileBatch batch = task.fileBatch();
        batch.add(plan.path + " → " + target);
        task.completeFiles(batch);
        try { plan.discard(); }
        catch (IOException cleanup) { task.warning = "저장은 완료됐지만 앱의 부분 파일을 정리하지 못했어요: " + cleanup.getMessage(); }
        App.ui(() -> Ui.toast(app, LocalDestination.label(plan.destination) + "에 저장했어요"));
    }

    private static void saveEntry(android.content.Context app, RemoteClient c, RemoteEntry e, String rel, Task t) throws IOException {
        saveEntry(app, c, e, rel, t, new HashSet<>(), 0);
    }

    private static void saveEntry(Context app, RemoteClient c, RemoteEntry e, String destination, Task t,
                                  Set<String> seen, int depth) throws IOException {
        t.checkpoint();
        if (e.link) throw new IOException("링크는 기기에 저장할 수 없어요: " + e.path);
        if (e.dir && !e.link) {
            if (depth > 64 || !seen.add(e.path) || seen.size() > 100_000) throw new IOException("폴더가 너무 깊거나 반복돼요");
            String child = LocalDestination.child(app, destination, e.name);
            for (RemoteEntry x : c.list(e.path)) saveEntry(app, c, x, child, t, seen, depth + 1);
            return;
        }
        t.current = e.name;
        RemoteEntry before = c.stat(e.path);
        if (!FileOperations.same(before, e)) throw new IOException("원본 파일이 변경됐어요: " + e.path);
        File partial = CacheFiles.temp(app, "download-batch-", ".part");
        try {
            try (InputStream in = c.open(e.path, 0); OutputStream out = new FileOutputStream(partial)) {
                pump(in, out, t);
            }
            t.checkpoint();
            if (e.size >= 0 && partial.length() != e.size || !FileOperations.same(c.stat(e.path), before)) {
                throw new IOException("다운로드 중 원본이 변경되거나 크기가 맞지 않아요: " + e.path);
            }
            String target = LocalDestination.publish(app, partial, e.name, destination, t::checkpoint);
            Task.FileBatch batch = t.fileBatch();
            batch.add(e.path + " → " + target);
            t.completeFiles(batch);
        } finally {
            CacheFiles.remove(partial);
        }
    }

    private static void pump(InputStream in, OutputStream out, Task t) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while (true) {
            t.checkpoint();
            n = in.read(buf);
            if (n < 0) break;
            if (n == 0) continue;
            out.write(buf, 0, n);
            t.done += n;
        }
    }

    private void sendToApps(final List<RemoteEntry> items) {
        sendToApps(items, false);
    }

    private void sendToApps(final List<RemoteEntry> items, boolean install) {
        runTask(install ? "APK 설치 준비" : "공유 준비", t -> {
            RemoteClient c = App.connected(this, server);
            File base = ShareProvider.root(this);
            CacheFiles.clearExpiredShares(base);
            String id = UUID.randomUUID().toString();
            File dir = CacheFiles.directory(new File(base, id));
            boolean complete = false;
            try {
                t.count = items.size();
                for (RemoteEntry e : items) t.total += e.size;
                final ArrayList<Uri> uris = new ArrayList<>();
                int i = 0;
                for (RemoteEntry e : items) {
                    t.checkpoint();
                    t.idx = ++i;
                    t.current = e.name;
                    String item = Integer.toString(i);
                    File slot = new File(dir, item);
                    java.nio.file.Files.createDirectory(slot.toPath());
                    try (InputStream in = c.open(e.path, 0); OutputStream out = new FileOutputStream(Paths.child(slot.getPath(), e.name))) {
                        pump(in, out, t);
                    }
                    uris.add(new Uri.Builder().scheme("content").authority(ShareProvider.AUTHORITY)
                            .appendPath(id).appendPath(item).appendPath(e.name).build());
                }
                t.checkpoint();
                java.nio.file.Files.setLastModifiedTime(dir.toPath(), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
                complete = true;
                App.ui(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (install) launchInstaller(uris.get(0));
                    else launchSend(uris, items.size() == 1 ? Paths.mime(items.get(0).name) : "*/*");
                });
            } finally {
                if (complete) CacheFiles.release(dir);
                else CacheFiles.remove(dir);
            }
        }, false);
    }

    private void launchInstaller(Uri uri) {
        Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        install.setClipData(ClipData.newRawUri("APK", uri));
        try {
            startActivity(install);
        } catch (android.content.ActivityNotFoundException error) {
            android.util.Log.w("Ferry", "Package installer unavailable", error);
            Ui.toast(this, "APK를 설치할 수 있는 시스템 앱이 없어요");
        } catch (SecurityException error) {
            android.util.Log.w("Ferry", "Package installation denied", error);
            Ui.toast(this, "설정에서 Ferry의 ‘출처를 알 수 없는 앱 설치’를 허용해 주세요");
        }
    }

    private void launchSend(ArrayList<Uri> uris, String mime) {
        Intent send = new Intent(uris.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        send.setType(mime);
        if (uris.size() == 1) send.putExtra(Intent.EXTRA_STREAM, uris.get(0));
        else send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
        ClipData cd = ClipData.newRawUri("files", uris.get(0));
        for (int i = 1; i < uris.size(); i++) cd.addItem(new ClipData.Item(uris.get(i)));
        send.setClipData(cd);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, "공유"));
    }

    private void withStreamUrl(final RemoteEntry e, final UrlCallback cb) {
        if (Build.VERSION.SDK_INT >= 33 && !notifAsked
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifAsked = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
        Ui.toast(this, "스트리밍 준비 중…");
        App.io(() -> {
            try {
                RemoteClient c = App.connected(this, server);
                RemoteEntry fresh = c.stat(e.path);
                if (fresh != null) e.size = fresh.size;
                final String url = App.STREAMS.register(c, e);
                App.ui(() -> {
                    try {
                        startForegroundService(new Intent(this, KeepAliveService.class));
                    } catch (RuntimeException ignored) {
                        // streaming still works while the app is in the foreground
                    }
                    cb.on(url);
                });
            } catch (Exception x) {
                fail("스트리밍을 시작할 수 없어요", x);
            }
        });
    }

    private interface UrlCallback {
        void on(String url);
    }

    private void stream(final RemoteEntry e, final boolean inApp) {
        if (inApp) {
            if (Build.VERSION.SDK_INT >= 33 && !notifAsked
                    && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notifAsked = true;
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
            }
            InAppStream.open(this, server, e.path);
            return;
        }
        withStreamUrl(e, url -> {
            String mime = Paths.mime(e.name);
            Intent v = new Intent(Intent.ACTION_VIEW);
            if (mime.equals("application/octet-stream")) v.setData(Uri.parse(url));
            else v.setDataAndType(Uri.parse(url), mime);
            try {
                startActivity(Intent.createChooser(v, "스트리밍으로 열기"));
            } catch (RuntimeException x) {
                Ui.toast(this, "열 수 있는 앱이 없어요");
            }
        });
    }

    private void copyStreamUrl(RemoteEntry e) {
        withStreamUrl(e, url -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = ClipData.newPlainText("stream", url);
            android.os.PersistableBundle extras = new android.os.PersistableBundle();
            extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
            clip.getDescription().setExtras(extras);
            cm.setPrimaryClip(clip);
            Ui.toast(this, "주소를 복사했어요 (이 기기 안에서만 열려요)");
        });
    }

    // ----------------------------------------------------------------- tasks

    private void fail(String what, Exception e) {
        final String m = e.getMessage() == null ? e.toString() : e.getMessage();
        App.ui(() -> Ui.toast(this, what + ": " + m));
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (taskBar == null) return;
            Task t = Transfers.active();
            List<Task> waiting = t == null ? Transfers.waiting() : Collections.emptyList();
            boolean queued = !waiting.isEmpty();
            if (queued) t = waiting.get(0);
            displayedTask = t;
            if (t == null) {
                taskBar.setVisibility(View.GONE);
            } else {
                taskBar.setVisibility(View.VISIBLE);
                taskTitle.setText(t.heading() + (Transfers.queued() > 1 ? "  (+" + (Transfers.queued() - 1) + ")" : ""));
                taskSub.setText(queued ? t.detail() + " · 대기 중" : t.detail());
                int p = t.permille();
                if (p >= 0) {
                    taskProgress.setIndeterminate(false);
                    taskProgress.setProgress(p);
                } else {
                    taskProgress.setIndeterminate(true);
                }
            }
            App.uiDelayed(this, 250);
        }
    };

    private boolean runTask(final String title, final Body body, final boolean refresh) {
        return runTask(title, "", body, refresh);
    }

    private boolean runTask(final String title, final String name, final Body body, final boolean refresh) {
        requestTransferNotifications();
        java.lang.ref.WeakReference<BrowserActivity> owner = new java.lang.ref.WeakReference<>(this);
        return Transfers.run(this, title, server.label(), name, body, () -> {
            BrowserActivity browser = owner.get();
            if (browser == null || browser.isDestroyed()) return;
            browser.updatePending();
            if (refresh && browser.cwd != null) browser.load(browser.cwd);
        });
    }

    private void requestTransferNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !notifAsked
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            notifAsked = true;
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        App.cancelUi(ticker);
        ticker.run();
    }

    @Override
    protected void onPause() {
        stopDrag();
        App.cancelUi(ticker);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putParcelableArrayList("pendingUploads", new ArrayList<>(pendingUploads));
        state.putString("folder", cwd);
        state.putStringArrayList("folderHistory", new ArrayList<>(history));
        state.putStringArrayList("selection", new ArrayList<>(selected));
        state.putBoolean("searchOpen", searchField.getVisibility() == View.VISIBLE);
        state.putString("search", searchField.getText().toString());
        state.putInt("firstFile", listView.getFirstVisiblePosition());
        View first = listView.getChildAt(0);
        if (first != null) state.putInt("firstFileTop", first.getTop() - listView.getPaddingTop());
    }

    @Override
    protected void onDestroy() {
        deepGen++;
        RemoteClient previous = deepClient;
        deepClient = null;
        if (previous != null) App.io(previous::close);
        App.cancelUi(deepStart);
        App.cancelUi(ticker);
        super.onDestroy();
    }
}
