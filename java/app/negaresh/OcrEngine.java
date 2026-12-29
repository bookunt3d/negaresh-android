package app.negaresh;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

final class OcrEngine {
    private static final String HOST = "ocr.negaresh.invalid";
    private static final String URL = "https://" + HOST + "/";
    private static final String CSP = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; "
            + "worker-src 'self' blob:; connect-src 'self'; img-src 'self' blob:; base-uri 'none'";

    interface Listener {
        void ready();
        void result(int page, String text);
        void error();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final WebView view;
    private final Listener listener;
    private volatile File image;
    private volatile byte[] imageBytes;
    private volatile int pageId;
    private boolean closed;

    OcrEngine(Context context, Listener listener) {
        this.listener = listener;
        view = new WebView(context);
        view.setImportantForAccessibility(WebView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setAlpha(0);
        view.getSettings().setJavaScriptEnabled(true);
        view.getSettings().setAllowFileAccess(false);
        view.getSettings().setAllowContentAccess(false);
        view.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        view.addJavascriptInterface(new Bridge(), "NativeOcr");
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView ignored, WebResourceRequest request) {
                return true;
            }

            @Override public WebResourceResponse shouldInterceptRequest(WebView ignored, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!"https".equals(uri.getScheme()) || !HOST.equals(uri.getHost())
                        || !"GET".equals(request.getMethod())) return missing();
                String path = uri.getEncodedPath();
                if (path == null || path.contains("..") || !path.matches("/[a-zA-Z0-9_./-]+")) return missing();
                try {
                    if (path.equals("/page/" + pageId)) {
                        byte[] bytes = imageBytes;
                        if (bytes != null) return response("image/png", null, new ByteArrayInputStream(bytes));
                        File frame = image;
                        return frame == null ? missing() : response("image/png", null, new FileInputStream(frame));
                    }
                    String type = mime(path);
                    String encoding = type.startsWith("text/") || type.equals("application/json") ? "UTF-8" : null;
                    return response(type, encoding, context.getAssets().open("ocr" + path));
                } catch (IOException error) {
                    return missing();
                }
            }

            @Override public void onReceivedError(WebView ignored, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) reportError();
            }

            @Override public boolean onRenderProcessGone(WebView ignored, android.webkit.RenderProcessGoneDetail detail) {
                reportError();
                return true;
            }
        });
    }

    WebView view() { return view; }
    void start() { view.loadUrl(URL + "index.html"); }

    void recognize(File file, byte[] bytes, int token, boolean screen) {
        image = file;
        imageBytes = bytes;
        pageId = token;
        view.evaluateJavascript("readPage(" + token + "," + screen + ")", null);
    }

    void close() {
        if (closed) return;
        closed = true;
        image = null;
        imageBytes = null;
        view.removeJavascriptInterface("NativeOcr");
        if (view.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) view.getParent()).removeView(view);
        }
        view.destroy();
    }

    private void reportError() {
        main.post(() -> { if (!closed) listener.error(); });
    }

    private final class Bridge {
        @JavascriptInterface public void ready() {
            main.post(() -> { if (!closed) listener.ready(); });
        }

        @JavascriptInterface public void result(int page, String text) {
            main.post(() -> { if (!closed && pageId == page) listener.result(page, text); });
        }

        @JavascriptInterface public void failed(String detail) {
            android.util.Log.w("NegareshOCR", "OCR runtime: " + detail);
            reportError();
        }
    }

    private static WebResourceResponse response(String mime, String encoding, InputStream body) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Content-Security-Policy", CSP);
        headers.put("Cross-Origin-Opener-Policy", "same-origin");
        headers.put("Cross-Origin-Embedder-Policy", "require-corp");
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse(mime, encoding, 200, "OK", headers, body);
    }

    private static WebResourceResponse missing() {
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                java.util.Collections.emptyMap(), new ByteArrayInputStream(new byte[0]));
    }

    private static String mime(String name) {
        if (name.endsWith(".mjs") || name.endsWith(".js")) return "text/javascript";
        if (name.endsWith(".html")) return "text/html";
        if (name.endsWith(".json")) return "application/json";
        if (name.endsWith(".txt") || name.endsWith(".tsv")) return "text/plain";
        if (name.endsWith(".wasm")) return "application/wasm";
        return "application/octet-stream";
    }
}
