package com.erhan.ailemguvende;

import android.app.AppOpsManager;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Tüm kanallardan (Yerel Dosya Yolu, Şifreli İnternet Tüneli, Wi-Fi LAN, Çevrimdışı Kod)
 * gelen talimatları doğrular, dosya yoluna yazar ve cihaza uygular.
 */
public class CommandProcessor {
    public static final String ACTION_LOCK_STATE_CHANGED = "com.erhan.ailemguvende.ACTION_LOCK_STATE_CHANGED";
    public static final String ACTION_DISMISS_APP_LOCK = "com.erhan.ailemguvende.ACTION_DISMISS_APP_LOCK";
    public static final String ACTION_STATUS_UPDATED = "com.erhan.ailemguvende.ACTION_STATUS_UPDATED";
    public static final String ACTION_AUDIO_POLICY_CHANGED = "com.erhan.ailemguvende.ACTION_AUDIO_POLICY_CHANGED";
    public static final String ACTION_TRIGGER_OTA_NOW = "com.erhan.ailemguvende.ACTION_TRIGGER_OTA_NOW";

    private final Context ctx;
    private final GuardianState state;
    private final FileCommandChannel fileChannel;

    public CommandProcessor(Context context, FileCommandChannel fileChannel) {
        this.ctx = context.getApplicationContext();
        this.state = GuardianState.get(ctx);
        this.fileChannel = fileChannel;
    }

    public JSONObject applySignedCommand(String rawEnvelopeJson, String sourceChannel, boolean persistToFile) {
        JSONObject res = new JSONObject();
        try {
            if (rawEnvelopeJson == null || rawEnvelopeJson.trim().isEmpty()) {
                res.put("ok", false);
                res.put("error", "Boş talimat");
                return res;
            }
            JSONObject env = new JSONObject(rawEnvelopeJson);
            return applySignedCommand(env, sourceChannel, persistToFile);
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) { }
            return res;
        }
    }

    public synchronized JSONObject applySignedCommand(JSONObject env, String sourceChannel, boolean persistToFile) {
        JSONObject res = new JSONObject();
        try {
            if (!state.isConfigured()) {
                res.put("ok", false);
                res.put("error", "Cihaz yapılandırılmamış");
                return res;
            }

            if (!GuardianCrypto.verifySignedCommand(env, state.getFamilyId(), state.getHmacKeyB64())) {
                state.addTamperLog("IMZA_HATASI", sourceChannel + " üzerinden geçersiz imzalı talimat reddedildi");
                res.put("ok", false);
                res.put("error", "Geçersiz imza (HMAC doğrulaması başarısız)");
                return res;
            }

            String targetId = env.optString("targetDeviceId", "ALL");
            if (!"ALL".equalsIgnoreCase(targetId) && !state.getDeviceId().equals(targetId)) {
                res.put("ok", false);
                res.put("ignored", true);
                res.put("reason", "Başka cihaza yönelik talimat");
                return res;
            }

            String cmdId = env.optString("commandId", "");
            long seq = env.optLong("seq", 0L);
            if (state.hasProcessedCommand(cmdId, seq)) {
                res.put("ok", true);
                res.put("duplicate", true);
                return res;
            }

            if (GuardianState.ROLE_MASTER.equals(state.getRole())
                    && state.getDeviceId().equals(env.optString("fromDeviceId", ""))) {
                res.put("ok", true);
                res.put("selfIgnored", true);
                return res;
            }

            // Hedef cihaz yalnızca Hedef modunda kilitleme komutlarını uygular (Ana cihaz kendi kendini yanlışlıkla kilitlemez)
            if (!GuardianState.ROLE_TARGET.equals(state.getRole())) {
                res.put("ok", false);
                res.put("error", "Cihaz Hedef modunda değil");
                return res;
            }

            if (persistToFile && fileChannel != null) {
                fileChannel.writeCommandFile(env);
            }

            String cmd = env.optString("cmd", "");
            JSONObject params = new JSONObject(env.optString("paramsJson", "{}"));
            state.markCommandProcessed(cmdId, seq);

            switch (cmd) {
                case "LOCK_SCREEN": {
                    int mins = params.optInt("durationMinutes", 30);
                    String msg = params.optString("message", "Cihaz yönetici tarafından kilitlendi.");
                    state.startScreenLock(mins, msg);
                    lockDeviceScreenNow();
                    broadcastAction(ACTION_LOCK_STATE_CHANGED, null);
                    launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
                    break;
                }
                case "UNLOCK_SCREEN": {
                    String reason = params.optString("reason", "Ana cihaz erken kilit açtı (" + sourceChannel + ")");
                    state.unlockScreen(reason);
                    broadcastAction(ACTION_LOCK_STATE_CHANGED, null);
                    break;
                }
                case "EXTEND_LOCK": {
                    int delta = params.optInt("deltaMinutes", 15);
                    state.extendScreenLock(delta);
                    broadcastAction(ACTION_LOCK_STATE_CHANGED, null);
                    if (state.isScreenLocked()) {
                        launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
                    }
                    break;
                }
                case "SET_APP_LOCK": {
                    String pkg = params.optString("packageName", "");
                    String appName = params.optString("appName", pkg);
                    boolean locked = params.optBoolean("locked", true);
                    String pin = params.has("customPin") ? params.optString("customPin", "") : null;
                    int dailyLimit = params.optInt("dailyLimitMin", -1);
                    int appVol = params.has("maxVolumePct") ? params.optInt("maxVolumePct", -1) : -2;
                    state.setAppLockRule(pkg, appName, locked, pin, dailyLimit, appVol);
                    applyDeviceOwnerAppSuspension(pkg, false);
                    if (!locked) {
                        broadcastAction(ACTION_DISMISS_APP_LOCK, pkg);
                    }
                    broadcastAction(ACTION_AUDIO_POLICY_CHANGED, pkg);
                    break;
                }
                case "SET_APP_AUDIO": {
                    String pkg = params.optString("packageName", "");
                    String appName = params.optString("appName", pkg);
                    int maxVol = params.optInt("maxVolumePct", -1);
                    state.setAppAudioLimit(pkg, appName, maxVol);
                    broadcastAction(ACTION_AUDIO_POLICY_CHANGED, pkg);
                    break;
                }
                case "SET_AUDIO_POLICY": {
                    String mode = params.optString("mode", "none");
                    int maxVol = params.optInt("maxVolumePct", 100);
                    boolean muteOnLock = params.optBoolean("muteOnLock", true);
                    state.setAudioPolicy(mode, maxVol, muteOnLock);
                    broadcastAction(ACTION_AUDIO_POLICY_CHANGED, null);
                    break;
                }
                case "UNLOCK_APP_ONE_TAP": {
                    String pkg = params.optString("packageName", "*");
                    int tempMinutes = params.optInt("tempMinutes", 0);
                    state.unlockAppOneTap(pkg, tempMinutes);
                    applyDeviceOwnerAppSuspension(pkg, false);
                    broadcastAction(ACTION_DISMISS_APP_LOCK, pkg);
                    broadcastAction(ACTION_AUDIO_POLICY_CHANGED, pkg);
                    break;
                }
                case "SET_WHITELIST": {
                    JSONArray pkgs = params.optJSONArray("packages");
                    if (pkgs != null) {
                        state.replaceWhitelist(pkgs);
                        state.addTamperLog("BEYAZ_LISTE", "Muaf liste güncellendi (" + pkgs.length() + " uygulama)");
                    } else {
                        String pkg = params.optString("packageName", "");
                        boolean exempt = params.optBoolean("exempt", true);
                        state.setPackageWhitelisted(pkg, exempt);
                        if (exempt) {
                            broadcastAction(ACTION_DISMISS_APP_LOCK, pkg);
                        }
                    }
                    break;
                }
                case "SET_SCHEDULE": {
                    boolean enabled = params.optBoolean("enabled", false);
                    String start = params.optString("startHHMM", "22:00");
                    String end = params.optString("endHHMM", "07:30");
                    state.setSleepSchedule(enabled, start, end);
                    break;
                }
                case "SET_PROTECTION": {
                    boolean blockSettings = params.optBoolean("blockSettingsTamper", true);
                    boolean blockUninstall = params.optBoolean("blockUninstall", true);
                    boolean blockReset = params.optBoolean("blockFactoryResetIfOwner", true);
                    state.setProtectionFlags(blockSettings, blockUninstall, blockReset);
                    GuardianAdminReceiver.applyDeviceOwnerPolicies(ctx);
                    break;
                }
                case "UPDATE_APK": {
                    String apkUrl = params.optString("apkUrl", "");
                    String mode = params.optString("mode", "now");
                    String hhmm = params.optString("scheduledTime", "");
                    long vCode = params.optLong("versionCode", 0L);
                    if ("scheduled".equalsIgnoreCase(mode) && !hhmm.isEmpty()) {
                        state.setScheduledUpdate(apkUrl, vCode, hhmm);
                        state.setLastUpdateStatus("Saat " + hhmm + " için otomatik güncelleme planlandı");
                        state.addTamperLog("OTA_PLAN", "Saat " + hhmm + " için APK güncellemesi planlandı");
                    } else {
                        state.setScheduledUpdate(apkUrl, vCode, "");
                        state.setLastUpdateStatus("Güncelleme talimatı alındı (" + sourceChannel + ")");
                        state.addTamperLog("OTA_BASLAT", "Anında APK güncelleme başlatılıyor");
                        Intent i = new Intent(ACTION_TRIGGER_OTA_NOW);
                        i.setPackage(ctx.getPackageName());
                        i.putExtra("apkUrl", apkUrl);
                        ctx.sendBroadcast(i);
                    }
                    break;
                }
                case "REQUEST_STATUS": {
                    state.addTamperLog("DURUM_ISTEK", "Ana cihaz güncel durum istedi (" + sourceChannel + ")");
                    break;
                }
                case "RENAME_DEVICE": {
                    String newName = params.optString("deviceName", "").trim();
                    if (!newName.isEmpty()) {
                        state.setDeviceName(newName);
                        state.addTamperLog("CIHAZ_ADI", "Cihaz adı güncellendi: " + newName);
                    }
                    break;
                }
                default:
                    res.put("ok", false);
                    res.put("error", "Bilinmeyen talimat: " + cmd);
                    return res;
            }

            if (!"REQUEST_STATUS".equals(cmd) && !"LOCK_SCREEN".equals(cmd) && !"UNLOCK_SCREEN".equals(cmd)) {
                state.addTamperLog("TALIMAT", cmd + " uygulandı (" + sourceChannel + ")");
            }

            JSONObject status = buildDeviceStatusSnapshot(true);
            if (fileChannel != null) {
                fileChannel.writeStatusFile(status);
            }
            broadcastAction(ACTION_STATUS_UPDATED, null);

            res.put("ok", true);
            res.put("cmd", cmd);
            res.put("status", status);
            return res;
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) { }
            return res;
        }
    }

    public void lockDeviceScreenNow() {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(ctx, GuardianAdminReceiver.class);
            if (dpm != null && dpm.isAdminActive(admin)) {
                dpm.lockNow();
            }
        } catch (Exception ignored) { }
    }

    public void launchLockScreenIfTarget(String mode, String appPkg) {
        if (!GuardianState.ROLE_TARGET.equals(state.getRole())) return;
        try {
            Intent i = new Intent(ctx, LockScreenActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra(LockScreenActivity.EXTRA_MODE, mode);
            if (appPkg != null && !appPkg.isEmpty()) {
                i.putExtra(LockScreenActivity.EXTRA_PACKAGE, appPkg);
            }
            ctx.startActivity(i);
        } catch (Exception ignored) { }
    }

    private void applyDeviceOwnerAppSuspension(String pkg, boolean suspend) {
        if (pkg == null || pkg.isEmpty() || "*".equals(pkg)) return;
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(ctx, GuardianAdminReceiver.class);
            if (Build.VERSION.SDK_INT >= 24 && dpm != null && dpm.isDeviceOwnerApp(ctx.getPackageName())) {
                dpm.setPackagesSuspended(admin, new String[]{pkg}, suspend);
            }
        } catch (Exception ignored) { }
    }

    private void broadcastAction(String action, String pkg) {
        Intent i = new Intent(action);
        i.setPackage(ctx.getPackageName());
        if (pkg != null) i.putExtra("packageName", pkg);
        ctx.sendBroadcast(i);
    }

    public JSONObject buildDeviceStatusSnapshot(boolean includeInstalledApps) {
        JSONObject o = new JSONObject();
        try {
            o.put("deviceId", state.getDeviceId());
            o.put("deviceName", state.getDeviceName());
            o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("role", state.getRole());
            o.put("familyId", state.getFamilyId());
            String hmac = state.getHmacKeyB64();
            o.put("keyCheck", hmac.isEmpty() ? "" : GuardianCrypto.sha256Hex("KEYCHK|" + hmac).substring(0, 12));
            o.put("timestamp", System.currentTimeMillis());

            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            o.put("versionName", pi.versionName);
            o.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode);

            // Pil bilgisi
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int pct = -1;
            boolean charging = false;
            if (bat != null) {
                int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lvl >= 0 && scale > 0) pct = (lvl * 100) / scale;
                int st = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
            o.put("batteryPct", pct);
            o.put("isCharging", charging);
            o.put("localIp", LanLinkManager.getLocalIpv4());
            GuardianForegroundService fgSvc = GuardianForegroundService.getActiveInstance();
            int httpPort = (fgSvc != null && fgSvc.getLanManager() != null)
                    ? fgSvc.getLanManager().getActualHttpPort() : LanLinkManager.HTTP_PORT;
            o.put("httpPort", httpPort);

            // Kilit durumu
            o.put("screenLocked", state.isScreenLocked());
            o.put("inSleepSchedule", state.isInSleepWindowNow());
            long remMs = state.getLockRemainingMs();
            o.put("lockRemainingSec", remMs < 0 ? -1L : (remMs + 999L) / 1000L);
            o.put("lockMessage", state.getLockMessage());

            // Yetki & Koruma Sağlığı
            JSONObject health = collectPermissionsHealth(ctx);
            o.put("health", health);
            o.put("isTv", health.optBoolean("isTv", false));
            o.put("isAdminActive", health.optBoolean("deviceAdmin", false));
            o.put("isDeviceOwner", health.optBoolean("deviceOwner", false));
            o.put("isAccessibilityActive", health.optBoolean("accessibility", false));
            o.put("hasOverlay", health.optBoolean("overlay", false));

            // Kurallar & Beyaz Liste & Günlükler & OTA
            JSONArray lockRulesArr = new JSONArray();
            for (GuardianState.AppLockRule r : state.getAppLocks().values()) {
                lockRulesArr.put(r.toJson());
            }
            o.put("appLocks", lockRulesArr);
            o.put("whitelistPackages", state.getWhitelistJsonArray());
            o.put("sleepSchedule", state.getSleepSchedule());
            o.put("audioPolicy", state.getAudioPolicy());
            o.put("currentMusicVolumePct", getCurrentMusicVolumePct(ctx));
            o.put("localCommandPath", fileChannel != null ? fileChannel.getActiveDisplayPath() : state.getLocalFolderPath());
            o.put("scheduledUpdateHHMM", state.getScheduledUpdateHHMM());
            o.put("pendingUpdateUrl", state.getPendingUpdateUrl());
            o.put("lastUpdateStatus", state.getLastUpdateStatus());
            o.put("tamperLogs", state.getTamperLogs());

            if (includeInstalledApps) {
                o.put("installedApps", collectLaunchableAppsJson(ctx));
            }
        } catch (Exception ignored) { }
        return o;
    }

    public static int getCurrentMusicVolumePct(Context ctx) {
        try {
            android.media.AudioManager am = (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return -1;
            if (Build.VERSION.SDK_INT >= 23 && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                return 0;
            }
            int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
            if (max <= 0) return 0;
            return Math.max(0, Math.min(100, Math.round((cur * 100.0f) / max)));
        } catch (Exception e) {
            return -1;
        }
    }

    public static JSONObject collectPermissionsHealth(Context ctx) {
        JSONObject h = new JSONObject();
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(ctx, GuardianAdminReceiver.class);
            boolean isAdmin = dpm != null && dpm.isAdminActive(admin);
            boolean isOwner = dpm != null && dpm.isDeviceOwnerApp(ctx.getPackageName());
            boolean accConnected = GuardianAccessibilityService.isServiceConnected();
            boolean accSettingOn = isAccessibilityEnabledInSettings(ctx);
            boolean acc = accConnected;
            boolean overlay = Build.VERSION.SDK_INT < 23
                    || Settings.canDrawOverlays(ctx)
                    || isAppOpAllowed(ctx, AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW);
            boolean usage = hasUsageStatsPermission(ctx);
            boolean battery = isIgnoringBatteryOpt(ctx);
            boolean install = Build.VERSION.SDK_INT < 26 || isOwner || ctx.getPackageManager().canRequestPackageInstalls();
            boolean allFiles = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager();
            boolean notif = Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;

            android.app.UiModeManager umm = (android.app.UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
            boolean isTv = (umm != null && umm.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
                    || !ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            boolean hasBattery = bat == null || bat.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true);

            int score = 0;
            if (isAdmin) score += 25;
            if (acc) score += 25;
            if (overlay) score += 20;
            if (usage) score += 10;
            if (battery || !hasBattery) score += 10;
            if (install || isOwner) score += 4;
            if (allFiles) score += 3;
            if (notif) score += 3;

            h.put("deviceAdmin", isAdmin);
            h.put("deviceOwner", isOwner);
            h.put("accessibility", acc);
            h.put("accessibilityConnected", accConnected);
            h.put("accessibilityInSettings", accSettingOn);
            h.put("overlay", overlay);
            h.put("usageStats", usage);
            h.put("batteryExempt", battery);
            h.put("hasBattery", hasBattery);
            h.put("isTv", isTv);
            h.put("canInstallApk", install);
            h.put("allFilesAccess", allFiles);
            h.put("notifications", notif);
            h.put("score", Math.min(100, score));
        } catch (Exception ignored) { }
        return h;
    }

    private static boolean isAppOpAllowed(Context ctx, String op) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? appOps.unsafeCheckOpNoThrow(op, Process.myUid(), ctx.getPackageName())
                    : appOps.checkOpNoThrow(op, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isAccessibilityEnabled(Context ctx) {
        return GuardianAccessibilityService.isServiceConnected();
    }

    public static boolean isAccessibilityEnabledInSettings(Context ctx) {
        if (GuardianAccessibilityService.isServiceConnected()) {
            return true;
        }
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager) ctx.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am != null) {
                List<android.accessibilityservice.AccessibilityServiceInfo> list = am.getEnabledAccessibilityServiceList(
                        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
                if (list != null) {
                    String myPkg = ctx.getPackageName();
                    for (android.accessibilityservice.AccessibilityServiceInfo info : list) {
                        if (info == null) continue;
                        if (info.getResolveInfo() != null && info.getResolveInfo().serviceInfo != null
                                && myPkg.equals(info.getResolveInfo().serviceInfo.packageName)) {
                            return true;
                        }
                        if (info.getId() != null && info.getId().startsWith(myPkg + "/")) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) { }
        try {
            int enabled = Settings.Secure.getInt(ctx.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (enabled != 1) return false;
            String settingVal = Settings.Secure.getString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (settingVal == null) return false;
            String expected = ctx.getPackageName() + "/" + GuardianAccessibilityService.class.getName();
            String shortExpected = ctx.getPackageName() + "/.GuardianAccessibilityService";
            TextUtils.SimpleStringSplitter splitter = new TextUtils.SimpleStringSplitter(':');
            splitter.setString(settingVal);
            while (splitter.hasNext()) {
                String comp = splitter.next();
                if (comp.equalsIgnoreCase(expected)
                        || comp.equalsIgnoreCase(shortExpected)
                        || comp.toLowerCase(java.util.Locale.US).startsWith((ctx.getPackageName() + "/").toLowerCase(java.util.Locale.US))) {
                    return true;
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    public static boolean hasUsageStatsPermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = Build.VERSION.SDK_INT >= 29
                    ? appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName())
                    : appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isIgnoringBatteryOpt(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return Build.VERSION.SDK_INT < 23 || (pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName()));
        } catch (Exception e) {
            return false;
        }
    }

    public static JSONArray collectLaunchableAppsJson(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            PackageManager pm = ctx.getPackageManager();
            List<JSONObject> rows = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();

            String[] categories = new String[]{
                    Intent.CATEGORY_LAUNCHER,
                    "android.intent.category.LEANBACK_LAUNCHER"
            };
            for (String cat : categories) {
                Intent main = new Intent(Intent.ACTION_MAIN, null);
                main.addCategory(cat);
                List<android.content.pm.ResolveInfo> infos = pm.queryIntentActivities(main, 0);
                for (android.content.pm.ResolveInfo ri : infos) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.equals(ctx.getPackageName()) || seen.contains(pkg)) continue;
                    seen.add(pkg);
                    CharSequence lbl = ri.loadLabel(pm);
                    String appName = lbl != null ? lbl.toString() : pkg;
                    boolean isSys = (ri.activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    JSONObject item = new JSONObject();
                    item.put("packageName", pkg);
                    item.put("appName", appName);
                    item.put("isSystem", isSys);
                    rows.add(item);
                }
            }

            // Bazı TV kutularında LAUNCHER/LEANBACK kategorisi eksik olan kullanıcı uygulamalarını da ekle
            try {
                List<ApplicationInfo> allApps = pm.getInstalledApplications(0);
                for (ApplicationInfo ai : allApps) {
                    String pkg = ai.packageName;
                    if (pkg == null || pkg.equals(ctx.getPackageName()) || seen.contains(pkg)) continue;
                    boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                    boolean hasLaunch = pm.getLaunchIntentForPackage(pkg) != null
                            || pm.getLeanbackLaunchIntentForPackage(pkg) != null;
                    if (!isSys || hasLaunch) {
                        seen.add(pkg);
                        CharSequence lbl = pm.getApplicationLabel(ai);
                        String appName = lbl != null ? lbl.toString() : pkg;
                        JSONObject item = new JSONObject();
                        item.put("packageName", pkg);
                        item.put("appName", appName);
                        item.put("isSystem", isSys);
                        rows.add(item);
                    }
                }
            } catch (Exception ignored) { }

            Collections.sort(rows, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return a.optString("appName").compareToIgnoreCase(b.optString("appName"));
                }
            });
            for (JSONObject r : rows) arr.put(r);
        } catch (Exception ignored) { }
        return arr;
    }
}
