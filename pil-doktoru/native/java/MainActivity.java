package com.erhan.pildoktoru;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.BridgeActivity;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro — Ana Activity ve Native JS Köprüsü (window.PilNative).
 */
public class MainActivity extends BridgeActivity {
    private static final int REQ_CORE_PERMS = 4001;
    private static WeakReference<MainActivity> activeInstance = new WeakReference<MainActivity>(null);
    private final ExecutorService bgExecutor = Executors.newCachedThreadPool();

    private volatile String pendingOpenTab = null;

    public static void pushLiveTick(final String payloadJson) {
        final MainActivity act = activeInstance.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (act.getBridge() == null || act.getBridge().getWebView() == null) return;
                    String quoted = JSONObject.quote(payloadJson != null ? payloadJson : "{}");
                    act.getBridge().getWebView().evaluateJavascript(
                        "window.onNativeTelemetryTick && window.onNativeTelemetryTick(" + quoted + ");",
                        null
                    );
                } catch (Throwable ignored) {}
            }
        });
    }

    public static void pushCacheSweepProgress(final String payloadJson) {
        final MainActivity act = activeInstance.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        act.notifyWebCallback("onNativeCacheSweepProgress", payloadJson);
    }

    public static void pushCacheSweepDone(final String payloadJson) {
        final MainActivity act = activeInstance.get();
        if (act == null || act.isFinishing() || act.isDestroyed()) return;
        act.notifyWebCallback("onNativeCacheSweepDone", payloadJson);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<MainActivity>(this);
        captureOpenTabIntent(getIntent());

        // İzleme açıksa arka plan servisini otomatik başlat
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject s = PilStorage.getSettings(getApplicationContext());
                if (s == null || s.optBoolean("monitorEnabled", true)) {
                    PilMonitorService.startMonitor(getApplicationContext());
                }
            }
        });

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new NativeBridge(), "PilNative");

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView != null) {
                    webView.evaluateJavascript("window.handleNativeBack && window.handleNativeBack()", new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (!"true".equals(value)) {
                                finish();
                            }
                        }
                    });
                } else {
                    finish();
                }
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureOpenTabIntent(intent);
    }

    private void captureOpenTabIntent(Intent intent) {
        if (intent == null) return;
        String tab = intent.getStringExtra("open_tab");
        if (tab != null && !tab.isEmpty()) {
            pendingOpenTab = tab;
            intent.removeExtra("open_tab");
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        activeInstance = new WeakReference<MainActivity>(this);
        PilMonitorService.setUiVisible(true);
        notifyWebCallback("onNativeAppVisibility", "true");
        notifyWebCallback("onNativePermissionsUpdated", buildPermissionsJson());
        if (pendingOpenTab != null) {
            String target = pendingOpenTab;
            pendingOpenTab = null;
            notifyWebCallback("onNativeOpenTab", target);
        }
        PilMonitorService svc = PilMonitorService.getInstance();
        if (svc != null) {
            svc.applyOverlayPreference();
        }
    }

    @Override
    public void onPause() {
        PilMonitorService.setUiVisible(false);
        notifyWebCallback("onNativeAppVisibility", "false");
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        notifyWebCallback("onNativePermissionsUpdated", buildPermissionsJson());
    }

    @Override
    public void onDestroy() {
        PilMonitorService.setUiVisible(false);
        if (activeInstance.get() == this) {
            activeInstance = new WeakReference<MainActivity>(null);
        }
        super.onDestroy();
    }

    private class NativeBridge {

        @JavascriptInterface
        public String getLiveTelemetry() {
            PilMonitorService svc = PilMonitorService.getInstance();
            if (svc != null) {
                return svc.buildTelemetryPayloadJson();
            }
            JSONObject fallback = new JSONObject();
            try {
                JSONObject state = PilStorage.loadStateObject(MainActivity.this);
                JSONObject s = state.optJSONObject("settings");
                if (s == null) s = PilStorage.defaultSettings();
                JSONObject snap = BatteryReader.readBatterySnapshot(
                    MainActivity.this,
                    s.optString("polarityMode", "auto"),
                    s.optBoolean("dualCell", false),
                    s.optDouble("customDesignMah", 0.0)
                );
                fallback.put("snapshot", snap);
                fallback.put("serviceRunning", PilMonitorService.isRunning());
                fallback.put("overlayActive", false);
                fallback.put("state", state);
            } catch (Throwable ignored) {}
            return fallback.toString();
        }

        @JavascriptInterface
        public String getDeviceDiagnostics() {
            return BatteryReader.readDeviceDiagnosticsJson(MainActivity.this);
        }

        @JavascriptInterface
        public String getSysfsDump() {
            return BatteryReader.readSysfsDumpJson(MainActivity.this);
        }

        @JavascriptInterface
        public String getAppUsage(int rangeHours) {
            JSONObject state = PilStorage.loadStateObject(MainActivity.this);
            double drainMa = state.optDouble("screenOnDrainMa", 0.0);
            JSONObject s = state.optJSONObject("settings");
            double customDesign = s != null ? s.optDouble("customDesignMah", 0.0) : 0.0;
            double designMah = customDesign > 200 ? customDesign : BatteryReader.readDesignCapacityMah(MainActivity.this);
            return BatteryReader.readAppUsageJson(MainActivity.this, rangeHours, drainMa, designMah);
        }

        @JavascriptInterface
        public String loadState() {
            return PilStorage.loadStateObject(MainActivity.this).toString();
        }

        @JavascriptInterface
        public boolean saveSettings(final String settingsJson) {
            boolean ok = PilStorage.updateSettings(MainActivity.this, settingsJson);
            if (ok) {
                final boolean calibChanged = settingsJson != null
                    && (settingsJson.contains("\"dualCell\"") || settingsJson.contains("\"polarityMode\""));
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        JSONObject s = PilStorage.getSettings(MainActivity.this);
                        if (s != null) {
                            if (s.optBoolean("monitorEnabled", true)) {
                                PilMonitorService.startMonitor(MainActivity.this);
                                PilMonitorService.rescheduleNow();
                                if (calibChanged) {
                                    PilMonitorService.resetCalibrationPeaks();
                                }
                            } else {
                                PilMonitorService.stopMonitor(MainActivity.this);
                            }
                            PilMonitorService.syncOverlay(MainActivity.this);
                        }
                    }
                });
            }
            return ok;
        }

        @JavascriptInterface
        public boolean saveBenchmarks(String benchmarksJson) {
            return PilStorage.saveBenchmarks(MainActivity.this, benchmarksJson);
        }

        @JavascriptInterface
        public boolean clearHistory() {
            return PilStorage.clearHistory(MainActivity.this);
        }

        @JavascriptInterface
        public String getPermissionsStatus() {
            return buildPermissionsJson();
        }

        @JavascriptInterface
        public void requestCorePermissions() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    List<String> needed = new ArrayList<String>();
                    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.POST_NOTIFICATIONS);
                    }
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.READ_PHONE_STATE);
                    }
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
                    }
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.ACCESS_COARSE_LOCATION);
                    }
                    if (!needed.isEmpty()) {
                        ActivityCompat.requestPermissions(MainActivity.this, needed.toArray(new String[0]), REQ_CORE_PERMS);
                    } else {
                        notifyWebCallback("onNativePermissionsUpdated", buildPermissionsJson());
                    }
                }
            });
        }

        @JavascriptInterface
        @SuppressLint("BatteryLife")
        public void openBatteryOptSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (Build.VERSION.SDK_INT >= 23) {
                            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                            i.setData(Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                            return;
                        }
                    } catch (Throwable ignored) {}
                    try {
                        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openUsageAccessSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                        return;
                    } catch (Throwable ignored) {}
                    try {
                        startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openOverlaySettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 23) {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                            startActivity(i);
                            return;
                        } catch (Throwable ignored) {}
                    }
                    openAppDetailsSettings();
                }
            });
        }

        @JavascriptInterface
        public void openSystemBatterySettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Intent.ACTION_POWER_USAGE_SUMMARY));
                    } catch (Throwable ignored) {
                        openAppDetailsSettings();
                    }
                }
            });
        }

        @JavascriptInterface
        public void openAppDetailsSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void testAlarm() {
            try {
                Intent i = new Intent(MainActivity.this, PilMonitorService.class);
                i.setAction(PilMonitorService.ACTION_TEST_ALARM);
                if (Build.VERSION.SDK_INT >= 26) {
                    ContextCompat.startForegroundService(MainActivity.this, i);
                } else {
                    startService(i);
                }
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public boolean shareTextReport(final String filename, final String content, final String mimeType) {
            try {
                File f = PilStorage.writeExportFile(MainActivity.this, filename, content);
                if (f == null || !f.exists()) return false;
                final Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType(mimeType != null && !mimeType.isEmpty() ? mimeType : "text/plain");
                            share.putExtra(Intent.EXTRA_SUBJECT, "Pil Doktoru Pro Teşhis Raporu");
                            share.putExtra(Intent.EXTRA_STREAM, uri);
                            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            startActivity(Intent.createChooser(share, "Raporu Paylaş / Kaydet"));
                        } catch (Throwable ignored) {}
                    }
                });
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @JavascriptInterface
        public void copyToClipboard(final String text) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(ClipData.newPlainText("Pil Doktoru Pro", text));
                        }
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void hapticTick() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (getBridge() != null && getBridge().getWebView() != null) {
                            getBridge().getWebView().performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        }
                    } catch (Throwable ignored) {}
                }
            });
        }

        // === YÖNETİM ODASI (v1.2.0) ===

        @JavascriptInterface
        public void runSmartRamCleanup() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = CommandCenterEngine.runSmartRamCleanup(
                        getApplicationContext(),
                        false,
                        new CommandCenterEngine.FlowListener() {
                            @Override
                            public void onStep(int step, int total, String message, String tone) {
                                try {
                                    JSONObject ev = new JSONObject();
                                    ev.put("step", step);
                                    ev.put("total", total);
                                    ev.put("message", message);
                                    ev.put("tone", tone);
                                    ev.put("ts", System.currentTimeMillis());
                                    notifyWebCallback("onNativeFlowStep", ev.toString());
                                } catch (Throwable ignored) {}
                            }
                        }
                    );
                    PilWidgetProvider.updateAllWidgets(getApplicationContext(), null);
                    notifyWebCallback("onNativeRamCleanupDone", res.toString());
                }
            });
        }

        @JavascriptInterface
        public String killAppBackground(String pkg) {
            String out = CommandCenterEngine.killSingleAppBackgroundJson(MainActivity.this, pkg);
            PilWidgetProvider.updateAllWidgets(getApplicationContext(), null);
            return out;
        }

        @JavascriptInterface
        public void openAppSettings(final String pkg) {
            if (pkg == null || pkg.isEmpty()) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
                        startActivity(i);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void uninstallApp(final String pkg) {
            if (pkg == null || pkg.isEmpty() || pkg.equals(getPackageName())) return;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
                        startActivity(i);
                    } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public String getLiveProcessFlow(int minutesBack) {
            return CommandCenterEngine.readLiveProcessFlowJson(MainActivity.this, minutesBack);
        }

        @JavascriptInterface
        public void startAppCacheAudit() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    String json = CommandCenterEngine.readAppCacheAuditJson(getApplicationContext());
                    notifyWebCallback("onNativeCacheAuditDone", json);
                }
            });
        }

        @JavascriptInterface
        public long clearOwnAppCache() {
            return CommandCenterEngine.clearOwnTempCache(MainActivity.this);
        }

        @JavascriptInterface
        public String getQuickControlStates() {
            return CommandCenterEngine.readQuickControlStatesJson(MainActivity.this);
        }

        @JavascriptInterface
        public boolean saveWhitelist(String whitelistJson) {
            return PilStorage.saveWhitelist(MainActivity.this, whitelistJson);
        }

        @JavascriptInterface
        public void refreshWidget() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    PilWidgetProvider.updateAllWidgets(getApplicationContext(), null);
                }
            });
        }

        @JavascriptInterface
        public void openSystemSetting(final String kind) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String action = Settings.ACTION_SETTINGS;
                        if ("display".equals(kind)) action = Settings.ACTION_DISPLAY_SETTINGS;
                        else if ("battery_saver".equals(kind)) action = Settings.ACTION_BATTERY_SAVER_SETTINGS;
                        else if ("wifi".equals(kind)) action = Settings.ACTION_WIFI_SETTINGS;
                        else if ("bluetooth".equals(kind)) action = Settings.ACTION_BLUETOOTH_SETTINGS;
                        else if ("location".equals(kind)) action = Settings.ACTION_LOCATION_SOURCE_SETTINGS;
                        else if ("storage".equals(kind)) action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS;
                        else if ("battery_usage".equals(kind)) action = Intent.ACTION_POWER_USAGE_SUMMARY;
                        else if ("battery_opt".equals(kind)) action = Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS;
                        startActivity(new Intent(action));
                    } catch (Throwable ignored) {
                        try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch (Throwable ignored2) {}
                    }
                }
            });
        }

        // === TARAYICISIZ UYGULAMA İÇİ GÜNCELLEYİCİ (v1.3.0) ===

        @JavascriptInterface
        public String getAppVersionJson() {
            return AppUpdater.getAppVersionJson(MainActivity.this);
        }

        @JavascriptInterface
        public void checkAppUpdate() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = AppUpdater.checkForUpdate(getApplicationContext());
                    notifyWebCallback("onNativeUpdateChecked", res.toString());
                }
            });
        }

        @JavascriptInterface
        public void downloadAndInstallUpdate(final String downloadUrl, final String fileName) {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = AppUpdater.downloadAndInstall(
                        MainActivity.this,
                        downloadUrl,
                        fileName,
                        new AppUpdater.ProgressListener() {
                            @Override
                            public void onProgress(int pct, long downloadedBytes, long totalBytes, String statusText) {
                                try {
                                    JSONObject ev = new JSONObject();
                                    ev.put("pct", pct);
                                    ev.put("downloadedBytes", downloadedBytes);
                                    ev.put("totalBytes", totalBytes);
                                    ev.put("status", statusText);
                                    notifyWebCallback("onNativeUpdateProgress", ev.toString());
                                } catch (Throwable ignored) {}
                            }
                        }
                    );
                    notifyWebCallback("onNativeUpdateDone", res.toString());
                }
            });
        }

        @JavascriptInterface
        public String installCachedUpdate() {
            return AppUpdater.installCachedApk(MainActivity.this).toString();
        }

        @JavascriptInterface
        public void openInstallUnknownAppsSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 26) {
                        try {
                            Intent i = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName())
                            );
                            startActivity(i);
                            return;
                        } catch (Throwable ignored) {}
                    }
                    openAppDetailsSettings();
                }
            });
        }

        // === SEÇMELİ GÜVENLİ TEK-TIK ÖNBELLEK ASİSTANI (v1.4.0) ===

        @JavascriptInterface
        public boolean isCacheAssistantEnabled() {
            return CacheCleanerAccessibilityService.isEnabled(MainActivity.this);
        }

        @JavascriptInterface
        public String getCacheSweepStatusJson() {
            return CacheCleanerAccessibilityService.getStatusJson(MainActivity.this);
        }

        @JavascriptInterface
        public void openAccessibilitySettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    } catch (Throwable ignored) {
                        openAppDetailsSettings();
                    }
                }
            });
        }

        @JavascriptInterface
        public String startBulkCacheClean(String targetsJson) {
            return CacheCleanerAccessibilityService.startSweep(MainActivity.this, targetsJson).toString();
        }

        @JavascriptInterface
        public void stopBulkCacheClean() {
            CacheCleanerAccessibilityService.stopSweep(MainActivity.this);
        }
    }

    private String buildPermissionsJson() {
        JSONObject obj = new JSONObject();
        try {
            boolean notifications = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
            boolean phoneState = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
            boolean location = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
            boolean usageStats = BatteryReader.hasUsageStatsPermission(this);
            boolean overlay = FloatingHudManager.canDraw(this);
            boolean installPackages = AppUpdater.canInstallPackages(this);
            boolean accessibilityCache = CacheCleanerAccessibilityService.isEnabled(this);
            boolean batteryIgnored = true;
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                batteryIgnored = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            }

            obj.put("notifications", notifications);
            obj.put("batteryIgnored", batteryIgnored);
            obj.put("usageStats", usageStats);
            obj.put("overlay", overlay);
            obj.put("installPackages", installPackages);
            obj.put("accessibilityCache", accessibilityCache);
            obj.put("phoneState", phoneState);
            obj.put("location", location);
            obj.put("serviceRunning", PilMonitorService.isRunning());
            obj.put("sdkInt", Build.VERSION.SDK_INT);
            obj.put("manufacturer", Build.MANUFACTURER != null ? Build.MANUFACTURER : "");
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    private void notifyWebCallback(final String fnName, final String payload) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (getBridge() == null || getBridge().getWebView() == null) return;
                    String quoted = JSONObject.quote(payload != null ? payload : "");
                    getBridge().getWebView().evaluateJavascript(
                        "window." + fnName + " && window." + fnName + "(" + quoted + ");",
                        null
                    );
                } catch (Throwable ignored) {}
            }
        });
    }
}
