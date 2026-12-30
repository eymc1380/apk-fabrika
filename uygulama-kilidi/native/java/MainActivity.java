package com.erhan.uygulamakilidi;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Base64;
import android.util.LruCache;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.biometric.BiometricManager;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Uygulama Kilidi Pro — Ana Activity ve Native JS Köprüsü (window.LockNative).
 */
public class MainActivity extends BridgeActivity {
    private static final int REQ_PERMS = 6201;
    private static WeakReference<MainActivity> activeInstance = new WeakReference<>(null);
    private final ExecutorService bgExecutor = Executors.newCachedThreadPool();
    private final LruCache<String, String> iconCache = new LruCache<>(240);

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<>(this);

        if (LockStorage.isSetupComplete(this)) {
            AppLockMonitorService.startService(this);
        }

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new LockBridge(), "LockNative");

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
        activeInstance = new WeakReference<>(this);

        // Kurulum tamamlandıysa kendi yönetim panelimizi de parmak izi/PIN ile koru
        if (LockStorage.isSetupComplete(this)) {
            JSONObject s = LockStorage.getSettings(this);
            if (s.optBoolean("protectSelf", true) && !LockStorage.isSelfUnlocked()) {
                Intent i = new Intent(this, LockScreenActivity.class);
                i.putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, getPackageName());
                i.putExtra(LockScreenActivity.EXTRA_TARGET_NAME, "Uygulama Kilidi Pro");
                i.putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_UNLOCK_SELF);
                i.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                startActivity(i);
            } else {
                // Oturum aktifken zamanlayıcıyı tazele (izin ekranlarından dönünce tekrar kilitlemez)
                LockStorage.markSelfUnlocked();
            }
        }

        notifyWeb("onNativeStatusUpdated", buildStatusJson());
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        notifyWeb("onNativeStatusUpdated", buildStatusJson());
    }

    @Override
    public void onDestroy() {
        if (activeInstance.get() == this) {
            activeInstance = new WeakReference<>(null);
        }
        super.onDestroy();
    }

    private void notifyWeb(final String fnName, final String jsonPayload) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (getBridge() == null || getBridge().getWebView() == null) return;
                    String quoted = JSONObject.quote(jsonPayload != null ? jsonPayload : "{}");
                    getBridge().getWebView().evaluateJavascript(
                        "window." + fnName + " && window." + fnName + "(" + quoted + ");",
                        null
                    );
                } catch (Throwable ignored) {}
            }
        });
    }

    private Set<String> detectInstallerPackages() {
        Set<String> out = new HashSet<>();
        // Bilinen tüm Android & Samsung Paket Yükleyicileri
        String[] known = new String[] {
            "com.samsung.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.oplus.appdetail"
        };
        PackageManager pm = getPackageManager();
        for (String pkg : known) {
            try {
                pm.getApplicationInfo(pkg, 0);
                out.add(pkg);
            } catch (Throwable ignored) {}
        }
        // APK dosyası veya INSTALL_PACKAGE intent'ini karşılayan tüm sistem yükleyicilerini dinamik keşfet
        try {
            Intent apkIntent = new Intent(Intent.ACTION_VIEW);
            apkIntent.setDataAndType(Uri.parse("content://example/test.apk"), "application/vnd.android.package-archive");
            List<ResolveInfo> resolved = pm.queryIntentActivities(apkIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        String p = ri.activityInfo.packageName;
                        if (!p.equals(getPackageName())) out.add(p);
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            Intent instIntent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            instIntent.setData(Uri.parse("package:com.example.dummy"));
            List<ResolveInfo> resolved = pm.queryIntentActivities(instIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        String p = ri.activityInfo.packageName;
                        if (!p.equals(getPackageName())) out.add(p);
                    }
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private Set<String> detectStoreAndSettingsPackages() {
        Set<String> out = new HashSet<>();
        String[] known = new String[] {
            "com.android.vending",
            "com.sec.android.app.samsungapps",
            "com.android.settings"
        };
        PackageManager pm = getPackageManager();
        for (String pkg : known) {
            try {
                pm.getApplicationInfo(pkg, 0);
                out.add(pkg);
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private String classifyApp(String pkg, String lowerName, boolean isSystem, boolean isInstaller) {
        String p = pkg.toLowerCase(Locale.US);
        if (isInstaller || p.equals("com.android.vending") || p.equals("com.sec.android.app.samsungapps") || p.equals("com.android.settings")) {
            return "installer";
        }
        if (p.contains("whatsapp") || p.contains("telegram") || p.contains("instagram")
            || p.contains("facebook") || p.contains("twitter") || p.contains("tiktok")
            || p.contains("snapchat") || p.contains("discord") || p.contains("messenger")
            || p.contains("messaging") || p.contains("mms") || p.contains("signal")
            || p.contains("viber") || p.contains("bip") || p.contains("mail") || p.contains("gmail")) {
            return "social";
        }
        if (p.contains("bank") || p.contains("garanti") || p.contains("isbank") || p.contains("akbank")
            || p.contains("ziraat") || p.contains("yapikredi") || p.contains("vakif") || p.contains("halkbank")
            || p.contains("qnb") || p.contains("enpara") || p.contains("papara") || p.contains("denizbank")
            || p.contains("teb") || p.contains("ing") || p.contains("kuveyt") || p.contains("finans")
            || p.contains("pay") || p.contains("wallet") || p.contains("binance") || p.contains("btcturk")
            || p.contains("paribu") || p.contains("midas") || lowerName.contains("banka") || lowerName.contains("mobil şube")) {
            return "finance";
        }
        if (p.contains("gallery") || p.contains("photos") || p.contains("camera") || p.contains("myfiles")
            || p.contains("documentsui") || p.contains("drive") || p.contains("notes") || p.contains("keep")
            || p.contains("video") || p.contains("album") || lowerName.contains("galeri") || lowerName.contains("dosyalar")) {
            return "media";
        }
        if (isSystem) {
            return "system";
        }
        return "user";
    }

    private String buildStatusJson() {
        JSONObject obj = new JSONObject();
        try {
            Context ctx = getApplicationContext();
            boolean bioOk = false;
            String bioText = "Cihazda parmak izi/biyometri desteklenmiyor";
            try {
                BiometricManager bm = BiometricManager.from(ctx);
                int r = bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | BiometricManager.Authenticators.BIOMETRIC_WEAK
                );
                if (r == BiometricManager.BIOMETRIC_SUCCESS) {
                    bioOk = true;
                    bioText = "Parmak izi hazır ve aktif";
                } else if (r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) {
                    bioText = "Telefon ayarlarından en az 1 parmak izi kaydedin";
                } else if (r == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) {
                    bioText = "Biyometrik donanım bulunamadı";
                } else {
                    bioText = "Biyometrik sensör şu an kullanılamıyor";
                }
            } catch (Throwable ignored) {}

            boolean overlayGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx);
            boolean usageGranted = AppLockMonitorService.hasUsageStatsPermission(ctx);
            boolean accRunning = AppLockAccessibilityService.isRunning();
            boolean batteryIgnored = true;
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                batteryIgnored = pm == null || pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
            }
            boolean cameraGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            boolean notifGranted = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;

            Set<String> locked = LockStorage.getLockedApps(ctx);
            Set<String> installers = detectInstallerPackages();
            boolean allInstallersLocked = !installers.isEmpty();
            for (String ip : installers) {
                if (!locked.contains(ip)) {
                    allInstallersLocked = false;
                    break;
                }
            }
            boolean settingsLocked = locked.contains("com.android.settings");
            boolean playStoreLocked = locked.contains("com.android.vending");
            boolean galaxyStoreLocked = locked.contains("com.sec.android.app.samsungapps");

            obj.put("setupComplete", LockStorage.isSetupComplete(ctx));
            obj.put("hasPin", LockStorage.hasPin(ctx));
            obj.put("hasPattern", LockStorage.hasPattern(ctx));
            obj.put("hasRecovery", LockStorage.hasRecoveryQuestion(ctx));
            obj.put("recoveryQuestion", LockStorage.getRecoveryQuestion(ctx));
            obj.put("biometricAvailable", bioOk);
            obj.put("biometricStatusText", bioText);
            obj.put("overlayGranted", overlayGranted);
            obj.put("usageStatsGranted", usageGranted);
            obj.put("accessibilityActive", accRunning);
            obj.put("batteryIgnored", batteryIgnored);
            obj.put("cameraGranted", cameraGranted);
            obj.put("notifGranted", notifGranted);
            obj.put("lockedCount", locked.size());
            obj.put("installerCount", installers.size());
            obj.put("installerPackages", new JSONArray(installers));
            obj.put("installersLocked", allInstallersLocked);
            obj.put("settingsLocked", settingsLocked);
            obj.put("playStoreLocked", playStoreLocked);
            obj.put("galaxyStoreLocked", galaxyStoreLocked);
            obj.put("settings", LockStorage.getSettings(ctx));
            obj.put("versionName", AppUpdater.getInstalledVersionName(ctx));
            obj.put("versionCode", AppUpdater.getInstalledVersionCode(ctx));
            obj.put("canInstallUpdates", AppUpdater.canInstallPackages(ctx));
            obj.put("intruderPhotoCount", LockStorage.listIntruderPhotos(ctx).size());
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    private String drawableToBase64(Drawable d) {
        if (d == null) return "";
        try {
            int size = 72;
            Bitmap bmp;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                Bitmap orig = ((BitmapDrawable) d).getBitmap();
                bmp = Bitmap.createScaledBitmap(orig, size, size, true);
            } else {
                bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bmp);
                d.setBounds(0, 0, canvas.getWidth(), canvas.getHeight());
                d.draw(canvas);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 85, baos);
            return "data:image/png;base64," + Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private class LockBridge {

        @JavascriptInterface
        public String getStatus() {
            return buildStatusJson();
        }

        @JavascriptInterface
        public String completeSetup(String pin, String pattern, String authMode, String recoveryQ, String recoveryA) {
            JSONObject res = new JSONObject();
            try {
                boolean savedAny = false;
                if (pin != null && pin.trim().length() >= 4) {
                    LockStorage.savePin(MainActivity.this, pin.trim());
                    savedAny = true;
                }
                if (pattern != null && pattern.trim().split("-").length >= 4) {
                    LockStorage.savePattern(MainActivity.this, pattern.trim());
                    savedAny = true;
                }
                if (!savedAny) {
                    res.put("ok", false);
                    res.put("error", "En az 4 haneli PIN veya 4 noktalı Desen belirleyin.");
                    return res.toString();
                }
                if (recoveryQ != null && !recoveryQ.trim().isEmpty() && recoveryA != null && !recoveryA.trim().isEmpty()) {
                    LockStorage.saveRecoveryQuestion(MainActivity.this, recoveryQ.trim(), recoveryA.trim());
                }
                JSONObject patch = new JSONObject();
                patch.put("authMode", "pattern".equals(authMode) ? "pattern" : "pin");
                patch.put("protectionEnabled", true);
                LockStorage.updateSettings(MainActivity.this, patch);
                LockStorage.markSelfUnlocked();

                // Servisi hemen başlat
                AppLockMonitorService.startService(MainActivity.this);
                LockWidgetProvider.refreshAllWidgets(MainActivity.this);

                res.put("ok", true);
            } catch (Throwable t) {
                try {
                    res.put("ok", false);
                    res.put("error", "Kurulum kaydedilemedi.");
                } catch (Throwable ignored) {}
            }
            return res.toString();
        }

        @JavascriptInterface
        public String updatePin(String newPin) {
            JSONObject res = new JSONObject();
            try {
                if (newPin == null || newPin.trim().length() < 4 || newPin.trim().length() > 8) {
                    res.put("ok", false);
                    res.put("error", "PIN 4 ile 8 rakam arasında olmalıdır.");
                    return res.toString();
                }
                LockStorage.savePin(MainActivity.this, newPin.trim());
                res.put("ok", true);
            } catch (Throwable ignored) {}
            return res.toString();
        }

        @JavascriptInterface
        public String updatePattern(String newPattern) {
            JSONObject res = new JSONObject();
            try {
                if (newPattern == null || newPattern.trim().split("-").length < 4) {
                    res.put("ok", false);
                    res.put("error", "Desen en az 4 noktadan oluşmalıdır.");
                    return res.toString();
                }
                LockStorage.savePattern(MainActivity.this, newPattern.trim());
                res.put("ok", true);
            } catch (Throwable ignored) {}
            return res.toString();
        }

        @JavascriptInterface
        public String saveRecovery(String question, String answer) {
            JSONObject res = new JSONObject();
            try {
                if (question == null || question.trim().isEmpty() || answer == null || answer.trim().length() < 2) {
                    res.put("ok", false);
                    res.put("error", "Geçerli bir kurtarma sorusu ve yanıtı girin.");
                    return res.toString();
                }
                LockStorage.saveRecoveryQuestion(MainActivity.this, question.trim(), answer.trim());
                res.put("ok", true);
            } catch (Throwable ignored) {}
            return res.toString();
        }

        @JavascriptInterface
        public void updateSettings(String patchJson) {
            try {
                JSONObject patch = new JSONObject(patchJson);
                LockStorage.updateSettings(MainActivity.this, patch);
                AppLockMonitorService.startService(MainActivity.this);
                AppLockMonitorService.refreshNotification(MainActivity.this);
                LockWidgetProvider.refreshAllWidgets(MainActivity.this);
                notifyWeb("onNativeStatusUpdated", buildStatusJson());
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void loadInstalledAppsAsync() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONArray arr = new JSONArray();
                    try {
                        PackageManager pm = getPackageManager();
                        Set<String> locked = LockStorage.getLockedApps(MainActivity.this);
                        Set<String> installers = detectInstallerPackages();
                        Set<String> storesAndSettings = detectStoreAndSettingsPackages();
                        List<ApplicationInfo> allApps = pm.getInstalledApplications(PackageManager.GET_META_DATA);

                        List<JSONObject> items = new ArrayList<>();
                        String myPkg = getPackageName();
                        for (ApplicationInfo ai : allApps) {
                            if (ai == null || ai.packageName == null) continue;
                            String pkg = ai.packageName;
                            if (pkg.equals(myPkg)) continue;
                            if (LockEngine.isIgnoredTransientPackage(MainActivity.this, pkg)) continue;

                            boolean isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                                && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                            boolean isUpdatedSystem = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                            boolean hasLauncher = pm.getLaunchIntentForPackage(pkg) != null;
                            boolean isInstaller = installers.contains(pkg);
                            boolean isSettings = "com.android.settings".equals(pkg);
                            boolean isImportantSystem = isInstaller || storesAndSettings.contains(pkg)
                                || pkg.contains("myfiles") || pkg.contains("documentsui")
                                || pkg.contains("gallery") || pkg.contains("dialer")
                                || pkg.contains("messaging") || pkg.contains("mms")
                                || pkg.contains("contacts") || pkg.contains("camera")
                                || pkg.contains("calendar") || pkg.contains("notes");

                            // Arayüzü olmayan çekirdek/overlay kütüphanelerini (örn. android.auto_generated_rro) filtrele,
                            // ancak gerçek uygulama, başlatılabilir sistem uygulaması, yükleyici veya önemli sistem uygulamasını mutlaka dahil et!
                            if (!hasLauncher && !isImportantSystem && (pkg.contains(".overlay") || pkg.contains(".rro") || pkg.startsWith("com.android.theme."))) {
                                continue;
                            }

                            CharSequence labelCs = pm.getApplicationLabel(ai);
                            String name = (labelCs != null && labelCs.length() > 0) ? labelCs.toString().trim() : pkg;
                            String cat = classifyApp(pkg, name.toLowerCase(Locale.forLanguageTag("tr-TR")), isSystem || isUpdatedSystem, isInstaller);

                            JSONObject item = new JSONObject();
                            item.put("pkg", pkg);
                            item.put("name", name);
                            item.put("isSystem", isSystem || isUpdatedSystem);
                            item.put("isUserApp", !isSystem && !isUpdatedSystem);
                            item.put("hasLauncher", hasLauncher);
                            item.put("isInstaller", isInstaller);
                            item.put("isSettings", isSettings);
                            item.put("isImportantSystem", isImportantSystem);
                            item.put("category", cat);
                            item.put("locked", locked.contains(pkg));
                            items.add(item);
                        }

                        Collections.sort(items, new Comparator<JSONObject>() {
                            @Override
                            public int compare(JSONObject a, JSONObject b) {
                                boolean la = a.optBoolean("locked", false);
                                boolean lb = b.optBoolean("locked", false);
                                if (la != lb) return la ? -1 : 1;
                                boolean ia = a.optBoolean("isInstaller", false);
                                boolean ib = b.optBoolean("isInstaller", false);
                                if (ia != ib) return ia ? -1 : 1;
                                return a.optString("name", "").compareToIgnoreCase(b.optString("name", ""));
                            }
                        });

                        for (JSONObject it : items) arr.put(it);
                    } catch (Throwable ignored) {}
                    notifyWeb("onNativeAppsLoaded", arr.toString());
                }
            });
        }

        @JavascriptInterface
        public void loadAppIconsBatchAsync(final String pkgsJson) {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject out = new JSONObject();
                    try {
                        JSONArray arr = new JSONArray(pkgsJson);
                        PackageManager pm = getPackageManager();
                        for (int i = 0; i < arr.length(); i++) {
                            String pkg = arr.optString(i, "");
                            if (pkg.isEmpty()) continue;
                            String cached = iconCache.get(pkg);
                            if (cached == null) {
                                try {
                                    Drawable d = pm.getApplicationIcon(pkg);
                                    cached = drawableToBase64(d);
                                    if (!cached.isEmpty()) iconCache.put(pkg, cached);
                                } catch (Throwable ignored) {
                                    cached = "";
                                }
                            }
                            if (cached != null && !cached.isEmpty()) {
                                out.put(pkg, cached);
                            }
                        }
                    } catch (Throwable ignored) {}
                    notifyWeb("onNativeIconsLoaded", out.toString());
                }
            });
        }

        @JavascriptInterface
        public boolean toggleAppLock(String pkg, boolean locked) {
            boolean res = LockStorage.toggleLockedApp(MainActivity.this, pkg, locked);
            AppLockMonitorService.refreshNotification(MainActivity.this);
            LockWidgetProvider.refreshAllWidgets(MainActivity.this);
            return res;
        }

        @JavascriptInterface
        public void setLockedAppsBatch(String pkgsJson) {
            try {
                JSONArray arr = new JSONArray(pkgsJson);
                Set<String> set = new HashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "");
                    if (!p.isEmpty()) set.add(p);
                }
                LockStorage.setLockedApps(MainActivity.this, set);
                AppLockMonitorService.refreshNotification(MainActivity.this);
                LockWidgetProvider.refreshAllWidgets(MainActivity.this);
                notifyWeb("onNativeStatusUpdated", buildStatusJson());
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public String toggleInstallerShield(boolean lockInstallers, boolean includeStores, boolean includeSettings) {
            JSONObject out = new JSONObject();
            try {
                Set<String> targets = new HashSet<>(detectInstallerPackages());
                if (includeStores) {
                    for (String s : new String[] { "com.android.vending", "com.sec.android.app.samsungapps" }) {
                        try {
                            getPackageManager().getApplicationInfo(s, 0);
                            targets.add(s);
                        } catch (Throwable ignored) {}
                    }
                }
                if (includeSettings) {
                    targets.add("com.android.settings");
                }
                Set<String> cur = LockStorage.getLockedApps(MainActivity.this);
                if (lockInstallers) {
                    cur.addAll(targets);
                } else {
                    cur.removeAll(targets);
                }
                LockStorage.setLockedApps(MainActivity.this, cur);
                AppLockMonitorService.refreshNotification(MainActivity.this);
                LockWidgetProvider.refreshAllWidgets(MainActivity.this);
                out.put("ok", true);
                out.put("affected", new JSONArray(targets));
                out.put("lockedCount", cur.size());
                notifyWeb("onNativeStatusUpdated", buildStatusJson());
            } catch (Throwable t) {
                try { out.put("ok", false); } catch (Throwable ignored) {}
            }
            return out.toString();
        }

        @JavascriptInterface
        public void relockAllNow() {
            LockStorage.relockAllSessions();
            LockStorage.markSelfUnlocked();
            LockWidgetProvider.refreshAllWidgets(MainActivity.this);
        }

        @JavascriptInterface
        public void testLockScreen() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(MainActivity.this, LockScreenActivity.class);
                    i.putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, getPackageName());
                    i.putExtra(LockScreenActivity.EXTRA_TARGET_NAME, "Test Kilit Ekranı");
                    i.putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_UNLOCK_APP);
                    i.addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(i);
                }
            });
        }

        @JavascriptInterface
        public String getProfiles() {
            return LockStorage.getProfiles(MainActivity.this).toString();
        }

        @JavascriptInterface
        public void saveProfiles(String json) {
            try {
                LockStorage.saveProfiles(MainActivity.this, new JSONArray(json));
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public String getAuditLogs() {
            return LockStorage.getAuditLogs(MainActivity.this).toString();
        }

        @JavascriptInterface
        public void clearAuditLogs() {
            LockStorage.clearAuditLogs(MainActivity.this);
        }

        @JavascriptInterface
        public void loadIntruderPhotosAsync() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONArray arr = new JSONArray();
                    try {
                        List<File> files = LockStorage.listIntruderPhotos(MainActivity.this);
                        for (File f : files) {
                            byte[] data = readFileBytes(f);
                            if (data == null || data.length == 0) continue;
                            JSONObject o = new JSONObject();
                            o.put("name", f.getName());
                            o.put("ts", f.lastModified());
                            o.put("dataUrl", "data:image/jpeg;base64," + Base64.encodeToString(data, Base64.NO_WRAP));
                            arr.put(o);
                        }
                    } catch (Throwable ignored) {}
                    notifyWeb("onNativeIntruderPhotosLoaded", arr.toString());
                }
            });
        }

        @JavascriptInterface
        public void clearIntruderPhotos() {
            LockStorage.deleteAllIntruderPhotos(MainActivity.this);
            notifyWeb("onNativeStatusUpdated", buildStatusJson());
        }

        // ---------- İzin Ekranları ----------

        @JavascriptInterface
        public void openOverlaySettings() {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void openUsageStatsSettings() {
            try {
                Intent i = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
                startActivity(i);
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void openAccessibilitySettings() {
            try {
                Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                startActivity(i);
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void openAppInfoSettings() {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable ignored) {}
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        public void openBatterySettings() {
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            } catch (Throwable ignored) {
                try {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Throwable ignored2) {}
            }
        }

        @JavascriptInterface
        public void openUnknownSourcesSettings() {
            try {
                if (Build.VERSION.SDK_INT >= 26) {
                    Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                }
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void requestCameraPermission() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    ActivityCompat.requestPermissions(MainActivity.this, new String[] { Manifest.permission.CAMERA }, REQ_PERMS);
                }
            });
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= 33) {
                        ActivityCompat.requestPermissions(MainActivity.this, new String[] { Manifest.permission.POST_NOTIFICATIONS }, REQ_PERMS);
                    }
                }
            });
        }

        // ---------- Tarayıcısız Uygulama İçi Güncelleyici ----------

        @JavascriptInterface
        public String getAppVersion() {
            return AppUpdater.getAppVersionJson(MainActivity.this);
        }

        @JavascriptInterface
        public void checkForUpdateAsync() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = AppUpdater.checkForUpdate(MainActivity.this);
                    notifyWeb("onNativeUpdateCheckResult", res.toString());
                }
            });
        }

        @JavascriptInterface
        public void downloadAndInstallUpdateAsync(final String url, final String fileName) {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = AppUpdater.downloadAndInstall(
                        MainActivity.this,
                        url,
                        fileName,
                        new AppUpdater.ProgressListener() {
                            @Override
                            public void onProgress(int pct, long downloaded, long total, String status) {
                                JSONObject p = new JSONObject();
                                try {
                                    p.put("pct", pct);
                                    p.put("downloaded", downloaded);
                                    p.put("total", total);
                                    p.put("status", status);
                                } catch (Throwable ignored) {}
                                notifyWeb("onNativeUpdateProgress", p.toString());
                            }
                        }
                    );
                    notifyWeb("onNativeUpdateDownloadResult", res.toString());
                }
            });
        }

        @JavascriptInterface
        public void installCachedApkAsync() {
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject res = AppUpdater.installCachedApk(MainActivity.this);
                    notifyWeb("onNativeUpdateDownloadResult", res.toString());
                }
            });
        }
    }

    private byte[] readFileBytes(File f) {
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(f);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) != -1) baos.write(buf, 0, r);
            return baos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (fis != null) try { fis.close(); } catch (Throwable ignored) {}
        }
    }
}
