package com.erhan.pildoktoru;

import android.app.ActivityManager;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.Process;
import android.os.storage.StorageManager;
import android.provider.Settings;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro v1.2.0 — Yönetim Odası Motoru:
 * - Akıllı & Korumalı Liste (Whitelist) destekli RAM optimizasyonu + adım adım canlı akış takibi
 * - Gerçek zamanlı UsageEvents işlem & arka plan servisi radarı
 * - %100 risksiz StorageStatsManager uygulama önbellek (Cache) denetçisi (kişisel dosya yollarına ASLA dokunmaz)
 * - Hızlı sistem kontrol durumları (parlaklık, Bluetooth, Konum, Wi-Fi, Güç Tasarrufu, RAM %)
 */
public final class CommandCenterEngine {
    private CommandCenterEngine() {}

    public interface FlowListener {
        void onStep(int step, int total, String message, String tone);
    }

    /** Korumalı sistem ve kullanıcı paket kümesini oluşturur. */
    public static Set<String> buildProtectedPackages(Context ctx) {
        Set<String> set = new HashSet<String>();
        set.add(ctx.getPackageName());
        set.add("android");
        set.add("com.android.systemui");
        set.add("com.android.phone");
        set.add("com.android.telecom");
        set.add("com.android.settings");
        set.add("com.android.providers.settings");
        set.add("com.google.android.gms");
        set.add("com.samsung.android.incallui");
        set.add("com.sec.android.app.launcher");
        set.add("com.google.android.apps.nexuslauncher");
        set.add("com.miui.home");

        // Varsayılan başlatıcıyı (Launcher) koru
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                set.add(ri.activityInfo.packageName);
            }
        } catch (Throwable ignored) {}

        // Kullanıcı korumalı listesini (Whitelist) ekle
        try {
            JSONObject state = PilStorage.loadStateObject(ctx);
            JSONArray wl = state.optJSONArray("whitelistPackages");
            if (wl != null) {
                for (int i = 0; i < wl.length(); i++) {
                    String p = wl.optString(i, "");
                    if (!p.isEmpty()) set.add(p);
                }
            }
        } catch (Throwable ignored) {}
        return set;
    }

    private static String resolveAppName(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {}
        return pkg;
    }

    private static void emit(FlowListener listener, JSONArray stepsArr, int step, int total, String msg, String tone) {
        try {
            JSONObject s = new JSONObject();
            s.put("ts", System.currentTimeMillis());
            s.put("step", step);
            s.put("total", total);
            s.put("message", msg);
            s.put("tone", tone);
            stepsArr.put(s);
            if (listener != null) listener.onStep(step, total, msg, tone);
        } catch (Throwable ignored) {}
    }

    /**
     * Korumalı liste (Whitelist) dışındaki arka plan önbellek süreçlerini güvenle serbest bırakır.
     * Gerçek önce/sonra RAM (MB) farkını ve her adımı canlı akış olarak kaydeder.
     */
    public static JSONObject runSmartRamCleanup(Context ctx, boolean isAuto, FlowListener listener) {
        JSONObject result = new JSONObject();
        JSONArray steps = new JSONArray();
        try {
            Context appCtx = ctx.getApplicationContext();
            ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
            PackageManager pm = appCtx.getPackageManager();
            if (am == null) {
                result.put("ok", false);
                result.put("error", "ActivityManager erişilemedi");
                return result;
            }

            ActivityManager.MemoryInfo beforeMi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(beforeMi);
            long totalBytes = beforeMi.totalMem;
            long usedBefore = Math.max(0L, totalBytes - beforeMi.availMem);
            int pctBefore = totalBytes > 0 ? (int) Math.round((usedBefore * 100.0) / totalBytes) : 0;

            emit(listener, steps, 1, 5,
                String.format(Locale.US, "Bellek durumu okundu: %%%d kullanımda (Boş: %d MB)", pctBefore, beforeMi.availMem / (1024 * 1024)),
                "accent");

            Set<String> protectedPkgs = buildProtectedPackages(appCtx);
            int userWhitelistCount = 0;
            JSONObject state = PilStorage.loadStateObject(appCtx);
            JSONArray wl = state.optJSONArray("whitelistPackages");
            if (wl != null) userWhitelistCount = wl.length();

            emit(listener, steps, 2, 5,
                "Korumalı liste uygulandı (" + userWhitelistCount + " kullanıcı + kritik sistem uygulaması hariç)",
                "good");

            // Aday paketleri topla (son 24 saatte kullanılanlar + başlatılabilir kullanıcı uygulamaları)
            Set<String> candidates = new HashSet<String>();
            if (BatteryReader.hasUsageStatsPermission(appCtx)) {
                try {
                    UsageStatsManager usm = (UsageStatsManager) appCtx.getSystemService(Context.USAGE_STATS_SERVICE);
                    if (usm != null) {
                        long end = System.currentTimeMillis();
                        List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, end - 86400000L, end);
                        if (stats != null) {
                            for (UsageStats us : stats) {
                                String pkg = us.getPackageName();
                                if (pkg != null && !protectedPkgs.contains(pkg)) candidates.add(pkg);
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            try {
                List<ApplicationInfo> installed = pm.getInstalledApplications(0);
                for (ApplicationInfo ai : installed) {
                    boolean isUserApp = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                    boolean isUpdatedSys = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                    if ((isUserApp || isUpdatedSys) && !protectedPkgs.contains(ai.packageName)) {
                        candidates.add(ai.packageName);
                    }
                }
            } catch (Throwable ignored) {}

            emit(listener, steps, 3, 5,
                candidates.size() + " arka plan paketi analiz ediliyor ve önbellek süreçleri serbest bırakılıyor...",
                "accent");

            int killedCount = 0;
            for (String pkg : candidates) {
                try {
                    am.killBackgroundProcesses(pkg);
                    killedCount++;
                } catch (Throwable ignored) {}
            }

            // Kısa bekleme: çekirdek sayfalarının serbest kalmasını ölç
            try { Thread.sleep(320L); } catch (InterruptedException ignored) {}

            ActivityManager.MemoryInfo afterMi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(afterMi);
            long usedAfter = Math.max(0L, totalBytes - afterMi.availMem);
            int pctAfter = totalBytes > 0 ? (int) Math.round((usedAfter * 100.0) / totalBytes) : 0;
            long freedBytes = Math.max(0L, afterMi.availMem - beforeMi.availMem);
            long freedMb = Math.round(freedBytes / (1024.0 * 1024.0));

            emit(listener, steps, 4, 5,
                String.format(Locale.US, "%d paketin arka plan süreci kırpıldı • Boş RAM: %d MB (+%d MB)",
                    killedCount, afterMi.availMem / (1024 * 1024), freedMb),
                freedMb > 0 ? "good" : "accent");

            String summary = String.format(Locale.US, "%s RAM optimizasyonu: +%d MB serbest (%%%d → %%%d, %d paket)",
                isAuto ? "Otomatik" : "Manuel", freedMb, pctBefore, pctAfter, killedCount);
            emit(listener, steps, 5, 5, "Tamamlandı! " + summary, "good");

            // Akış geçmişine kaydet
            JSONObject logItem = new JSONObject();
            logItem.put("ts", System.currentTimeMillis());
            logItem.put("kind", isAuto ? "auto_ram" : "manual_ram");
            logItem.put("title", isAuto ? "Otomatik RAM Koruma" : "Akıllı RAM Optimizasyonu");
            logItem.put("detail", String.format(Locale.US, "+%d MB boşaltıldı (%%%d → %%%d • %d paket)", freedMb, pctBefore, pctAfter, killedCount));
            logItem.put("freedMb", freedMb);
            JSONArray flowLogs = state.optJSONArray("actionLogs");
            if (flowLogs == null) { flowLogs = new JSONArray(); state.put("actionLogs", flowLogs); }
            PilStorage.prependCapped(flowLogs, logItem, 40);
            PilStorage.saveStateObject(appCtx, state);

            result.put("ok", true);
            result.put("isAuto", isAuto);
            result.put("killedPackages", killedCount);
            result.put("protectedCount", userWhitelistCount);
            result.put("pctBefore", pctBefore);
            result.put("pctAfter", pctAfter);
            result.put("freedMb", freedMb);
            result.put("availAfterMb", afterMi.availMem / (1024 * 1024));
            result.put("steps", steps);
            result.put("summary", summary);
        } catch (Throwable t) {
            try {
                result.put("ok", false);
                result.put("error", String.valueOf(t.getMessage()));
            } catch (Throwable ignored) {}
        }
        return result;
    }

    /** Tek bir uygulamanın arka plan önbellek süreçlerini serbest bırakır. */
    public static String killSingleAppBackgroundJson(Context ctx, String pkg) {
        JSONObject res = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();
            if (pkg == null || pkg.isEmpty() || pkg.equals(appCtx.getPackageName())) {
                res.put("ok", false);
                res.put("message", "Bu paket durdurulamaz");
                return res.toString();
            }
            ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
            PackageManager pm = appCtx.getPackageManager();
            String appName = resolveAppName(pm, pkg);

            ActivityManager.MemoryInfo beforeMi = new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(beforeMi);
                am.killBackgroundProcesses(pkg);
                try { Thread.sleep(160L); } catch (InterruptedException ignored) {}
                ActivityManager.MemoryInfo afterMi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(afterMi);
                long freedMb = Math.max(0L, Math.round((afterMi.availMem - beforeMi.availMem) / (1024.0 * 1024.0)));

                JSONObject state = PilStorage.loadStateObject(appCtx);
                JSONObject logItem = new JSONObject();
                logItem.put("ts", System.currentTimeMillis());
                logItem.put("kind", "app_kill");
                logItem.put("title", appName + " — Arka Plan Durduruldu");
                logItem.put("detail", freedMb > 0 ? ("+" + freedMb + " MB RAM serbest kaldı") : "Arka plan önbellek süreci serbest bırakıldı");
                JSONArray flowLogs = state.optJSONArray("actionLogs");
                if (flowLogs == null) { flowLogs = new JSONArray(); state.put("actionLogs", flowLogs); }
                PilStorage.prependCapped(flowLogs, logItem, 40);
                PilStorage.saveStateObject(appCtx, state);

                res.put("ok", true);
                res.put("appName", appName);
                res.put("freedMb", freedMb);
            }
        } catch (Throwable t) {
            try { res.put("ok", false); res.put("error", String.valueOf(t.getMessage())); } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    /**
     * Gerçek zamanlı işlem ve arka plan servis akış radarı (UsageStatsManager.queryEvents).
     * Hangi uygulamaların son dakika/saatlerde öne geçtiğini, arka plan servisi başlattığını gösterir.
     */
    public static String readLiveProcessFlowJson(Context ctx, int minutesBack) {
        JSONObject out = new JSONObject();
        JSONArray eventsArr = new JSONArray();
        JSONArray topWakeArr = new JSONArray();
        try {
            Context appCtx = ctx.getApplicationContext();
            if (!BatteryReader.hasUsageStatsPermission(appCtx)) {
                out.put("permissionGranted", false);
                out.put("events", eventsArr);
                out.put("topWakeApps", topWakeArr);
                return out.toString();
            }

            UsageStatsManager usm = (UsageStatsManager) appCtx.getSystemService(Context.USAGE_STATS_SERVICE);
            PackageManager pm = appCtx.getPackageManager();
            if (usm == null) {
                out.put("permissionGranted", true);
                out.put("events", eventsArr);
                out.put("topWakeApps", topWakeArr);
                return out.toString();
            }

            long end = System.currentTimeMillis();
            long start = end - Math.max(5, Math.min(720, minutesBack)) * 60000L;
            UsageEvents ue = usm.queryEvents(start, end);
            UsageEvents.Event ev = new UsageEvents.Event();

            List<JSONObject> collected = new ArrayList<JSONObject>();
            Map<String, Integer> wakeCount = new HashMap<String, Integer>();
            Map<String, Integer> fgsCount = new HashMap<String, Integer>();
            Map<String, String> nameCache = new HashMap<String, String>();

            while (ue != null && ue.hasNextEvent()) {
                ue.getNextEvent(ev);
                int type = ev.getEventType();
                String label = null;
                String tone = "accent";
                boolean isService = false;

                if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                    label = "▶ Ön Planda Açıldı";
                    tone = "good";
                } else if (type == UsageEvents.Event.ACTIVITY_PAUSED) {
                    label = "⏸ Arka Plana Geçti";
                    tone = "muted";
                } else if (Build.VERSION.SDK_INT >= 29 && type == UsageEvents.Event.FOREGROUND_SERVICE_START) {
                    label = "🛰️ Arka Plan Servisi Başladı";
                    tone = "warn";
                    isService = true;
                } else if (Build.VERSION.SDK_INT >= 29 && type == UsageEvents.Event.FOREGROUND_SERVICE_STOP) {
                    label = "⏹️ Arka Plan Servisi Durdu";
                    tone = "muted";
                    isService = true;
                } else if (type == UsageEvents.Event.STANDBY_BUCKET_CHANGED) {
                    label = "🔋 Pil Bekleme Grubu Değişti";
                    tone = "accent";
                }

                if (label == null) continue;
                String pkg = ev.getPackageName();
                if (pkg == null || pkg.isEmpty()) continue;

                String appName = nameCache.get(pkg);
                if (appName == null) {
                    appName = resolveAppName(pm, pkg);
                    nameCache.put(pkg, appName);
                }

                if (isService || type == UsageEvents.Event.ACTIVITY_RESUMED) {
                    Integer c = wakeCount.get(pkg);
                    wakeCount.put(pkg, (c != null ? c : 0) + 1);
                }
                if (Build.VERSION.SDK_INT >= 29 && type == UsageEvents.Event.FOREGROUND_SERVICE_START) {
                    Integer f = fgsCount.get(pkg);
                    fgsCount.put(pkg, (f != null ? f : 0) + 1);
                }

                JSONObject item = new JSONObject();
                item.put("ts", ev.getTimeStamp());
                item.put("pkg", pkg);
                item.put("name", appName);
                item.put("label", label);
                item.put("tone", tone);
                item.put("isService", isService);
                collected.add(item);
            }

            // En yeniden eskiye son 50 olay
            for (int i = collected.size() - 1; i >= 0 && eventsArr.length() < 50; i--) {
                eventsArr.put(collected.get(i));
            }

            // En çok aktivite / servis üreten ilk 10 uygulama
            List<Map.Entry<String, Integer>> sorted = new ArrayList<Map.Entry<String, Integer>>(wakeCount.entrySet());
            Collections.sort(sorted, new Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    return Integer.compare(b.getValue(), a.getValue());
                }
            });
            for (int i = 0; i < sorted.size() && i < 10; i++) {
                String pkg = sorted.get(i).getKey();
                if (pkg.equals(appCtx.getPackageName())) continue;
                JSONObject w = new JSONObject();
                w.put("pkg", pkg);
                w.put("name", nameCache.containsKey(pkg) ? nameCache.get(pkg) : resolveAppName(pm, pkg));
                w.put("events", sorted.get(i).getValue());
                w.put("fgsStarts", fgsCount.containsKey(pkg) ? fgsCount.get(pkg) : 0);
                topWakeArr.put(w);
            }

            out.put("permissionGranted", true);
            out.put("minutesBack", minutesBack);
            out.put("totalEvents", collected.size());
            out.put("events", eventsArr);
            out.put("topWakeApps", topWakeArr);
        } catch (Throwable t) {
            try {
                out.put("permissionGranted", false);
                out.put("error", String.valueOf(t.getMessage()));
                out.put("events", eventsArr);
                out.put("topWakeApps", topWakeArr);
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    /** Belirli zaman penceresinde en çok arka plan servisi / aktivite tetikleyen uygulamaları bulur (Gece Bekleme raporu için). */
    public static JSONArray findTopWakeAppsInRange(Context ctx, long startMs, long endMs, int maxApps) {
        JSONArray arr = new JSONArray();
        try {
            if (!BatteryReader.hasUsageStatsPermission(ctx)) return arr;
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            PackageManager pm = ctx.getPackageManager();
            if (usm == null) return arr;

            UsageEvents ue = usm.queryEvents(startMs, endMs);
            UsageEvents.Event ev = new UsageEvents.Event();
            Map<String, Integer> counts = new HashMap<String, Integer>();
            String selfPkg = ctx.getPackageName();

            while (ue != null && ue.hasNextEvent()) {
                ue.getNextEvent(ev);
                int t = ev.getEventType();
                boolean interesting = (Build.VERSION.SDK_INT >= 29 && t == UsageEvents.Event.FOREGROUND_SERVICE_START)
                    || t == UsageEvents.Event.ACTIVITY_RESUMED;
                if (!interesting) continue;
                String pkg = ev.getPackageName();
                if (pkg == null || pkg.equals(selfPkg)) continue;
                Integer cur = counts.get(pkg);
                counts.put(pkg, (cur != null ? cur : 0) + 1);
            }

            List<Map.Entry<String, Integer>> sorted = new ArrayList<Map.Entry<String, Integer>>(counts.entrySet());
            Collections.sort(sorted, new Comparator<Map.Entry<String, Integer>>() {
                @Override
                public int compare(Map.Entry<String, Integer> a, Map.Entry<String, Integer> b) {
                    return Integer.compare(b.getValue(), a.getValue());
                }
            });
            for (int i = 0; i < sorted.size() && i < maxApps; i++) {
                JSONObject o = new JSONObject();
                o.put("pkg", sorted.get(i).getKey());
                o.put("name", resolveAppName(pm, sorted.get(i).getKey()));
                o.put("wakes", sorted.get(i).getValue());
                arr.put(o);
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    /**
     * %100 Risksiz Uygulama Önbellek (Cache) Denetçisi (StorageStatsManager — API 26+).
     * Hiçbir kullanıcı klasörünü (Documents, Download, OtoSMS vb.) taramaz veya silmez;
     * sadece Android'in resmi paket önbellek vs veri boyutunu salt-okunur raporlar.
     */
    public static String readAppCacheAuditJson(Context ctx) {
        JSONObject out = new JSONObject();
        JSONArray list = new JSONArray();
        try {
            Context appCtx = ctx.getApplicationContext();
            long ownCacheBytes = dirSize(new File(appCtx.getCacheDir(), "exports"));
            out.put("ownCacheBytes", ownCacheBytes);

            if (Build.VERSION.SDK_INT < 26) {
                out.put("supported", false);
                out.put("permissionGranted", false);
                out.put("apps", list);
                return out.toString();
            }
            out.put("supported", true);
            if (!BatteryReader.hasUsageStatsPermission(appCtx)) {
                out.put("permissionGranted", false);
                out.put("apps", list);
                return out.toString();
            }

            StorageStatsManager ssm = (StorageStatsManager) appCtx.getSystemService(Context.STORAGE_STATS_SERVICE);
            PackageManager pm = appCtx.getPackageManager();
            if (ssm == null) {
                out.put("permissionGranted", true);
                out.put("apps", list);
                return out.toString();
            }

            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            List<JSONObject> items = new ArrayList<JSONObject>();
            long totalCache = 0L;
            long totalData = 0L;

            for (ApplicationInfo ai : apps) {
                try {
                    StorageStats st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, Process.myUserHandle());
                    long cache = st.getCacheBytes();
                    long data = Math.max(0L, st.getDataBytes() - cache);
                    long appSize = st.getAppBytes();
                    totalCache += cache;
                    totalData += data;

                    if (cache >= 1024L * 1024L) { // En az 1 MB önbelleği olanları listele
                        JSONObject item = new JSONObject();
                        item.put("pkg", ai.packageName);
                        CharSequence lbl = pm.getApplicationLabel(ai);
                        item.put("name", (lbl != null && lbl.length() > 0) ? lbl.toString() : ai.packageName);
                        item.put("isSystem", (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
                        item.put("cacheBytes", cache);
                        item.put("dataBytes", data);
                        item.put("appBytes", appSize);
                        items.add(item);
                    }
                } catch (Throwable ignored) {}
            }

            Collections.sort(items, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    return Long.compare(b.optLong("cacheBytes", 0), a.optLong("cacheBytes", 0));
                }
            });

            int limit = Math.min(40, items.size());
            for (int i = 0; i < limit; i++) list.put(items.get(i));

            out.put("permissionGranted", true);
            out.put("totalCacheBytes", totalCache);
            out.put("totalDataBytes", totalData);
            out.put("scannedApps", apps.size());
            out.put("apps", list);
        } catch (Throwable t) {
            try {
                out.put("permissionGranted", false);
                out.put("error", String.valueOf(t.getMessage()));
                out.put("apps", list);
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    /** Hızlı toplam uygulama önbelleği (salt-okunur, yalnızca seçmeli eşik bildirimi için). */
    public static long readTotalAppCacheBytes(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return 0L;
        try {
            Context appCtx = ctx.getApplicationContext();
            if (!BatteryReader.hasUsageStatsPermission(appCtx)) return 0L;
            StorageStatsManager ssm = (StorageStatsManager) appCtx.getSystemService(Context.STORAGE_STATS_SERVICE);
            PackageManager pm = appCtx.getPackageManager();
            if (ssm == null || pm == null) return 0L;
            long total = 0L;
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : apps) {
                try {
                    StorageStats st = ssm.queryStatsForPackage(StorageManager.UUID_DEFAULT, ai.packageName, Process.myUserHandle());
                    total += Math.max(0L, st.getCacheBytes());
                } catch (Throwable ignored) {}
            }
            return total;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** Yalnızca Pil Doktoru Pro'nun kendi geçici dışa aktarım dosyalarını siler (sıfır risk). */
    public static long clearOwnTempCache(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getCacheDir(), "exports");
        long before = dirSize(dir);
        deleteChildren(dir);
        return before;
    }

    private static long dirSize(File f) {
        if (f == null || !f.exists()) return 0L;
        if (f.isFile()) return f.length();
        long sum = 0L;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) sum += dirSize(c);
        }
        return sum;
    }

    private static void deleteChildren(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            if (c.isDirectory()) deleteChildren(c);
            try { c.delete(); } catch (Throwable ignored) {}
        }
    }

    /** Hızlı Pil İyileştirme Puanı ve yönetim odası müdahale kartları için sistem durumları. */
    public static String readQuickControlStatesJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();
            int bright = -1;
            boolean brightAuto = false;
            try {
                bright = Settings.System.getInt(appCtx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
                brightAuto = Settings.System.getInt(appCtx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                    == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
            } catch (Throwable ignored) {}
            o.put("brightnessPct", bright >= 0 ? Math.min(100, Math.round(bright * 100.0 / 255.0)) : -1);
            o.put("brightnessAuto", brightAuto);

            boolean btOn = false;
            try {
                BluetoothManager bm = (BluetoothManager) appCtx.getSystemService(Context.BLUETOOTH_SERVICE);
                BluetoothAdapter ba = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
                if (ba != null) btOn = ba.isEnabled();
            } catch (Throwable ignored) {}
            o.put("bluetoothOn", btOn);

            boolean locOn = false;
            try {
                LocationManager lm = (LocationManager) appCtx.getSystemService(Context.LOCATION_SERVICE);
                if (lm != null) {
                    if (Build.VERSION.SDK_INT >= 28) locOn = lm.isLocationEnabled();
                    else locOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
                }
            } catch (Throwable ignored) {}
            o.put("locationOn", locOn);

            boolean wifiOn = false;
            try {
                WifiManager wm = (WifiManager) appCtx.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) wifiOn = wm.isWifiEnabled();
            } catch (Throwable ignored) {}
            o.put("wifiOn", wifiOn);

            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            o.put("powerSave", pm != null && pm.isPowerSaveMode());

            ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                long used = Math.max(0L, mi.totalMem - mi.availMem);
                o.put("ramUsedPct", mi.totalMem > 0 ? Math.round((used * 100.0) / mi.totalMem) : 0);
                o.put("ramAvailMb", mi.availMem / (1024 * 1024));
                o.put("ramTotalMb", mi.totalMem / (1024 * 1024));
            }
        } catch (Throwable ignored) {}
        return o.toString();
    }
}
