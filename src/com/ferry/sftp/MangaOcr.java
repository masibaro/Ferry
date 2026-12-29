package com.ferry.sftp;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class MangaOcr {
    private static final String ORIGIN = "https://ferry-ocr.invalid";
    private static final String INDEX = ORIGIN + "/index.html";
    private static final String CSP = "default-src 'none'; script-src 'self' blob: 'unsafe-eval'; "
            + "connect-src 'self' blob:; worker-src blob:";

    interface Listener {
        void result(String text);
    }

    private static final class Page {
        final int request;
        final byte[] png;

        Page(int request, byte[] png) {
            this.request = request;
            this.png = png;
        }
    }

    private final Context context;
    private final Listener listener;
    private final ExecutorService encoder = Executors.newSingleThreadExecutor();
    private final Runnable timeout = () -> fail("OCR timed out", null);
    private WebView web;
    private boolean ready;
    private volatile int request;
    private volatile Page page;

    MangaOcr(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void read(Bitmap source, int region) {
        int id = ++request;
        page = null;
        App.cancelUi(timeout);
        App.uiDelayed(timeout, 45000);
        try {
            if (web == null) open();
        } catch (RuntimeException error) {
            fail("Could not start OCR WebView", error);
            return;
        }
        encoder.execute(() -> {
            if (id != request) return;
            try {
                byte[] png = encode(source, region);
                App.ui(() -> {
                    if (id != request) return;
                    page = new Page(id, png);
                    dispatch();
                });
            } catch (RuntimeException | OutOfMemoryError error) {
                App.ui(() -> {
                    if (id == request) fail("Could not prepare OCR image", error);
                });
            }
        });
    }

    void discard() {
        request++;
        page = null;
        App.cancelUi(timeout);
    }

    void reset() {
        discard();
        ready = false;
        if (web == null) return;
        WebView previous = web;
        web = null;
        previous.removeJavascriptInterface("FerryOcr");
        previous.destroy();
    }

    void close() {
        reset();
        encoder.shutdownNow();
    }

    private void open() {
        web = new WebView(context);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.addJavascriptInterface(new Results(), "FerryOcr");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest query) {
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest query) {
                return resource(query.getUrl(), query.getMethod());
            }

            @Override public void onPageFinished(WebView view, String url) {
                if (view != web || ready || !INDEX.equals(url)) return;
                ready = true;
                dispatch();
            }

            @Override public void onReceivedError(WebView view, WebResourceRequest query, WebResourceError error) {
                if (view == web && query.isForMainFrame()) fail("Could not load OCR assets", null);
            }

            @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                if (view == web) fail("OCR renderer exited", null);
                return true;
            }
        });
        web.loadUrl(INDEX);
    }

    private WebResourceResponse resource(Uri url, String method) {
        if (!"GET".equals(method) || !"https".equals(url.getScheme())
                || !"ferry-ocr.invalid".equals(url.getEncodedAuthority())) return missing();
        String path = url.getEncodedPath();
        if (path == null) return missing();
        Page current = page;
        if (current != null && path.equals("/page/" + current.request + ".png")) {
            return new WebResourceResponse("image/png", null, 200, "OK",
                    Collections.singletonMap("Cache-Control", "no-store"), new ByteArrayInputStream(current.png));
        }
        String mime;
        switch (path) {
            case "/index.html": mime = "text/html"; break;
            case "/reader.js":
            case "/tesseract.min.js":
            case "/worker.min.js":
            case "/tesseract-core-lstm.wasm.js": mime = "application/javascript"; break;
            case "/kor.traineddata.gz":
            case "/eng.traineddata.gz": mime = "application/octet-stream"; break;
            default: return missing();
        }
        try {
            return response(mime, context.getAssets().open("manga-ocr" + path));
        } catch (IOException error) {
            Log.w("Ferry", "Bundled OCR asset is missing: " + path, error);
            return missing();
        }
    }

    private static WebResourceResponse response(String mime, InputStream input) {
        return new WebResourceResponse(mime, null, 200, "OK",
                Collections.singletonMap("Content-Security-Policy", CSP), input);
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private void dispatch() {
        Page current = page;
        if (!ready || web == null || current == null) return;
        web.evaluateJavascript("readPage(" + current.request + ");", null);
    }

    private void fail(String reason, Throwable error) {
        Log.w("Ferry", reason, error);
        reset();
        listener.result("글자를 인식할 수 없어요. OCR을 다시 켜거나 다음 페이지에서 시도해 주세요.");
    }

    private final class Results {
        @JavascriptInterface public void complete(int id, String lines, boolean failed) {
            App.ui(() -> {
                if (id != request || page == null) return;
                if (failed) {
                    fail("OCR worker could not recognize the page", null);
                    return;
                }
                try {
                    String text = format(lines);
                    page = null;
                    App.cancelUi(timeout);
                    listener.result(text.isEmpty() ? "읽을 수 있는 글자를 찾지 못했어요." : text);
                } catch (JSONException error) {
                    fail("Invalid OCR result", error);
                }
            });
        }
    }

    static String format(String data) throws JSONException {
        JSONArray lines = new JSONArray(data);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.getJSONObject(i);
            String value = line.getString("text").trim();
            if (value.isEmpty()) continue;
            if (text.length() > 0) text.append('\n');
            if (line.getDouble("confidence") < 65) text.append("[불확실] ");
            text.append(value);
        }
        return text.toString();
    }

    static Rect sourceRect(Bitmap source, int region) {
        int width = source.getWidth();
        return new Rect(region == 2 ? width / 2 : 0, 0,
                region == 1 ? width / 2 : width, source.getHeight());
    }

    private static byte[] encode(Bitmap source, int region) {
        Rect crop = sourceRect(source, region);
        double scale = Math.min(2, 2400.0 / Math.max(crop.width(), crop.height()));
        int width = Math.max(1, (int) Math.round(crop.width() * scale));
        int height = Math.max(1, (int) Math.round(crop.height() * scale));
        Bitmap scaled = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(scaled);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(source, crop, new Rect(0, 0, width, height), new Paint(Paint.FILTER_BITMAP_FLAG));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, bytes)) {
                throw new IllegalStateException("Could not encode OCR image");
            }
            return bytes.toByteArray();
        } finally {
            scaled.recycle();
        }
    }
}
