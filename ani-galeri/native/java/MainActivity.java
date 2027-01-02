package com.erhan.anigaleri;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private final ExecutorService bgPool = Executors.newFixedThreadPool(3);
    private final Map<String, StringBuilder> textBuffers = new ConcurrentHashMap<>();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final WebView webView = this.getBridge().getWebView();
        WebSettings ws = webView.getSettings();
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);

        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public String getAppVersion() {
                return AppUpdater.getAppVersionJson(MainActivity.this);
            }

            @JavascriptInterface
            public void checkUpdateAsync(final String reqId) {
                bgPool.execute(() -> {
                    JSONObject res = AppUpdater.checkForUpdate(MainActivity.this);
                    deliverCallback(webView, "__onNativeUpdateCheck", reqId, res.toString());
                });
            }

            @JavascriptInterface
            public void downloadUpdateAsync(final String reqId, final String url, final String fileName) {
                bgPool.execute(() -> {
                    JSONObject res = AppUpdater.downloadAndInstall(MainActivity.this, url, fileName,
                        (pct, downloaded, total, status) -> {
                            try {
                                JSONObject p = new JSONObject();
                                p.put("pct", pct);
                                p.put("downloaded", downloaded);
                                p.put("total", total);
                                p.put("status", status);
                                deliverCallback(webView, "__onNativeUpdateProgress", reqId, p.toString());
                            } catch (Throwable ignored) {}
                        });
                    deliverCallback(webView, "__onNativeUpdateDone", reqId, res.toString());
                });
            }

            @JavascriptInterface
            public String installCachedUpdate() {
                return AppUpdater.installCachedApk(MainActivity.this).toString();
            }

            @JavascriptInterface
            public void openInstallPermission() {
                runOnUiThread(() -> {
                    try {
                        if (Build.VERSION.SDK_INT >= 26) {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                        }
                    } catch (Throwable ignored) {}
                });
            }

            @JavascriptInterface
            public void detectFacesAsync(final String reqId, final String base64Image) {
                bgPool.execute(() -> {
                    JSONObject res = FaceDetectorHelper.detectFacesFromBase64(base64Image);
                    deliverCallback(webView, "__onNativeFaceResult", reqId, res.toString());
                });
            }

            @JavascriptInterface
            public String beginTextBuffer() {
                String token = UUID.randomUUID().toString();
                textBuffers.put(token, new StringBuilder(65536));
                return token;
            }

            @JavascriptInterface
            public boolean appendTextBuffer(String token, String chunk) {
                StringBuilder sb = textBuffers.get(token);
                if (sb == null) return false;
                if (chunk != null) sb.append(chunk);
                return true;
            }

            @JavascriptInterface
            public void driveRequestAsync(final String reqId, final String url, final String method, final String bodyJson) {
                bgPool.execute(() -> {
                    JSONObject res = DriveHttpProxy.execute(url, method, bodyJson);
                    deliverCallback(webView, "__onNativeDriveResponse", reqId, res.toString());
                });
            }

            @JavascriptInterface
            public void driveRequestFromBufferAsync(final String reqId, final String url, final String method, final String bufferToken) {
                final StringBuilder sb = textBuffers.remove(bufferToken);
                final String body = sb != null ? sb.toString() : "";
                bgPool.execute(() -> {
                    JSONObject res = DriveHttpProxy.execute(url, method, body);
                    deliverCallback(webView, "__onNativeDriveResponse", reqId, res.toString());
                });
            }

            @JavascriptInterface
            public String beginExportFile(String fileName, String mimeType) {
                return ExportFileHelper.beginExport(MainActivity.this, fileName, mimeType);
            }

            @JavascriptInterface
            public String appendExportChunk(String token, String base64Chunk) {
                return ExportFileHelper.appendChunk(token, base64Chunk);
            }

            @JavascriptInterface
            public String finishExportFile(String token, boolean saveToDownloads, boolean openShare) {
                return ExportFileHelper.finishExport(MainActivity.this, token, saveToDownloads, openShare);
            }

            @JavascriptInterface
            public void setKeepScreenOn(final boolean enabled) {
                runOnUiThread(() -> {
                    try {
                        if (enabled) {
                            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        } else {
                            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        }
                    } catch (Throwable ignored) {}
                });
            }

            @JavascriptInterface
            public void setImmersiveMode(final boolean enabled) {
                runOnUiThread(() -> {
                    try {
                        View decor = getWindow().getDecorView();
                        if (enabled) {
                            decor.setSystemUiVisibility(
                                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            );
                        } else {
                            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
                        }
                    } catch (Throwable ignored) {}
                });
            }

            @JavascriptInterface
            public void copyToClipboard(final String text) {
                runOnUiThread(() -> {
                    try {
                        ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cb != null) {
                            cb.setPrimaryClip(ClipData.newPlainText("Anı Galeri", text != null ? text : ""));
                        }
                    } catch (Throwable ignored) {}
                });
            }

            @JavascriptInterface
            public void shareText(final String subject, final String text) {
                runOnUiThread(() -> {
                    try {
                        Intent sendIntent = new Intent(Intent.ACTION_SEND);
                        sendIntent.setType("text/plain");
                        sendIntent.putExtra(Intent.EXTRA_SUBJECT, subject != null ? subject : "Anı Galeri");
                        sendIntent.putExtra(Intent.EXTRA_TEXT, text != null ? text : "");
                        startActivity(Intent.createChooser(sendIntent, "Paylaş"));
                    } catch (Throwable ignored) {}
                });
            }

            @JavascriptInterface
            public void hapticTick() {
                runOnUiThread(() -> {
                    try {
                        webView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                        if (v != null && v.hasVibrator()) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                v.vibrate(VibrationEffect.createOneShot(10, VibrationEffect.DEFAULT_AMPLITUDE));
                            } else {
                                v.vibrate(10);
                            }
                        }
                    } catch (Throwable ignored) {}
                });
            }

        }, "AndroidBridge");

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return typeof window.handleAndroidBack === 'function' ? window.handleAndroidBack() : false; })()",
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (!"true".equals(value)) {
                                setEnabled(false);
                                getOnBackPressedDispatcher().onBackPressed();
                                setEnabled(true);
                            }
                        }
                    }
                );
            }
        });
    }

    @Override
    public void onPause() {
        super.onPause();
        try {
            WebView wv = this.getBridge().getWebView();
            if (wv != null) {
                wv.evaluateJavascript("window.__onAppLifecycle && window.__onAppLifecycle('pause');", null);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onResume() {
        super.onResume();
        try {
            WebView wv = this.getBridge().getWebView();
            if (wv != null) {
                wv.evaluateJavascript("window.__onAppLifecycle && window.__onAppLifecycle('resume');", null);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try { bgPool.shutdownNow(); } catch (Throwable ignored) {}
    }

    private void deliverCallback(final WebView webView, final String fnName, final String reqId, final String jsonPayload) {
        final String quotedId = JSONObject.quote(reqId != null ? reqId : "");
        final String quotedPayload = JSONObject.quote(jsonPayload != null ? jsonPayload : "{}");
        runOnUiThread(() -> {
            try {
                webView.evaluateJavascript(
                    "if(typeof window." + fnName + "==='function'){window." + fnName + "(" + quotedId + "," + quotedPayload + ");}",
                    null
                );
            } catch (Throwable ignored) {}
        });
    }
}
