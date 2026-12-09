package com.erhan.kupurkasa;

import android.Manifest;
import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private static final int REQ_STORAGE_PERM = 2001;
    private static final int REQ_IMPORT_FILE = 2002;
    private static final int REQ_EXPORT_FILE = 2003;
    private int pendingDenom = 0;
    private String pendingExportJson = "";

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
            public void openQrScanner() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            IntentIntegrator integrator = new IntentIntegrator(MainActivity.this);
                            integrator.setCaptureActivity(PortraitCaptureActivity.class);
                            integrator.setDesiredBarcodeFormats(IntentIntegrator.QR_CODE);
                            integrator.setPrompt("PC ekranındaki Kasa QR kodunu okutun");
                            integrator.setBeepEnabled(true);
                            integrator.setOrientationLocked(true);
                            integrator.initiateScan();
                        } catch (Exception e) {
                            notifyWebToast("QR tarayıcı açılamadı");
                        }
                    }
                });
            }

            @JavascriptInterface
            public void openImportFilePicker() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("*/*");
                            startActivityForResult(intent, REQ_IMPORT_FILE);
                        } catch (Exception e) {
                            notifyWebToast("Dosya seçici açılamadı");
                        }
                    }
                });
            }

            @JavascriptInterface
            public void openExportFilePicker(String json) {
                pendingExportJson = (json != null && !json.trim().isEmpty())
                    ? json
                    : KasaStorage.loadData(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String ts = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.getDefault()).format(new Date());
                            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("application/json");
                            intent.putExtra(Intent.EXTRA_TITLE, "kasa_yedek_" + ts + ".json");
                            startActivityForResult(intent, REQ_EXPORT_FILE);
                        } catch (Exception e) {
                            notifyWebToast("Yedek kaydetme penceresi açılamadı");
                        }
                    }
                });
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
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        IntentResult scanResult = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scanResult != null) {
            if (scanResult.getContents() != null) {
                notifyWebQrScanned(scanResult.getContents());
            }
            return;
        }

        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_IMPORT_FILE) {
            String content = KasaStorage.readTextFromUri(this, uri);
            if (content != null && !content.trim().isEmpty()) {
                try {
                    JSONObject parsed = new JSONObject(content);
                    if (parsed.has("counts")) {
                        KasaStorage.saveData(this, content);
                        notifyWebImported(content);
                        return;
                    }
                } catch (Exception e) {
                    // Geçersiz JSON
                }
            }
            notifyWebToast("Geçerli bir Kasa Küpür yedek dosyası seçin (.json)");
        } else if (requestCode == REQ_EXPORT_FILE) {
            boolean ok = KasaStorage.writeTextToUri(this, uri, pendingExportJson);
            notifyWebToast(ok ? "Yedek dosyası telefon deposuna kaydedildi" : "Yedek kaydedilemedi");
        }
    }

    private void notifyWebQrScanned(final String rawPayload) {
        if (this.getBridge() == null || this.getBridge().getWebView() == null) return;
        final WebView webView = this.getBridge().getWebView();
        final String quoted = JSONObject.quote(rawPayload);
        webView.post(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript(
                    "window.onNativeQrScanned && window.onNativeQrScanned(" + quoted + ");",
                    null
                );
            }
        });
    }

    private void notifyWebImported(final String json) {
        if (this.getBridge() == null || this.getBridge().getWebView() == null) return;
        final WebView webView = this.getBridge().getWebView();
        final String quoted = JSONObject.quote(json);
        webView.post(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript(
                    "window.onNativeDataImported && window.onNativeDataImported(" + quoted + ");",
                    null
                );
            }
        });
    }

    private void notifyWebToast(final String message) {
        if (this.getBridge() == null || this.getBridge().getWebView() == null) return;
        final WebView webView = this.getBridge().getWebView();
        final String quoted = JSONObject.quote(message);
        webView.post(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript(
                    "window.onNativeToast && window.onNativeToast(" + quoted + ");",
                    null
                );
            }
        });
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
