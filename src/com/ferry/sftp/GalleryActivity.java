package com.ferry.sftp;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.ferry.sftp.net.Paths;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.RemoteEntry;
import com.ferry.sftp.net.Server;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.View.*;

public class GalleryActivity extends Activity {
    private static final int PLAY_VIDEO = 20;
    private static String snapshotId;
    private static List<RemoteEntry> snapshot;
    private final ExecutorService previews = Executors.newFixedThreadPool(2);
    private final List<RemoteEntry> files = new ArrayList<>();
    private final Map<Integer, Preview> loaded = new HashMap<>();
    private Server server;
    private volatile int index;
    private volatile boolean closed;
    private PreviewView image, neighbor;
    private TextView title, status;
    private String titleBase = "";
    private FrameLayout previous, next, page, play;
    private MediaGestures gestures;
    private boolean sliding, manga, rtl, fullscreen;
    private int split, half;
    private int enhancement;
    private boolean textEnhancement;
    private boolean ocrEnabled;
    private MangaOcr ocr;
    private Bitmap ocrSource;
    private int ocrRegion;
    private android.widget.ScrollView ocrPanel;
    private TextView ocrButton, ocrText;
    private volatile int enhancementRequest;
    private Bitmap enhancementSource, enhanced;
    private LinearLayout bar, controls;
    private TextView mangaButton, directionButton, splitButton, enhancementButton, textEnhancementButton;
    private static final String[] ENHANCEMENT_LABELS = {"끔", "약하게", "강하게"};

    private static final class Preview {
        Bitmap bitmap;
        boolean failed;
        String error;
    }

    private static final class PreviewView extends View {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF bounds = new RectF();
        private Bitmap bitmap;
        private int region;
        private final android.graphics.Rect source = new android.graphics.Rect();

        PreviewView(Activity activity) {
            super(activity);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void show(Bitmap next, int part) {
            if (bitmap == next && region == part) return;
            bitmap = next;
            region = part;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap == null) return;
            if (canvas.isHardwareAccelerated() && (bitmap.getWidth() > canvas.getMaximumBitmapWidth()
                    || bitmap.getHeight() > canvas.getMaximumBitmapHeight())) {
                bitmap = MediaPreview.displayable(bitmap,
                        Math.min(canvas.getMaximumBitmapWidth(), canvas.getMaximumBitmapHeight()) / 2);
            }
            int bw = bitmap.getWidth(), bh = bitmap.getHeight();
            int from = region == 2 ? bw / 2 : 0, to = region == 1 ? bw / 2 : bw;
            source.set(from, 0, to, bh);
            float scale = Math.min(getWidth() / (float) (to - from), getHeight() / (float) bh);
            float w = (to - from) * scale, h = bh * scale;
            float x = (getWidth() - w) / 2f, y = (getHeight() - h) / 2f;
            bounds.set(x, y, x + w, y + h);
            canvas.drawBitmap(bitmap, source, bounds, paint);
        }
    }

    static void open(Activity source, Server server, RemoteEntry selected, String query, List<RemoteEntry> shown) {
        List<RemoteEntry> media = new ArrayList<>();
        for (RemoteEntry entry : shown) {
            if (MediaPreview.supports(entry)) media.add(entry);
        }
        snapshotId = UUID.randomUUID().toString();
        snapshot = media;
        source.startActivity(new Intent(source, GalleryActivity.class).putExtra("id", server.id)
                .putExtra("path", selected.path).putExtra("query", query).putExtra("snapshot", snapshotId));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        server = Store.get(this).server(getIntent().getStringExtra("id"));
        String path = state == null ? getIntent().getStringExtra("path") : state.getString("path");
        if (server == null || path == null) {
            Ui.toast(this, "미리볼 파일을 찾을 수 없어요");
            finish();
            return;
        }
        manga = state != null && state.containsKey("manga") ? state.getBoolean("manga")
                : getIntent().getBooleanExtra("manga",
                getSharedPreferences("ferry_reader", MODE_PRIVATE).getBoolean("gallery_manga", false));
        half = state == null ? getIntent().getIntExtra("half", 0) : state.getInt("half");
        rtl = getSharedPreferences("ferry_reader", MODE_PRIVATE).getBoolean("gallery_rtl", false);
        enhancement = Math.max(0, Math.min(2, getSharedPreferences("ferry_reader", MODE_PRIVATE)
                .getInt("gallery_enhancement", 0)));
        textEnhancement = getSharedPreferences("ferry_reader", MODE_PRIVATE)
                .getBoolean("gallery_text_enhancement", false);
        ocrEnabled = getSharedPreferences("ferry_reader", MODE_PRIVATE).getBoolean("gallery_ocr", false);
        int savedSplit = state == null ? getIntent().getIntExtra("split", -1) : state.getInt("split", -1);
        split = savedSplit >= 0 && savedSplit <= 2 ? savedSplit
                : getSharedPreferences("ferry_reader", MODE_PRIVATE).getInt("gallery_split", 0);
        build();
        if (snapshotId != null && snapshotId.equals(getIntent().getStringExtra("snapshot"))
                && showFolder(snapshot, path)) return;
        String query = getIntent().getStringExtra("query");
        boolean hidden = Store.get(this).showHidden();
        int sort = Store.get(this).sortMode();
        App.io(() -> {
            try {
                List<RemoteEntry> entries = App.connected(this, server).list(Paths.parent(path));
                entries.removeIf(entry -> !MediaPreview.supports(entry) || (!entry.path.equals(path)
                        && ((!hidden && entry.name.startsWith(".")) || (query != null
                        && !entry.name.toLowerCase(Locale.getDefault()).contains(query)))));
                BrowserActivity.sortEntries(entries, sort);
                App.ui(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (!showFolder(entries, path)) status.setText("파일이 이동되었거나 삭제됐어요");
                });
            } catch (IOException e) {
                App.ui(() -> {
                    if (!isFinishing() && !isDestroyed()) status.setText("갤러리를 열 수 없어요: " + e.getMessage());
                });
            }
        });
    }

    private boolean showFolder(List<RemoteEntry> entries, String path) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).path.equals(path)) {
                files.addAll(entries);
                index = i;
                showPage();
                return true;
            }
        }
        return false;
    }

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "뒤로", v -> finish()));
        title = Ui.text(this, "갤러리", 16, Color.WHITE, true);
        title.setMaxLines(2);
        title.setAccessibilityHeading(true);
        bar.addView(title, Ui.weight(1));
        directionButton = Ui.barButton(this, "", "화면을 누르면 넘어가는 방향 전환", v -> {
            rtl = !rtl;
            save();
            updateModeButtons();
            if (!files.isEmpty()) showPage();
        });
        splitButton = Ui.barButton(this, "", "가로로 긴 그림 나눠 보기 전환", v -> {
            split = (split + 1) % 3;
            half = 0;
            save();
            updateModeButtons();
            if (!files.isEmpty()) showPage();
        });
        mangaButton = Ui.barButton(this, "만화", "만화 모드 전환", v -> {
            manga = !manga;
            save();
            updateModeButtons();
            if (!files.isEmpty()) showPage();
        });
        bar.addView(splitButton);
        bar.addView(directionButton);
        bar.addView(mangaButton);
        enhancementButton = Ui.barButton(this, "", "화질 보정", v -> showEnhancementOptions());
        bar.addView(enhancementButton);
        textEnhancementButton = Ui.barButton(this, "", "글자 자동 보정", v -> {
            textEnhancement = !textEnhancement;
            getSharedPreferences("ferry_reader", MODE_PRIVATE).edit()
                    .putBoolean("gallery_text_enhancement", textEnhancement).apply();
            refreshEnhancement();
        });
        bar.addView(textEnhancementButton);
        ocrButton = Ui.barButton(this, "", "OCR 읽기", v -> {
            ocrEnabled = !ocrEnabled;
            getSharedPreferences("ferry_reader", MODE_PRIVATE).edit().putBoolean("gallery_ocr", ocrEnabled).apply();
            updateModeButtons();
            updateOcr();
        });
        bar.addView(ocrButton);
        updateModeButtons();
        bar = AdaptiveLayout.readerBar(bar);
        root.addView(bar);

        page = new FrameLayout(this);
        neighbor = new PreviewView(this);
        neighbor.setVisibility(INVISIBLE);
        page.addView(neighbor, new FrameLayout.LayoutParams(-1, -1));
        image = new PreviewView(this);
        page.addView(image, new FrameLayout.LayoutParams(-1, -1));
        status = Ui.text(this, "불러오는 중…", 14, Color.WHITE, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(14), Ui.dp(10), Ui.dp(14), Ui.dp(10));
        status.setBackground(Ui.rect(0xBB000000, 12, 0));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        statusParams.bottomMargin = Ui.dp(16);
        page.addView(status, statusParams);
        play = Ui.iconButton(this, R.drawable.ic_play, Color.WHITE, "동영상 재생", v -> {
            if (!sliding && !files.isEmpty() && MediaPreview.video(files.get(index))) {
                InAppStream.open(this, server, files.get(index).path, PLAY_VIDEO, index > 0, index + 1 < files.size());
            }
        });
        Ui.press(play, 0xB3000000, 32, 0x99FFFFFF);
        play.setVisibility(GONE);
        page.addView(play, new FrameLayout.LayoutParams(Ui.dp(64), Ui.dp(64), Gravity.CENTER));
        gestures = new MediaGestures(page, image, new MediaGestures.Paging() {
            @Override public boolean hasPage(int direction) {
                return !sliding && target(direction * sign()) != null;
            }

            @Override public void drag(float offset) {
                if (!sliding) translate(offset, offset < 0 ? 1 : -1);
            }

            @Override public void release(int direction) {
                if (direction == 0) {
                    if (!sliding) {
                        int side = image.getTranslationX() < 0 ? 1 : -1;
                        image.animate().translationX(0).setDuration(150)
                                .setUpdateListener(a -> translate(image.getTranslationX(), side))
                                .withEndAction(() -> translate(0, side)).start();
                    }
                } else {
                    step(direction * sign());
                }
            }
        }, this::onTap);
        page.setOnTouchListener((v, event) -> {
            if (sliding) return true;
            if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) image.animate().cancel();
            return gestures.onTouch(v, event);
        });
        root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));

        controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        previous = Ui.iconButton(this, R.drawable.ic_chevron, Color.WHITE, "이전 파일", v -> step(-1));
        previous.getChildAt(0).setRotation(180);
        next = Ui.iconButton(this, R.drawable.ic_chevron, Color.WHITE, "다음 파일", v -> step(1));
        previous.setEnabled(false);
        next.setEnabled(false);
        controls.addView(previous);
        controls.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 0, 1));
        controls.addView(Ui.barButton(this, "전체화면", "전체화면", v -> setFullscreen(true)));
        controls.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 0, 1));
        controls.addView(next);
        updateNavLabels();
        root.addView(controls);
        ocrPanel = new android.widget.ScrollView(this);
        ocrPanel.setBackgroundColor(0xFF202020);
        ocrText = Ui.text(this, "", 20, Color.WHITE, false);
        ocrText.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(12));
        ocrText.setTextIsSelectable(true);
        ocrText.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        ocrPanel.addView(ocrText, new FrameLayout.LayoutParams(-1, -2));
        ocrPanel.setVisibility(GONE);
        root.addView(ocrPanel, new LinearLayout.LayoutParams(-1, Ui.dp(132)));
        setContentView(root);
    }

    private void save() {
        getSharedPreferences("ferry_reader", MODE_PRIVATE).edit().putBoolean("gallery_manga", manga)
                .putBoolean("gallery_rtl", rtl).putInt("gallery_split", split).apply();
    }

    private void updateModeButtons() {
        updateNavLabels();
        mangaButton.setText(manga ? "만화 ON" : "만화");
        mangaButton.setTextColor(manga ? 0xFFFFB066 : Color.WHITE);
        directionButton.setText(rtl ? "탭 좌=다음" : "탭 우=다음");
        directionButton.setVisibility(manga ? VISIBLE : GONE);
        splitButton.setText(split == 0 ? "분할 끔" : split == 1 ? "분할 좌→우" : "분할 우→좌");
        splitButton.setVisibility(manga ? VISIBLE : GONE);
        String label = "화질 보정: " + ENHANCEMENT_LABELS[enhancement];
        enhancementButton.setText(label);
        enhancementButton.setContentDescription(label);
        enhancementButton.setVisibility(manga ? VISIBLE : GONE);
        String textLevel = textEnhancement ? "켬" : "끔";
        textEnhancementButton.setText("글자 보정: " + textLevel);
        textEnhancementButton.setContentDescription("글자 자동 보정: " + textLevel);
        textEnhancementButton.setVisibility(manga ? VISIBLE : GONE);
        String ocrLabel = "OCR 읽기: " + (ocrEnabled ? "켬" : "끔");
        ocrButton.setText(ocrLabel);
        ocrButton.setContentDescription(ocrLabel);
        ocrButton.setVisibility(manga ? VISIBLE : GONE);
    }

    private void showEnhancementOptions() {
        new android.app.AlertDialog.Builder(this).setTitle("화질 보정")
                .setSingleChoiceItems(ENHANCEMENT_LABELS, enhancement, (dialog, choice) -> {
                    dialog.dismiss();
                    if (choice == enhancement) return;
                    enhancement = choice;
                    getSharedPreferences("ferry_reader", MODE_PRIVATE).edit()
                            .putInt("gallery_enhancement", choice).apply();
                    refreshEnhancement();
                }).setNegativeButton("닫기", null).show();
    }

    private void refreshEnhancement() {
        clearEnhancement();
        updateModeButtons();
        if (!files.isEmpty()) showPreviewBitmap(preview(index));
    }

    private void clearEnhancement() {
        enhancementRequest++;
        enhancementSource = null;
        enhanced = null;
    }

    private void updateEnhancement(Bitmap source) {
        if (enhancementSource == source) return;
        clearEnhancement();
        if (source == null) return;
        enhancementSource = source;
        int request = enhancementRequest;
        int strength = enhancement;
        boolean correctText = textEnhancement;
        previews.execute(() -> {
            java.util.function.BooleanSupplier obsolete = () -> closed || request != enhancementRequest;
            if (obsolete.getAsBoolean()) return;
            Bitmap result;
            try {
                Bitmap text = correctText ? MangaTextEnhancement.apply(source, obsolete) : null;
                if (strength == 0) {
                    result = text;
                } else {
                    try {
                        result = MangaEnhancement.apply(text == null ? source : text, strength, obsolete);
                    } finally {
                        if (text != null) text.recycle();
                    }
                }
            } catch (RuntimeException | OutOfMemoryError error) {
                android.util.Log.w("Ferry", "Manga enhancement failed", error);
                App.ui(() -> {
                    if (!closed && request == enhancementRequest) Ui.toast(this, "화질 보정을 적용할 수 없어 원본으로 표시해요");
                });
                return;
            }
            if (result == null) return;
            App.ui(() -> {
                if (closed || request != enhancementRequest) {
                    result.recycle();
                    return;
                }
                enhanced = result;
                image.show(enhanced, region(index, half));
            });
        });
    }

    private void updateNavLabels() {
        if (previous != null) previous.setContentDescription(manga ? "이전 페이지" : "이전 파일");
        if (next != null) next.setContentDescription(manga ? "다음 페이지" : "다음 파일");
    }

    // Right-to-left manga puts the next page on the left of the current one.
    private int sign() {
        return manga && rtl ? -1 : 1;
    }

    // Wide scans of two facing pages are shown as two halves, in the chosen order.
    private int parts(int file) {
        if (!manga || split == 0 || file < 0 || file >= files.size() || MediaPreview.video(files.get(file))) return 1;
        Bitmap bitmap = preview(file);
        return bitmap != null && bitmap.getWidth() > bitmap.getHeight() * 1.1f ? 2 : 1;
    }

    private int region(int file, int part) {
        if (parts(file) < 2) return 0;
        return (part == 0) == (split == 1) ? 1 : 2;
    }

    private int[] target(int logical) {
        int count = parts(index);
        if (logical > 0) {
            if (half + 1 < count) return new int[]{index, half + 1};
            return index + 1 < files.size() ? new int[]{index + 1, 0} : null;
        }
        if (half > 0) return new int[]{index, half - 1};
        return index > 0 ? new int[]{index - 1, parts(index - 1) - 1} : null;
    }

    private void updateNav() {
        previous.setEnabled(target(-1) != null);
        previous.setAlpha(previous.isEnabled() ? 1f : .25f);
        next.setEnabled(target(1) != null);
        next.setAlpha(next.isEnabled() ? 1f : .25f);
    }

    private void onTap() {
        float x = gestures.tapX(), width = page.getWidth();
        if (width <= 0) return;
        float ratio = x / width;
        if (manga && !sliding) {
            if (ratio < .4f) {
                step(-sign());
                return;
            }
            if (ratio > .6f) {
                step(sign());
                return;
            }
        }
        if (ratio >= .33f && ratio <= .67f) setFullscreen(!fullscreen);
    }

    @Override public void onBackPressed() {
        if (fullscreen) setFullscreen(false);
        else super.onBackPressed();
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (files.isEmpty()) return super.dispatchKeyEvent(event);
        int direction = ReaderKeys.direction(this, event);
        if (direction != 0) {
            step(direction);
            return true;
        }
        return ReaderKeys.volumeIsPageKey(this, event) || super.dispatchKeyEvent(event);
    }

    private void setFullscreen(boolean on) {
        fullscreen = on;
        bar.setVisibility(on ? GONE : VISIBLE);
        controls.setVisibility(on ? GONE : VISIBLE);
        updateOcrVisibility();
        Immersive.set(this, on);
    }

    private void translate(float offset, int direction) {
        image.setTranslationX(offset);
        play.setTranslationX(offset);
        int[] target = target(direction * sign());
        Bitmap bitmap = offset != 0 && target != null ? preview(target[0]) : null;
        neighbor.show(bitmap, target == null ? 0 : region(target[0], target[1]));
        neighbor.setTranslationX(offset + direction * page.getWidth());
        neighbor.setVisibility(bitmap == null ? INVISIBLE : VISIBLE);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == PLAY_VIDEO && resultCode == RESULT_OK && data != null) {
            int direction = data.getIntExtra("galleryDirection", 0);
            if (direction == -1 || direction == 1) step(direction);
        }
    }

    private void step(int direction) {
        final int[] target = target(direction);
        if (sliding || target == null) return;
        final int width = page.getWidth();
        if (width > 0 && image.bitmap != null
                && android.animation.ValueAnimator.areAnimatorsEnabled()) {
            sliding = true;
            final int visual = direction * sign();
            image.animate().translationX(-visual * width).setDuration(180)
                    .setUpdateListener(a -> translate(image.getTranslationX(), visual))
                    .setInterpolator(new DecelerateInterpolator()).withEndAction(() -> {
                        index = target[0];
                        half = target[1];
                        showPage();
                        sliding = false;
                    }).start();
            return;
        }
        index = target[0];
        half = target[1];
        showPage();
    }

    private void showPage() {
        RemoteEntry entry = files.get(index);
        titleBase = baseTitle();
        title.setText(titleBase);
        updateNav();
        play.setVisibility(MediaPreview.video(entry) ? VISIBLE : GONE);
        FrameLayout.LayoutParams statusParams = (FrameLayout.LayoutParams) status.getLayoutParams();
        statusParams.gravity = (MediaPreview.video(entry) ? Gravity.BOTTOM : Gravity.CENTER_VERTICAL)
                | Gravity.CENTER_HORIZONTAL;
        status.setLayoutParams(statusParams);
        gestures.reset();
        translate(0, 1);
        loaded.keySet().removeIf(position -> Math.abs(position - index) > 1);
        Preview prior = loaded.get(index);
        if (prior != null && prior.failed) loaded.remove(index);
        renderPreview();
        requestPreview(index);
        if (prior != null && prior.bitmap != null) preloadNeighbors();
    }

    private String baseTitle() {
        return files.get(index).name + "  ·  " + (index + 1) + "/" + files.size()
                + (parts(index) > 1 ? "  (" + (half + 1) + "/2)" : "");
    }

    private void preloadNeighbors() {
        requestPreview(index - 1);
        requestPreview(index + 1);
    }

    private Bitmap preview(int position) {
        Preview result = loaded.get(position);
        return result != null && result.bitmap != null ? result.bitmap
                : MediaPreview.cachedThumbnail(server, files.get(position));
    }

    private void renderPreview() {
        Bitmap bitmap = preview(index);
        if (bitmap != null) {
            half = Math.max(0, Math.min(half, parts(index) - 1));
            RemoteEntry entry = files.get(index);
            if (manga && !MediaPreview.video(entry)) {
                new PlaybackHistory(this, PlaybackHistory.MANGA).startFolder(server.id, entry.path, index + 1, half, split);
            }
        }
        showPreviewBitmap(bitmap);
        titleBase = baseTitle();
        title.setText(titleBase);
        updateNav();
        Preview result = loaded.get(index);
        status.setText(result != null && result.failed
                ? (MediaPreview.video(files.get(index)) ? "썸네일을 만들 수 없어요" : "이 이미지를 미리볼 수 없어요")
                + (result.error == null ? "" : "\n" + result.error)
                : "불러오는 중…");
        status.setVisibility(bitmap == null ? VISIBLE : GONE);
    }

    private void showPreviewBitmap(Bitmap bitmap) {
        Preview loadedPreview = loaded.get(index);
        updateEnhancement(manga && (enhancement != 0 || textEnhancement) && !MediaPreview.video(files.get(index))
                && loadedPreview != null ? loadedPreview.bitmap : null);
        image.show(enhanced == null ? bitmap : enhanced, region(index, half));
        updateOcr();
    }

    private boolean hasOcrPage() {
        return ocrEnabled && manga && !files.isEmpty() && !MediaPreview.video(files.get(index));
    }

    private void updateOcrVisibility() {
        ocrPanel.setVisibility(!fullscreen && hasOcrPage() ? VISIBLE : GONE);
    }

    private void updateOcr() {
        updateOcrVisibility();
        if (!hasOcrPage()) {
            ocrSource = null;
            if (ocr != null && (!ocrEnabled || !manga)) {
                ocr.close();
                ocr = null;
            } else if (ocr != null) {
                ocr.discard();
            }
            return;
        }
        Preview preview = loaded.get(index);
        Bitmap source = preview == null ? null : preview.bitmap;
        int part = region(index, half);
        if (source == null) {
            if (ocr != null) ocr.discard();
            ocrSource = null;
            ocrText.setText(preview != null && preview.failed ? "이미지를 읽을 수 없어 OCR을 실행하지 못했어요."
                    : "OCR: 이미지 불러오는 중…");
            return;
        }
        if (source == ocrSource && part == ocrRegion) return;
        ocrSource = source;
        ocrRegion = part;
        ocrPanel.scrollTo(0, 0);
        ocrText.setText("글자 인식 중…");
        if (ocr == null) ocr = new MangaOcr(this, ocrText::setText);
        ocr.read(source, part);
    }

    private void requestPreview(int position) {
        if (position < 0 || position >= files.size() || loaded.containsKey(position)) return;
        RemoteEntry entry = files.get(position);
        Preview result = new Preview();
        loaded.put(position, result);
        previews.execute(() -> {
            if (closed) return;
            Bitmap bitmap = null;
            String error = null;
            try {
                bitmap = MediaPreview.load(this, server, entry, MediaPreview.video(entry) ? 640 : 2048,
                        () -> closed || Math.abs(position - index) > 1);
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                if (!(e instanceof RemoteClient.Cancelled)) {
                    android.util.Log.d("Ferry", "Gallery preview unavailable", e);
                    error = e instanceof OutOfMemoryError ? "메모리가 부족해요"
                            : (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                }
            }
            Bitmap decoded = bitmap;
            String reason = error;
            App.ui(() -> {
                if (closed || loaded.get(position) != result) return;
                result.bitmap = decoded;
                result.failed = decoded == null;
                result.error = reason;
                if (position == index) {
                    renderPreview();
                    preloadNeighbors();
                } else {
                    float offset = image.getTranslationX();
                    if (offset != 0 && image.getScaleX() == 1f) translate(offset, offset < 0 ? 1 : -1);
                }
            });
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("path", files.isEmpty() ? getIntent().getStringExtra("path") : files.get(index).path);
        state.putInt("half", half);
        state.putInt("split", split);
        state.putBoolean("manga", manga);
    }

    @Override protected void onDestroy() {
        closed = true;
        if (ocr != null) ocr.close();
        if (isFinishing() && snapshotId != null && snapshotId.equals(getIntent().getStringExtra("snapshot"))) {
            snapshotId = null;
            snapshot = null;
        }
        if (image != null) image.animate().setUpdateListener(null).cancel();
        previews.shutdownNow();
        super.onDestroy();
    }
}
