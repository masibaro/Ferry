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
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class MangaOcr {
    private static final String ORIGIN = "https://ferry-ocr.invalid";
    private static final String INDEX = ORIGIN + "/index.html";
    private static final String CSP = "default-src 'none'; script-src 'self' blob: 'unsafe-eval'; "
            + "connect-src 'self' blob:; worker-src blob:";

    interface Listener {
        void result(List<MangaOcrOverlay.Line> lines, String error);
    }

    private static final class Page {
        final int request;
        final byte[] png;
        final Bitmap source;
        final Rect crop;
        final int width, height;

        Page(int request, byte[] png, Bitmap source, Rect crop, int width, int height) {
            this.request = request;
            this.png = png;
            this.source = source;
            this.crop = crop;
            this.width = width;
            this.height = height;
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
                Page encoded = encode(id, source, region);
                App.ui(() -> {
                    if (id != request) return;
                    page = encoded;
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
        listener.result(Collections.emptyList(), "글자를 인식할 수 없어요. 다음 페이지에서 다시 시도해 주세요.");
    }

    private final class Results {
        @JavascriptInterface public void complete(int id, String lines, boolean failed) {
            App.ui(() -> {
                Page current = page;
                if (id != request || current == null) return;
                if (failed) {
                    fail("OCR worker could not recognize the page", null);
                    return;
                }
                page = null;
                encoder.execute(() -> {
                    if (id != request) return;
                    try {
                        List<MangaOcrOverlay.Line> overlay = MangaOcrOverlay.prepare(current.source,
                                current.crop, current.width, current.height, lines, () -> id != request);
                        App.ui(() -> {
                            if (id != request) return;
                            App.cancelUi(timeout);
                            listener.result(overlay, null);
                        });
                    } catch (JSONException | RuntimeException | OutOfMemoryError error) {
                        App.ui(() -> {
                            if (id == request) fail("Could not prepare OCR overlay", error);
                        });
                    }
                });
            });
        }
    }

    static Rect sourceRect(Bitmap source, int region) {
        int width = source.getWidth();
        return new Rect(region == 2 ? width / 2 : 0, 0,
                region == 1 ? width / 2 : width, source.getHeight());
    }

    private static Page encode(int id, Bitmap source, int region) {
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
            return new Page(id, bytes.toByteArray(), source, crop, width, height);
        } finally {
            scaled.recycle();
        }
    }
}
