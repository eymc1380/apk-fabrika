package com.erhan.adimsayar;

import android.Manifest;
import android.annotation.SuppressLint;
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
import android.os.PowerManager;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.WindowManager;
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
 * Adım Sayar Pro — Ana Activity ve Native JS Köprüsü (window.StepNative).
 */
public class MainActivity extends BridgeActivity {
    private static final int REQ_STEP_PERMS = 5101;
    private static WeakReference<MainActivity> activeInstance = new WeakReference<MainActivity>(null);
    private final ExecutorService bgExecutor = Executors.newCachedThreadPool();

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
                        "window.onNativeStepTick && window.onNativeStepTick(" + quoted + ");",
                        null
                    );
                } catch (Throwable ignored) {}
            }
        });
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<MainActivity>(this);

        // Arka plan adım izleme servisini başlat
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                JSONObject s = StepStorage.getSettings(getApplicationContext());
                if (s == null || s.optBoolean("serviceEnabled", true)) {
                    StepTrackerService.startTracker(getApplicationContext());
                }
            }
        });

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new StepBridge(), "StepNative");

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
    public void onResume() {
        super.onResume();
        activeInstance = new WeakReference<MainActivity>(this);
        StepTrackerService.setUiVisible(true);
        notifyWebCallback("onNativeAppVisibility", "true");
        notifyWebCallback("onNativePermissionsUpdated", buildPermissionsJson());
    }

    @Override
    public void onPause() {
        StepTrackerService.setUiVisible(false);
        notifyWebCallback("onNativeAppVisibility", "false");
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        notifyWebCallback("onNativePermissionsUpdated", buildPermissionsJson());
        // Aktivite izni yeni verildiyse donanım adım sensörünü hemen yeniden bağla
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                StepTrackerService svc = StepTrackerService.getInstance();
                if (svc != null) {
                    svc.reloadSensorAndSettings();
                } else {
                    StepTrackerService.startTracker(getApplicationContext());
                }
            }
        });
    }

    @Override
    public void onDestroy() {
        StepTrackerService.setUiVisible(false);
        if (activeInstance.get() == this) {
            activeInstance = new WeakReference<MainActivity>(null);
        }
        super.onDestroy();
    }

    private class StepBridge {

        @JavascriptInterface
        public String getLivePayload() {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) {
                return svc.buildLivePayloadJson();
            }
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public String toggleStopwatch() {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) return svc.toggleStopwatchSync();
            StepTrackerService.sendAction(MainActivity.this, StepTrackerService.ACTION_SW_TOGGLE);
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public String startStopwatch() {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) return svc.startStopwatchSync();
            StepTrackerService.sendAction(MainActivity.this, StepTrackerService.ACTION_SW_START);
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public String pauseStopwatch() {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) return svc.pauseStopwatchSync();
            StepTrackerService.sendAction(MainActivity.this, StepTrackerService.ACTION_SW_PAUSE);
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public String addLap(String label) {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) return svc.lapStopwatchSync(label);
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public String resetStopwatch(boolean saveSession, String note) {
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) return svc.resetStopwatchSync(saveSession, note);
            return buildFallbackPayloadJson();
        }

        @JavascriptInterface
        public boolean saveSettings(String settingsJson) {
            boolean ok = StepStorage.updateSettings(MainActivity.this, settingsJson);
            if (ok) {
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        JSONObject s = StepStorage.getSettings(MainActivity.this);
                        if (s != null && s.optBoolean("serviceEnabled", true)) {
                            StepTrackerService.startTracker(MainActivity.this);
                            StepTrackerService svc = StepTrackerService.getInstance();
                            if (svc != null) svc.reloadSensorAndSettings();
                        } else {
                            StepTrackerService.stopTracker(MainActivity.this);
                        }
                        StepWidgetProvider.updateAllWidgets(getApplicationContext());
                        StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
                    }
                });
            }
            return ok;
        }

        @JavascriptInterface
        public String setManualRecord(int steps, double km, String dateStr) {
            StepStorage.setManualRecord(MainActivity.this, steps, km, dateStr);
            StepWidgetProvider.updateAllWidgets(getApplicationContext());
            StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
            return getLivePayload();
        }

        @JavascriptInterface
        public String setWaterGlasses(int glasses) {
            StepStorage.setWaterGlasses(MainActivity.this, glasses);
            return getLivePayload();
        }

        @JavascriptInterface
        public String adjustTodaySteps(int deltaSteps) {
            StepStorage.adjustTodaySteps(MainActivity.this, deltaSteps);
            StepWidgetProvider.updateAllWidgets(getApplicationContext());
            StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
            StepTrackerService svc = StepTrackerService.getInstance();
            if (svc != null) svc.reloadSensorAndSettings();
            return getLivePayload();
        }

        @JavascriptInterface
        public boolean clearSessions() {
            return StepStorage.clearSessions(MainActivity.this);
        }

        @JavascriptInterface
        public String exportFullBackupJson() {
            return StepStorage.cloneStateSnapshot(MainActivity.this).toString();
        }

        @JavascriptInterface
        public boolean importBackupJson(String backupJson) {
            boolean ok = StepStorage.importBackupJson(MainActivity.this, backupJson);
            if (ok) {
                StepWidgetProvider.updateAllWidgets(getApplicationContext());
                StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
                StepTrackerService svc = StepTrackerService.getInstance();
                if (svc != null) svc.reloadSensorAndSettings();
            }
            return ok;
        }

        @JavascriptInterface
        public boolean requestPinWidget(final String kind) {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    AppWidgetManager awm = AppWidgetManager.getInstance(MainActivity.this);
                    if (awm != null && awm.isRequestPinAppWidgetSupported()) {
                        Class<?> cls = "compact".equals(kind) ? StepCompactWidgetProvider.class : StepWidgetProvider.class;
                        ComponentName provider = new ComponentName(MainActivity.this, cls);
                        return awm.requestPinAppWidget(provider, null, null);
                    }
                }
            } catch (Throwable ignored) {}
            return false;
        }

        @JavascriptInterface
        public void refreshWidgets() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    StepWidgetProvider.updateAllWidgets(getApplicationContext());
                    StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
                }
            });
        }

        @JavascriptInterface
        public void setKeepScreenOn(final boolean keepOn) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (keepOn) {
                            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        } else {
                            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        }
                    } catch (Throwable ignored) {}
                }
            });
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
                    if (Build.VERSION.SDK_INT >= 29
                        && ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.ACTIVITY_RECOGNITION)
                            != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.ACTIVITY_RECOGNITION);
                    }
                    if (Build.VERSION.SDK_INT >= 33
                        && ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        needed.add(Manifest.permission.POST_NOTIFICATIONS);
                    }
                    if (!needed.isEmpty()) {
                        ActivityCompat.requestPermissions(MainActivity.this, needed.toArray(new String[0]), REQ_STEP_PERMS);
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
        public boolean shareTextReport(final String filename, final String content, final String mimeType) {
            try {
                File f = StepStorage.writeExportFile(MainActivity.this, filename, content);
                if (f == null || !f.exists()) return false;
                final Uri uri = FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", f);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent share = new Intent(Intent.ACTION_SEND);
                            share.setType(mimeType != null && !mimeType.isEmpty() ? mimeType : "text/plain");
                            share.putExtra(Intent.EXTRA_SUBJECT, "Adım Sayar Pro Raporu");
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
                            cm.setPrimaryClip(ClipData.newPlainText("Adım Sayar Pro", text));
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

        // === TARAYICISIZ UYGULAMA İÇİ GÜNCELLEYİCİ ===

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
    }

    private String buildFallbackPayloadJson() {
        JSONObject out = new JSONObject();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                StepStorage.rolloverDayIfNeededLocked(st);
                StepStorage.recomputeRecordsLocked(st);
                JSONObject settings = st.optJSONObject("settings");
                JSONObject today = st.optJSONObject("today");
                JSONObject records = st.optJSONObject("records");
                JSONObject sw = st.optJSONObject("stopwatch");
                JSONObject sensor = st.optJSONObject("sensor");
                double stride = StepStorage.computeStrideCm(settings);
                int steps = today.optInt("steps", 0);
                double km = StepStorage.stepsToKm(steps, stride);
                int goal = Math.max(500, settings.optInt("dailyGoal", 10000));
                int prevRec = today.optInt("dayStartRecordSteps", 0);
                boolean hasPrior = prevRec > 0;
                int remRec = hasPrior ? Math.max(0, (prevRec + 1) - steps) : 0;

                JSONObject live = new JSONObject();
                live.put("nowMs", System.currentTimeMillis());
                live.put("serviceRunning", StepTrackerService.isRunning());
                live.put("sensorType", sensor != null ? sensor.optString("activeSensorType", "NONE") : "NONE");
                live.put("sensorName", sensor != null ? sensor.optString("activeSensorName", "Sensör") : "Sensör");
                live.put("hasActivityPermission", StepTrackerService.hasActivityRecognitionPermission(this));
                live.put("strideCm", stride);
                live.put("todaySteps", steps);
                live.put("todayKm", Math.round(km * 1000.0) / 1000.0);
                live.put("todayCalories", StepStorage.estimateCalories(steps, km, settings.optInt("weightKg", 75), today.optLong("activeMs", 0L)));
                live.put("dailyGoal", goal);
                live.put("goalRemaining", Math.max(0, goal - steps));
                live.put("goalPercent", Math.min(100.0, Math.round((steps * 1000.0) / goal) / 10.0));
                live.put("bestDaySteps", records.optInt("bestDaySteps", 0));
                live.put("bestDayKm", records.optDouble("bestDayKm", 0.0));
                live.put("bestDayDate", records.optString("bestDayDate", ""));
                live.put("prevRecordSteps", prevRec);
                live.put("prevRecordKm", today.optDouble("dayStartRecordKm", 0.0));
                live.put("hasPriorRecord", hasPrior);
                live.put("recordBrokenToday", hasPrior && steps > prevRec);
                live.put("remainingToRecord", remRec);
                live.put("remainingKmToRecord", Math.round(StepStorage.stepsToKm(remRec, stride) * 1000.0) / 1000.0);
                live.put("recordMarginSteps", (hasPrior && steps > prevRec) ? (steps - prevRec) : 0);
                live.put("liveCadence", 0);
                live.put("liveSpeedKmh", 0.0);
                live.put("isWalkingNow", false);
                live.put("swRunning", sw.optBoolean("running", false));
                live.put("swPausedByAuto", sw.optBoolean("pausedByAuto", false));
                live.put("swAutoStarted", sw.optBoolean("autoStarted", false));
                live.put("swElapsedMs", StepTrackerService.computeStopwatchElapsedMsLocked(sw, System.currentTimeMillis()));
                live.put("swSteps", sw.optInt("steps", 0));
                live.put("swKm", sw.optDouble("distanceKm", 0.0));
                live.put("swSpeedKmh", 0.0);
                live.put("swPaceMinPerKm", 0.0);

                out.put("live", live);
                out.put("state", new JSONObject(st.toString()));
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private String buildPermissionsJson() {
        JSONObject obj = new JSONObject();
        try {
            boolean activity = StepTrackerService.hasActivityRecognitionPermission(this);
            boolean notifications = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
            boolean installPackages = AppUpdater.canInstallPackages(this);
            boolean batteryIgnored = true;
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                batteryIgnored = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            boolean canPinWidget = false;
            if (Build.VERSION.SDK_INT >= 26) {
                AppWidgetManager awm = AppWidgetManager.getInstance(this);
                canPinWidget = awm != null && awm.isRequestPinAppWidgetSupported();
            }

            obj.put("activityRecognition", activity);
            obj.put("notifications", notifications);
            obj.put("batteryIgnored", batteryIgnored);
            obj.put("installPackages", installPackages);
            obj.put("canPinWidget", canPinWidget);
            obj.put("serviceRunning", StepTrackerService.isRunning());
            obj.put("sdkInt", Build.VERSION.SDK_INT);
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
