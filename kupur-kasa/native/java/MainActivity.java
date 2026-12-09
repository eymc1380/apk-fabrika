package com.erhan.kupurkasa;

import android.Manifest;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    private static final int REQ_STORAGE_PERM = 2001;
    private int pendingDenom = 0;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestStoragePermissionIfNeeded();
        extractIntentDenom(getIntent());

        // Açılışta depodan veriyi hazırlayıp widget'ı tazele
        KasaStorage.loadData(this);
        KupurWidgetProvider.updateAllWidgets(this);

        WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public String loadKasaData() {
                return KasaStorage.loadData(MainActivity.this);
            }

            @JavascriptInterface
            public boolean saveKasaData(String json) {
                return KasaStorage.saveData(MainActivity.this, json);
            }

            @JavascriptInterface
            public boolean clearKasaData(String cleanJson) {
                return KasaStorage.clearAllPermanently(MainActivity.this, cleanJson);
            }

            @JavascriptInterface
            public void refreshWidget() {
                KupurWidgetProvider.updateAllWidgets(MainActivity.this);
            }

            @JavascriptInterface
            public String pinHomeWidget() {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        AppWidgetManager appWidgetManager = AppWidgetManager.getInstance(MainActivity.this);
                        ComponentName provider = new ComponentName(MainActivity.this, KupurWidgetProvider.class);
                        if (appWidgetManager.isRequestPinAppWidgetSupported()) {
                            boolean ok = appWidgetManager.requestPinAppWidget(provider, null, null);
                            return ok ? "requested" : "unsupported";
                        }
                    }
                    return "unsupported";
                } catch (Exception e) {
                    return "error";
                }
            }

            @JavascriptInterface
            public String getStoragePath() {
                return KasaStorage.getStorageDisplayPath(MainActivity.this);
            }

            @JavascriptInterface
            public String createManualBackup(String json) {
                return KasaStorage.createManualBackup(MainActivity.this, json);
            }

            @JavascriptInterface
            public String listBackupFiles() {
                return KasaStorage.listBackupFiles(MainActivity.this);
            }

            @JavascriptInterface
            public String restoreBackupFile(String fileName) {
                return KasaStorage.restoreBackupFile(MainActivity.this, fileName);
            }

            @JavascriptInterface
            public void copyToClipboard(String text) {
                try {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData clip = ClipData.newPlainText("Kasa Küpür", text);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(clip);
                    }
                } catch (Exception e) {
                    // Yoksay
                }
            }

            @JavascriptInterface
            public int consumePendingDenom() {
                int val = pendingDenom;
                pendingDenom = 0;
                return val;
            }

        }, "AndroidBridge");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        extractIntentDenom(intent);
        if (pendingDenom > 0 && this.getBridge() != null && this.getBridge().getWebView() != null) {
            final int denomToSelect = pendingDenom;
            pendingDenom = 0;
            final WebView webView = this.getBridge().getWebView();
            webView.post(new Runnable() {
                @Override
                public void run() {
                    webView.evaluateJavascript(
                        "window.onNativeDenomSelect && window.onNativeDenomSelect(" + denomToSelect + ");",
                        null
                    );
                }
            });
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        KupurWidgetProvider.updateAllWidgets(this);
    }

    private void extractIntentDenom(Intent intent) {
        if (intent != null) {
            int d = intent.getIntExtra("selected_denom", 0);
            if (d > 0) {
                pendingDenom = d;
            }
        }
    }

    private void requestStoragePermissionIfNeeded() {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            boolean readOk = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean writeOk = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (!readOk || !writeOk) {
                ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQ_STORAGE_PERM);
            }
        }
    }
}
