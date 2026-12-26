package com.erhan.pildoktoru;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro bellek önbellekli (zero-disk-read) kalıcı JSON durum deposu.
 * Diskten yalnızca açılışta bir kez okur; yazma işlemlerini arka planda ve toplu yapar.
 */
public final class PilStorage {
    private static final String STATE_FILE = "pil_doktoru_state_v1.json";
    private static final Object LOCK = new Object();
    private static final ExecutorService IO_EXEC = Executors.newSingleThreadExecutor();
    private static JSONObject memoryCache = null;

    private PilStorage() {}

    public static JSONObject defaultSettings() {
        JSONObject s = new JSONObject();
        try {
            s.put("monitorEnabled", true);
            s.put("overlayEnabled", false);
            s.put("autoStartOnBoot", true);
            s.put("powerMode", "eco"); // eco | balanced | lab
            s.put("sampleIntervalMs", 2000);
            s.put("polarityMode", "auto"); // auto | normal | invert
            s.put("dualCell", false);
            s.put("customDesignMah", 0);

            // Akıllı Koruma Alarmları
            s.put("chargeLimitEnabled", true);
            s.put("chargeLimitPct", 80);
            s.put("fullAlarmEnabled", true);
            s.put("lowAlarmEnabled", true);
            s.put("lowAlarmPct", 20);
            s.put("highTempEnabled", true);
            s.put("highTempC", 42.0);
            s.put("lowTempEnabled", false);
            s.put("lowTempC", 5.0);
            s.put("highVoltEnabled", true);
            s.put("highVoltMv", 4480);
            s.put("unplugAlarmEnabled", false);
            s.put("alarmSound", true);
            s.put("alarmVibrate", true);

            // Yönetim Odası: Otomatik Akıllı RAM Koruma
            s.put("autoRamGuardEnabled", false);
            s.put("autoRamThresholdPct", 85);

            // Yönetim Odası: Seçmeli Güvenli Önbellek Temizleyici (Varsayılan KAPALI)
            s.put("autoCacheAlertEnabled", false);
            s.put("autoCacheThresholdMb", 500);
            s.put("cacheSkipWhitelist", true);
            s.put("cacheIncludeSystem", false);
        } catch (Throwable ignored) {}
        return s;
    }

    public static JSONArray defaultWhitelist() {
        JSONArray a = new JSONArray();
        a.put("com.erhan.pildoktoru");
        a.put("com.erhan.otosms");
        a.put("com.whatsapp");
        a.put("com.whatsapp.w4b");
        return a;
    }

    public static JSONObject defaultState() {
        JSONObject root = new JSONObject();
        try {
            root.put("version", 4);
            root.put("settings", defaultSettings());
            root.put("chargeSessions", new JSONArray());
            root.put("dischargeSessions", new JSONArray());
            root.put("benchmarks", new JSONArray());
            root.put("capacityEstimates", new JSONArray());
            root.put("resistanceSamples", new JSONArray());
            root.put("totalWearCycles", 0.0);
            root.put("screenOnDrainMa", 0.0);
            root.put("screenOffDrainMa", 0.0);
            root.put("screenOnDrainSamples", 0);
            root.put("screenOffDrainSamples", 0);
            root.put("detectedInvertedPolarity", -1); // -1: bilinmiyor, 0: normal, 1: ters
            root.put("alarmLogs", new JSONArray());
            root.put("whitelistPackages", defaultWhitelist());
            root.put("standbyReports", new JSONArray());
            root.put("actionLogs", new JSONArray());
        } catch (Throwable ignored) {}
        return root;
    }

    public static JSONObject loadStateObject(Context ctx) {
        synchronized (LOCK) {
            if (memoryCache != null) {
                return memoryCache;
            }
            File file = new File(ctx.getApplicationContext().getFilesDir(), STATE_FILE);
            if (!file.exists()) {
                memoryCache = defaultState();
                flushToDiskSync(ctx, memoryCache.toString());
                return memoryCache;
            }
            BufferedReader br = null;
            try {
                br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                JSONObject loaded = new JSONObject(sb.toString());
                ensureFields(loaded);
                memoryCache = loaded;
                return memoryCache;
            } catch (Throwable ignored) {
                memoryCache = defaultState();
                return memoryCache;
            } finally {
                try { if (br != null) br.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void ensureFields(JSONObject root) {
        try {
            JSONObject defSettings = defaultSettings();
            JSONObject curSettings = root.optJSONObject("settings");
            if (curSettings == null) {
                root.put("settings", defSettings);
            } else {
                JSONArray names = defSettings.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String k = names.getString(i);
                        if (!curSettings.has(k)) {
                            curSettings.put(k, defSettings.get(k));
                        }
                    }
                }
            }
            if (!root.has("chargeSessions")) root.put("chargeSessions", new JSONArray());
            if (!root.has("dischargeSessions")) root.put("dischargeSessions", new JSONArray());
            if (!root.has("benchmarks")) root.put("benchmarks", new JSONArray());
            if (!root.has("capacityEstimates")) root.put("capacityEstimates", new JSONArray());
            if (!root.has("resistanceSamples")) root.put("resistanceSamples", new JSONArray());
            if (!root.has("alarmLogs")) root.put("alarmLogs", new JSONArray());
            if (!root.has("whitelistPackages")) root.put("whitelistPackages", defaultWhitelist());
            if (!root.has("standbyReports")) root.put("standbyReports", new JSONArray());
            if (!root.has("actionLogs")) root.put("actionLogs", new JSONArray());
            if (!root.has("detectedInvertedPolarity")) root.put("detectedInvertedPolarity", -1);
        } catch (Throwable ignored) {}
    }

    public static int getDetectedInvertedPolarity(Context ctx) {
        try {
            return loadStateObject(ctx).optInt("detectedInvertedPolarity", -1);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    public static void setDetectedInvertedPolarity(Context ctx, boolean inverted) {
        synchronized (LOCK) {
            try {
                JSONObject state = loadStateObject(ctx);
                int val = inverted ? 1 : 0;
                if (state.optInt("detectedInvertedPolarity", -1) != val) {
                    state.put("detectedInvertedPolarity", val);
                    saveStateObject(ctx, state);
                }
            } catch (Throwable ignored) {}
        }
    }

    public static boolean saveStateObject(final Context ctx, JSONObject state) {
        final String snapshotStr;
        synchronized (LOCK) {
            memoryCache = state;
            snapshotStr = state.toString();
        }
        final Context appCtx = ctx.getApplicationContext();
        IO_EXEC.execute(new Runnable() {
            @Override
            public void run() {
                flushToDiskSync(appCtx, snapshotStr);
            }
        });
        return true;
    }

    public static boolean saveStateObjectSync(Context ctx, JSONObject state) {
        final String snapshotStr;
        synchronized (LOCK) {
            memoryCache = state;
            snapshotStr = state.toString();
        }
        return flushToDiskSync(ctx.getApplicationContext(), snapshotStr);
    }

    private static boolean flushToDiskSync(Context appCtx, String jsonStr) {
        synchronized (LOCK) {
            FileOutputStream fos = null;
            try {
                File dir = appCtx.getFilesDir();
                File tmp = new File(dir, STATE_FILE + ".tmp");
                File dst = new File(dir, STATE_FILE);
                byte[] bytes = jsonStr.getBytes(StandardCharsets.UTF_8);
                fos = new FileOutputStream(tmp);
                fos.write(bytes);
                fos.flush();
                fos.close();
                fos = null;
                if (dst.exists()) dst.delete();
                return tmp.renameTo(dst);
            } catch (Throwable ignored) {
                return false;
            } finally {
                try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
            }
        }
    }

    public static JSONObject getSettings(Context ctx) {
        return loadStateObject(ctx).optJSONObject("settings");
    }

    public static boolean updateSettings(Context ctx, String settingsJson) {
        synchronized (LOCK) {
            try {
                JSONObject state = loadStateObject(ctx);
                JSONObject incoming = new JSONObject(settingsJson);
                JSONObject cur = state.optJSONObject("settings");
                if (cur == null) cur = defaultSettings();
                JSONArray keys = incoming.names();
                if (keys != null) {
                    for (int i = 0; i < keys.length(); i++) {
                        String k = keys.getString(i);
                        cur.put(k, incoming.get(k));
                    }
                }
                state.put("settings", cur);
                return saveStateObject(ctx, state);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean saveBenchmarks(Context ctx, String benchmarksJson) {
        synchronized (LOCK) {
            try {
                JSONObject state = loadStateObject(ctx);
                JSONArray arr = new JSONArray(benchmarksJson);
                state.put("benchmarks", arr);
                return saveStateObject(ctx, state);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean saveWhitelist(Context ctx, String whitelistJson) {
        synchronized (LOCK) {
            try {
                JSONObject state = loadStateObject(ctx);
                JSONArray arr = new JSONArray(whitelistJson);
                state.put("whitelistPackages", arr);
                return saveStateObject(ctx, state);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean clearHistory(Context ctx) {
        synchronized (LOCK) {
            try {
                JSONObject state = loadStateObject(ctx);
                state.put("chargeSessions", new JSONArray());
                state.put("dischargeSessions", new JSONArray());
                state.put("capacityEstimates", new JSONArray());
                state.put("resistanceSamples", new JSONArray());
                state.put("alarmLogs", new JSONArray());
                state.put("standbyReports", new JSONArray());
                state.put("actionLogs", new JSONArray());
                state.put("totalWearCycles", 0.0);
                state.put("screenOnDrainMa", 0.0);
                state.put("screenOffDrainMa", 0.0);
                state.put("screenOnDrainSamples", 0);
                state.put("screenOffDrainSamples", 0);
                return saveStateObject(ctx, state);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static void prependCapped(JSONArray arr, JSONObject item, int maxItems) {
        try {
            List<Object> list = new ArrayList<Object>();
            list.add(item);
            for (int i = 0; i < arr.length() && list.size() < maxItems; i++) {
                list.add(arr.get(i));
            }
            while (arr.length() > 0) arr.remove(arr.length() - 1);
            for (Object o : list) arr.put(o);
        } catch (Throwable ignored) {}
    }

    /** Paylaşılabilir dosya oluşturur (cacheDir altında). */
    public static File writeExportFile(Context ctx, String filename, String content) {
        FileOutputStream fos = null;
        try {
            String safeName = filename.replaceAll("[^a-zA-Z0-9._-]", "_");
            if (safeName.isEmpty()) safeName = "pil_doktoru_rapor.txt";
            File outDir = new File(ctx.getCacheDir(), "exports");
            if (!outDir.exists()) outDir.mkdirs();
            File f = new File(outDir, safeName);
            fos = new FileOutputStream(f);
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            return f;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
        }
    }
}
