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
import android.graphics.Insets;
import android.graphics.Point;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Bundle;
import android.util.Rational;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.Server;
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
    private static final int SEEK_BACK_MS = -5000, SEEK_FORWARD_MS = 15000;
    private static final int SWIPE_DP_PER_SECOND = 10;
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
    private LinearLayout controls;
    private FrameLayout playPause;
    private SeekBar timeline;
    private TextView elapsed, durationLabel;
    private TextView swipePreview;
    private int swipeStart = -1, swipeTarget = -1;
    private boolean scrubbing;
    private int displayedSecond = -1;
    private ProgressBar spin;
    private TextView titleView;
    private View subtitleButton;

    private String[] subNames = new String[0];
    private String[] subUrls = new String[0];
    private String subtitleChoice; // null: automatic, empty: off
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
    private static final float[] SPEEDS = {.5f, .75f, 1f, 1.25f, 1.5f, 2f};
    private MediaPlayer player;
    private int speedIndex = 2, buffered;
    private boolean buffering;
    private InAppStream.Source stream;
    private volatile int streamRequest;
    private TextView speedButton, playbackInfo, retryButton;
    private final Runnable slowStart = () -> {
        if (!prepared && !isFinishing() && !isDestroyed()) {
            playbackInfo.setText("연결이 오래 걸려요 · 네트워크를 확인하거나 다시 시도해 주세요");
            playbackInfo.setVisibility(View.VISIBLE);
            retryButton.setVisibility(View.VISIBLE);
        }
    };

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
            if (controls.getVisibility() == View.VISIBLE && !scrubbing) updateControls();
            App.uiDelayed(this, 100);
        }
    };
    private final Runnable hideBar = () -> topBar.setVisibility(View.GONE);
    private final Runnable hideControls = () -> {
        if (!scrubbing) hidePlaybackControls();
    };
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
        speedIndex = Math.max(0, Math.min(SPEEDS.length - 1, store.pref("player_speed", 2)));
        int savedViewMode = store.pref("player_view_mode", 0);
        viewMode = ViewMode.values()[savedViewMode >= 0 && savedViewMode < ViewMode.values().length ? savedViewMode : 0];
        playbackServer = getIntent().getStringExtra(InAppStream.SERVER);
        playbackPath = getIntent().getStringExtra(InAppStream.PATH);
        if (playbackServer == null || playbackPath == null || playbackPath.isEmpty()) {
            Ui.toast(this, "재생할 파일 정보가 없어요");
            finish();
            return;
        }
        playback = new PlaybackHistory(this);
        resumePosition = playback.position(playbackServer, playbackPath);
        if (b != null) {
            resumePosition = b.getInt("playbackPosition", resumePosition);
            subtitleChoice = b.getString("subtitleChoice");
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
                return prepared && !isPip() && video.getDuration() > 0;
            }

            @Override public void drag(float offset) {
                int duration = prepared && !isPip() ? video.getDuration() : 0;
                if (offset == 0 || duration <= 0) {
                    clearSwipePreview();
                    return;
                }
                if (swipeStart < 0) swipeStart = video.getCurrentPosition();
                if (Math.abs(offset) < MediaGestures.swipeThreshold()) {
                    swipeTarget = -1;
                    swipePreview.setVisibility(View.GONE);
                    return;
                }
                int target = swipeSeekTarget(offset, duration);
                if (target == swipeTarget) return;
                swipeTarget = target;
                int seconds = target / 1000;
                int delta = seconds - swipeStart / 1000;
                swipePreview.setText(String.format(Locale.ROOT, "%02d:%02d:%02d (%+d초)",
                        seconds / 3600, seconds / 60 % 60, seconds % 60, delta));
                swipePreview.setVisibility(View.VISIBLE);
            }

            @Override public void release(int direction, float offset) {
                int duration = prepared && !isPip() ? video.getDuration() : 0;
                int target = direction == 0 || duration <= 0 ? -1 : swipeSeekTarget(offset, duration);
                clearSwipePreview();
                if (target >= 0) {
                    video.seekTo(target);
                    showPlaybackControls();
                }
            }
        };
        gestures = new MediaGestures(gestureArea, video, paging, () -> {
            if (!prepared) return;
            if (controls.getVisibility() == View.VISIBLE) hidePlaybackControls();
            else showPlaybackControls();
        }, new PlaybackLevelDrag());
        gestureArea.setOnTouchListener(gestures);
        root.addView(gestureArea, new FrameLayout.LayoutParams(-1, -1));

        swipePreview = Ui.text(this, "", 24, Color.WHITE, true);
        swipePreview.setPadding(Ui.dp(20), Ui.dp(10), Ui.dp(20), Ui.dp(10));
        swipePreview.setBackground(Ui.rect(0xDD000000, 12, 0));
        swipePreview.setVisibility(View.GONE);
        root.addView(swipePreview, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        subView = new TextView(this);
        subView.setGravity(Gravity.CENTER);
        subView.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(8), Ui.dp(2));
        subView.setVisibility(View.GONE);
        root.addView(subView, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        root.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> applySubStyle());

        spin = new ProgressBar(this);
        root.addView(spin, new FrameLayout.LayoutParams(Ui.dp(36), Ui.dp(36), Gravity.CENTER));
        LinearLayout connection = new LinearLayout(this);
        connection.setOrientation(LinearLayout.VERTICAL);
        connection.setGravity(Gravity.CENTER);
        playbackInfo = Ui.text(this, "스트림 연결 중…", 13, Color.WHITE, false);
        playbackInfo.setGravity(Gravity.CENTER);
        playbackInfo.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        playbackInfo.setBackgroundColor(0xBB000000);
        playbackInfo.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        connection.addView(playbackInfo);
        retryButton = Ui.button(this, "다시 시도", false, v -> retryPlayback());
        retryButton.setVisibility(View.GONE);
        connection.addView(retryButton);
        FrameLayout.LayoutParams connectionParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        connectionParams.bottomMargin = Ui.dp(90);
        root.addView(connection, connectionParams);

        topBar = new LinearLayout(this);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(18));
        topBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xAA000000, 0}));
        topBar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "뒤로", v -> finish()));
        titleView = Ui.ellipsized(Ui.text(this, Paths.name(playbackPath), 15, Color.WHITE, true),
                android.text.TextUtils.TruncateAt.MIDDLE);
        titleView.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        topBar.addView(titleView, Ui.weight(1));
        subtitleButton = Ui.iconButton(this, R.drawable.ic_cc, Color.WHITE, "자막 설정", v -> showSettings());
        subtitleButton.setVisibility(View.GONE);
        topBar.addView(subtitleButton);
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
        speedButton = Ui.button(this, speedLabel(), false, v -> chooseSpeed());
        speedButton.setTextColor(Color.WHITE);
        speedButton.setContentDescription("재생 속도 선택");
        topBar.addView(speedButton);
        root.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));
        addPlaybackControls();
        setContentView(root);
        hideSystemBars();
        showBar();
    }

    private boolean isCurrentStream(int request) {
        return request == streamRequest && !isFinishing() && !isDestroyed();
    }

    private void startPlayback(int request, InAppStream.Source source) {
        if (!isCurrentStream(request)) {
            source.close();
            return;
        }
        stream = source;
        titleView.setText(source.title);
        try {
            startForegroundService(new Intent(this, KeepAliveService.class));
        } catch (IllegalStateException | SecurityException e) {
            android.util.Log.w("Ferry", "Unable to start streaming foreground service", e);
        }

        video.setOnPreparedListener(mp -> {
            if (!isCurrentStream(request) || stream != source) return;
            player = mp;
            prepared = true;
            buffering = false;
            App.cancelUi(slowStart);
            mp.setOnBufferingUpdateListener((media, percent) -> {
                if (!isCurrentStream(request) || player != media) return;
                buffered = Math.max(0, Math.min(100, percent));
                if (buffering) showBuffering();
            });
            mp.setOnInfoListener((media, what, extra) -> {
                if (!isCurrentStream(request) || player != media) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    buffering = true;
                    spin.setVisibility(View.VISIBLE);
                    showBuffering();
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                    buffering = false;
                    spin.setVisibility(View.GONE);
                    playbackInfo.setVisibility(View.GONE);
                }
                return false;
            });
            int duration = video.getDuration();
            if (duration > 0 && resumePosition >= duration) resumePosition = 0;
            if (playback != null && !recorded) {
                playback.start(playbackServer, playbackPath, resumePosition);
                recorded = true;
            }
            restoringPosition = resumePosition > 0;
            if (restoringPosition) {
                mp.setOnSeekCompleteListener(media -> {
                    if (isCurrentStream(request) && player == media) restoringPosition = false;
                });
                video.seekTo(resumePosition);
            }
            videoW = mp.getVideoWidth();
            videoH = mp.getVideoHeight();
            video.requestLayout();
            spin.setVisibility(View.GONE);
            playbackInfo.setVisibility(View.GONE);
            retryButton.setVisibility(View.GONE);
            video.start();
            applySpeed(speedIndex);
            updatePip();
            showBar();
        });
        video.setOnCompletionListener(mp -> {
            if (!isCurrentStream(request) || player != mp) return;
            restoringPosition = false;
            completed = true;
            resumePosition = 0;
            if (recorded) playback.checkpoint(playbackServer, playbackPath, 0);
        });
        video.setOnErrorListener((mp, what, extra) -> {
            if (!isCurrentStream(request) || stream != source || (player != null && player != mp)) return true;
            if (prepared && !restoringPosition && !completed) {
                try {
                    int position = mp.getCurrentPosition();
                    if (position > 0) {
                        resumePosition = position;
                        if (recorded) playback.checkpoint(playbackServer, playbackPath, position);
                    }
                }
                catch (RuntimeException ignored) {}
            }
            prepared = false;
            player = null;
            clearSwipePreview();
            hidePlaybackControls();
            releaseStream();
            showStreamError(playbackError(what, extra));
            return true;
        });
        video.setVideoURI(Uri.parse(source.url));
        if (stream == source) loadSubtitles(request, source);
    }

    private void loadSubtitles(int request, InAppStream.Source source) {
        App.io(() -> {
            try {
                InAppStream.Subtitles found = source.loadSubtitles();
                if (found == null) return;
                App.ui(() -> {
                    if (!isCurrentStream(request) || stream != source) return;
                    subNames = found.names;
                    subUrls = found.urls;
                    subtitleButton.setVisibility(View.VISIBLE);
                    int index = subtitleChoice == null ? preferredSubtitle(source.title)
                            : java.util.Arrays.asList(subNames).indexOf(subtitleChoice);
                    selectSubtitle(index);
                });
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Ferry", "Unable to prepare streaming subtitles", e);
                App.ui(() -> {
                    if (isCurrentStream(request) && stream == source) {
                        Ui.toast(this, "같은 폴더의 자막을 모두 확인하지 못했어요");
                    }
                });
            }
        });
    }

    static String playbackError(int what, int extra) {
        String reason;
        if (extra == MediaPlayer.MEDIA_ERROR_IO || extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT) {
            reason = "스트림 연결이 끊겼거나 응답 시간이 초과됐어요";
        } else if (extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_MALFORMED) {
            reason = "이 기기의 디코더가 형식/코덱을 지원하지 않거나 파일이 손상됐어요";
        } else if (what == MediaPlayer.MEDIA_ERROR_SERVER_DIED) {
            reason = "기기의 미디어 서비스가 중단됐어요";
        } else reason = "스트림을 재생할 수 없어요";
        return reason + " (" + what + "/" + extra + ")\n다시 시도하거나 브라우저의 다른 앱으로 스트리밍을 사용해 주세요";
    }

    private String speedLabel() { return String.format(Locale.US, "%s×", Float.toString(SPEEDS[speedIndex])); }

    private void chooseSpeed() {
        String[] labels = new String[SPEEDS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = SPEEDS[i] + "×";
        new android.app.AlertDialog.Builder(this).setTitle("재생 속도 (기기 디코더 지원에 따름)")
                .setSingleChoiceItems(labels, speedIndex, (d, i) -> {
                    d.dismiss();
                    if (!prepared) { Ui.toast(this, "재생 준비 후 속도를 바꿀 수 있어요"); return; }
                    applySpeed(i);
                }).setNegativeButton("닫기", null).show();
    }

    private void applySpeed(int choice) {
        if (!prepared || player == null) return;
        try {
            boolean playing = video.isPlaying();
            player.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(SPEEDS[choice]).setPitch(1f));
            if (!playing) video.pause();
            speedIndex = choice;
            store.setPref("player_speed", choice);
            speedButton.setText(speedLabel());
        } catch (IllegalArgumentException | IllegalStateException error) {
            Ui.toast(this, "이 기기의 디코더는 요청한 재생 속도를 지원하지 않아요");
            try {
                float actual = player.getPlaybackParams().getSpeed();
                int index = java.util.Arrays.binarySearch(SPEEDS, actual);
                if (index >= 0) {
                    speedIndex = index;
                    speedButton.setText(speedLabel());
                } else speedButton.setText(actual + "×");
            } catch (RuntimeException ignored) {}
        }
    }

    private void showBuffering() {
        playbackInfo.setText("버퍼링 중 · 수신 버퍼 " + buffered + "%\n계속 멈추면 네트워크를 확인해 주세요");
        playbackInfo.setVisibility(View.VISIBLE);
    }

    private void retryPlayback() {
        if (isFinishing() || isDestroyed()) return;
        savePlaybackPosition();
        boolean firstAttempt = streamRequest == 0;
        final int request = ++streamRequest;
        prepared = false; player = null; buffering = false; completed = false;
        clearSwipePreview();
        hidePlaybackControls();
        restoringPosition = false;
        buffered = 0;
        App.cancelUi(slowStart);
        if (!firstAttempt) {
            video.stopPlayback();
            video.setVideoURI(null);
            releaseStream();
        }
        Server server = store.server(playbackServer);
        if (server == null) {
            showStreamError("서버가 삭제되었거나 열 수 없어요");
            return;
        }
        if (server.isLocal() && !ServerListActivity.hasStorageAccess(this)) {
            showStreamError("서버 목록에서 내 휴대폰을 열고 파일 접근을 허용해 주세요");
            return;
        }
        if (Server.FTP.equals(server.protocol) && store.pref("ftp_warning:" + server.id, 0) != 1) {
            showStreamError("FTP 연결 전 보안 안내를 확인하세요");
            Ui.confirm(this, "암호화되지 않는 FTP", "FTP는 비밀번호와 파일을 암호화하지 않아요.",
                    "FTP로 연결", true, () -> {
                        if (!isCurrentStream(request)) return;
                        store.setPref("ftp_warning:" + server.id, 1);
                        retryPlayback();
                    });
            return;
        }
        spin.setVisibility(View.VISIBLE);
        playbackInfo.setVisibility(View.VISIBLE);
        playbackInfo.setText(firstAttempt ? "스트림 연결 중…" : "다시 연결 중…");
        retryButton.setVisibility(View.GONE);
        App.uiDelayed(slowStart, 20000);
        App.io(() -> {
            try {
                InAppStream.Source source = InAppStream.prepare(this, server, playbackPath, () -> request != streamRequest);
                if (source == null) return;
                if (request != streamRequest) source.close();
                else App.ui(() -> startPlayback(request, source));
            } catch (IOException | RuntimeException e) {
                String detail = e instanceof IOException ? e.getMessage() : null;
                App.ui(() -> {
                    if (isCurrentStream(request)) showStreamError("스트림을 연결할 수 없어요"
                            + (detail == null ? "" : "\n" + detail));
                });
            }
        });
    }

    private void showStreamError(String message) {
        App.cancelUi(slowStart);
        spin.setVisibility(View.GONE);
        playbackInfo.setText(message);
        playbackInfo.setVisibility(View.VISIBLE);
        retryButton.setVisibility(View.VISIBLE);
        if (!isPip()) showBar();
    }

    private void releaseStream() {
        if (stream != null) {
            stream.close();
            stream = null;
        }
        selectSubtitle(-1);
        subNames = subUrls = new String[0];
        subtitleButton.setVisibility(View.GONE);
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

    private int preferredSubtitle(String videoName) {
        String prefix = InAppStream.subtitlePrefix(videoName);
        int firstMatch = -1;
        for (int i = 0; i < subNames.length; i++) {
            String n = subNames[i].toLowerCase(Locale.ROOT);
            if (!n.startsWith(prefix)) continue;
            if (firstMatch < 0) firstMatch = i;
            if (n.contains(".ko") || n.contains("kor") || n.contains("한글") || n.contains("한국")) return i;
        }
        return firstMatch;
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
        if (controls.getVisibility() == View.VISIBLE && controls.getHeight() > 0) {
            bottom = Math.max(bottom, root.getHeight() - controls.getTop());
        }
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
        final int request = streamRequest;
        sh.item(R.drawable.ic_close, "자막 끄기", false, () -> {
            if (!isCurrentStream(request)) return;
            subtitleChoice = "";
            selectSubtitle(-1);
        });
        for (int i = 0; i < subNames.length; i++) {
            final int idx = i;
            sh.item(idx == subIndex ? R.drawable.ic_check : R.drawable.ic_cc, subNames[i], false, () -> {
                if (!isCurrentStream(request) || idx >= subNames.length) return;
                subtitleChoice = subNames[idx];
                selectSubtitle(idx);
            });
        }
        sh.show();
    }

    // ------------------------------------------------------------ chrome

    private void addPlaybackControls() {
        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setBackgroundColor(0xCC000000);
        int sidePadding = Ui.dp(8);
        int verticalPadding = Ui.dp(4);
        controls.setPadding(sidePadding, verticalPadding, sidePadding, verticalPadding);
        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        transport.addView(Ui.barButton(this, "−5초", "5초 뒤로", v -> seekBy(SEEK_BACK_MS)));
        playPause = Ui.iconButton(this, R.drawable.ic_play, Color.WHITE, "재생", v -> {
            if (!prepared) return;
            if (video.isPlaying()) video.pause();
            else video.start();
            updatePip();
            showPlaybackControls();
        });
        transport.addView(playPause);
        transport.addView(Ui.barButton(this, "+15초", "15초 앞으로", v -> seekBy(SEEK_FORWARD_MS)));
        controls.addView(transport, Ui.lp(-1, -2));

        LinearLayout times = new LinearLayout(this);
        times.setGravity(Gravity.CENTER_VERTICAL);
        elapsed = Ui.text(this, "0:00", 14, Color.WHITE, false);
        durationLabel = Ui.text(this, "0:00", 14, Color.WHITE, false);
        timeline = new SeekBar(this);
        timeline.setContentDescription("재생 위치");
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { scrubbing = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                scrubbing = false;
                if (prepared) video.seekTo(bar.getProgress());
                showPlaybackControls();
            }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (!fromUser || !prepared) return;
                showElapsed(progress);
                if (!scrubbing) {
                    video.seekTo(progress);
                    showPlaybackControls();
                }
            }
        });
        times.addView(elapsed, Ui.lp(-2, -2));
        times.addView(timeline, new LinearLayout.LayoutParams(0, Ui.dp(40), 1f));
        times.addView(durationLabel, Ui.lp(-2, -2));
        controls.addView(times, Ui.lp(-1, -2));
        controls.setVisibility(View.GONE);
        root.addView(controls, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        controls.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> applySubStyle());
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = Build.VERSION.SDK_INT >= 30
                    ? insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout())
                    : Insets.max(insets.getSystemWindowInsets(), insets.getDisplayCutout() == null ? Insets.NONE
                            : Insets.of(insets.getDisplayCutout().getSafeInsetLeft(), 0,
                                    insets.getDisplayCutout().getSafeInsetRight(),
                                    insets.getDisplayCutout().getSafeInsetBottom()));
            int left = sidePadding + safe.left;
            int right = sidePadding + safe.right;
            if (controls.getPaddingLeft() != left || controls.getPaddingRight() != right) {
                controls.setPadding(left, verticalPadding, right, verticalPadding);
            }
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) controls.getLayoutParams();
            if (lp.bottomMargin != safe.bottom) {
                lp.bottomMargin = safe.bottom;
                controls.setLayoutParams(lp);
            }
            return insets;
        });
    }

    private void seekBy(int delta) {
        if (!prepared) return;
        int duration = video.getDuration();
        if (duration <= 0) return;
        video.seekTo(seekTarget(video.getCurrentPosition(), delta, duration));
        showPlaybackControls();
    }

    private int swipeSeekTarget(float offset, int duration) {
        int start = swipeStart < 0 ? video.getCurrentPosition() : swipeStart;
        long seconds = Math.round(offset / (double) Ui.dp(SWIPE_DP_PER_SECOND));
        return seekTarget(start, seconds * 1000, duration);
    }

    private static int seekTarget(int position, long delta, int duration) {
        return (int) Math.max(0, Math.min(duration, position + delta));
    }

    private void clearSwipePreview() {
        swipeStart = swipeTarget = -1;
        swipePreview.setVisibility(View.GONE);
    }

    private final class PlaybackLevelDrag implements MediaGestures.VerticalDrag {
        private boolean brightness;
        private float brightnessStart;
        private AudioManager audio;
        private int volumeStart, minVolume, maxVolume, volume;

        @Override public boolean start(boolean left) {
            if (!prepared || isPip()) return false;
            brightness = left;
            if (left) {
                brightnessStart = ReaderBrightness.current(PlayerActivity.this);
                return true;
            }
            audio = getSystemService(AudioManager.class);
            if (audio == null || audio.isVolumeFixed()) return false;
            minVolume = audio.getStreamMinVolume(AudioManager.STREAM_MUSIC);
            maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            volume = volumeStart = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            return maxVolume > minVolume;
        }

        @Override public void change(float fraction) {
            if (!prepared || isPip()) return;
            String label;
            int percent;
            if (brightness) {
                label = "밝기";
                percent = Math.round(100 * ReaderBrightness.apply(PlayerActivity.this, brightnessStart + fraction));
            } else {
                label = "볼륨";
                int target = Math.max(minVolume, Math.min(maxVolume,
                        Math.round(volumeStart + fraction * (maxVolume - minVolume))));
                if (target != volume) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                }
                percent = Math.round(100f * (volume - minVolume) / (maxVolume - minVolume));
            }
            String text = label + " " + percent + "%";
            if (!text.contentEquals(swipePreview.getText())) swipePreview.setText(text);
            swipePreview.setVisibility(View.VISIBLE);
        }

        @Override public void end() {
            clearSwipePreview();
        }
    }

    private void updateControls() {
        int size = Math.max(0, video.getDuration());
        int position = Math.max(0, video.getCurrentPosition());
        timeline.setEnabled(size > 0);
        if (timeline.getMax() != size) {
            timeline.setMax(size);
            durationLabel.setText(PlaybackHistory.time(size));
        }
        timeline.setProgress(position);
        timeline.setSecondaryProgress((int) (size * (long) buffered / 100));
        showElapsed(position);
        boolean playing = video.isPlaying();
        String label = playing ? "일시정지" : "재생";
        if (!label.contentEquals(playPause.getContentDescription())) {
            playPause.setContentDescription(label);
            Ui.setIcon(playPause, playing ? R.drawable.ic_pause : R.drawable.ic_play, Color.WHITE);
        }
    }

    private void showElapsed(int position) {
        if (displayedSecond == position / 1000) return;
        displayedSecond = position / 1000;
        elapsed.setText(PlaybackHistory.time(position));
    }

    private void showPlaybackControls() {
        if (!prepared || isPip()) return;
        controls.setVisibility(View.VISIBLE);
        updateControls();
        scheduleBarHide(hideControls);
    }

    private void hidePlaybackControls() {
        App.cancelUi(hideControls);
        scrubbing = false;
        if (controls.getVisibility() == View.VISIBLE) {
            controls.setVisibility(View.GONE);
            applySubStyle();
        }
    }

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
        scheduleBarHide(hideBar);
    }

    private void scheduleBarHide(Runnable hide) {
        App.cancelUi(hide);
        android.view.accessibility.AccessibilityManager am = getSystemService(android.view.accessibility.AccessibilityManager.class);
        if (am == null || !am.isTouchExplorationEnabled()) {
            App.uiDelayed(hide, am == null ? 3500 : am.getRecommendedTimeoutMillis(3500,
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS));
        }
    }

    private void hideSystemBars() {
        Immersive.set(this, true);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (ev.getAction() == MotionEvent.ACTION_DOWN && topBar != null && !isPip()) showBar();
        return super.dispatchTouchEvent(ev);
    }

    @Override public void onBackPressed() {
        if (controls != null && controls.getVisibility() == View.VISIBLE) hidePlaybackControls();
        else super.onBackPressed();
    }

    // ------------------------------------------------------------ picture in picture

    private boolean isPip() {
        return isInPictureInPictureMode();
    }

    private boolean supportsPip() {
        return !Privacy.enabled(this)
                && getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE);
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
            clearSwipePreview();
            hidePlaybackControls();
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
        if (video == null) return;
        IntentFilter f = new IntentFilter(ACTION_TOGGLE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pipReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(pipReceiver, f);
        App.cancelUi(subTick);
        subTick.run();
        if (playback != null) App.uiDelayed(playbackTick, 5000);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        if (video != null && streamRequest == 0) retryPlayback();
    }

    @Override protected void onPause() {
        if (swipePreview != null) clearSwipePreview();
        savePlaybackPosition();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        savePlaybackPosition();
        state.putInt("playbackPosition", resumePosition);
        state.putString("subtitleChoice", subtitleChoice);
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onStop() {
        savePlaybackPosition();
        if (controls != null) hidePlaybackControls();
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
        streamRequest++;
        App.cancelUi(slowStart);
        App.cancelUi(playbackTick);
        App.cancelUi(hideBar);
        App.cancelUi(subTick);
        if (video != null) {
            video.stopPlayback();
            releaseStream();
        }
        super.onDestroy();
    }
}
