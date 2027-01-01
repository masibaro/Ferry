package com.ferry.sftp;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Layout;
import android.text.InputFilter;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.Editable;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import com.ferry.sftp.net.Server;
import com.ferry.sftp.net.Paths;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shows a plain-text file as a list of paragraph chunks so big files stay responsive. */
public class TextActivity extends Activity {
    private static final long LIMIT = 30L << 20;
    private static final int CHUNK = 2500;
    private static final int MAX_PAGE_HISTORY = 2048;
    private static final int MAX_PAGE_LAYOUT = 16 * 1024;
    private static final int[][] THEMES = Ui.READER_THEMES;
    private Server server;
    private String path, name;
    private SharedPreferences prefs;
    private TextView title, status;
    private ListView list;
    private float size;
    private int theme;
    private volatile boolean closed;
    private int restore = -1, navigation;
    private PlaybackHistory reading;
    private boolean paged, fullscreen, leftNext;
    private TextView directionButton;
    private LoadBar loadBar;
    private int[] starts = new int[0];
    private ReaderFormat fmt;
    private TextView pageView, probe;
    private String full;
    private int pageStart, pageEnd, pagePadding;
    private final ArrayDeque<Integer> previousPages = new ArrayDeque<>();
    private final ArrayDeque<Integer> nextPages = new ArrayDeque<>();
    private final LinkedHashMap<Integer, Integer> pageStarts = new LinkedHashMap<>(16, .75f, true);
    private float pageTextSize;
    private boolean compactPage;
    private LinearLayout topBar;
    private android.view.GestureDetector taps;
    private int matchStart = -1, matchEnd;
    private String lastSearch = "";
    private FrameLayout screen;
    private LinearLayout reader, editorPanel;
    private EditText editor;
    private TextView saveButton, editorStatus;
    private TextDocument document;
    private boolean saving, staleDraft;
    private int editOffset;
    private File savedDraft;
    private ReaderBrightness readerBrightness;
    private TextEdits edits;
    private boolean applyingEdit;
    private String editSearch = "", replacement = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        prefs = getSharedPreferences("ferry_reader", MODE_PRIVATE);
        server = Store.get(this).server(getIntent().getStringExtra("id"));
        path = getIntent().getStringExtra("path");
        name = getIntent().getStringExtra("name") == null ? "텍스트" : getIntent().getStringExtra("name");
        long fileSize = getIntent().getLongExtra("size", 0);
        if (server == null || path == null) {
            Ui.toast(this, "파일을 찾을 수 없어요");
            finish();
            return;
        }
        reading = new PlaybackHistory(this, PlaybackHistory.READ);
        fmt = ReaderFormat.forText(this);
        size = fmt.get(ReaderFormat.SIZE);
        theme = Math.max(0, Math.min(THEMES.length - 1, prefs.getInt("text_theme", 0)));
        paged = prefs.getBoolean("text_paged", false);
        leftNext = prefs.getBoolean("text_left_next", false);
        build();
        if (fileSize > LIMIT) {
            status.setText("파일이 너무 커서 열 수 없어요 (30MB 이하만 지원)");
            return;
        }
        loadBar.begin(fileSize);
        App.io(() -> {
            String draft = readDraft(state);
            File temp = null;
            try {
                temp = Fetch.toCache(this, server, path, LIMIT, ".txt", () -> closed, loadBar::update);
                byte[] data = readAll(temp);
                TextDocument.Decoded decoded = TextDocument.decode(data);
                String text = normalize(decoded.text);
                int[] offsets = splitOffsets(text);
                App.ui(() -> {
                    if (closed) return;
                    starts = offsets;
                    full = text;
                    document = decoded.editable;
                    loadBar.end();
                    status.setVisibility(View.GONE);
                    ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                    int old = Math.max(0, Math.min(prefs.getInt(key(), 0), starts.length - 1));
                    int offset = prefs.getInt(offKey(), starts[old]);
                    reading.startReading(server.id, path, percent(offset), "text");
                    showMode(offset);
                    updateTitle();
                    if (draft != null) {
                        savedDraft = draftFile(state);
                        staleDraft = document == null || !document.matches(state.getByteArray("editFingerprint"));
                        openEditor(draft, state.getInt("editSelectionStart"), state.getInt("editSelectionEnd"), offset);
                    }
                });
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                App.ui(() -> {
                    if (!closed) {
                        loadBar.end();
                        status.setText("파일을 열 수 없어요\n" + e.getMessage());
                    }
                });
            } finally {
                if (temp != null) CacheFiles.remove(temp);
            }
        });
    }

    private String key() {
        return "pos:" + server.id + ":" + path;
    }

    private String offKey() {
        return "off:" + server.id + ":" + path;
    }

    // Character offset of the first line that is fully visible at the top of the screen.
    private int topOffset() {
        int first = list.getFirstVisiblePosition();
        if (first < 0 || first >= starts.length) return 0;
        View v = list.getChildAt(0);
        int local = 0;
        if (v instanceof TextView && ((TextView) v).getLayout() != null) {
            TextView t = (TextView) v;
            android.text.Layout l = t.getLayout();
            int y = Math.max(0, -v.getTop() - t.getPaddingTop());
            int line = l.getLineForVertical(y);
            if (l.getLineTop(line) < y) {
                if (line + 1 < l.getLineCount()) line++;
                else if (list.getChildCount() > 1 && first + 1 < starts.length) return starts[first + 1];
            }
            local = l.getLineStart(line);
        }
        return starts[first] + local;
    }

    private void restoreTo(int offset, int token, int tries) {
        if (closed || paged || token != navigation || starts.length == 0) return;
        int c = java.util.Arrays.binarySearch(starts, offset);
        if (c < 0) c = Math.max(0, -c - 2);
        final int chunk = c, local = offset - starts[c];
        list.setSelectionFromTop(chunk, 0);
        list.post(() -> {
            if (closed || paged || token != navigation) return;
            View v = list.getChildAt(chunk - list.getFirstVisiblePosition());
            android.text.Layout l = v instanceof TextView ? ((TextView) v).getLayout() : null;
            if (local > 0 && l != null) {
                int line = l.getLineForOffset(Math.min(local, l.getText().length()));
                list.setSelectionFromTop(chunk, -(l.getLineTop(line) + v.getPaddingTop()));
            } else if (v == null && tries > 0) {
                list.postDelayed(() -> restoreTo(offset, token, tries - 1), 40);
                return;
            }
            list.post(() -> {
                if (token != navigation || closed) return;
                restore = -1;
                updateTitle();
            });
        });
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] out = new byte[(int) f.length()];
            int off = 0, n;
            while (off < out.length && (n = in.read(out, off, out.length - off)) > 0) off += n;
            return out;
        }
    }

    static String decode(byte[] b) {
        return TextDocument.decode(b).text;
    }

    static List<String> split(String text) {
        String s = normalize(text);
        int[] offsets = splitOffsets(s);
        List<String> result = new ArrayList<>(offsets.length);
        for (int i = 0; i < offsets.length; i++) {
            result.add(s.substring(offsets[i], i + 1 < offsets.length ? offsets[i + 1] : s.length()));
        }
        return result;
    }

    private static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static int[] splitOffsets(String s) {
        List<Integer> out = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            out.add(i);
            int end = Math.min(s.length(), i + CHUNK);
            if (end < s.length()) {
                int nl = s.lastIndexOf('\n', end);
                if (nl > i + CHUNK / 2) end = nl + 1;
                else {
                    int sp = s.lastIndexOf(' ', end);
                    if (sp > i + CHUNK / 2) end = sp + 1;
                }
                if (end < s.length() && Character.isHighSurrogate(s.charAt(end - 1))
                        && Character.isLowSurrogate(s.charAt(end))) end--;
            }
            i = end;
        }
        int[] offsets = new int[Math.max(1, out.size())];
        for (int j = 0; j < out.size(); j++) offsets[j] = out.get(j);
        return offsets;
    }

    private String chunk(int i) {
        return full.substring(starts[i], i + 1 < starts.length ? starts[i + 1] : full.length());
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
        TextView pageButton = Ui.barButton(this, paged ? "연속" : "한 장", "보기 방식 전환", null);
        directionButton = Ui.barButton(this, "", "화면을 누르면 넘어가는 방향 전환", v -> {
            leftNext = !leftNext;
            prefs.edit().putBoolean("text_left_next", leftNext).apply();
            updateDirection();
        });
        pageButton.setOnClickListener(v -> {
            if (full == null) return;
            int offset = currentOffset();
            paged = !paged;
            prefs.edit().putBoolean("text_paged", paged).apply();
            pageButton.setText(paged ? "연속" : "한 장");
            updateDirection();
            showMode(offset);
        });
        updateDirection();
        bar.addView(directionButton);
        bar.addView(pageButton);
        bar.addView(Ui.barButton(this, "◐", "배경 바꾸기", v -> {
            theme = (theme + 1) % THEMES.length;
            prefs.edit().putInt("text_theme", theme).apply();
            applyTheme();
        }));
        bar.addView(Ui.barButton(this, "서식", "글자 크기, 간격, 여백 설정", v -> fmt.show(this, this::applyFormat)));
        bar.addView(Ui.barButton(this, "편집", "텍스트 편집", v -> {
            if (full == null) {
                Ui.toast(this, "파일을 먼저 열어 주세요");
            } else if (document == null) {
                Ui.toast(this, "2MiB 이하의 지원되는 일반 텍스트만 편집할 수 있어요");
            } else {
                int offset = currentOffset();
                openEditor(full, offset, offset, offset);
            }
        }));
        bar.addView(Ui.barButton(this, "⋮", "읽기 도구", v -> ReaderTools.show(this, full != null,
                this::turn, this::bookmarks, this::search, this::goToProgress, () -> setFullscreen(true))));
        topBar = AdaptiveLayout.readerBar(bar);
        root.addView(topBar);
        list = new ListView(this);
        list.setDivider(null);
        list.setVerticalScrollBarEnabled(true);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return starts.length; }

            @Override public Object getItem(int i) { return chunk(i); }

            @Override public long getItemId(int i) { return i; }

            @Override public View getView(int i, View v, ViewGroup parent) {
                TextView t;
                if (v instanceof TextView) {
                    t = (TextView) v;
                } else {
                    t = new TextView(TextActivity.this);
                    enableReaderSelection(t);
                }
                t.setLayoutParams(new AbsListView.LayoutParams(-1, -2));
                t.setPadding(Ui.dp(fmt.get(ReaderFormat.SIDE)), i == 0 ? Ui.dp(fmt.get(ReaderFormat.TOP)) : 0, Ui.dp(fmt.get(ReaderFormat.SIDE)),
                        i == starts.length - 1 ? Ui.dp(fmt.get(ReaderFormat.TOP)) : 0);
                configure(t);
                t.setTextColor(THEMES[theme][1]);
                t.setText(styled(chunk(i), starts[i], gap(t)));
                return t;
            }
        });
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView view, int s) {
                if (s == SCROLL_STATE_TOUCH_SCROLL && restore >= 0) {
                    navigation++;
                    restore = -1;
                }
            }

            @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                updateTitle();
            }
        });
        taps = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(android.view.MotionEvent e) {
                onTap(e.getX());
                return true;
            }

            @Override public boolean onFling(android.view.MotionEvent a, android.view.MotionEvent b, float vx, float vy) {
                if (!paged || Math.abs(vx) < 800 || Math.abs(vx) < Math.abs(vy) * 1.5f) return false;
                turn((vx < 0) != leftNext ? 1 : -1);
                return true;
            }
        });
        android.widget.FrameLayout body = new android.widget.FrameLayout(this);
        pageView = new TextView(this);
        pageView.setVisibility(View.GONE);
        body.addView(list, new android.widget.FrameLayout.LayoutParams(-1, -1));
        body.addView(pageView, new android.widget.FrameLayout.LayoutParams(-1, -1));
        readerBrightness = new ReaderBrightness(this, body);
        list.setOnTouchListener(readerBrightness.wrap((v, e) -> {
            taps.onTouchEvent(e);
            return false;
        }));
        enableReaderSelection(pageView);
        pageView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                clearPageLayout();
                if (!paged || full == null) return;
                int token = navigation;
                pageView.post(() -> {
                    if (!closed && paged && token == navigation) {
                        showPage(currentOffset());
                    }
                });
            }
        });
        probe = new TextView(this);
        status = Ui.text(this, "", 14, Color.GRAY, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        body.addView(status, new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        loadBar = new LoadBar(this, THEMES[theme][1]);
        body.addView(loadBar, new android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        reader = root;
        screen = new FrameLayout(this);
        screen.addView(reader, new FrameLayout.LayoutParams(-1, -1));
        setContentView(screen);
        applyTheme();
        list.setVisibility(paged ? View.GONE : View.VISIBLE);
        pageView.setVisibility(paged ? View.VISIBLE : View.GONE);
    }

    private void enableReaderSelection(TextView text) {
        text.setTextIsSelectable(true);
        View.OnTouchListener gestures = readerBrightness.wrap((v, event) -> {
            taps.onTouchEvent(event);
            return false;
        });
        text.setOnTouchListener(new View.OnTouchListener() {
            private boolean selectingText;

            @Override public boolean onTouch(View view, MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    selectingText = text.hasSelection();
                } else if (!selectingText && text.hasSelection()) {
                    selectingText = true;
                    MotionEvent cancel = MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    gestures.onTouch(view, cancel);
                    cancel.recycle();
                }
                return !selectingText && gestures.onTouch(view, event);
            }
        });
    }

    // Same settings for every view that shows text so the paginator measures what is drawn.
    private void configure(TextView t) {
        t.setTextSize(size);
        t.setLineSpacing(0, fmt.get(ReaderFormat.LINE) / 100f);
        t.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        t.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
    }

    private int gap(TextView t) {
        return Math.round(t.getTextSize() * fmt.get(ReaderFormat.PARA) / 100f);
    }

    private void updateDirection() {
        directionButton.setText(leftNext ? "좌=다음" : "우=다음");
        directionButton.setVisibility(paged ? View.VISIBLE : View.GONE);
    }

    private void setFullscreen(boolean on) {
        fullscreen = on;
        topBar.setVisibility(on ? View.GONE : View.VISIBLE);
        Immersive.set(this, on);
    }

    private void openEditor(String draft, int start, int end, int offset) {
        editOffset = offset;
        editorPanel = new LinearLayout(this);
        editorPanel.setOrientation(LinearLayout.VERTICAL);
        editorPanel.setBackgroundColor(THEMES[theme][0]);
        editorPanel.setClickable(true);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setBackgroundColor(Color.BLACK);
        actions.addView(Ui.iconButton(this, R.drawable.ic_back, Color.WHITE, "편집 닫기", v -> closeEditor()));
        TextView heading = Ui.text(this, name, 16, Color.WHITE, true);
        heading.setSingleLine(true);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        actions.addView(heading, Ui.weight(1));
        saveButton = Ui.barButton(this, "저장", "텍스트 파일 저장", v -> saveEditor());
        actions.addView(saveButton);
        editorPanel.addView(actions);
        LinearLayout tools = new LinearLayout(this);
        tools.addView(Ui.button(this, "실행취소", false, v -> history(false)));
        tools.addView(Ui.button(this, "다시실행", false, v -> history(true)));
        tools.addView(Ui.button(this, "찾기/바꾸기", false, v -> replaceEditor()));
        tools.addView(Ui.button(this, "다른 이름", false, v -> {
            if (saving || staleDraft) return;
            Ui.prompt(this, "같은 폴더에 다른 이름으로 저장 (기존 파일 덮어쓰기 안 함)", name, "저장", value -> {
                try { saveEditor(Paths.child(Paths.parent(path), value)); }
                catch (IOException error) { updateEditorStatus(error.getMessage()); }
            });
        }));
        editorPanel.addView(AdaptiveLayout.readerBar(tools));
        editorStatus = Ui.text(this, "", 13, THEMES[theme][1], false);
        editorStatus.setPadding(Ui.dp(16), Ui.dp(6), Ui.dp(16), Ui.dp(6));
        editorPanel.addView(editorStatus);
        editor = new EditText(this);
        editor.setSaveEnabled(false);
        editor.setSaveFromParentEnabled(false);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(THEMES[theme][1]);
        editor.setTextSize(size);
        editor.setBackgroundColor(Color.TRANSPARENT);
        editor.setPadding(Ui.dp(16), Ui.dp(10), Ui.dp(16), Ui.dp(10));
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(TextDocument.EDIT_LIMIT)});
        editor.setText(draft);
        editor.setSelection(Math.max(0, Math.min(editor.length(), start)), Math.max(0, Math.min(editor.length(), end)));
        edits = new TextEdits();
        editor.addTextChangedListener(new TextWatcher() {
            private String removed;
            private int selectionStart, selectionEnd;
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {
                if (applyingEdit) return;
                removed = text.subSequence(start, start + count).toString();
                selectionStart = editor.getSelectionStart(); selectionEnd = editor.getSelectionEnd();
            }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (!applyingEdit && !edits.record(start, removed, text.subSequence(start, start + count).toString(),
                        selectionStart, selectionEnd)) {
                    updateEditorStatus("큰 변경으로 실행취소 기록을 초기화했어요 (기록 최대 64단계/1Mi 문자)");
                }
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        editorPanel.addView(editor, new LinearLayout.LayoutParams(-1, 0, 1));
        screen.addView(editorPanel, new FrameLayout.LayoutParams(-1, -1));
        reader.setVisibility(View.GONE);
        updateEditorStatus(staleDraft ? "원본이 변경됐어요. 편집 내용을 복사한 뒤 파일을 다시 열어 주세요." : "");
    }

    private void updateEditorStatus(String message) {
        editorStatus.setText(message);
        editorStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        saveButton.setEnabled(!saving && !staleDraft);
        editor.setEnabled(!saving);
    }

    private void saveEditor() {
        saveEditor(null);
    }

    private void saveEditor(String destination) {
        if (saving || staleDraft) return;
        String draft = normalize(editor.getText().toString());
        if (draft.equals(full) && destination == null) {
            Ui.toast(this, "변경된 내용이 없어요");
            return;
        }
        saving = true;
        updateEditorStatus("저장 중…");
        TextDocument original = document;
        String sourcePath = path;
        boolean queued = Transfers.run(this, "텍스트 저장", server.label(), name, task -> {
            try {
                task.checkpoint();
                task.total = original.encode(draft).length;
                TextDocument saved = original.save(App.connected(this, server), sourcePath, draft, destination,
                        task::progress, () -> task.cancel);
                App.ui(() -> {
                    if (closed) return;
                    if (destination != null) {
                        path = destination;
                        name = Paths.name(destination);
                        getIntent().putExtra("path", path).putExtra("name", name);
                        reading.startReading(server.id, path, percent(editOffset), "text");
                    }
                    document = saved;
                    full = draft;
                    starts = splitOffsets(draft);
                    clearPageLayout();
                    matchStart = -1;
                    ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                    saving = false;
                    updateEditorStatus("저장했어요 · " + name);
                });
            } catch (Exception e) {
                App.ui(() -> {
                    if (closed) return;
                    saving = false;
                    updateEditorStatus("저장하지 못했어요 · " + e.getMessage());
                });
                throw e;
            }
        }, () -> {
            if (!closed && saving) {
                saving = false;
                updateEditorStatus("저장을 완료하지 못했어요. 전송 기록에서 취소/오류를 확인해 주세요");
            }
        });
        if (!queued) {
            saving = false;
            updateEditorStatus("저장 전송을 시작하지 못했어요. 전송 기록을 확인해 주세요");
        }
    }

    private void history(boolean redo) {
        if (saving || editor == null) return;
        try {
            TextEdits.Edit change = redo ? edits.redo(editor.getText().toString(), editor.getSelectionStart(), editor.getSelectionEnd())
                    : edits.undo(editor.getText().toString(), editor.getSelectionStart(), editor.getSelectionEnd());
            if (change == null) { Ui.toast(this, redo ? "다시실행할 변경이 없어요" : "실행취소할 변경이 없어요"); return; }
            applyingEdit = true;
            try {
                editor.getText().replace(change.start, change.start + change.removed.length(), change.inserted);
                editor.setSelection(Math.max(0, Math.min(editor.length(), change.selectionStart)),
                        Math.max(0, Math.min(editor.length(), change.selectionEnd)));
            } finally { applyingEdit = false; }
        } catch (IllegalStateException error) {
            edits.clear(); updateEditorStatus(error.getMessage());
        }
    }

    private void replaceEditor() {
        if (saving || editor == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(16), Ui.dp(8), Ui.dp(16), Ui.dp(8));
        EditText find = new EditText(this), replace = new EditText(this);
        find.setHint("찾을 내용 (대소문자 구분, 정규식 아님)"); find.setText(editSearch);
        replace.setHint("바꿀 내용 (비워두면 삭제)"); replace.setText(replacement);
        box.addView(find); box.addView(replace);
        TextView result = new TextView(this);
        box.addView(result);
        box.addView(Ui.button(this, "다음 찾기", false, v -> {
            editSearch = find.getText().toString();
            if (editSearch.isEmpty()) { result.setText("찾을 내용을 입력해 주세요"); return; }
            String text = editor.getText().toString();
            int at = text.indexOf(editSearch, Math.max(0, editor.getSelectionEnd()));
            if (at < 0) at = text.indexOf(editSearch);
            if (at < 0) { result.setText("검색 결과가 없어요"); return; }
            editor.setSelection(at, at + editSearch.length());
            result.setText("선택한 위치 " + (at + 1));
        }));
        box.addView(Ui.button(this, "선택 바꾸기", false, v -> {
            if (saving) return;
            editSearch = find.getText().toString(); replacement = replace.getText().toString();
            int start = Math.min(editor.getSelectionStart(), editor.getSelectionEnd());
            int end = Math.max(editor.getSelectionStart(), editor.getSelectionEnd());
            if (editSearch.isEmpty() || start < 0 || !editor.getText().subSequence(start, end).toString().equals(editSearch)) {
                result.setText("다음 찾기로 일치하는 내용을 선택해 주세요"); return;
            }
            if ((long) editor.length() - (end - start) + replacement.length() > TextDocument.EDIT_LIMIT) {
                result.setText("편집 용량 한도를 넘어요"); return;
            }
            editor.getText().replace(start, end, replacement);
            editor.setSelection(start + replacement.length());
            result.setText("선택 내용을 바꿨어요");
        }));
        box.addView(Ui.button(this, "모두 바꾸기", false, v -> {
            if (saving) return;
            editSearch = find.getText().toString(); replacement = replace.getText().toString();
            try {
                String before = editor.getText().toString();
                String after = TextEdits.replaceAll(before, editSearch, replacement, TextDocument.EDIT_LIMIT);
                if (before.equals(after)) result.setText("변경된 내용이 없어요");
                else {
                    editor.getText().replace(0, editor.length(), after);
                    result.setText("모두 바꿨어요");
                }
            } catch (IOException error) { result.setText(error.getMessage()); }
        }));
        new android.app.AlertDialog.Builder(this).setTitle("찾기/바꾸기").setView(box).setNegativeButton("닫기", null).show();
    }

    private void closeEditor() {
        if (saving) return;
        if (normalize(editor.getText().toString()).equals(full)) leaveEditor();
        else Ui.confirm(this, "편집 닫기", "저장하지 않은 변경 내용을 버릴까요?", "버리기", true, this::leaveEditor);
    }

    private void leaveEditor() {
        Ui.hideKeyboard(editor);
        screen.removeView(editorPanel);
        editor = null;
        editorPanel = null;
        staleDraft = false;
        CacheFiles.remove(savedDraft);
        savedDraft = null;
        reader.setVisibility(View.VISIBLE);
        showMode(editOffset);
        updateTitle();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (editor == null) return;
        state.putBoolean("editing", true);
        File temp = null;
        try {
            temp = CacheFiles.temp(this, "text-draft-", ".txt");
            Files.write(temp.toPath(), editor.getText().toString().getBytes(StandardCharsets.UTF_8));
            CacheFiles.remove(savedDraft);
            savedDraft = temp;
            state.putString("editDraftFile", temp.getName());
        } catch (IOException e) {
            CacheFiles.remove(temp);
            android.util.Log.w("Ferry", "Could not preserve text draft", e);
            Ui.toast(this, "편집 초안을 보존하지 못했어요");
            return;
        }
        if (document != null && !staleDraft) state.putByteArray("editFingerprint", document.fingerprint());
        state.putInt("editSelectionStart", editor.getSelectionStart());
        state.putInt("editSelectionEnd", editor.getSelectionEnd());
    }

    private File draftFile(Bundle state) {
        String name = state == null ? null : state.getString("editDraftFile");
        return name != null && name.matches("text-draft-[0-9-]+\\.txt") ? new File(getCacheDir(), name) : null;
    }

    private String readDraft(Bundle state) {
        File file = draftFile(state);
        if (file == null) {
            if (state != null && (state.getBoolean("editing", false) || state.containsKey("editDraftFile"))) {
                App.ui(() -> { if (!closed) Ui.toast(this, "편집 초안 기록이 없어 복원하지 못했어요. 원본만 열어요."); });
            }
            return null;
        }
        try {
            if (file.length() > 3L * TextDocument.EDIT_LIMIT) throw new IOException("Draft exceeds size limit");
            String draft = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (draft.length() > TextDocument.EDIT_LIMIT) throw new IOException("Draft exceeds character limit");
            return draft;
        } catch (IOException e) {
            android.util.Log.w("Ferry", "Could not restore text draft", e);
            App.ui(() -> {
                if (!closed) Ui.toast(this, "편집 초안이 없거나 손상돼 복원하지 못했어요. 원본만 열어요.");
            });
            return null;
        }
    }

    @Override public void onBackPressed() {
        if (editor != null) closeEditor();
        else if (fullscreen) setFullscreen(false);
        else super.onBackPressed();
    }

    private void onTap(float x) {
        float width = (paged ? pageView : list).getWidth();
        if (width <= 0 || full == null) return;
        if (x >= width / 3f && x <= width * 2f / 3f) setFullscreen(!fullscreen);
        else if (paged) turn((x < width / 2f) == leftNext ? 1 : -1);
    }

    // ------------------------------------------------------------ one page at a time

    private void showMode(int offset) {
        list.setVisibility(paged ? View.GONE : View.VISIBLE);
        pageView.setVisibility(paged ? View.VISIBLE : View.GONE);
        jump(offset);
    }

    private void jump(int offset) {
        if (full == null) return;
        clearPageHistory();
        restore = Math.max(0, Math.min(offset, full.length()));
        int token = ++navigation;
        if (paged) {
            pageView.post(() -> {
                if (!closed && paged && token == navigation && restore >= 0) showPage(restore);
            });
        } else {
            restoreTo(restore, token, 8);
        }
    }

    private int availableHeight() {
        return Math.max(1, pageView.getHeight() - 2 * pagePadding);
    }

    private android.text.Layout measure(String text) {
        int side = pageSide();
        probe.setPadding(side, 0, side, 0);
        configure(probe);
        probe.setTextSize(pageTextSize);
        if (compactPage) probe.setLineSpacing(0, 1);
        probe.setText(ReaderFormat.style(text, compactPage ? 0 : gap(probe)));
        probe.measure(View.MeasureSpec.makeMeasureSpec(pageView.getWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return probe.getLayout();
    }

    private int pageSide() {
        return Math.min(Ui.dp(fmt.get(ReaderFormat.SIDE)), Math.max(0, (pageView.getWidth() - 1) / 2));
    }

    private void fitPage(int start) {
        pageTextSize = size;
        compactPage = false;
        int height = pageView.getHeight();
        pagePadding = Math.min(Ui.dp(fmt.get(ReaderFormat.TOP)), Math.max(0, (height - 1) / 2));
        String sample = full.substring(start, characterBoundary(Math.min(full.length(), start + 256)));
        int firstLine = measure(sample).getLineBottom(0);
        if (firstLine <= height) {
            pagePadding = Math.min(pagePadding, (height - firstLine) / 2);
            return;
        }
        pagePadding = 0;
        compactPage = true;
        while (pageTextSize > 1f && measure(sample).getLineBottom(0) > height) {
            pageTextSize = Math.max(1f, pageTextSize * 0.8f);
        }
    }

    // End of the page that begins at start: only whole lines that fit are included.
    private int pageEnd(int start, int limit, int height) {
        for (int window = 4096; ; window *= 2) {
            int end = characterBoundary(Math.min(limit, start + window));
            Layout l = measure(full.substring(start, end));
            int lines = l.getLineCount(), fit = 0;
            while (fit < lines && l.getLineBottom(fit) <= height) fit++;
            if (fit < lines || end == limit || window >= MAX_PAGE_LAYOUT) {
                return characterBoundary(start + l.getLineEnd(Math.max(1, fit) - 1));
            }
        }
    }

    private int characterBoundary(int index) {
        return index > 0 && index < full.length() && Character.isLowSurrogate(full.charAt(index))
                && Character.isHighSurrogate(full.charAt(index - 1)) ? index - 1 : index;
    }

    private int pageStartBefore(int end) {
        Integer known = pageStarts.get(end);
        if (known != null) return known;

        int from = Math.max(0, end - MAX_PAGE_LAYOUT);
        if (from > 0) {
            if (characterBoundary(from) != from) from++;
            // Prefer a real line break near the start, without scanning the entire paragraph.
            for (int i = from, stop = Math.min(end - 1, from + 1024); i < stop; i++) {
                if (full.charAt(i) == '\n') { from = i + 1; break; }
            }
        }
        fitPage(characterBoundary(Math.max(from, end - 256)));
        Layout l = measure(full.substring(from, end));
        int last = l.getLineCount() - 1;
        if (last > 0 && l.getLineStart(last) == end - from) last--;
        int first = last, height = availableHeight();
        while (first > 0 && l.getLineBottom(last) - l.getLineTop(first - 1) <= height) first--;
        int start = characterBoundary(from + l.getLineStart(first));
        int lastStart = characterBoundary(from + l.getLineStart(last));
        // Wrapping the suffix alone can differ. Fall back to a smaller slice that still ends at the anchor.
        for (int candidate : new int[]{start, lastStart}) {
            fitPage(candidate);
            if (pageEnd(candidate, end, availableHeight()) == end) return candidate;
        }
        return end - Character.charCount(full.codePointBefore(end));
    }

    private void showPage(int start) {
        showPage(start, -1);
    }

    private void showPage(int start, int endBoundary) {
        if (full == null || pageView.getHeight() <= 0 || pageView.getWidth() <= 0) return;
        int len = full.length();
        start = characterBoundary(Math.max(0, Math.min(start, len)));
        if (start == len && len > 0) start = pageStartBefore(len);
        fitPage(start);
        int end = pageEnd(start, endBoundary > start ? endBoundary : len, availableHeight());
        if (end <= start && start < len) end = start + Character.charCount(full.codePointAt(start));
        if (end > start) {
            pageStarts.merge(end, start, Math::min);
            if (pageStarts.size() > MAX_PAGE_HISTORY) pageStarts.remove(pageStarts.keySet().iterator().next());
        }
        pageStart = start;
        pageEnd = end;
        restore = -1;
        int side = pageSide();
        pageView.setPadding(side, pagePadding, side, pagePadding);
        pageView.setGravity(Gravity.TOP);
        configure(pageView);
        pageView.setTextSize(pageTextSize);
        if (compactPage) pageView.setLineSpacing(0, 1);
        pageView.setTextColor(THEMES[theme][1]);
        int displayEnd = end > start && full.charAt(end - 1) == '\n' ? end - 1 : end;
        pageView.setText(styled(full.substring(start, displayEnd), start, compactPage ? 0 : gap(pageView)));
        updateTitle();
    }

    private void turn(int dir) {
        if (full == null) return;
        if (!paged) {
            if (restore >= 0) return;
            if (list.canScrollVertically(dir)) list.smoothScrollBy(dir * Math.max(1, list.getHeight() - Ui.dp(24)), 180);
            else Ui.toast(this, dir < 0 ? "첫 페이지예요" : "마지막 페이지예요");
            return;
        }
        if (restore >= 0) return;
        if (dir > 0) {
            if (pageEnd < full.length()) {
                if (!nextPages.isEmpty() && nextPages.peek() != pageEnd) nextPages.clear();
                if (!nextPages.isEmpty()) nextPages.pop();
                rememberPage(previousPages, pageStart);
                showPage(pageEnd, nextPages.isEmpty() ? -1 : nextPages.peek());
            } else Ui.toast(this, "마지막 페이지예요");
        } else if (pageStart > 0) {
            int current = pageStart;
            int previous = previousPages.isEmpty() ? pageStartBefore(current) : previousPages.pop();
            rememberPage(nextPages, current);
            showPage(previous, current);
        } else {
            Ui.toast(this, "첫 페이지예요");
        }
    }

    private static void rememberPage(ArrayDeque<Integer> pages, int start) {
        if (pages.size() == MAX_PAGE_HISTORY) pages.removeLast();
        pages.push(start);
    }

    private void clearPageHistory() {
        previousPages.clear();
        nextPages.clear();
    }

    private void clearPageLayout() {
        clearPageHistory();
        pageStarts.clear();
    }

    private int currentOffset() {
        if (restore >= 0) return restore;
        return paged && full != null ? pageStart : topOffset();
    }

    private void applyFormat() {
        size = fmt.get(ReaderFormat.SIZE);
        prefs.edit().putFloat("text_size", size).apply();
        clearPageLayout();
        if (full == null) return;
        int offset = currentOffset();
        if (paged) {
            showPage(offset);
        } else {
            ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
            jump(offset);
        }
    }

    private void applyTheme() {
        list.setBackgroundColor(THEMES[theme][0]);
        pageView.setBackgroundColor(THEMES[theme][0]);
        pageView.setTextColor(THEMES[theme][1]);
        status.setTextColor(THEMES[theme][1]);
        if (loadBar != null) loadBar.tint(THEMES[theme][1]);
        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
    }

    private void updateTitle() {
        if (full == null) return;
        title.setText(name + "  ·  " + visiblePercent() + "%");
    }

    private int visiblePercent() {
        boolean atEnd = paged ? pageEnd == full.length()
                : list.getChildCount() > 0 && !list.canScrollVertically(1);
        return restore < 0 && atEnd ? 100 : percent(currentOffset());
    }

    private int percent(int offset) {
        return full == null || full.isEmpty() ? 0 : Math.max(0, Math.min(100, Math.round(100f * offset / full.length())));
    }

    private void goToProgress() {
        ReaderTools.number(this, "읽기 진행률 (%)", visiblePercent(), 0, 100,
                n -> jump((int) Math.round((double) full.length() * n / 100)));
    }

    private void bookmarks() {
        int offset = currentOffset();
        String label = percent(offset) + "%";
        if (!full.isEmpty()) label += " · " + ReaderTools.excerpt(full, offset, offset);
        ReaderTools.bookmarks(this, prefs, ReaderTools.bookmarkKey("text", server.id, path), Integer.toString(offset),
                label, mark -> {
                    try {
                        jump(Integer.parseInt(mark));
                    } catch (NumberFormatException ignored) {
                        Ui.toast(this, "책갈피를 열 수 없어요");
                    }
                });
    }

    private void search() {
        Ui.prompt(this, "본문 검색", lastSearch, "검색", query -> {
            lastSearch = query;
            App.io(() -> {
                Matcher matches = Pattern.compile(query, Pattern.LITERAL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)
                        .matcher(full);
                List<String> labels = new ArrayList<>();
                List<int[]> offsets = new ArrayList<>();
                while (!closed && offsets.size() < ReaderTools.MAX_RESULTS && matches.find()) {
                    offsets.add(new int[]{matches.start(), matches.end()});
                    labels.add(percent(matches.start()) + "% · " + ReaderTools.excerpt(full, matches.start(), matches.end()));
                }
                boolean more = offsets.size() == ReaderTools.MAX_RESULTS && matches.find();
                App.ui(() -> {
                    if (closed || isFinishing() || !query.equals(lastSearch)) return;
                    ReaderTools.results(this, query, labels, more, i -> {
                        matchStart = offsets.get(i)[0];
                        matchEnd = offsets.get(i)[1];
                        ((BaseAdapter) list.getAdapter()).notifyDataSetChanged();
                        jump(matchStart);
                    }, this::search);
                });
            });
        });
    }

    private CharSequence styled(String text, int offset, int gap) {
        CharSequence base = ReaderFormat.style(text, gap);
        int start = Math.max(0, matchStart - offset), end = Math.min(text.length(), matchEnd - offset);
        if (matchStart < 0 || end <= start) return base;
        SpannableString result = new SpannableString(base);
        result.setSpan(new BackgroundColorSpan(0xFFFFDA64), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        result.setSpan(new ForegroundColorSpan(Color.BLACK), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return result;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (editor != null) return super.dispatchKeyEvent(event);
        int direction = ReaderKeys.direction(this, event);
        if (direction != 0 && full != null) {
            turn(direction);
            return true;
        }
        return (full != null && ReaderKeys.volumeIsPageKey(this, event)) || super.dispatchKeyEvent(event);
    }

    @Override protected void onPause() {
        if (full != null && server != null) {
            int offset = editor == null ? currentOffset() : editOffset;
            int chunk = java.util.Arrays.binarySearch(starts, offset);
            if (chunk < 0) chunk = Math.max(0, -chunk - 2);
            prefs.edit().putInt(key(), chunk).putInt(offKey(), offset).apply();
            reading.checkpoint(server.id, path, visiblePercent());
        }
        super.onPause();
    }

    @Override protected void onDestroy() {
        closed = true;
        if (isFinishing()) CacheFiles.remove(savedDraft);
        else CacheFiles.release(savedDraft);
        super.onDestroy();
    }
}
