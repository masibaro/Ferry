package com.ferry.sftp;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.Server;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Downloads a PDF to the cache and shows it page by page, rendering only pages near the viewport. */
public class PdfActivity extends Activity {
    private static final long LIMIT = 300L << 20;
    private static final float MAX_ZOOM = 4f;
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private final ExecutorService searcher = Executors.newSingleThreadExecutor();
    private final List<PageView> pages = new ArrayList<>();
    private final List<PdfText.Hit> hits = new ArrayList<>();
    private Server server;
    private File file;
    private PdfRenderer pdf;
    private ParcelFileDescriptor descriptor;
    private PdfText text;
    private TextView title, status, count;
    private EditText query;
    private LinearLayout searchRow;
    private ScrollView scroll;
    private HorizontalScrollView horizontal;
    private LinearLayout column;
    private ScaleGestureDetector pinch;
    private String name = "";
    private float zoom = 1f, gestureScale = 1f, anchorX, anchorY, focusX, focusY;
    private int current = -1, page;
    private boolean single;
    private float downX, downY;
    private long downTime;
    private boolean gestureMulti;
    private TextView modeButton, directionButton;
    private boolean leftNext;
    private LinearLayout topBar;
    private boolean fullscreen, fellBack;
    private String remotePath;
    private LoadBar loadBar;
    private long pdfSize;
    private RangeFile range;
    private android.os.HandlerThread ioThread;
    private boolean multiTouch, cancelSent;
    private volatile int searchId;
    private volatile boolean closed;
    private String notesKey;
    private boolean preparingNotes;
    private int visiblePage;

    private final class PageView extends View {
        final int index;
        final float ratio;
        Bitmap bitmap;
        boolean pending, failed;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint mark = new Paint();

        PageView(int index, float ratio) {
            super(PdfActivity.this);
            this.index = index;
            this.ratio = ratio;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            canvas.drawColor(Color.WHITE);
            if (bitmap != null) canvas.drawBitmap(bitmap, null, new RectF(0, 0, getWidth(), getHeight()), paint);
            for (int i = 0; i < hits.size(); i++) {
                PdfText.Hit hit = hits.get(i);
                if (hit.page != index) continue;
                mark.setColor(i == current ? 0x99FF7A00 : 0x66FFD400);
                for (float[] r : hit.rects) {
                    canvas.drawRect(r[0] * getWidth(), r[1] * getHeight(), r[2] * getWidth(), r[3] * getHeight(), mark);
                }
            }
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        server = Store.get(this).server(getIntent().getStringExtra("id"));
        String path = getIntent().getStringExtra("path");
        name = getIntent().getStringExtra("name") == null ? "PDF" : getIntent().getStringExtra("name");
        long size = getIntent().getLongExtra("size", 0);
        if (server == null || path == null) {
            Ui.toast(this, "PDF 파일을 찾을 수 없어요");
            finish();
            return;
        }
        single = getSharedPreferences("ferry_reader", MODE_PRIVATE).getBoolean("pdf_single", false);
        leftNext = getSharedPreferences("ferry_reader", MODE_PRIVATE).getBoolean("pdf_left_next", false);
        build();
        if (size > LIMIT) {
            status.setText("PDF가 너무 커서 열 수 없어요 (300MB 이하만 지원)");
            return;
        }
        remotePath = path;
        pdfSize = size;
        if (size > 0) {
            loadBar.begin(size);
            startRemote(path, size);
        } else {
            startDownload(path);
        }
    }

    // Streams only the blocks the renderer asks for so the first pages show immediately.
    private void startRemote(String path, long size) {
        App.io(() -> {
            File temp = null;
            RangeFile source = null;
            ParcelFileDescriptor opened = null;
            android.os.HandlerThread thread = null;
            try {
                RemoteClient client = App.connected(this, server);
                temp = CacheFiles.temp(this, "pdf-", ".pdf");
                source = new RangeFile(temp, size, offset -> client.open(path, offset));
                thread = new android.os.HandlerThread("pdf-io");
                thread.start();
                opened = getSystemService(android.os.storage.StorageManager.class).openProxyFileDescriptor(
                        ParcelFileDescriptor.MODE_READ_ONLY, source, new android.os.Handler(thread.getLooper()));
                final RangeFile pollRef = source;
                App.ui(() -> loadBar.poll(pollRef::fetched));
                final File fileRef = temp;
                final RangeFile sourceRef = source;
                final ParcelFileDescriptor descriptorRef = opened;
                final android.os.HandlerThread threadRef = thread;
                App.ui(() -> {
                    if (closed) {
                        discard(fileRef, sourceRef, descriptorRef, threadRef);
                        return;
                    }
                    file = fileRef;
                    range = sourceRef;
                    descriptor = descriptorRef;
                    ioThread = threadRef;
                    renderer.execute(this::openDocument);
                });
            } catch (IOException | RuntimeException e) {
                discard(temp, source, opened, thread);
                App.ui(() -> {
                    if (!closed) startDownload(path);
                });
            }
        });
    }

    private static void discard(File file, RangeFile source, ParcelFileDescriptor descriptor,
            android.os.HandlerThread thread) {
        try {
            if (descriptor != null) descriptor.close();
        } catch (IOException ignored) {
            // nothing to release
        }
        if (source != null) source.close();
        if (thread != null) thread.quitSafely();
        CacheFiles.remove(file);
    }

    private void startDownload(String path) {
        loadBar.begin(pdfSize);
        App.io(() -> {
            try {
                RemoteClient client = App.connected(this, server);
                File temp = CacheFiles.temp(this, "pdf-", ".pdf");
                try (InputStream in = client.open(path, 0); OutputStream out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[64 * 1024];
                    long total = 0;
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        if (closed) {
                            CacheFiles.remove(temp);
                            return;
                        }
                        total += n;
                        if (total > LIMIT) throw new IOException("PDF가 너무 커요");
                        out.write(buffer, 0, n);
                        loadBar.update(total);
                    }
                } catch (IOException | RuntimeException e) {
                    CacheFiles.remove(temp);
                    throw e;
                }
                App.ui(() -> {
                    if (closed) {
                        CacheFiles.remove(temp);
                        return;
                    }
                    file = temp;
                    renderer.execute(this::openDocument);
                });
            } catch (IOException | RuntimeException e) {
                App.ui(() -> {
                    loadBar.end();
                    if (!closed) status.setText("PDF를 불러올 수 없어요\n" + e.getMessage());
                });
            }
        });
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF2B2B2B);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.BLACK);
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "뒤로", v -> finish()));
        title = Ui.text(this, name, 15, Color.WHITE, true);
        title.setMaxLines(2);
        title.setAccessibilityHeading(true);
        bar.addView(title, Ui.weight(1));
        bar.addView(Ui.iconButton(this, R.drawable.ic_more, Color.WHITE, "읽기 도구", v ->
                new Ui.Sheet(this, "읽기 도구", "")
                        .item(R.drawable.ic_search, "PDF에서 찾기", false, this::toggleSearch)
                        .item(R.drawable.ic_info, "문서 메모 (로컬)", false, this::notes)
                        .item(R.drawable.ic_info, "책갈피", false, this::bookmarks)
                        .item(R.drawable.ic_info, "페이지 번호로 이동", false, () -> {
                            if (!pages.isEmpty()) ReaderTools.number(this, "페이지 번호", visiblePage + 1, 1, pages.size(),
                                    n -> jumpPage(n - 1));
                            else Ui.toast(this, "PDF를 먼저 열어 주세요");
                        })
                        .item(R.drawable.ic_back, "이전 페이지", false, () -> turnPage(-1))
                        .item(R.drawable.ic_chevron, "다음 페이지", false, () -> turnPage(1))
                        .item(R.drawable.ic_info, "전체화면", false, () -> setFullscreen(true)).show()));
        modeButton = Ui.barButton(this, single ? "한 장" : "연속", "보기 방식 전환", v -> setSingle(!single));
        directionButton = Ui.barButton(this, "", "화면을 누르면 넘어가는 방향 전환", v -> {
            leftNext = !leftNext;
            getSharedPreferences("ferry_reader", MODE_PRIVATE).edit().putBoolean("pdf_left_next", leftNext).apply();
            updateDirection();
        });
        updateDirection();
        bar.addView(directionButton);
        bar.addView(modeButton);
        bar.addView(zoomButton("−", "축소", 1 / 1.25f));
        bar.addView(zoomButton("+", "확대", 1.25f));
        topBar = AdaptiveLayout.readerBar(bar);
        root.addView(topBar);

        searchRow = new LinearLayout(this);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setBackgroundColor(0xFF161616);
        searchRow.setVisibility(View.GONE);
        query = new EditText(this);
        query.setHint("PDF에서 찾기");
        query.setHintTextColor(0xFF8C8982);
        query.setTextColor(Color.WHITE);
        query.setTextSize(15);
        query.setSingleLine(true);
        query.setInputType(InputType.TYPE_CLASS_TEXT);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setBackground(null);
        query.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(8), Ui.dp(8));
        query.setOnEditorActionListener((v, action, event) -> {
            startSearch();
            return true;
        });
        searchRow.addView(query, Ui.weight(1));
        count = Ui.text(this, "", 13, 0xFFB0B0B0, false);
        count.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        searchRow.addView(count);
        FrameLayout up = Ui.iconButton(this, R.drawable.ic_chevron, Color.WHITE, "이전 결과", v -> step(-1));
        up.getChildAt(0).setRotation(-90);
        FrameLayout down = Ui.iconButton(this, R.drawable.ic_chevron, Color.WHITE, "다음 결과", v -> step(1));
        down.getChildAt(0).setRotation(90);
        searchRow.addView(up);
        searchRow.addView(down);
        root.addView(searchRow);

        FrameLayout body = new FrameLayout(this);
        scroll = new ScrollView(this);
        scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> refresh());
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!pages.isEmpty() && (r - l != or - ol || (single && b - t != ob - ot)) && or - ol > 0) {
                scroll.post(this::layoutPages);
            }
        });
        horizontal = new HorizontalScrollView(this);
        horizontal.setHorizontalScrollBarEnabled(false);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setGravity(Gravity.CENTER);
        scroll.setFillViewport(true);
        horizontal.setFillViewport(true);
        horizontal.addView(column, new FrameLayout.LayoutParams(-2, -2));
        scroll.addView(horizontal, new FrameLayout.LayoutParams(-1, -2));
        body.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        status = Ui.text(this, "", 14, Color.WHITE, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        loadBar = new LoadBar(this, Color.WHITE);
        body.addView(loadBar, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        pinch = new ScaleGestureDetector(this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                int[] origin = new int[2];
                scroll.getLocationInWindow(origin);
                focusX = detector.getFocusX() - origin[0];
                focusY = detector.getFocusY() - origin[1];
                anchorX = horizontal.getScrollX() + focusX;
                anchorY = scroll.getScrollY() + focusY;
                column.setPivotX(anchorX);
                column.setPivotY(anchorY);
                gestureScale = 1f;
                return !pages.isEmpty();
            }

            @Override public boolean onScale(ScaleGestureDetector detector) {
                float next = Math.max(1f, Math.min(MAX_ZOOM, zoom * gestureScale * detector.getScaleFactor())) / zoom;
                gestureScale = next;
                column.setScaleX(next);
                column.setScaleY(next);
                return true;
            }

            @Override public void onScaleEnd(ScaleGestureDetector detector) {
                column.setScaleX(1f);
                column.setScaleY(1f);
                zoomBy(gestureScale, focusX, focusY, anchorX, anchorY);
                gestureScale = 1f;
            }
        });
        pinch.setQuickScaleEnabled(false);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        pinch.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = event.getRawX();
            downY = event.getRawY();
            downTime = event.getEventTime();
            gestureMulti = false;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) gestureMulti = true;
        if (action == MotionEvent.ACTION_UP && !gestureMulti && !multiTouch && tapZone(event)) {
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) multiTouch = true;
        if (multiTouch) {
            if (!cancelSent) {
                cancelSent = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                multiTouch = false;
                cancelSent = false;
            }
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    private boolean tapZone(MotionEvent up) {
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        if (up.getEventTime() - downTime > 500 || Math.abs(up.getRawX() - downX) > slop
                || Math.abs(up.getRawY() - downY) > slop || pages.isEmpty()) return false;
        int[] o = new int[2];
        scroll.getLocationOnScreen(o);
        float x = up.getRawX() - o[0], y = up.getRawY() - o[1];
        if (x < 0 || y < 0 || x > scroll.getWidth() || y > scroll.getHeight()) return false;
        float third = scroll.getWidth() / 3f;
        if (x >= third && x <= third * 2) setFullscreen(!fullscreen);
        else if (!single) return false;
        else if (x < third) setPage(page + (leftNext ? 1 : -1));
        else setPage(page + (leftNext ? -1 : 1));
        return true;
    }

    private void updateDirection() {
        directionButton.setText(leftNext ? "좌=다음" : "우=다음");
        directionButton.setVisibility(single ? View.VISIBLE : View.GONE);
    }

    private void setFullscreen(boolean on) {
        fullscreen = on;
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        if (on) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
            searchRow.setVisibility(View.GONE);
        }
        Immersive.set(this, on);
        scroll.post(this::layoutPages);
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (pages.isEmpty() || (searchRow.isShown() && query.hasFocus())) {
            return super.dispatchKeyEvent(event);
        }
        int direction = ReaderKeys.direction(this, event);
        if (direction != 0) {
            turnPage(direction);
            return true;
        }
        return ReaderKeys.volumeIsPageKey(this, event) || super.dispatchKeyEvent(event);
    }

    private void turnPage(int direction) {
        if (pages.isEmpty()) return;
        if (single) {
            setPage(page + direction);
        } else {
            int current = 0;
            int y = scroll.getScrollY();
            for (PageView view : pages) {
                if (view.getTop() > y) break;
                current = view.index;
            }
            int next = Math.max(0, Math.min(pages.size() - 1, current + direction));
            PageView target = pages.get(next);
            scroll.scrollTo(scroll.getScrollX(), target.getTop());
        }
    }

    private void setSingle(boolean value) {
        if (pages.isEmpty()) return;
        int middle = scroll.getScrollY() + scroll.getHeight() / 2;
        int visible = page;
        if (!single) {
            for (PageView p : pages) if (p.getTop() <= middle) visible = p.index;
        }
        single = value;
        page = visible;
        getSharedPreferences("ferry_reader", MODE_PRIVATE).edit().putBoolean("pdf_single", single).apply();
        modeButton.setText(single ? "한 장" : "연속");
        updateDirection();
        applyMode();
        horizontal.scrollTo(0, 0);
        scroll.scrollTo(0, 0);
        if (!single) after(() -> scroll.scrollTo(0, pages.get(page).getTop()));
    }

    private void setPage(int index) {
        index = Math.max(0, Math.min(pages.size() - 1, index));
        if (index == page) return;
        page = index;
        applyMode();
    }

    private void applyMode() {
        for (PageView p : pages) p.setVisibility(!single || p.index == page ? View.VISIBLE : View.GONE);
        layoutPages();
    }

    private void after(Runnable r) {
        column.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                column.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                r.run();
            }
        });
    }

    private TextView zoomButton(String label, String description, float factor) {
        TextView button = Ui.barButton(this, label, description, null);
        button.setTextSize(20);
        button.setOnClickListener(v -> {
            float fx = scroll.getWidth() / 2f, fy = scroll.getHeight() / 2f;
            zoomBy(factor, fx, fy, horizontal.getScrollX() + fx, scroll.getScrollY() + fy);
        });
        return button;
    }

    private void zoomBy(float factor, float fx, float fy, float ax, float ay) {
        float next = Math.max(1f, Math.min(MAX_ZOOM, zoom * factor));
        final float ratio = next / zoom;
        if (Math.abs(ratio - 1f) < 0.001f) return;
        zoom = next;
        layoutPages();
        column.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() {
                column.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                horizontal.scrollTo(Math.max(0, Math.round(ax * ratio - fx)), 0);
                scroll.scrollTo(0, Math.max(0, Math.round(ay * ratio - fy)));
                refresh();
            }
        });
    }

    // Runs on the renderer thread, which also owns every PdfRenderer call.
    private void openDocument() {
        try {
            if (descriptor == null) descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
            pdf = new PdfRenderer(descriptor);
            final List<Float> ratios = new ArrayList<>();
            for (int i = 0; i < pdf.getPageCount(); i++) {
                PdfRenderer.Page page = pdf.openPage(i);
                ratios.add(page.getHeight() / (float) Math.max(1, page.getWidth()));
                page.close();
            }
            App.ui(() -> {
                loadBar.end();
                if (closed) return;
                status.setVisibility(View.GONE);
                for (int i = 0; i < ratios.size(); i++) {
                    PageView view = new PageView(i, ratios.get(i));
                    pages.add(view);
                    column.addView(view);
                }
                int saved = Math.max(0, Math.min(pages.size() - 1,
                        getSharedPreferences("ferry_reader", MODE_PRIVATE).getInt(posKey(), 0)));
                page = saved;
                if (single) applyMode();
                scroll.post(this::layoutPages);
                if (!single && saved > 0) after(() -> scroll.scrollTo(0, pages.get(saved).getTop()));
            });
        } catch (SecurityException e) {
            fail("암호가 걸린 PDF는 열 수 없어요");
        } catch (IOException | RuntimeException e) {
            if (range != null && !fellBack) {
                fellBack = true;
                releaseSource();
                App.ui(() -> {
                    if (!closed) startDownload(remotePath);
                });
                return;
            }
            fail("PDF를 열 수 없어요\n" + e.getMessage());
        }
    }

    // Runs on the renderer thread.
    private void releaseSource() {
        try {
            if (pdf != null) pdf.close();
        } catch (RuntimeException ignored) {
            // renderer was not usable
        }
        pdf = null;
        try {
            if (descriptor != null) descriptor.close();
        } catch (IOException ignored) {
            // nothing to release
        }
        descriptor = null;
        if (range != null) range.close();
        range = null;
        if (ioThread != null) ioThread.quitSafely();
        ioThread = null;
        CacheFiles.remove(file);
        file = null;
    }

    private void fail(String message) {
        App.ui(() -> {
            loadBar.end();
            if (closed) return;
            status.setVisibility(View.VISIBLE);
            status.setText(message);
        });
    }

    private void layoutPages() {
        int viewport = scroll.getWidth();
        if (viewport <= 0) {
            scroll.post(this::layoutPages);
            return;
        }
        int gap = single ? 0 : Ui.dp(8);
        column.setMinimumWidth(viewport);
        column.setMinimumHeight(single ? scroll.getHeight() : 0);
        for (PageView page : pages) {
            int fit = single ? Math.min(viewport, Math.round(scroll.getHeight() / page.ratio)) : viewport;
            int width = Math.round(fit * zoom);
            page.bitmap = null;
            page.pending = false;
            page.failed = false;
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(width, Math.round(width * page.ratio));
            params.bottomMargin = gap;
            page.setLayoutParams(params);
            page.invalidate();
        }
        scroll.post(this::refresh);
    }

    private void refresh() {
        if (pages.isEmpty() || closed) return;
        int top = scroll.getScrollY() - scroll.getHeight();
        int bottom = scroll.getScrollY() + scroll.getHeight() * 2;
        int middle = scroll.getScrollY() + scroll.getHeight() / 2;
        int shown = 0;
        for (PageView page : pages) {
            boolean near = single ? page.index == this.page : page.getBottom() >= top && page.getTop() <= bottom;
            if (single) shown = this.page;
            else if (page.getTop() <= middle) shown = page.index;
            if (near && page.bitmap == null && !page.pending && !page.failed && page.getWidth() > 0) request(page);
            else if (!near && page.bitmap != null) {
                page.bitmap = null;
                page.invalidate();
            }
        }
        title.setText(name + "  ·  " + (shown + 1) + "/" + pages.size());
        visiblePage = shown;
    }

    private void jumpPage(int target) {
        if (pages.isEmpty() || target < 0 || target >= pages.size()) { Ui.toast(this, "페이지를 찾을 수 없어요"); return; }
        if (single) setPage(target);
        else scroll.scrollTo(0, pages.get(target).getTop());
        refresh();
    }

    private void bookmarks() {
        if (pages.isEmpty()) { Ui.toast(this, "PDF를 먼저 열어 주세요"); return; }
        ReaderTools.bookmarks(this, getSharedPreferences("ferry_reader", MODE_PRIVATE),
                ReaderTools.bookmarkKey("pdf", server.id, remotePath), Integer.toString(visiblePage),
                (visiblePage + 1) + "쪽", value -> {
                    try { jumpPage(Integer.parseInt(value)); }
                    catch (NumberFormatException error) { Ui.toast(this, "책갈피를 읽을 수 없어요"); }
                });
    }

    private void notes() {
        if (pages.isEmpty() || file == null) { Ui.toast(this, "PDF를 먼저 열어 주세요"); return; }
        int here = visiblePage;
        if (notesKey != null) {
            ReaderNotes.show(this, notesKey, Integer.toString(here), (here + 1) + "쪽", value -> {
                try { jumpPage(Integer.parseInt(value)); }
                catch (NumberFormatException error) { Ui.toast(this, "메모 위치를 읽을 수 없어요"); }
            });
            return;
        }
        if (preparingNotes) { Ui.toast(this, "메모용 문서 확인 중이에요"); return; }
        preparingNotes = true;
        Ui.toast(this, "메모를 원본에 연결하기 위해 전체 PDF를 확인해요");
        File original = file;
        RangeFile source = range;
        searcher.execute(() -> {
            try {
                if (source != null) source.fetchAll(() -> closed);
                String key = ReaderNotes.key("pdf", server.id, remotePath, ReaderNotes.fingerprint(original, () -> closed));
                App.ui(() -> {
                    if (closed) return;
                    preparingNotes = false; notesKey = key;
                    notes();
                });
            } catch (IOException | RuntimeException error) {
                App.ui(() -> {
                    if (!closed) {
                        preparingNotes = false;
                        Ui.toast(this, "문서 메모를 열 수 없어요 · " + error.getMessage());
                    }
                });
            }
        });
    }

    private void request(PageView view) {
        view.pending = true;
        final int width = Math.min(view.getWidth(), 2400);
        final int height = Math.max(1, Math.round(width * view.ratio));
        final int expected = view.getWidth();
        renderer.execute(() -> {
            Bitmap bitmap = null;
            try {
                if (closed || pdf == null) return;
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                PdfRenderer.Page page = pdf.openPage(view.index);
                try {
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                } finally {
                    page.close();
                }
            } catch (RuntimeException | OutOfMemoryError e) {
                android.util.Log.w("Ferry", "PDF page render failed", e);
                bitmap = null;
            }
            final Bitmap result = bitmap;
            App.ui(() -> {
                view.pending = false;
                if (closed || view.getWidth() != expected) return;
                view.bitmap = result;
                view.failed = result == null;
                view.invalidate();
                refresh();
            });
        });
    }

    // ------------------------------------------------------------------ search

    private void toggleSearch() {
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (searchRow.getVisibility() == View.VISIBLE) {
            searchRow.setVisibility(View.GONE);
            keyboard.hideSoftInputFromWindow(query.getWindowToken(), 0);
            clearHits();
            count.setText("");
            return;
        }
        searchRow.setVisibility(View.VISIBLE);
        query.requestFocus();
        keyboard.showSoftInput(query, 0);
    }

    private void clearHits() {
        searchId++;
        hits.clear();
        current = -1;
        for (PageView page : pages) page.invalidate();
    }

    private void startSearch() {
        final String needle = query.getText().toString().trim();
        getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        clearHits();
        if (needle.isEmpty() || pages.isEmpty()) {
            count.setText("");
            return;
        }
        final int id = searchId;
        final int total = pages.size();
        count.setText("검색 중…");
        searcher.execute(() -> {
            try {
                if (text == null) {
                    RangeFile source = range;
                    if (source != null) source.fetchAll(() -> closed || id != searchId);
                    text = new PdfText(this, file);
                }
                for (int page = 0; page < total; page++) {
                    if (closed || id != searchId) return;
                    final List<PdfText.Hit> found = text.search(page, needle);
                    final int done = page + 1;
                    App.ui(() -> {
                        if (closed || id != searchId) return;
                        hits.addAll(found);
                        boolean first = current < 0 && !hits.isEmpty();
                        if (first) goTo(0);
                        else if (!found.isEmpty()) for (PdfText.Hit h : found) pages.get(h.page).invalidate();
                        updateCount(done < total ? " · 검색 중 " + done + "/" + total : "");
                    });
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                android.util.Log.w("Ferry", "PDF search failed", e);
                App.ui(() -> {
                    if (!closed && id == searchId) count.setText("검색할 수 없어요");
                });
            }
        });
    }

    private void updateCount(String suffix) {
        if (hits.isEmpty()) count.setText(suffix.isEmpty() ? "결과 없음" : suffix.substring(3));
        else count.setText((current + 1) + "/" + hits.size() + suffix);
    }

    private void step(int direction) {
        if (hits.isEmpty()) return;
        goTo((current + direction + hits.size()) % hits.size());
        updateCount(count.getText().toString().contains("검색 중")
                ? count.getText().toString().substring(count.getText().toString().indexOf(" · ")) : "");
    }

    private void goTo(int index) {
        int previous = current;
        current = index;
        PdfText.Hit hit = hits.get(index);
        if (previous >= 0 && previous < hits.size()) pages.get(hits.get(previous).page).invalidate();
        if (single) setPage(hit.page);
        PageView page = pages.get(hit.page);
        page.invalidate();
        Runnable move = () -> {
        float top = hit.rects.isEmpty() ? 0 : hit.rects.get(0)[1];
        float left = hit.rects.isEmpty() ? 0 : hit.rects.get(0)[0];
        scroll.scrollTo(0, Math.max(0, Math.round(page.getTop() + top * page.getHeight() - scroll.getHeight() / 3f)));
        horizontal.scrollTo(Math.max(0, Math.round(left * page.getWidth() - scroll.getWidth() / 3f)), 0);
        refresh();
        };
        if (single) after(move);
        else move.run();
    }

    private String posKey() {
        return "pdfpos:" + server.id + ":" + getIntent().getStringExtra("path");
    }

    @Override public void onBackPressed() {
        if (fullscreen) setFullscreen(false);
        else super.onBackPressed();
    }

    @Override protected void onPause() {
        if (!pages.isEmpty() && server != null) {
            int shown = page;
            if (!single) {
                int middle = scroll.getScrollY() + scroll.getHeight() / 2;
                for (PageView p : pages) if (p.getTop() <= middle) shown = p.index;
            }
            getSharedPreferences("ferry_reader", MODE_PRIVATE).edit().putInt(posKey(), shown).apply();
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        closed = true;
        searcher.execute(() -> {
            try {
                if (text != null) text.close();
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Ferry", "Unable to close PDF text", e);
            }
        });
        searcher.shutdown();
        renderer.execute(() -> {
            try {
                if (pdf != null) pdf.close();
                if (descriptor != null) descriptor.close();
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Ferry", "Unable to close PDF", e);
            }
            if (range != null) range.close();
            if (ioThread != null) ioThread.quitSafely();
            CacheFiles.remove(file);
        });
        renderer.shutdown();
        super.onDestroy();
    }
}
