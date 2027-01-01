package com.ferry.sftp;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.ferry.sftp.net.Server;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** EPUB reader: extracts the book to the cache and shows one chapter at a time in a locked-down WebView. */
public class EpubActivity extends Activity {
    private static final long LIMIT = 200L << 20;
    static final String CHAPTER_CSP = "default-src 'none'; script-src 'none'; object-src 'none'; connect-src 'none'; "
            + "frame-src 'none'; base-uri 'none'; form-action 'none'; "
            + "style-src 'self' file: 'unsafe-inline'; img-src 'self' file: data:; font-src 'self' file: data:";
    private Server server;
    private String path, name;
    private SharedPreferences prefs;
    private TextView title, status;
    private WebView web;
    private volatile Epub book;
    private File zip, dir;
    private int chapter, loadId, motion;
    private String chapterUrl, targetSearch, targetFragment;
    private boolean ready, pageFinished, reflowing, recorded, paused;
    private Location pending, current, reflowLocation;
    private final ArrayDeque<Location> back = new ArrayDeque<>();
    private ReaderFormat fmt;
    private PlaybackHistory reading;
    private boolean paged;
    private int nonFullH;
    private TextView pageInfo;
    private TextView modeButton;
    private int theme;
    private boolean fullscreen, leftNext;
    private LinearLayout topBar, nav;
    private TextView directionButton;
    private LoadBar loadBar;
    private long[] chapterBytes, estimatedPageStarts;
    private long bookBytes;
    private String estimateLayout, renderedLayout;
    private String lastSearch = "";
    private volatile int searchRequest;
    private android.view.GestureDetector taps;
    private final Runnable track = this::trackAnchor;
    private final Runnable reflow = this::finishReflow;
    private volatile boolean closed;
    private String notesKey;

    private static final class Location {
        final int chapter;
        final float fraction;
        final String anchor;
        final int page, pages;

        Location(int chapter, float fraction, String anchor) {
            this(chapter, fraction, anchor, 0, 0);
        }

        Location(int chapter, float fraction, String anchor, int page, int pages) {
            this.chapter = chapter;
            this.fraction = Float.isNaN(fraction) ? 0 : Math.max(0, Math.min(1, fraction));
            this.anchor = anchor != null && anchor.matches("\\d+:\\d+") ? anchor : null;
            this.page = page;
            this.pages = pages;
        }

        static Location decode(String saved, int count) {
            String[] parts = saved.split(":");
            try {
                int ch = Math.max(0, Math.min(count - 1, Integer.parseInt(parts[0])));
                return new Location(ch, Float.parseFloat(parts[1]), parts.length >= 4 ? parts[2] + ":" + parts[3] : null);
            } catch (RuntimeException ignored) {
                return new Location(0, 0, null);
            }
        }

        String encode() {
            return chapter + ":" + fraction + (anchor == null ? "" : ":" + anchor);
        }
    }

    // Sample within the translated page; skip blank space and prefer the first whole visible line.
    private static final String ANCHOR_JS = "(function(y0){function f(y){for(var k=1;k<10;k+=2){"
            + "var r=document.caretRangeFromPoint(innerWidth*k/10,y);"
            + "if(r&&r.startContainer.nodeType==3&&/\\S/.test(r.startContainer.nodeValue)){"
            + "var b=r.getBoundingClientRect();if(b.bottom>y0&&b.top<innerHeight)return r}}return null}"
            + "var r=null;for(var y=y0;y<innerHeight*.8&&!r;y+=12)r=f(y);"
            + "if(!r)return '';var n=r.startContainer,L=n.nodeValue.length;"
            + "var q=document.createRange();q.setStart(n,Math.min(r.startOffset,L));q.setEnd(n,Math.min(L,r.startOffset+1));"
            + "var b=q.getBoundingClientRect();if(b.top<y0-3){var r2=f(b.bottom+2);if(r2)r=r2}"
            + "var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),i=0,t;"
            + "while((t=w.nextNode())){if(t===r.startContainer)return i+':'+r.startOffset;i++}return ''})";

    private static final String FIND_JS = "function find(q){"
            + "if(window.CSS&&CSS.highlights)CSS.highlights.delete('ferry-search');"
            + "var walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),nodes=[],chunks=[],off=0,t,last;"
            + "while((t=walker.nextNode())){var p=t.parentElement,v=t.nodeValue;"
            + "if(!p||!v||p.closest('script,style,noscript,template')||getComputedStyle(p).visibility==='hidden'||!p.getClientRects().length)continue;"
            + "var block=p;while(block.parentElement&&getComputedStyle(block).display==='inline')block=block.parentElement;"
            + "if(last&&last!==block&&!/\\s$/.test(chunks[chunks.length-1])&&!/^\\s/.test(v)){chunks.push(' ');off++}"
            + "last=block;nodes.push([t,off]);chunks.push(v);off+=v.length;}"
            + "var expr='';for(var i=0;i<q.length;i++){var c=q[i];"
            + "expr+=c===' '?'\\\\s+':('\\\\.^$*+?()[]{}|'.indexOf(c)>=0?'\\\\'+c:c)}"
            + "var m=new RegExp(expr,'iu').exec(chunks.join(''));if(!m)return null;"
            + "var start=m.index,end=start+m[0].length-1,a,b;"
            + "for(var i=nodes.length-1;i>=0;i--){var n=nodes[i];"
            + "if(!b&&n[1]<=end)b=n;if(n[1]<=start){a=n;break}}if(!a||!b)return null;"
            + "var r=document.createRange();r.setStart(a[0],start-a[1]);r.setEnd(b[0],end-b[1]+1);"
            + "if(window.CSS&&CSS.highlights&&window.Highlight)CSS.highlights.set('ferry-search',new Highlight(r));"
            + "return r.getClientRects()[0]||null}";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        prefs = getSharedPreferences("ferry_reader", MODE_PRIVATE);
        server = Store.get(this).server(getIntent().getStringExtra("id"));
        path = getIntent().getStringExtra("path");
        name = getIntent().getStringExtra("name") == null ? "EPUB" : getIntent().getStringExtra("name");
        reading = new PlaybackHistory(this, PlaybackHistory.READ);
        long size = getIntent().getLongExtra("size", 0);
        if (server == null || path == null) {
            Ui.toast(this, "파일을 찾을 수 없어요");
            finish();
            return;
        }
        fmt = ReaderFormat.forEpub(this);
        paged = prefs.getBoolean("epub_paged", false);
        theme = Math.max(0, Math.min(Ui.READER_THEMES.length - 1,
                prefs.getInt("epub_theme", prefs.getBoolean("epub_dark", false) ? 2 : 0)));
        leftNext = prefs.getBoolean("epub_left_next", false);
        build();
        if (size > LIMIT) {
            status.setText("파일이 너무 커서 열 수 없어요 (200MB 이하만 지원)");
            return;
        }
        loadBar.begin(size);
        App.io(() -> {
            File z = null, out = null;
            boolean transferred = false;
            try {
                z = Fetch.toCache(this, server, path, LIMIT, ".epub", () -> closed, loadBar::update);
                if (closed) return;
                out = CacheFiles.directory(new File(getCacheDir(), "epub-" + System.nanoTime()));
                Epub opened = Epub.open(z, out);
                String noteIdentity = ReaderNotes.key("epub", server.id, path, ReaderNotes.fingerprint(z, () -> closed));
                long[] weights = new long[opened.spine.size()];
                long totalBytes = 0;
                for (int i = 0; i < weights.length; i++) {
                    weights[i] = Math.max(1, opened.spine.get(i).length());
                    totalBytes += weights[i];
                }
                long total = totalBytes;
                File openedZip = z, openedDir = out;
                App.ui(() -> {
                    if (closed) {
                        removeCache(openedZip, openedDir);
                        return;
                    }
                    zip = openedZip;
                    dir = openedDir;
                    chapterBytes = weights;
                    bookBytes = total;
                    book = opened;
                    notesKey = noteIdentity;
                    loadBar.end();
                    status.setVisibility(View.GONE);
                    show(Location.decode(prefs.getString(key(), "0:0"), book.spine.size()), null, null, false);
                });
                transferred = true;
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                App.ui(() -> {
                    if (!closed) {
                        loadBar.end();
                        status.setVisibility(View.VISIBLE);
                        status.setText("EPUB을 열 수 없어요\n" + e.getMessage());
                    }
                });
            } finally {
                if (!transferred) {
                    if (z != null) CacheFiles.remove(z);
                    if (out != null) CacheFiles.remove(out);
                }
            }
        });
    }

    private String key() {
        return "epub:" + server.id + ":" + path;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.BLACK);
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "뒤로", v -> finish()));
        title = Ui.text(this, name, 15, Color.WHITE, true);
        title.setMaxLines(2);
        title.setAccessibilityHeading(true);
        bar.addView(title, Ui.weight(1));
        bar.addView(Ui.iconButton(this, R.drawable.ic_menu, Color.WHITE, "목차", v -> toc()));
        directionButton = Ui.barButton(this, "", "화면을 누르면 넘어가는 방향 전환", v -> {
            leftNext = !leftNext;
            prefs.edit().putBoolean("epub_left_next", leftNext).apply();
            updateDirection();
        });
        updateDirection();
        bar.addView(directionButton);
        modeButton = Ui.barButton(this, paged ? "한 장" : "연속", "보기 방식 전환", v -> toggleMode());
        bar.addView(modeButton);
        bar.addView(Ui.barButton(this, "◐", "배경 바꾸기", v -> {
            theme = (theme + 1) % Ui.READER_THEMES.length;
            prefs.edit().putInt("epub_theme", theme).apply();
            applyTheme();
        }));
        bar.addView(Ui.barButton(this, "서식", "글자 크기, 간격, 여백 설정", v -> fmt.show(this, this::applyFormat)));
        topBar = AdaptiveLayout.readerBar(bar);
        root.addView(topBar);

        FrameLayout body = new FrameLayout(this);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(false);
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setBlockNetworkLoads(true);
        s.setTextZoom(fmt.get(ReaderFormat.SIZE));
        s.setDisplayZoomControls(false);
        applyZoomMode();
        web.setWebViewClient(new WebViewClient() {
            private boolean allowed(Uri u) {
                return "file".equals(u.getScheme()) && u.getPath() != null && book != null && book.contains(new File(u.getPath()));
            }

            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!allowed(u)) return true;
                if (!r.isForMainFrame()) return false;
                int index = book.chapterOf(new File(u.getPath()));
                if (index >= 0) {
                    if (index != chapter) show(new Location(index, 0, null), null, u.getFragment(), true);
                    else if (ready) place(new Location(index, 0, null), null, u.getFragment());
                }
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                String p = r.getUrl().getPath();
                if (p != null && p.toLowerCase(java.util.Locale.ROOT).endsWith(".js")) {
                    return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                }
                if (allowed(r.getUrl())) {
                    File resource = new File(p);
                    String lower = p.toLowerCase(java.util.Locale.ROOT);
                    if (book.chapterOf(resource) >= 0 || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".xhtml")) {
                        try { return chapterResponse(resource); }
                        catch (IOException error) {
                            android.util.Log.w("Ferry", "Could not serve protected EPUB chapter", error);
                            return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                        }
                    }
                    return null;
                }
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
            }

            @Override public void onPageFinished(WebView v, String url) {
                if (closed || pageFinished || !url.equals(chapterUrl) || !url.equals(v.getUrl())) return;
                pageFinished = true;
                requestReflow(pending);
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError error) {
                if (closed || !r.isForMainFrame() || !r.getUrl().toString().equals(chapterUrl)) return;
                App.cancelUi(reflow);
                App.cancelUi(track);
                chapterUrl = null;
                ready = pageFinished = reflowing = false;
                status.setText("이 장을 열 수 없어요");
                status.setVisibility(View.VISIBLE);
            }
        });
        web.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            if (ready && !reflowing) scheduleTrack(160);
        });
        taps = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(android.view.MotionEvent e) {
                int type = web.getHitTestResult().getType();
                if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) return false;
                onTap(e.getX());
                return false;
            }
        });
        web.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l == or - ol && b - t == ob - ot) return;
            if (!fullscreen && b - t > 0) nonFullH = b - t;
            else if (r - l != or - ol && fullscreen) nonFullH = 0;
            if (pageFinished && r > l && b > t) requestReflow(reflowLocation != null ? reflowLocation
                    : ready && current != null && current.chapter == chapter ? current : pending);
        });
        final int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        body.addView(web, new FrameLayout.LayoutParams(-1, -1));
        ReaderBrightness brightness = new ReaderBrightness(this, body);
        web.setOnTouchListener(brightness.wrap(new View.OnTouchListener() {
            private float downX, downY;
            private boolean dragging, multiTouch;

            @Override public boolean onTouch(View v, MotionEvent e) {
                if (!paged) {
                    taps.onTouchEvent(e);
                    return false;
                }
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getX();
                        downY = e.getY();
                        dragging = multiTouch = false;
                        break;
                    case MotionEvent.ACTION_POINTER_DOWN:
                        multiTouch = true;
                        cancelDrag(v, e);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                    case MotionEvent.ACTION_UP:
                        float dx = e.getX() - downX;
                        float dy = e.getY() - downY;
                        int direction = multiTouch ? 0 : swipeDirection(dx, dy, Ui.dp(48));
                        if (Math.max(Math.abs(dx), Math.abs(dy)) > slop || direction != 0) cancelDrag(v, e);
                        if (dragging) {
                            if (e.getActionMasked() == MotionEvent.ACTION_UP && direction != 0) turn(direction);
                            return true;
                        }
                        break;
                    default:
                        if (dragging) return true;
                        break;
                }
                taps.onTouchEvent(e);
                return false;
            }

            // End native WebView dragging before handling a page turn ourselves.
            private void cancelDrag(View v, MotionEvent event) {
                if (dragging) return;
                dragging = true;
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                taps.onTouchEvent(cancel);
                v.onTouchEvent(cancel);
                cancel.recycle();
            }
        }));
        status = Ui.text(this, "", 14, Color.GRAY, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        body.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        loadBar = new LoadBar(this, Ui.READER_THEMES[theme][1]);
        body.addView(loadBar, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        nav = new LinearLayout(this);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setBackgroundColor(Color.BLACK);
        pageInfo = Ui.text(this, "", 13, Color.WHITE, true);
        pageInfo.setGravity(Gravity.CENTER);
        pageInfo.setMinHeight(Ui.dp(40));
        nav.addView(pageInfo, new LinearLayout.LayoutParams(0, -2, 1));
        nav.addView(Ui.barButton(this, "도구", "읽기 도구", v -> ReaderTools.show(this, ready,
                this::turn, this::bookmarks, this::search, this::goTo, () -> setFullscreen(true))));
        nav.addView(Ui.barButton(this, "메모", "문서 메모 (로컬)", v -> notes()));
        root.addView(nav);
        setContentView(root);
        applyTheme();
    }

    static WebResourceResponse chapterResponse(File file) throws IOException {
        BufferedInputStream input = new BufferedInputStream(new FileInputStream(file));
        try {
            input.mark(2);
            int first = input.read(), second = input.read();
            input.reset();
            String encoding = first == 0xff && second == 0xfe ? "UTF-16LE"
                    : first == 0xfe && second == 0xff ? "UTF-16BE" : "UTF-8";
            String mime = file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".xhtml")
                    ? "application/xhtml+xml" : "text/html";
            return new WebResourceResponse(mime, encoding, 200, "OK",
                    java.util.Collections.singletonMap("Content-Security-Policy", CHAPTER_CSP), input);
        } catch (IOException | RuntimeException error) {
            input.close();
            throw error;
        }
    }

    private void updateDirection() {
        directionButton.setText(leftNext ? "좌=다음" : "우=다음");
    }

    private static int swipeDirection(float dx, float dy, int minimum) {
        if (Math.abs(dx) < minimum || Math.abs(dx) <= Math.abs(dy) * 1.5f) return 0;
        return dx < 0 ? 1 : -1;
    }

    private void setFullscreen(boolean on) {
        withAnchor(() -> {
            fullscreen = on;
            topBar.setVisibility(on ? View.GONE : View.VISIBLE);
            nav.setVisibility(on ? View.GONE : View.VISIBLE);
            Immersive.set(this, on);
        });
    }

    private void onTap(float x) {
        float width = web.getWidth();
        if (width <= 0 || book == null) return;
        if (x >= width / 3f && x <= width * 2f / 3f) {
            setFullscreen(!fullscreen);
        } else turn((x < width / 2f) == leftNext ? 1 : -1);
    }

    // Moves one column; at either end of the chapter continues into the neighboring chapter.
    private void turn(int dir) {
        if (!ready || reflowing) return;
        if (!paged) {
            if (!(dir > 0 ? web.pageDown(false) : web.pageUp(false))) move(dir, dir < 0);
            else scheduleTrack(100);
            return;
        }
        int load = loadId, operation = ++motion;
        evaluate("(function(d){if(!window.__go)return null;"
                + "var k=window.__pg,n=window.__pages(),x=k+d;"
                + "if(x<0||x>=n)return false;window.__go(x);return true})(" + dir + ")", r -> {
            if (!valid(load, operation)) return;
            if ("true".equals(r)) trackAnchor();
            else if ("false".equals(r)) move(dir, dir < 0);
        });
    }

    private void applyZoomMode() {
        WebSettings s = web.getSettings();
        s.setSupportZoom(!paged);
        s.setBuiltInZoomControls(!paged);
        s.setDisplayZoomControls(false);
    }

    // The WebView's real size in CSS pixels; vw/vh units proved unreliable inside WebView, so page boxes use these.
    private float cssW() {
        float d = getResources().getDisplayMetrics().density;
        return Math.max(100, (float) Math.floor(web.getWidth() / d));
    }

    // Page height ignores the toolbars, so showing or hiding them never changes how the text is split into pages.
    private int pageHeightPx() {
        int h = web.getHeight();
        return fullscreen && nonFullH > 0 && nonFullH < h ? nonFullH : h;
    }

    private float cssH() {
        float d = getResources().getDisplayMetrics().density;
        return Math.max(100, (float) Math.floor(pageHeightPx() / d));
    }

    private int pageShift() {
        float d = getResources().getDisplayMetrics().density;
        return Math.round((web.getHeight() - pageHeightPx()) / 2f / d);
    }

    // Runs change while remembering which line is on top, then scrolls back to that line.
    private void withAnchor(Runnable change) {
        if (!ready || reflowing) {
            change.run();
            if (pageFinished) requestReflow(reflowLocation != null ? reflowLocation : current != null ? current : pending);
            return;
        }
        readLocation(location -> {
            change.run();
            requestReflow(location != null ? location : current);
        });
    }

    private void toggleMode() {
        if (!ready) return;
        withAnchor(() -> {
            paged = !paged;
            prefs.edit().putBoolean("epub_paged", paged).apply();
            modeButton.setText(paged ? "한 장" : "연속");
            applyZoomMode();
        });
    }

    private void applyFormat() {
        withAnchor(() -> web.getSettings().setTextZoom(fmt.get(ReaderFormat.SIZE)));
    }

    private void applyTheme() {
        int bg = Ui.READER_THEMES[theme][0];
        web.setBackgroundColor(bg);
        loadBar.tint(Ui.READER_THEMES[theme][1]);
        if (ready) withAnchor(() -> {});
    }

    // Colors, spacing and (in one-page mode) columns; images keep their own colors so they never look inverted.
    private String themeJs() {
        int bg = Ui.READER_THEMES[theme][0] & 0xFFFFFF, fg = Ui.READER_THEMES[theme][1] & 0xFFFFFF;
        int top = fmt.get(ReaderFormat.TOP), bottom = top;
        int line = fmt.get(ReaderFormat.LINE), para = fmt.get(ReaderFormat.PARA);
        final int side = fmt.get(ReaderFormat.SIDE);
        StringBuilder css = new StringBuilder();
        css.append(String.format("html,body{background:#%06X!important;color:#%06X!important;margin:0!important}", bg, fg));
        css.append("body *:not(img):not(svg):not(image){background-color:transparent!important;color:inherit!important}");
        if (line > 0) css.append("body,body *:not(img):not(svg){line-height:").append(line / 100f).append("!important}");
        if (para > 0) css.append("p{margin-top:0!important;margin-bottom:").append(para / 100f).append("em!important}");
        css.append("body{box-sizing:border-box!important;padding:").append(top).append("px ").append(side).append("px ")
                .append(bottom).append("px ").append(side).append("px!important}");
        css.append("img,svg,video{max-width:100%!important;height:auto!important;object-fit:contain}");
        css.append("::highlight(ferry-search){background:#ffda64;color:#000}");
        if (paged) {
            css.append("html{overflow:hidden!important;height:" + (int) cssH() + "px!important}");
            css.append("body{width:" + (int) cssW() + "px!important;height:" + (int) cssH() + "px!important;overflow:visible!important;column-width:calc(" + (int) cssW() + "px - ")
                    .append(side * 2).append("px)!important;column-gap:").append(side * 2).append("px!important;column-fill:auto!important}");
            css.append("img,svg,video{max-height:calc(" + (int) cssH() + "px - ").append(top + bottom).append("px)!important;break-inside:avoid}");
        }
        return "var s=document.getElementById('ferry-theme');if(!s){s=document.createElement('style');"
                + "s.id='ferry-theme';(document.head||document.documentElement).appendChild(s)}s.textContent='" + css + "';"
                + "var W=" + (int) cssW() + ";window.__sy=" + (paged ? pageShift() : 0) + ";"
                + "window.__top=" + (paged ? top : 0) + ";window.__pages=function(){return Math.max(1,Math.ceil(document.body.scrollWidth/W))};"
                + "window.__go=function(k){var b=document.body,n=window.__pages();k=Math.max(0,Math.min(n-1,k));"
                + "window.__pg=k;b.style.setProperty('transform','translate('+(-k*W)+'px,'+(window.__sy||0)+'px)','important');return n};"
                + (paged ? "scrollTo(0,0);window.__go(window.__pg||0);"
                        : "document.body.style.removeProperty('transform');window.__pg=0;");
    }

    private boolean valid(int load, int operation) {
        return !closed && chapterUrl != null && load == loadId && operation == motion;
    }

    private void evaluate(String expression, ValueCallback<String> result) {
        web.evaluateJavascript("(function(){if(location.search!=='?ferry=" + loadId
                + "')return null;return " + expression + "})()", result);
    }

    private void requestReflow(Location location) {
        if (location == null || !pageFinished || closed) return;
        reflowing = true;
        reflowLocation = location;
        motion++;
        App.cancelUi(track);
        App.cancelUi(reflow);
        App.uiDelayed(reflow, 64);
    }

    private void finishReflow() {
        if (closed || !pageFinished || web.getWidth() == 0 || web.getHeight() == 0 || reflowLocation == null) return;
        int load = loadId, operation = motion;
        Location target = reflowLocation;
        String query = targetSearch, fragment = targetFragment;
        String layout = layoutSignature();
        evaluate("(function(){if(!document.body)return false;" + themeJs()
                + positionJs(target, query, fragment) + "return true})()", result -> {
            if (!valid(load, operation)) return;
            reflowing = false;
            reflowLocation = null;
            targetSearch = targetFragment = null;
            if (!"true".equals(result)) {
                if (!ready) {
                    status.setText("이 장을 표시할 수 없어요");
                    status.setVisibility(View.VISIBLE);
                }
                return;
            }
            renderedLayout = layout;
            if (query != null) {
                evaluate("window.__ferryFound===true", found -> {
                    if (valid(load, operation) && "false".equals(found)) Ui.toast(this, "이 장에서 검색어를 표시할 수 없어요");
                });
            }
            boolean newChapter = !ready;
            if (newChapter) {
                ready = true;
                current = target;
                if (!recorded) {
                    reading.startReading(server.id, path, progress(current), "epub");
                    recorded = true;
                }
                web.clearHistory();
            }
            trackAnchor();
        });
    }

    private String positionJs(Location location, String query, String fragment) {
        StringBuilder js = new StringBuilder("var rect=null;");
        if (query != null) {
            js.append(FIND_JS).append("rect=find(").append(JSONObject.quote(query))
                    .append(");window.__ferryFound=rect!==null;");
        } else if (fragment != null) {
            js.append("var e=document.getElementById(").append(JSONObject.quote(fragment))
                    .append(");if(e)rect=e.getBoundingClientRect();");
        } else if (location.anchor != null) {
            String[] a = location.anchor.split(":");
            js.append("var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),i=0,t;")
                    .append("while((t=w.nextNode())){if(i++!==" + a[0] + ")continue;")
                    .append("var L=t.nodeValue.length;if(L){var o=Math.min(" + a[1] + ",L-1),r=document.createRange();")
                    .append("r.setStart(t,o);r.setEnd(t,o+1);rect=r.getBoundingClientRect();")
                    .append("if(!rect.width&&!rect.height)rect=null}break;}");
        }
        if (paged) {
            js.append("var w=").append((int) cssW()).append(",n=window.__pages(),f=").append(location.fraction)
                    .append(";window.__go(rect?Math.floor((rect.left+window.__pg*w+2)/w):Math.round(f*(n-1)));");
        } else {
            js.append("var e=document.scrollingElement;")
                    .append("if(rect)scrollBy(0,rect.top-2);")
                    .append("else scrollTo(0,Math.max(0,e.scrollHeight-innerHeight)*").append(location.fraction).append(");");
        }
        return js.toString();
    }

    private void scheduleTrack(long delay) {
        App.cancelUi(track);
        App.uiDelayed(track, delay);
    }

    private void readLocation(Consumer<Location> callback) {
        if (!ready || closed || reflowing) return;
        int load = loadId, operation = motion, ch = chapter;
        boolean columns = paged;
        evaluate("(function(){var k=0,n=0,f=0;"
                + (columns ? "n=window.__pages();k=Math.min(window.__pg,n-1)+1;f=n>1?(k-1)/(n-1):1;"
                : "var e=document.scrollingElement,h=e.scrollHeight-innerHeight;f=h>0?scrollY/h:1;")
                + "return [f," + ANCHOR_JS + "((window.__sy||0)+(window.__top||0)+2),k,n]})()", r -> {
            if (!valid(load, operation) || reflowing) return;
            Location location = null;
            try {
                if (r != null) {
                    JSONArray v = new JSONArray(r);
                    location = new Location(ch, (float) v.getDouble(0), v.optString(1), v.getInt(2), v.getInt(3));
                }
            } catch (JSONException ignored) {
                // Keep the most recent valid position.
            }
            if (location != null) {
                current = location;
                updatePageInfo();
                if (paused) save();
            }
            callback.accept(location);
        });
    }

    private void trackAnchor() {
        readLocation(location -> {});
    }

    private int progress(Location location) {
        return Math.round(100f * (location.chapter + location.fraction) / book.spine.size());
    }

    private void updatePageInfo() {
        if (!ready || current == null) return;
        String position = progress(current) + "%";
        if (paged && current.pages > 0) {
            long[] starts = estimatedPages();
            position += "  ·  약 " + estimatedPage(current, starts) + "/" + starts[starts.length - 1] + "쪽";
        }
        pageInfo.setText(position);
    }

    private String layoutSignature() {
        return (int) cssW() + "x" + (int) cssH() + ":" + fmt.get(ReaderFormat.SIZE)
                + ":" + fmt.get(ReaderFormat.LINE) + ":" + fmt.get(ReaderFormat.PARA)
                + ":" + fmt.get(ReaderFormat.TOP) + ":" + fmt.get(ReaderFormat.SIDE)
                + ":" + bookBytes + ":" + chapterBytes.length;
    }

    private long[] estimatedPages() {
        String layout = renderedLayout;
        if (layout.equals(estimateLayout) && estimatedPageStarts != null) return estimatedPageStarts;
        String pref = key() + ":estimate";
        String saved = prefs.getString(pref, "");
        double rate = 0;
        if (saved.startsWith(layout + "=")) {
            try {
                rate = Double.parseDouble(saved.substring(layout.length() + 1));
            } catch (NumberFormatException ignored) {
                // Recalibrate when the saved estimate cannot be read.
            }
        }
        if (!Double.isFinite(rate) || rate <= 0) {
            // A short cover or title page should not set an outsized rate for the entire book.
            rate = current.pages / (double) Math.max(1024, chapterBytes[chapter]);
            prefs.edit().putString(pref, layout + "=" + rate).apply();
        }
        long[] starts = new long[chapterBytes.length + 1];
        for (int i = 0; i < chapterBytes.length; i++) {
            starts[i + 1] = starts[i] + Math.max(1, Math.round(chapterBytes[i] * rate));
        }
        estimateLayout = layout;
        return estimatedPageStarts = starts;
    }

    private long estimatedPage(Location location, long[] starts) {
        int ch = location.chapter;
        long span = starts[ch + 1] - starts[ch];
        long offset = location.pages == 1 && ch + 1 < chapterBytes.length ? 0
                : Math.round((span - 1d) * location.fraction);
        return starts[ch] + offset + 1;
    }

    private void save() {
        if (!recorded || current == null) return;
        reading.checkpoint(server.id, path, progress(current));
        prefs.edit().putString(key(), current.encode()).apply();
    }

    private void show(int index, float fraction) {
        show(new Location(index, fraction, null), null, null, true);
    }

    private void show(Location destination, String query, String fragment, boolean remember) {
        if (closed || book == null) return;
        if (remember && ready && current != null) {
            if (back.size() == 100) back.removeLast();
            back.push(current);
        }
        if (ready && chapter == destination.chapter) {
            place(destination, query, fragment);
            return;
        }
        App.cancelUi(track);
        App.cancelUi(reflow);
        ready = pageFinished = reflowing = false;
        reflowLocation = null;
        chapter = destination.chapter;
        pending = destination;
        targetSearch = query;
        targetFragment = fragment;
        chapterUrl = Uri.fromFile(book.spine.get(chapter)).buildUpon().appendQueryParameter("ferry", Integer.toString(++loadId)).build().toString();
        web.stopLoading();
        status.setVisibility(View.GONE);
        pageInfo.setText("");
        web.loadUrl(chapterUrl);
        String book_ = book.title.isEmpty() ? name : book.title;
        title.setText(book_ + "  ·  " + (chapter + 1) + "/" + book.spine.size());
    }

    private void place(Location location, String query, String fragment) {
        targetSearch = query;
        targetFragment = fragment;
        requestReflow(location);
    }

    private void move(int delta, boolean toEnd) {
        if (!ready) return;
        int next = chapter + delta;
        if (next < 0 || next >= book.spine.size()) {
            Ui.toast(this, delta < 0 ? "첫 장이에요" : "마지막 장이에요");
            return;
        }
        show(next, toEnd ? 1f : 0);
    }

    private void toc() {
        if (book == null) return;
        Ui.Sheet s = new Ui.Sheet(this, "목차", book.title);
        for (Epub.Toc t : book.toc) {
            s.item(R.drawable.ic_file, t.title, false,
                    () -> show(new Location(t.chapter, 0, null), null, t.fragment, true));
        }
        s.show();
    }

    private void goTo() {
        readLocation(location -> {
            Location here = location != null ? location : current;
            if (here == null) return;
            List<String> options = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            options.add("책 진행률 (%)");
            actions.add(() ->
                    ReaderTools.number(this, "책 진행률 (%)", progress(here), 0, 100, n -> {
                        double position = n * (double) book.spine.size() / 100;
                        int target = Math.min(book.spine.size() - 1, (int) position);
                        show(target, (float) (position - target));
                    }));
            options.add("장 번호");
            actions.add(() -> ReaderTools.number(this, "장 번호", here.chapter + 1, 1, book.spine.size(),
                    n -> show(n - 1, 0)));
            if (paged && here.pages > 0) {
                long[] starts = estimatedPages();
                long total = starts[starts.length - 1];
                if (total <= Integer.MAX_VALUE) {
                    options.add("책 전체 페이지 (약)");
                    actions.add(() -> ReaderTools.number(this, "책 전체 페이지 (약)", (int) estimatedPage(here, starts),
                            1, (int) total, n -> {
                                long offset = n - 1L;
                                int target = Arrays.binarySearch(starts, offset);
                                if (target < 0) target = -target - 2;
                                long span = starts[target + 1] - starts[target];
                                show(target, span > 1 ? (float) ((offset - starts[target]) / (span - 1d)) : 0);
                            }));
                }
                options.add("이 장의 페이지");
                actions.add(() -> ReaderTools.number(this, "이 장의 페이지", here.page, 1, here.pages,
                        n -> show(here.chapter, here.pages > 1 ? (n - 1f) / (here.pages - 1) : 0)));
            }
            new android.app.AlertDialog.Builder(this).setTitle("위치로 이동")
                    .setItems(options.toArray(new String[0]), (d, i) -> actions.get(i).run())
                    .setNegativeButton("닫기", null).show();
        });
    }

    private void bookmarks() {
        readLocation(location -> {
            Location here = location != null ? location : current;
            if (here == null) return;
            String label = (here.chapter + 1) + "장 · " + progress(here) + "%";
            if (paged && here.pages > 0) label += " · " + here.page + "/" + here.pages + "쪽";
            ReaderTools.bookmarks(this, prefs, ReaderTools.bookmarkKey("epub", server.id, path), here.encode(),
                    label, saved -> show(Location.decode(saved, book.spine.size()), null, null, true));
        });
    }

    private void notes() {
        if (!ready || notesKey == null) { Ui.toast(this, "EPUB을 먼저 열어 주세요"); return; }
        readLocation(location -> {
            Location here = location != null ? location : current;
            if (here == null) { Ui.toast(this, "현재 메모 위치를 읽을 수 없어요"); return; }
            ReaderNotes.show(this, notesKey, here.encode(), (here.chapter + 1) + "장 · " + progress(here) + "%",
                    value -> show(Location.decode(value, book.spine.size()), null, null, true));
        });
    }

    private void search() {
        Ui.prompt(this, "책 전체 본문 검색", lastSearch, "검색", value -> {
            lastSearch = value;
            int request = ++searchRequest;
            Epub searching = book;
            String query = value.replaceAll("\\s+", " ");
            Ui.toast(this, "책에서 검색하는 중이에요");
            App.io(() -> {
                Pattern pattern = Pattern.compile(query, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
                List<String> labels = new ArrayList<>();
                List<Integer> indices = new ArrayList<>();
                boolean more = false, incomplete = false;
                for (int i = 0; i < searching.spine.size() && !closed && request == searchRequest; i++) {
                    try {
                        String text = ReaderTools.epubText(searching.spine.get(i));
                        Matcher matcher = pattern.matcher(text);
                        if (!matcher.find()) continue;
                        if (indices.size() >= ReaderTools.MAX_RESULTS) {
                            more = true;
                            break;
                        }
                        labels.add((i + 1) + "장 · " + ReaderTools.excerpt(text, matcher.start(), matcher.end()));
                        indices.add(i);
                    } catch (IOException | RuntimeException ignored) {
                        incomplete = true;
                    }
                }
                boolean truncated = more, skipped = incomplete;
                App.ui(() -> {
                    if (closed || isFinishing() || paused || request != searchRequest) return;
                    if (skipped) Ui.toast(this, "일부 장은 검색하지 못했어요");
                    ReaderTools.results(this, query, labels, truncated, i ->
                            show(new Location(indices.get(i), 0, null), query, null, true), this::search);
                });
            });
        });
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int direction = ReaderKeys.direction(this, event);
        if (direction != 0 && ready) {
            turn(direction);
            return true;
        }
        return (ready && ReaderKeys.volumeIsPageKey(this, event)) || super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (fullscreen) setFullscreen(false);
        else if (!back.isEmpty()) show(back.pop(), null, null, false);
        else super.onBackPressed();
    }

    @Override protected void onResume() {
        super.onResume();
        paused = false;
    }

    @Override protected void onPause() {
        paused = true;
        save();
        trackAnchor();
        super.onPause();
    }

    @Override protected void onDestroy() {
        closed = true;
        App.cancelUi(track);
        App.cancelUi(reflow);
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        removeCache(zip, dir);
        super.onDestroy();
    }

    private static void removeCache(File zip, File dir) {
        if (zip == null && dir == null) return;
        App.io(() -> {
            if (zip != null) CacheFiles.remove(zip);
            if (dir != null) CacheFiles.remove(dir);
        });
    }
}
