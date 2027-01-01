package com.ferry.sftp;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ferry.sftp.net.OAuth;
import com.ferry.sftp.net.RemoteClient;
import com.ferry.sftp.net.Server;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class ServerEditActivity extends Activity {
    private static final int PICK_KEY = 41;
    private static final PasswordTransformationMethod ASTERISK_MASK = new PasswordTransformationMethod() {
        @Override public CharSequence getTransformation(CharSequence source, View view) {
            return new CharSequence() {
                @Override public int length() { return source.length(); }

                @Override public char charAt(int index) {
                    if (index < 0 || index >= length()) throw new IndexOutOfBoundsException();
                    return '*';
                }

                @Override public CharSequence subSequence(int start, int end) {
                    if (start < 0 || end < start || end > length()) throw new IndexOutOfBoundsException();
                    char[] mask = new char[end - start];
                    java.util.Arrays.fill(mask, '*');
                    return new String(mask);
                }

                @Override public String toString() { return subSequence(0, length()).toString(); }
            };
        }
    };

    private static final String[] PROTOCOLS = {Server.SFTP, Server.FTP, Server.FTPS, Server.DROPBOX, Server.GDRIVE};

    private Server server;
    private boolean editing;
    private String protocol = Server.SFTP;
    private boolean useKey;
    private int lastDefaultPort = 22;

    private EditText name, host, port, user, password, key, passphrase, startPath, group, connectTimeout, readTimeout, ftpEncoding;
    private CheckBox ftpPassive, legacyRsa;
    private LinearLayout passwordBox, keyBox, sshBox, cloudBox, ftpOptions, rsaOptions;
    private EditText clientId, clientSecret;
    private TextView connectButton, cloudHelp, secretLabel, idLabel;
    private String refreshToken = "";
    private int dropboxRole;
    private LinearLayout roleBox;
    private volatile OAuth.Session pending;
    private volatile boolean resumed;
    private TextView[] protoTabs, authTabs;
    private TextView status;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        Ui.window(this);
        String id = getIntent().getStringExtra("id");
        Server existing = id == null ? null : Store.get(this).server(id);
        editing = existing != null;
        server = editing ? existing : new Server();
        protocol = server.protocol;
        useKey = server.useKey;
        if (server.isCloud()) refreshToken = server.password;
        lastDefaultPort = Server.defaultPort(protocol);
        build();
        if (server.credentialsError != null) status.setText(server.credentialsError);
    }

    private void build() {
        boolean cloudProfile = server.isCloud();
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(8), Ui.dp(6), Ui.dp(16), Ui.dp(6));
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, Ui.TEXT, "뒤로", v -> finish()));
        TextView title = Ui.text(this, editing ? "서버 편집" : "새 서버", 20, Ui.TEXT, true);
        title.setPadding(Ui.dp(6), 0, 0, 0);
        bar.addView(title);
        root.addView(bar);

        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setFillViewport(true);
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(20), Ui.dp(8), Ui.dp(20), Ui.dp(28));
        sv.addView(f);

        name = Ui.field(this, "예: 집 NAS", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        name.setText(server.name);
        label(f, "이름");
        f.addView(name, Ui.lp(-1, -2));
        label(f, "그룹 (선택)");
        group = Ui.field(this, "예: 집 · 업무", InputType.TYPE_CLASS_TEXT);
        group.setText(server.group);
        f.addView(group, Ui.lp(-1, -2));

        label(f, "프로토콜");
        protoTabs = segmented(f, new String[]{"SFTP", "FTP", "FTPS", "Dropbox", "Drive"}, indexOf(protocol), i -> {
            String previous = protocol;
            protocol = PROTOCOLS[i];
            if (!previous.equals(protocol)) invalidateAccount(true);
            if (!Server.SFTP.equals(protocol)) useKey = false;
            String cur = port.getText().toString().trim();
            if (cur.isEmpty() || cur.equals(String.valueOf(lastDefaultPort))) {
                port.setText(String.valueOf(Server.defaultPort(protocol)));
            }
            lastDefaultPort = Server.defaultPort(protocol);
            refreshAuth();
        });

        sshBox = new LinearLayout(this);
        sshBox.setOrientation(LinearLayout.VERTICAL);
        f.addView(sshBox, Ui.lp(-1, -2));
        label(sshBox, "호스트 · 포트");
        LinearLayout hp = new LinearLayout(this);
        host = Ui.field(this, "example.com 또는 192.168.0.10",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        host.setText(cloudProfile ? "" : server.host);
        host.setTypeface(android.graphics.Typeface.MONOSPACE);
        port = Ui.field(this, "22", InputType.TYPE_CLASS_NUMBER);
        port.setText(String.valueOf(cloudProfile ? lastDefaultPort : server.port));
        port.setTypeface(android.graphics.Typeface.MONOSPACE);
        hp.addView(host, Ui.weight(1));
        LinearLayout.LayoutParams pp = Ui.lp(Ui.dp(92), -2);
        pp.leftMargin = Ui.dp(10);
        hp.addView(port, pp);
        sshBox.addView(hp, Ui.lp(-1, -2));

        label(sshBox, "사용자 이름");
        user = Ui.field(this, "username", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        user.setText(cloudProfile ? "" : server.user);
        sshBox.addView(user, Ui.lp(-1, -2));

        label(sshBox, "인증 방식");
        authTabs = segmented(sshBox, new String[]{"비밀번호", "SSH 키"}, useKey ? 1 : 0, i -> {
            useKey = i == 1;
            refreshAuth();
        });

        passwordBox = new LinearLayout(this);
        passwordBox.setOrientation(LinearLayout.VERTICAL);
        label(passwordBox, "비밀번호");
        password = passwordField("********", cloudProfile ? "" : server.password);
        passwordBox.addView(password, Ui.lp(-1, -2));
        sshBox.addView(passwordBox, Ui.lp(-1, -2));

        keyBox = new LinearLayout(this);
        keyBox.setOrientation(LinearLayout.VERTICAL);
        label(keyBox, "개인 키 (OpenSSH / PEM)");
        key = Ui.field(this, "-----BEGIN OPENSSH PRIVATE KEY-----",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        key.setTypeface(android.graphics.Typeface.MONOSPACE);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        key.setTextSize(11.5f);
        key.setMinLines(4);
        key.setMaxLines(8);
        key.setGravity(Gravity.TOP);
        key.setText(cloudProfile ? "" : server.keyText);
        keyBox.addView(key, Ui.lp(-1, -2));
        TextView pick = Ui.button(this, "키 파일 불러오기", false, v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(i, PICK_KEY);
        });
        pick.setMinHeight(Ui.dp(48));
        LinearLayout.LayoutParams pk = Ui.lp(-2, -2);
        pk.topMargin = Ui.dp(10);
        keyBox.addView(pick, pk);
        label(keyBox, "암호문구 (키에 설정한 경우)");
        passphrase = passwordField("선택", cloudProfile ? "" : server.passphrase);
        keyBox.addView(passphrase, Ui.lp(-1, -2));
        sshBox.addView(keyBox, Ui.lp(-1, -2));

        cloudBox = new LinearLayout(this);
        cloudBox.setOrientation(LinearLayout.VERTICAL);
        idLabel = label(cloudBox, "앱 키");
        clientId = Ui.field(this, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        clientId.setTypeface(android.graphics.Typeface.MONOSPACE);
        clientId.setText(cloudProfile ? server.host : "");
        cloudBox.addView(clientId, Ui.lp(-1, -2));
        secretLabel = label(cloudBox, "클라이언트 보안 비밀");
        clientSecret = passwordField("GOCSPX-…", Server.GDRIVE.equals(server.protocol) ? server.passphrase : "");
        cloudBox.addView(clientSecret, Ui.lp(-1, -2));
        roleBox = new LinearLayout(this);
        roleBox.setOrientation(LinearLayout.VERTICAL);
        label(roleBox, "Dropbox 계정 종류");
        segmented(roleBox, new String[]{"개인 계정", "업무용 계정"}, 0, i -> {
            if (dropboxRole != i) invalidateAccount(false);
            dropboxRole = i;
        });
        cloudBox.addView(roleBox, Ui.lp(-1, -2));
        connectButton = Ui.button(this, "", true, v -> connectAccount());
        LinearLayout.LayoutParams cb = Ui.lp(-1, -2);
        cb.topMargin = Ui.dp(16);
        cloudBox.addView(connectButton, cb);
        cloudHelp = Ui.text(this, "", 12.5f, Ui.SUB, false);
        cloudHelp.setLineSpacing(Ui.dp(2), 1f);
        LinearLayout.LayoutParams ch = Ui.lp(-1, -2);
        ch.topMargin = Ui.dp(12);
        cloudBox.addView(cloudHelp, ch);
        f.addView(cloudBox, Ui.lp(-1, -2));

        label(f, "시작 폴더 (선택)");
        startPath = Ui.field(this, "비워두면 최상위 폴더", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        startPath.setTypeface(android.graphics.Typeface.MONOSPACE);
        startPath.setText(server.startPath);
        f.addView(startPath, Ui.lp(-1, -2));

        label(f, "연결 시간 제한 (초 · 5–120)");
        connectTimeout = Ui.field(this, "15", InputType.TYPE_CLASS_NUMBER);
        connectTimeout.setText(String.valueOf(server.connectTimeoutSeconds));
        f.addView(connectTimeout, Ui.lp(-1, -2));
        label(f, "응답 시간 제한 (초 · 5–600)");
        readTimeout = Ui.field(this, "30", InputType.TYPE_CLASS_NUMBER);
        readTimeout.setText(String.valueOf(server.readTimeoutSeconds));
        f.addView(readTimeout, Ui.lp(-1, -2));
        f.addView(Ui.text(this, "SFTP·FTP·FTPS에 적용해요. 계정 연결과 클라우드 통신은 별도의 제한을 사용해요.",
                12.5f, Ui.SUB, false));
        ftpOptions = new LinearLayout(this);
        ftpOptions.setOrientation(LinearLayout.VERTICAL);
        label(ftpOptions, "FTP 파일 이름 인코딩");
        ftpEncoding = Ui.field(this, "UTF-8 · EUC-KR · windows-949", InputType.TYPE_CLASS_TEXT);
        ftpEncoding.setText(server.ftpEncoding);
        ftpOptions.addView(ftpEncoding, Ui.lp(-1, -2));
        ftpPassive = option(ftpOptions, "FTP 수동(Passive) 모드", server.ftpPassive);
        ftpOptions.addView(Ui.text(this, "대부분의 네트워크에서는 수동 모드가 필요해요. 끄면 능동(Active) 모드를 사용해요.",
                12.5f, Ui.SUB, false));
        f.addView(ftpOptions, Ui.lp(-1, -2));
        rsaOptions = new LinearLayout(this);
        rsaOptions.setOrientation(LinearLayout.VERTICAL);
        legacyRsa = option(rsaOptions, "레거시 ssh-rsa (SHA-1) 허용", server.legacySshRsa);
        rsaOptions.addView(Ui.text(this, "오래된 서버에만 필요해요. 새 서버는 기본적으로 꺼져 있어요. "
                + "기존 연결은 호환성을 위해 이전 설정을 유지해요.", 12.5f, Ui.SUB, false));
        f.addView(rsaOptions, Ui.lp(-1, -2));

        status = Ui.text(this, "", 13, Ui.SUB, false);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setLineSpacing(Ui.dp(2), 1f);
        LinearLayout.LayoutParams sp = Ui.lp(-1, -2);
        sp.topMargin = Ui.dp(18);
        f.addView(status, sp);

        LinearLayout actions = new LinearLayout(this);
        TextView test = Ui.button(this, "연결 테스트", false, v -> test());
        TextView save = Ui.button(this, "저장", true, v -> save());
        actions.addView(test, Ui.weight(1));
        actions.addView(Ui.space(this, 1), Ui.lp(Ui.dp(10), 1));
        actions.addView(save, Ui.weight(1));
        LinearLayout.LayoutParams ap = Ui.lp(-1, -2);
        ap.topMargin = Ui.dp(14);
        f.addView(actions, ap);

        root.addView(sv, Ui.lp(-1, 0));
        ((LinearLayout.LayoutParams) sv.getLayoutParams()).weight = 1;
        setContentView(AdaptiveLayout.centered(root, 720));
        watchAccountField(clientId);
        watchAccountField(clientSecret);
        refreshAuth();
    }

    private int indexOf(String p) {
        for (int i = 0; i < PROTOCOLS.length; i++) if (PROTOCOLS[i].equals(p)) return i;
        return 0;
    }

    private EditText passwordField(String hint, String value) {
        EditText field = Ui.field(this, hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setTransformationMethod(ASTERISK_MASK);
        field.setText(value);
        return field;
    }

    private CheckBox option(LinearLayout parent, String text, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(text);
        box.setTextColor(Ui.TEXT);
        box.setButtonTintList(android.content.res.ColorStateList.valueOf(Ui.ACCENT));
        box.setChecked(checked);
        box.setMinHeight(Ui.dp(48));
        parent.addView(box, Ui.lp(-1, -2));
        return box;
    }

    private TextView label(LinearLayout parent, String s) {
        TextView t = Ui.text(this, s, 12.5f, Ui.SUB, true);
        LinearLayout.LayoutParams p = Ui.lp(-2, -2);
        p.topMargin = Ui.dp(18);
        p.bottomMargin = Ui.dp(8);
        p.leftMargin = Ui.dp(2);
        parent.addView(t, p);
        return t;
    }

    private interface Pick {
        void on(int index);
    }

    private TextView[] segmented(LinearLayout parent, String[] labels, int selected, Pick cb) {
        LinearLayout row = new LinearLayout(this);
        row.setBackground(Ui.rect(Ui.SURFACE, 12, Ui.LINE));
        row.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
        final TextView[] tabs = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView t = Ui.text(this, labels[i], 14, Ui.SUB, true);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(Ui.dp(48));
            t.setOnClickListener(v -> {
                paint(tabs, idx);
                cb.on(idx);
            });
            tabs[i] = t;
            row.addView(t, Ui.weight(1));
        }
        paint(tabs, selected);
        parent.addView(row, Ui.lp(-1, -2));
        return tabs;
    }

    private void paint(TextView[] tabs, int sel) {
        for (int i = 0; i < tabs.length; i++) {
            boolean on = i == sel;
            tabs[i].setSelected(on);
            tabs[i].setTextColor(on ? Ui.ON_PRIMARY : Ui.SUB);
            tabs[i].setBackground(on ? Ui.rect(Ui.PRIMARY, 9, 0) : null);
        }
    }

    private void refreshAuth() {
        boolean cloud = Server.DROPBOX.equals(protocol) || Server.GDRIVE.equals(protocol);
        sshBox.setVisibility(cloud ? View.GONE : View.VISIBLE);
        cloudBox.setVisibility(cloud ? View.VISIBLE : View.GONE);
        if (cloud) {
            boolean drive = Server.GDRIVE.equals(protocol);
            idLabel.setText(drive ? "클라이언트 ID" : "앱 키 (App key)");
            clientId.setHint(drive ? "123456-abc.apps.googleusercontent.com" : "Dropbox 앱 키");
            secretLabel.setVisibility(drive ? View.VISIBLE : View.GONE);
            roleBox.setVisibility(drive ? View.GONE : View.VISIBLE);
            clientSecret.setVisibility(drive ? View.VISIBLE : View.GONE);
            connectButton.setText(refreshToken.isEmpty() ? "계정 연결" : "연결됨 · 다시 연결");
            cloudHelp.setText(drive
                    ? "Google Cloud Console에서 Drive API를 켜고 'OAuth 클라이언트 ID'를 '데스크톱 앱' 유형으로 만든 뒤 ID와 보안 비밀을 붙여넣으세요. 앱을 '프로덕션'으로 게시하지 않으면 연결이 7일마다 만료돼요."
                    : "dropbox.com/developers/apps 에서 앱을 만들고(Scoped access · Full Dropbox) files.metadata/content 읽기·쓰기 권한을 켠 뒤, Redirect URI에 "
                    + OAuth.REDIRECT + " 를 추가하고 앱 키를 붙여넣으세요.");
        }
        boolean sftp = Server.SFTP.equals(protocol);
        ftpOptions.setVisibility(!cloud && !sftp ? View.VISIBLE : View.GONE);
        rsaOptions.setVisibility(sftp ? View.VISIBLE : View.GONE);
        authTabs[1].setVisibility(sftp ? View.VISIBLE : View.GONE);
        if (!sftp) useKey = false;
        paint(authTabs, useKey ? 1 : 0);
        paint(protoTabs, indexOf(protocol));
        keyBox.setVisibility(useKey ? View.VISIBLE : View.GONE);
        // password stays visible for key auth too: it doubles as a fallback
        ((TextView) passwordBox.getChildAt(0)).setText(useKey ? "비밀번호 (선택)" : "비밀번호");
    }

    private Server collect() {
        Server s = server.copy();
        s.name = name.getText().toString().trim();
        s.group = group.getText().toString().trim();
        try {
            s.connectTimeoutSeconds = Integer.parseInt(connectTimeout.getText().toString().trim());
            s.readTimeoutSeconds = Integer.parseInt(readTimeout.getText().toString().trim());
        } catch (NumberFormatException e) {
            s.connectTimeoutSeconds = 0;
            s.readTimeoutSeconds = 0;
        }
        s.ftpEncoding = ftpEncoding.getText().toString().trim();
        s.ftpPassive = ftpPassive.isChecked();
        s.legacySshRsa = legacyRsa.isChecked();
        s.protocol = protocol;
        if (s.isCloud()) {
            s.host = clientId.getText().toString().trim();
            s.port = 0;
            s.user = "";
            s.useKey = false;
            s.password = refreshToken;
            s.keyText = "";
            s.passphrase = Server.GDRIVE.equals(protocol) ? clientSecret.getText().toString().trim() : "";
            s.credentialsError = null;
            String cp = startPath.getText().toString().trim();
            s.startPath = cp.isEmpty() || cp.startsWith("/") ? cp : "/" + cp;
            return s;
        }
        s.host = host.getText().toString().trim();
        try {
            s.port = Integer.parseInt(port.getText().toString().trim());
        } catch (NumberFormatException e) {
            s.port = Server.defaultPort(protocol);
        }
        s.user = user.getText().toString().trim();
        s.useKey = useKey;
        s.password = password.getText().toString();
        s.keyText = key.getText().toString();
        s.passphrase = passphrase.getText().toString();
        s.credentialsError = null;
        String sp = startPath.getText().toString().trim();
        s.startPath = sp.isEmpty() || sp.startsWith("/") || sp.startsWith("~") ? sp : "/" + sp;
        return s;
    }

    private String validate(Server s) {
        if (s.group.length() > 128) return "그룹 이름은 128자 이하여야 해요";
        if (s.connectTimeoutSeconds < 5 || s.connectTimeoutSeconds > 120) return "연결 제한은 5–120초 사이여야 해요";
        if (s.readTimeoutSeconds < 5 || s.readTimeoutSeconds > 600) return "응답 제한은 5–600초 사이여야 해요";
        if (s.isCloud()) {
            if (s.host.isEmpty()) return Server.GDRIVE.equals(s.protocol) ? "클라이언트 ID를 입력하세요" : "앱 키를 입력하세요";
            if (Server.GDRIVE.equals(s.protocol) && s.passphrase.isEmpty()) return "클라이언트 보안 비밀을 입력하세요";
            if (s.password.isEmpty()) return "'계정 연결'로 먼저 로그인하세요";
            return null;
        }
        if (s.host.isEmpty()) return "호스트를 입력하세요";
        if (!Server.SFTP.equals(s.protocol)) {
            try {
                if (!java.nio.charset.Charset.isSupported(s.ftpEncoding)) return "지원하지 않는 FTP 문자 인코딩이에요";
            } catch (IllegalArgumentException e) {
                return "FTP 문자 인코딩 이름을 확인하세요";
            }
        }
        if (s.port < 1 || s.port > 65535) return "포트는 1–65535 사이여야 해요";
        if (s.user.isEmpty() && !Server.FTP.equals(s.protocol) && !Server.FTPS.equals(s.protocol)) return "사용자 이름을 입력하세요";
        if (s.useKey && s.keyText.trim().isEmpty()) return "개인 키를 붙여넣거나 파일로 불러오세요";
        return null;
    }

    private void save() {
        Server s = collect();
        String err = validate(s);
        if (err != null) {
            Ui.toast(this, err);
            return;
        }
        Store st = Store.get(this);
        try {
            st.saveServer(s);
        } catch (IllegalStateException e) {
            status.setTextColor(Ui.DANGER);
            status.setText(e.getMessage());
            return;
        }
        App.drop(s.id);
        finish();
    }

    private void test() {
        final Server s = collect();
        String err = validate(s);
        if (err != null) {
            Ui.toast(this, err);
            return;
        }
        if (Server.FTP.equals(s.protocol)) {
            Ui.confirm(this, "암호화되지 않는 FTP", "FTP는 비밀번호와 파일을 암호화하지 않아요. 가능하면 SFTP 또는 FTPS를 사용하세요.",
                    "FTP 연결 테스트", true, () -> testConnection(s));
        } else {
            testConnection(s);
        }
    }

    private void connectAccount() {
        final Server s = collect();
        if (!s.isCloud()) return;
        if (s.host.isEmpty() || (Server.GDRIVE.equals(s.protocol) && s.passphrase.isEmpty())) {
            Ui.toast(this, validate(s));
            return;
        }
        cancelAccountConnection();
        final OAuth.Session session = OAuth.begin(s.protocol, s.host, s.passphrase, dropboxRole == 1 ? "work" : "personal");
        pending = session;
        status.setTextColor(Ui.SUB);
        status.setText("브라우저에서 로그인한 뒤 이 앱으로 돌아오세요…");
        App.io(() -> {
            try {
                if (session.isCancelled()) return;
                App.ui(() -> {
                    if (!isCurrentAccountConnection(session)) return;
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(session.url)));
                    } catch (RuntimeException e) {
                        cancelAccountConnection();
                        status.setTextColor(Ui.DANGER);
                        status.setText("브라우저를 열 수 없어요");
                    }
                });
                String code = OAuth.awaitCode(session, OAuth.PORT, 3 * 60 * 1000L);
                // Android may block networking while the browser is in front, so wait until we are visible again
                for (int i = 0; i < 100 && !resumed && !session.isCancelled(); i++) Thread.sleep(200);
                String token = null;
                for (int attempt = 0; token == null; attempt++) {
                    if (session.isCancelled()) return;
                    try {
                        token = OAuth.exchange(session, code);
                    } catch (java.net.UnknownHostException | java.net.ConnectException | java.net.SocketTimeoutException e) {
                        if (attempt >= 5 || session.isCancelled()) throw e;
                        Thread.sleep(1000);
                    }
                }
                final String refresh = token;
                App.ui(() -> acceptAccountConnection(session, refresh));
            } catch (Exception e) {
                if (session.isCancelled()) return;
                App.ui(() -> {
                    if (!isCurrentAccountConnection(session)) return;
                    cancelAccountConnection();
                    status.setTextColor(Ui.DANGER);
                    status.setText(e.getMessage() == null ? "로그인하지 못했어요" : e.getMessage());
                });
            }
        });
    }

    private void watchAccountField(EditText field) {
        field.addTextChangedListener(new TextWatcher() {
            private String previous;

            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                previous = s.toString().trim();
            }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable s) {
                boolean changed = !s.toString().trim().equals(previous);
                previous = null;
                if (changed) invalidateAccount(true);
            }
        });
    }

    private void invalidateAccount(boolean forgetToken) {
        boolean hadAccount = pending != null || forgetToken && !refreshToken.isEmpty();
        cancelAccountConnection();
        if (forgetToken) refreshToken = "";
        if (hadAccount) {
            status.setTextColor(Ui.SUB);
            status.setText("계정 설정이 바뀌었어요. 연결이 필요하면 ‘계정 연결’을 눌러 주세요");
        }
        connectButton.setText(refreshToken.isEmpty() ? "계정 연결" : "연결됨 · 다시 연결");
    }

    private void cancelAccountConnection() {
        OAuth.Session session = pending;
        pending = null;
        if (session != null) session.cancel();
    }

    private boolean isCurrentAccountConnection(OAuth.Session session) {
        return pending == session && !session.isCancelled() && !isFinishing() && !isDestroyed();
    }

    private void acceptAccountConnection(OAuth.Session session, String token) {
        if (!isCurrentAccountConnection(session)) return;
        pending = null;
        refreshToken = token;
        status.setTextColor(Ui.ACCENT);
        status.setText("계정이 연결됐어요. 저장을 눌러 주세요");
        refreshAuth();
    }

    private void testConnection(Server s) {
        status.setTextColor(Ui.SUB);
        status.setText("연결 중…");
        App.io(() -> {
            RemoteClient c = App.newClient(this, s);
            try {
                c.connect();
                String home = c.home();
                int n = c.list(s.startPath.isEmpty() ? home : s.startPath).size();
                App.ui(() -> {
                    status.setTextColor(Ui.ACCENT);
                    status.setText("연결 성공 · " + home + " (" + n + "개 항목)");
                });
            } catch (Exception e) {
                App.ui(() -> {
                    status.setTextColor(Ui.DANGER);
                    status.setText(e.getMessage());
                });
            } finally {
                c.close();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        cancelAccountConnection();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == PICK_KEY && res == RESULT_OK && data != null && data.getData() != null) {
            Uri u = data.getData();
            try (InputStream in = getContentResolver().openInputStream(u)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 256 * 1024) throw new java.io.IOException("Private key too large");
                    out.write(buf, 0, n);
                }
                key.setText(new String(out.toByteArray(), "UTF-8"));
            } catch (Exception e) {
                Ui.toast(this, "키 파일을 읽을 수 없어요");
            }
        }
    }
}
