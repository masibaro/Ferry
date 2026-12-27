package com.ferry.sftp;

import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import com.ferry.sftp.net.Subs;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** In-app player: picture-in-picture, external subtitles with sync/style controls. */
public class PlayerActivity extends Activity {
    private static final String ACTION_TOGGLE = "com.ferry.sftp.PIP_TOGGLE";
    private static final int[] COLORS = {0xFFFFFFFF, 0xFFFFE066, 0xFF7DE3FF, 0xFF8CF59B, 0xFFFF9FD0};
    private static final String[] COLOR_NAMES = {"흰색", "노란색", "하늘색", "초록색", "분홍색"};

    private Store store;
    private PlaybackHistory playback;
    private String playbackServer, playbackPath;
    private int resumePosition;
    private boolean recorded, restoringPosition, completed;
    private FrameLayout root;
    private VideoView video;
    private TextView subView;
    private LinearLayout topBar;
    private MediaController controller;
    private ProgressBar spin;

    private String[] subNames = new String[0];
    private String[] subUrls = new String[0];
    private int subIndex = -1;
    private int subRequest;
    private List<Subs.Cue> cues;
    private long syncMs;
    private int subSize, subBottom, subColor, subBg;
    private boolean prepared;
    private int videoW, videoH;
    private ViewMode viewMode;
    private TextView viewButton;
    private MediaGestures gestures;
    private String shown = "";

    enum ViewMode {
        ORIGINAL("원본"), FIT_HEIGHT("세로맞춤"), FIT_WIDTH("가로맞춤"), FILL("채우기");

        final String label;

        ViewMode(String label) { this.label = label; }

        ViewMode next() {
            return values()[(ordinal() + 1) % values().length];
        }

        Point size(int width, int height, int videoWidth, int videoHeight) {
            double horizontal = (double) width / videoWidth;
            double vertical = (double) height / videoHeight;
            double scale;
            switch (this) {
                case FIT_HEIGHT: scale = vertical; break;
                case FIT_WIDTH: scale = horizontal; break;
                case FILL: scale = Math.max(horizontal, vertical); break;
                default: scale = Math.min(horizontal, vertical); break;
            }
            return new Point(Math.max(1, (int) Math.round(videoWidth * scale)),
                    Math.max(1, (int) Math.round(videoHeight * scale)));
        }
    }

    private final Runnable subTick = new Runnable() {
        @Override
        public void run() {
            updateSubtitle();
            App.uiDelayed(this, 100);
        }
    };
    private final Runnable hideBar = () -> topBar.setVisibility(View.GONE);
    private final Runnable playbackTick = new Runnable() {
        @Override public void run() {
            savePlaybackPosition();
            App.uiDelayed(this, 5000);
        }
    };

    private final BroadcastReceiver pipReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (video.isPlaying()) video.pause();
            else video.start();
            updatePip();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.init(this);
        store = Store.get(this);
        int savedViewMode = store.pref("player_view_mode", 0);
        viewMode = ViewMode.values()[savedViewMode >= 0 && savedViewMode < ViewMode.values().length ? savedViewMode : 0];
        playbackServer = getIntent().getStringExtra(InAppStream.SERVER);
        playbackPath = getIntent().getStringExtra(InAppStream.PATH);
        if (playbackServer != null && playbackPath != null) {
            playback = new PlaybackHistory(this);
            resumePosition = playback.position(playbackServer, playbackPath);
        }
        String url = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");
        String[] n = getIntent().getStringArrayExtra("subNames");
        String[] u = getIntent().getStringArrayExtra("subUrls");
        if (n != null && u != null && n.length == u.length) {
            subNames = n;
            subUrls = u;
        }
        subSize = store.pref("sub_size", 20);
        subBottom = store.pref("sub_bottom", 7);
        subColor = store.pref("sub_color", COLORS[0]);
        subBg = store.pref("sub_bg", 0);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new VideoView(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec), height = MeasureSpec.getSize(heightSpec);
                if (videoW <= 0 || videoH <= 0 || width <= 0 || height <= 0) {
                    super.onMeasure(widthSpec, heightSpec);
                    return;
                }
                Point size = (isPip() ? ViewMode.ORIGINAL : viewMode).size(width, height, videoW, videoH);
                setMeasuredDimension(size.x, size.y);
            }
        };
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        View gestureArea = new View(this);
        gestureArea.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        MediaGestures.Paging paging = new MediaGestures.Paging() {
            @Override public boolean hasPage(int direction) {
                return getIntent().getBooleanExtra(direction < 0 ? "galleryPrevious" : "galleryNext", false);
            }

            @Override public void drag(float offset) {}

            @Override public void release(int direction) {
                if (direction == 0) return;
                savePlaybackPosition();
                setResult(RESULT_OK, new Intent().putExtra("galleryDirection", direction));
                finish();
            }
        };
        gestures = new MediaGestures(gestureArea, video, paging, () -> {
            if (!prepared) return;
            if (controller.isShowing()) controller.hide();
            else controller.show();
        });
        gestureArea.setOnTouchListener(gestures);
        root.addView(gestureArea, new FrameLayout.LayoutParams(-1, -1));

        subView = new TextView(this);
        subView.setGravity(Gravity.CENTER);
        subView.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        subView.setVisibility(View.GONE);
        root.addView(subView, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> applySubStyle());

        spin = new ProgressBar(this);
        root.addView(spin, new FrameLayout.LayoutParams(Ui.dp(36), Ui.dp(36), Gravity.CENTER));

        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(18));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xAA000000, 0}));
        topBar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "뒤로", v -> finish()));
        TextView t = Ui.ellipsized(Ui.text(this, title == null ? "" : title, 15, Color.WHITE, true),
                android.text.TextUtils.TruncateAt.MIDDLE);
        t.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        topBar.addView(t, Ui.weight(1));
        if (subUrls.length > 0) topBar.addView(Ui.iconButton(this, R.drawable.ic_cc, Color.WHITE, "자막 설정", v -> showSettings()));
        if (supportsPip()) topBar.addView(Ui.iconButton(this, R.drawable.ic_pip, Color.WHITE, "작은 화면에서 재생", v -> enterPip()));
        viewButton = Ui.button(this, "View", false, v -> {
            viewMode = viewMode.next();
            store.setPref("player_view_mode", viewMode.ordinal());
            updateViewButton();
            gestures.reset();
            video.requestLayout();
            showBar();
        });
        viewButton.setTextColor(Color.WHITE);
        viewButton.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        Ui.press(viewButton, 0x66000000, 14, 0x66FFFFFF);
        updateViewButton();
        topBar.addView(viewButton, Ui.lp(-2, -2));
        root.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        setContentView(root);

        controller = new MediaController(this);
        controller.setAnchorView(video);
        video.setMediaController(controller);
        video.setOnPreparedListener(mp -> {
            prepared = true;
            int duration = video.getDuration();
            if (duration > 0 && resumePosition >= duration) resumePosition = 0;
            if (playback != null && !recorded) {
                playback.start(playbackServer, playbackPath, resumePosition);
                recorded = true;
            }
            restoringPosition = resumePosition > 0;
            if (restoringPosition) {
                mp.setOnSeekCompleteListener(player -> restoringPosition = false);
                video.seekTo(resumePosition);
            }
            videoW = mp.getVideoWidth();
            videoH = mp.getVideoHeight();
            video.requestLayout();
            spin.setVisibility(View.GONE);
            video.start();
            updatePip();
            showBar();
        });
        video.setOnCompletionListener(mp -> {
            restoringPosition = false;
            completed = true;
            resumePosition = 0;
            if (recorded) playback.checkpoint(playbackServer, playbackPath, 0);
        });
        video.setOnErrorListener((mp, what, extra) -> {
            prepared = false;
            spin.setVisibility(View.GONE);
            Ui.toast(this, "이 형식은 앱에서 재생할 수 없어요. '다른 앱으로 스트리밍'을 사용해 보세요");
            return true;
        });
        video.setVideoURI(Uri.parse(url));

        if (subUrls.length > 0) selectSubtitle(preferredSubtitle());
        hideSystemBars();
        showBar();
    }

    private void savePlaybackPosition() {
        if (!recorded || !prepared || restoringPosition || video.getDuration() <= 0) return;
        if (completed) {
            if (!video.isPlaying()) return;
            completed = false;
        }
        int position = video.getCurrentPosition();
        if (position == resumePosition) return;
        resumePosition = position;
        playback.checkpoint(playbackServer, playbackPath, position);
    }

    // ------------------------------------------------------------ subtitles

    private int preferredSubtitle() {
        for (int i = 0; i < subNames.length; i++) {
            String n = subNames[i].toLowerCase(Locale.ROOT);
            if (n.contains(".ko") || n.contains("kor") || n.contains("한글") || n.contains("한국")) return i;
        }
        return 0;
    }

    private void selectSubtitle(final int index) {
        subIndex = index;
        final int request = ++subRequest;
        cues = null;
        shown = "";
        subView.setVisibility(View.GONE);
        if (index < 0) return;
        final String name = subNames[index];
        final String url = subUrls[index];
        App.io(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(8000);
                c.setReadTimeout(20000);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[16384];
                    int r;
                    while ((r = in.read(buf)) != -1) {
                        if (bo.size() + r > 8 * 1024 * 1024) throw new IOException("자막 파일이 너무 커요");
                        bo.write(buf, 0, r);
                    }
                }
                final List<Subs.Cue> parsed = Subs.parse(name, bo.toByteArray());
                App.ui(() -> {
                    if (subRequest != request || isFinishing() || isDestroyed()) return;
                    cues = parsed;
                    if (parsed.isEmpty()) Ui.toast(this, "자막을 읽지 못했어요: " + name);
                });
            } catch (IOException | IllegalArgumentException e) {
                App.ui(() -> {
                    if (subRequest == request && !isFinishing() && !isDestroyed()) Ui.toast(this, "자막을 불러오지 못했어요");
                });
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    private void updateSubtitle() {
        if (cues == null || !prepared) return;
        Subs.Cue c = Subs.at(cues, video.getCurrentPosition() - syncMs);
        String text = c == null ? "" : c.text;
        if (text.equals(shown)) return;
        shown = text;
        subView.setText(text);
        subView.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void applySubStyle() {
        float size = isPip() ? Math.max(9, subSize * 0.5f) : subSize;
        subView.setTextSize(size);
        subView.setTextColor(subColor);
        subView.setShadowLayer(Ui.dp(3), 0, 0, Color.BLACK);
        subView.setBackgroundColor(subBg == 1 ? 0x99000000 : Color.TRANSPARENT);
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) subView.getLayoutParams();
        int bottom = root.getHeight() * subBottom / 100;
        int maxW = (int) (root.getWidth() * 0.92f);
        if (p.bottomMargin != bottom || subView.getMaxWidth() != maxW) {
            p.bottomMargin = bottom;
            subView.setMaxWidth(maxW);
            subView.setLayoutParams(p);
        }
    }

    private void showSettings() {
        LinearLayout box = Ui.card(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(20), Ui.dp(18), Ui.dp(20), Ui.dp(18));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        final Dialog d = Ui.dialog(this, scroll, true);
        TextView heading = Ui.text(this, "자막", 18, Ui.TEXT, true);
        heading.setAccessibilityHeading(true);
        box.addView(heading);
        box.addView(Ui.space(this, 14));

        box.addView(Ui.button(this, subIndex < 0 ? "자막 끔" : subNames[subIndex], false, v -> {
            d.dismiss();
            chooseFile();
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 16));

        final TextView syncLabel = Ui.text(this, "", 14, Ui.TEXT, true);
        syncLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        final Runnable showSync = () -> syncLabel.setText(String.format(Locale.US, "싱크  %+.1f초", syncMs / 1000.0));
        showSync.run();
        box.addView(syncLabel);
        LinearLayout sync = new LinearLayout(this);
        box.addView(sync);
        int[] deltas = {-1000, -100, 100, 1000};
        String[] names = {"−1", "−0.1", "+0.1", "+1"};
        for (int i = 0; i < deltas.length; i++) {
            if (i == 2) {
                sync = new LinearLayout(this);
                box.addView(sync);
            }
            final int dl = deltas[i];
            TextView b = Ui.button(this, names[i], false, v -> {
                syncMs += dl;
                showSync.run();
                updateSubtitle();
            });
            b.setContentDescription((dl < 0 ? "자막 앞당기기 " : "자막 늦추기 ") + (Math.abs(dl) == 100 ? "0.1초" : "1초"));
            LinearLayout.LayoutParams lp = Ui.weight(1);
            lp.setMargins(Ui.dp(2), Ui.dp(3), Ui.dp(2), Ui.dp(3));
            sync.addView(b, lp);
        }
        TextView reset = Ui.button(this, "싱크 초기화", false, v -> {
            syncMs = 0;
            showSync.run();
            updateSubtitle();
        });
        box.addView(reset);

        box.addView(Ui.text(this, "크기", 14, Ui.TEXT, true));
        box.addView(seek("자막 크기", 10, 44, subSize, v -> {
            subSize = v;
            store.setPref("sub_size", v);
            applySubStyle();
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));

        box.addView(Ui.text(this, "위치 (아래에서)", 14, Ui.TEXT, true));
        box.addView(seek("자막 위치 (아래에서)", 0, 60, subBottom, v -> {
            subBottom = v;
            store.setPref("sub_bottom", v);
            applySubStyle();
        }), Ui.lp(-1, -2));
        box.addView(Ui.space(this, 8));

        box.addView(Ui.text(this, "색상", 14, Ui.TEXT, true));
        final LinearLayout sw = new LinearLayout(this);
        sw.setPadding(0, Ui.dp(10), 0, Ui.dp(10));
        final List<View> dots = new ArrayList<>();
        for (int i = 0; i < COLORS.length; i++) {
            final int col = COLORS[i];
            View dot = new android.widget.Button(this);
            dot.setContentDescription(COLOR_NAMES[i]);
            dot.setMinimumWidth(0);
            dot.setOnClickListener(v -> {
                subColor = col;
                store.setPref("sub_color", col);
                applySubStyle();
                for (int k = 0; k < dots.size(); k++) paintDot(dots.get(k), COLORS[k]);
            });
            dots.add(dot);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(48), 1f);
            sw.addView(dot, lp);
            paintDot(dot, col);
        }
        box.addView(sw);

        final TextView bg = Ui.button(this, subBg == 1 ? "배경 반투명" : "배경 없음", false, null);
        bg.setOnClickListener(v -> {
            subBg = subBg == 1 ? 0 : 1;
            store.setPref("sub_bg", subBg);
            bg.setText(subBg == 1 ? "배경 반투명" : "배경 없음");
            applySubStyle();
        });
        box.addView(bg, Ui.lp(-1, -2));
        d.show();
    }

    private void paintDot(View dot, int col) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(col);
        g.setStroke(Ui.dp(col == subColor ? 3 : 1), col == subColor ? Ui.ACCENT : Ui.LINE);
        dot.setSelected(col == subColor);
        dot.setBackground(new android.graphics.drawable.InsetDrawable(g, Ui.dp(5)));
    }

    private interface IntCb {
        void on(int v);
    }

    private SeekBar seek(String label, final int min, int max, int value, final IntCb cb) {
        SeekBar s = new SeekBar(this);
        s.setContentDescription(label);
        s.setMinimumHeight(Ui.dp(48));
        s.setMax(max - min);
        s.setProgress(value - min);
        s.setProgressTintList(ColorStateList.valueOf(Ui.ACCENT));
        s.setThumbTintList(ColorStateList.valueOf(Ui.ACCENT));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) cb.on(p + min);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {}

            @Override
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        return s;
    }

    private void chooseFile() {
        Ui.Sheet sh = new Ui.Sheet(this, "자막 파일", null);
        sh.item(R.drawable.ic_close, "자막 끄기", false, () -> selectSubtitle(-1));
        for (int i = 0; i < subNames.length; i++) {
            final int idx = i;
            sh.item(idx == subIndex ? R.drawable.ic_check : R.drawable.ic_cc, subNames[i], false, () -> selectSubtitle(idx));
        }
        sh.show();
    }

    // ------------------------------------------------------------ chrome

    private void updateViewButton() {
        viewButton.setText("View\n" + viewMode.label);
        if (Build.VERSION.SDK_INT >= 30) {
            viewButton.setContentDescription("화면 맞춤 변경");
            viewButton.setStateDescription(viewMode.label);
        } else {
            viewButton.setContentDescription("화면 맞춤 변경: " + viewMode.label);
        }
    }

    private void showBar() {
        topBar.setVisibility(View.VISIBLE);
        App.cancelUi(hideBar);
        android.view.accessibility.AccessibilityManager am = getSystemService(android.view.accessibility.AccessibilityManager.class);
        if (am == null || !am.isTouchExplorationEnabled()) {
            App.uiDelayed(hideBar, am == null ? 3500 : am.getRecommendedTimeoutMillis(3500,
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS));
        }
    }

    private void hideSystemBars() {
        Immersive.set(this, true);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN && !isPip()) showBar();
        return super.dispatchTouchEvent(ev);
    }

    // ------------------------------------------------------------ picture in picture

    private boolean isPip() {
        return isInPictureInPictureMode();
    }

    private boolean supportsPip() {
        return getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private PictureInPictureParams pipParams() {
        PictureInPictureParams.Builder b = new PictureInPictureParams.Builder();
        if (videoW > 0 && videoH > 0) {
            float r = Math.max(0.45f, Math.min(2.3f, videoW / (float) videoH));
            b.setAspectRatio(new Rational(Math.round(r * 1000), 1000));
        }
        boolean playing = video.isPlaying();
        Intent i = new Intent(ACTION_TOGGLE).setPackage(getPackageName());
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        ArrayList<RemoteAction> actions = new ArrayList<>();
        String label = playing ? "일시정지" : "재생";
        actions.add(new RemoteAction(Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play),
                label, label, pi));
        b.setActions(actions);
        return b.build();
    }

    private void updatePip() {
        if (!prepared || !supportsPip()) return;
        try {
            setPictureInPictureParams(pipParams());
        } catch (RuntimeException ignored) {
            // PiP unavailable on this device
        }
    }

    private void enterPip() {
        if (isPip() || !supportsPip()) return;
        try {
            enterPictureInPictureMode(pipParams());
        } catch (RuntimeException e) {
            Ui.toast(this, "이 기기에서는 PIP를 지원하지 않아요");
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (prepared && video.isPlaying()) enterPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        if (inPip) {
            gestures.reset();
            controller.hide();
            topBar.setVisibility(View.GONE);
            App.cancelUi(hideBar);
        } else {
            hideSystemBars();
            showBar();
        }
        video.requestLayout();
        applySubStyle();
    }

    // ------------------------------------------------------------ lifecycle

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter f = new IntentFilter(ACTION_TOGGLE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, f);
        App.cancelUi(subTick);
        subTick.run();
        if (playback != null) App.uiDelayed(playbackTick, 5000);
    }

    @Override protected void onPause() {
        savePlaybackPosition();
        super.onPause();
    }

    @Override
    protected void onStop() {
        savePlaybackPosition();
        App.cancelUi(playbackTick);
        App.cancelUi(subTick);
        try {
            unregisterReceiver(pipReceiver);
        } catch (IllegalArgumentException ignored) {
            // not registered
        }
        // PiP window dismissed with its close button
        if (isPip() && !isFinishing()) finish();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        App.cancelUi(playbackTick);
        App.cancelUi(hideBar);
        App.cancelUi(subTick);
        video.stopPlayback();
        if (isFinishing()) stopService(new Intent(this, KeepAliveService.class));
        super.onDestroy();
    }
}
