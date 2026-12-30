package com.erhan.uygulamakilidi;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.File;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Uygulama Kilidi Pro — Güvenli Depolama ve Oturum Yönetimi.
 * PIN/Desen/Kurtarma yanıtları tuzlu SHA-256 ile saklanır; harici depolamaya kesinlikle dokunulmaz.
 */
public class LockStorage {
    private static final String PREFS_NAME = "uygulama_kilidi_secure_prefs";
    private static final String KEY_SETTINGS = "settings_json";
    private static final String KEY_LOCKED_APPS = "locked_apps_json";
    private static final String KEY_PROFILES = "profiles_json";
    private static final String KEY_AUDIT_LOGS = "audit_logs_json";
    private static final String KEY_CRED_SALT = "cred_salt";
    private static final String KEY_PIN_HASH = "pin_hash";
    private static final String KEY_PATTERN_HASH = "pattern_hash";
    private static final String KEY_RECOVERY_Q = "recovery_q";
    private static final String KEY_RECOVERY_HASH = "recovery_hash";
    private static final String KEY_SETUP_DONE = "setup_done";
    private static final String KEY_FAILED_COUNT = "failed_count";
    private static final String KEY_COOLDOWN_UNTIL = "cooldown_until";

    // Bellek içi anlık kilit açma oturumları (packageName -> unlock timestamp / expiry)
    // Değer = Long.MAX_VALUE => ekran kapanana veya uygulamadan çıkana kadar açık
    // Değer > 0 => bu epoch ms'ye kadar açık
    private static final ConcurrentHashMap<String, Long> UNLOCKED_SESSIONS = new ConcurrentHashMap<>();
    private static volatile long selfUnlockedUntil = 0L;
    private static volatile String activeForegroundPkg = "";
    private static volatile String activeAppSessionPkg = "";

    private static final Object LOCK = new Object();

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ---------- Tuzlu SHA-256 Kimlik Doğrulama ----------

    private static String ensureSalt(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String salt = p.getString(KEY_CRED_SALT, null);
        if (salt == null || salt.length() < 16) {
            byte[] bytes = new byte[24];
            new SecureRandom().nextBytes(bytes);
            salt = Base64.encodeToString(bytes, Base64.NO_WRAP);
            p.edit().putString(KEY_CRED_SALT, salt).apply();
        }
        return salt;
    }

    public static String hashSecret(String secret, String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest((salt + "::" + secret.trim()).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return false;
        try {
            return MessageDigest.isEqual(a.getBytes("UTF-8"), b.getBytes("UTF-8"));
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isSetupComplete(Context ctx) {
        return prefs(ctx).getBoolean(KEY_SETUP_DONE, false);
    }

    public static boolean hasPin(Context ctx) {
        String h = prefs(ctx).getString(KEY_PIN_HASH, "");
        return h != null && !h.isEmpty();
    }

    public static boolean hasPattern(Context ctx) {
        String h = prefs(ctx).getString(KEY_PATTERN_HASH, "");
        return h != null && !h.isEmpty();
    }

    public static void savePin(Context ctx, String pin) {
        if (pin == null || pin.length() < 4) return;
        String salt = ensureSalt(ctx);
        String hash = hashSecret(pin, salt);
        prefs(ctx).edit()
            .putString(KEY_PIN_HASH, hash)
            .putBoolean(KEY_SETUP_DONE, true)
            .apply();
    }

    public static void savePattern(Context ctx, String patternCsv) {
        if (patternCsv == null || patternCsv.split("-").length < 4) return;
        String salt = ensureSalt(ctx);
        String hash = hashSecret(patternCsv, salt);
        prefs(ctx).edit()
            .putString(KEY_PATTERN_HASH, hash)
            .putBoolean(KEY_SETUP_DONE, true)
            .apply();
    }

    public static boolean verifyPin(Context ctx, String pin) {
        if (pin == null || pin.isEmpty()) return false;
        String stored = prefs(ctx).getString(KEY_PIN_HASH, "");
        if (stored == null || stored.isEmpty()) return false;
        String salt = ensureSalt(ctx);
        return constantTimeEquals(stored, hashSecret(pin, salt));
    }

    public static boolean verifyPattern(Context ctx, String patternCsv) {
        if (patternCsv == null || patternCsv.isEmpty()) return false;
        String stored = prefs(ctx).getString(KEY_PATTERN_HASH, "");
        if (stored == null || stored.isEmpty()) return false;
        String salt = ensureSalt(ctx);
        return constantTimeEquals(stored, hashSecret(patternCsv, salt));
    }

    public static void saveRecoveryQuestion(Context ctx, String question, String answer) {
        if (question == null || answer == null || answer.trim().isEmpty()) return;
        String salt = ensureSalt(ctx);
        String normalized = answer.trim().toLowerCase(java.util.Locale.forLanguageTag("tr-TR"));
        prefs(ctx).edit()
            .putString(KEY_RECOVERY_Q, question.trim())
            .putString(KEY_RECOVERY_HASH, hashSecret("rec:" + normalized, salt))
            .apply();
    }

    public static String getRecoveryQuestion(Context ctx) {
        return prefs(ctx).getString(KEY_RECOVERY_Q, "");
    }

    public static boolean hasRecoveryQuestion(Context ctx) {
        String q = getRecoveryQuestion(ctx);
        String h = prefs(ctx).getString(KEY_RECOVERY_HASH, "");
        return q != null && !q.isEmpty() && h != null && !h.isEmpty();
    }

    public static boolean verifyRecoveryAnswer(Context ctx, String answer) {
        if (answer == null || answer.trim().isEmpty()) return false;
        String stored = prefs(ctx).getString(KEY_RECOVERY_HASH, "");
        if (stored == null || stored.isEmpty()) return false;
        String salt = ensureSalt(ctx);
        String normalized = answer.trim().toLowerCase(java.util.Locale.forLanguageTag("tr-TR"));
        return constantTimeEquals(stored, hashSecret("rec:" + normalized, salt));
    }

    // ---------- Başarısız Deneme & Soğuma (Brute-Force Koruması) ----------

    public static int getFailedAttempts(Context ctx) {
        return prefs(ctx).getInt(KEY_FAILED_COUNT, 0);
    }

    public static int incrementFailedAttempts(Context ctx) {
        int next = getFailedAttempts(ctx) + 1;
        SharedPreferences.Editor ed = prefs(ctx).edit().putInt(KEY_FAILED_COUNT, next);
        if (next >= 5 && next % 5 == 0) {
            ed.putLong(KEY_COOLDOWN_UNTIL, System.currentTimeMillis() + 30_000L);
        }
        ed.apply();
        return next;
    }

    public static void resetFailedAttempts(Context ctx) {
        prefs(ctx).edit()
            .putInt(KEY_FAILED_COUNT, 0)
            .putLong(KEY_COOLDOWN_UNTIL, 0L)
            .apply();
    }

    public static long getCooldownRemainingMs(Context ctx) {
        long until = prefs(ctx).getLong(KEY_COOLDOWN_UNTIL, 0L);
        long rem = until - System.currentTimeMillis();
        return rem > 0 ? rem : 0L;
    }

    // ---------- Ayarlar ----------

    public static JSONObject getSettings(Context ctx) {
        synchronized (LOCK) {
            JSONObject defaults = defaultSettings();
            String raw = prefs(ctx).getString(KEY_SETTINGS, null);
            if (raw == null || raw.isEmpty()) return defaults;
            try {
                JSONObject saved = new JSONObject(raw);
                Iterator<String> keys = saved.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    defaults.put(k, saved.get(k));
                }
            } catch (Throwable ignored) {}
            return defaults;
        }
    }

    public static JSONObject defaultSettings() {
        JSONObject o = new JSONObject();
        try {
            o.put("protectionEnabled", true);
            o.put("authMode", "pin");             // "pin" | "pattern"
            o.put("biometricEnabled", true);
            o.put("autoBiometric", true);
            o.put("relockMode", "immediate");     // "immediate" | "screen_off" | "timeout_60" | "timeout_180" | "timeout_300" | "timeout_900"
            o.put("scrambleKeypad", false);
            o.put("hidePatternPath", false);
            o.put("fakeCrashEnabled", false);
            o.put("intruderSelfieEnabled", false);
            o.put("intruderThreshold", 3);
            o.put("alertNewApp", true);
            o.put("vibrateFeedback", true);
            o.put("protectSelf", true);
            o.put("scheduleEnabled", false);
            o.put("weekdayScheduleEnabled", true);
            o.put("weekdayStart", "09:00");
            o.put("weekdayEnd", "18:00");
            o.put("weekendScheduleEnabled", true);
            o.put("weekendStart", "10:00");
            o.put("weekendEnd", "22:00");
            o.put("scheduleStart", "09:00");
            o.put("scheduleEnd", "18:00");
            o.put("activeProfileId", "custom");
        } catch (Throwable ignored) {}
        return o;
    }

    public static void updateSettings(Context ctx, JSONObject patch) {
        if (patch == null) return;
        synchronized (LOCK) {
            JSONObject cur = getSettings(ctx);
            Iterator<String> keys = patch.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    cur.put(k, patch.get(k));
                } catch (Throwable ignored) {}
            }
            prefs(ctx).edit().putString(KEY_SETTINGS, cur.toString()).apply();
        }
    }

    public static boolean isProtectionEnabled(Context ctx) {
        return isSetupComplete(ctx) && getSettings(ctx).optBoolean("protectionEnabled", true);
    }

    public static boolean isScheduleActiveNow(JSONObject settings) {
        if (!settings.optBoolean("scheduleEnabled", false)) return true;
        Calendar cal = Calendar.getInstance();
        int dow = cal.get(Calendar.DAY_OF_WEEK);
        boolean isWeekend = (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY);
        int nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);

        if (isWeekend) {
            if (!settings.optBoolean("weekendScheduleEnabled", true)) return false;
            String start = settings.optString("weekendStart", "10:00");
            String end = settings.optString("weekendEnd", "22:00");
            return isTimeInRange(nowMin, parseHhMm(start, 10 * 60), parseHhMm(end, 22 * 60));
        } else {
            if (!settings.optBoolean("weekdayScheduleEnabled", true)) return false;
            String fallbackStart = settings.optString("scheduleStart", "09:00");
            String fallbackEnd = settings.optString("scheduleEnd", "18:00");
            String start = settings.optString("weekdayStart", fallbackStart);
            String end = settings.optString("weekdayEnd", fallbackEnd);
            return isTimeInRange(nowMin, parseHhMm(start, 9 * 60), parseHhMm(end, 18 * 60));
        }
    }

    private static boolean isTimeInRange(int nowMin, int startMin, int endMin) {
        if (startMin == endMin) return true;
        if (startMin < endMin) {
            return nowMin >= startMin && nowMin < endMin;
        }
        // Gece yarısını aşan zaman aralığı (örn. 22:00 - 07:00)
        return nowMin >= startMin || nowMin < endMin;
    }

    private static int parseHhMm(String s, int fallback) {
        try {
            String[] parts = s.split(":");
            int h = Integer.parseInt(parts[0].trim());
            int m = Integer.parseInt(parts[1].trim());
            if (h >= 0 && h <= 23 && m >= 0 && m <= 59) return h * 60 + m;
        } catch (Throwable ignored) {}
        return fallback;
    }

    // ---------- Kilitli Uygulamalar ----------

    public static Set<String> getLockedApps(Context ctx) {
        synchronized (LOCK) {
            Set<String> set = new HashSet<>();
            String raw = prefs(ctx).getString(KEY_LOCKED_APPS, "[]");
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String pkg = arr.optString(i, "");
                    if (!pkg.isEmpty() && !pkg.equals(ctx.getPackageName())) {
                        set.add(pkg);
                    }
                }
            } catch (Throwable ignored) {}
            return set;
        }
    }

    public static void setLockedApps(Context ctx, Set<String> apps) {
        synchronized (LOCK) {
            JSONArray arr = new JSONArray();
            if (apps != null) {
                for (String pkg : apps) {
                    if (pkg != null && !pkg.isEmpty() && !pkg.equals(ctx.getPackageName())) {
                        arr.put(pkg);
                    }
                }
            }
            prefs(ctx).edit().putString(KEY_LOCKED_APPS, arr.toString()).apply();
        }
    }

    public static boolean toggleLockedApp(Context ctx, String pkg, boolean locked) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(ctx.getPackageName())) return false;
        synchronized (LOCK) {
            Set<String> set = getLockedApps(ctx);
            if (locked) {
                set.add(pkg);
            } else {
                set.remove(pkg);
                UNLOCKED_SESSIONS.remove(pkg);
            }
            setLockedApps(ctx, set);
            return locked;
        }
    }

    // ---------- Oturum ve Yeniden Kilitleme Mantığı ----------

    public static void markAppUnlocked(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        JSONObject s = getSettings(ctx);
        String mode = s.optString("relockMode", "immediate");
        if ("screen_off".equals(mode)) {
            UNLOCKED_SESSIONS.put(pkg, Long.MAX_VALUE);
        } else if ("immediate".equals(mode)) {
            UNLOCKED_SESSIONS.put(pkg, Long.MAX_VALUE);
        } else {
            long timeoutMs = getTimeoutMs(mode);
            UNLOCKED_SESSIONS.put(pkg, System.currentTimeMillis() + timeoutMs);
        }
        activeAppSessionPkg = pkg;
    }

    public static void onAppLeft(Context ctx, String prevPkg) {
        if (prevPkg == null || prevPkg.isEmpty()) return;
        if (!UNLOCKED_SESSIONS.containsKey(prevPkg)) return;
        JSONObject s = getSettings(ctx);
        String mode = s.optString("relockMode", "immediate");
        if ("immediate".equals(mode)) {
            UNLOCKED_SESSIONS.remove(prevPkg);
        } else if (!"screen_off".equals(mode)) {
            long timeoutMs = getTimeoutMs(mode);
            UNLOCKED_SESSIONS.put(prevPkg, System.currentTimeMillis() + timeoutMs);
        }
    }

    public static boolean isAppCurrentlyUnlocked(String pkg) {
        Long until = UNLOCKED_SESSIONS.get(pkg);
        if (until == null) return false;
        if (until == Long.MAX_VALUE) return true;
        if (System.currentTimeMillis() <= until) return true;
        UNLOCKED_SESSIONS.remove(pkg);
        return false;
    }

    public static void relockAllSessions() {
        UNLOCKED_SESSIONS.clear();
        selfUnlockedUntil = 0L;
        activeAppSessionPkg = "";
    }

    public static void markSelfUnlocked() {
        // Kendi uygulamamız açıkken kısa aralıklarla tekrar sormasın (ekran kapanınca sıfırlanır)
        selfUnlockedUntil = System.currentTimeMillis() + 5 * 60_000L;
    }

    public static boolean isSelfUnlocked() {
        return System.currentTimeMillis() < selfUnlockedUntil;
    }

    public static void setActiveForegroundPkg(String pkg) {
        activeForegroundPkg = pkg != null ? pkg : "";
    }

    public static String getActiveForegroundPkg() {
        return activeForegroundPkg;
    }

    public static String getActiveAppSessionPkg() {
        return activeAppSessionPkg;
    }

    public static long getTimeoutMs(String mode) {
        if ("timeout_60".equals(mode)) return 60_000L;
        if ("timeout_180".equals(mode)) return 180_000L;
        if ("timeout_300".equals(mode)) return 300_000L;
        if ("timeout_900".equals(mode)) return 900_000L;
        return 0L;
    }

    public static boolean shouldLockPackage(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals(ctx.getPackageName())) return false;
        if (!isSetupComplete(ctx)) return false;
        JSONObject settings = getSettings(ctx);
        if (!settings.optBoolean("protectionEnabled", true)) return false;
        if (!isScheduleActiveNow(settings)) return false;
        Set<String> locked = getLockedApps(ctx);
        if (!locked.contains(pkg)) return false;
        return !isAppCurrentlyUnlocked(pkg);
    }

    // ---------- Güvenlik Profilleri ----------

    public static JSONArray getProfiles(Context ctx) {
        synchronized (LOCK) {
            String raw = prefs(ctx).getString(KEY_PROFILES, null);
            if (raw != null && !raw.isEmpty()) {
                try {
                    return new JSONArray(raw);
                } catch (Throwable ignored) {}
            }
            return new JSONArray();
        }
    }

    public static void saveProfiles(Context ctx, JSONArray profiles) {
        synchronized (LOCK) {
            prefs(ctx).edit().putString(KEY_PROFILES, profiles != null ? profiles.toString() : "[]").apply();
        }
    }

    // ---------- Güvenlik Günlüğü (Audit Log) ----------

    public static void appendAuditLog(Context ctx, String pkg, String appName, String method, boolean success, String photoPath) {
        synchronized (LOCK) {
            JSONArray arr = getAuditLogs(ctx);
            JSONArray next = new JSONArray();
            try {
                JSONObject item = new JSONObject();
                item.put("ts", System.currentTimeMillis());
                item.put("pkg", pkg != null ? pkg : "");
                item.put("appName", appName != null ? appName : pkg);
                item.put("method", method != null ? method : "pin");
                item.put("success", success);
                if (photoPath != null && !photoPath.isEmpty()) {
                    item.put("photo", photoPath);
                }
                next.put(item);
                int limit = Math.min(arr.length(), 119);
                for (int i = 0; i < limit; i++) {
                    next.put(arr.get(i));
                }
                prefs(ctx).edit().putString(KEY_AUDIT_LOGS, next.toString()).apply();
            } catch (Throwable ignored) {}
        }
    }

    public static JSONArray getAuditLogs(Context ctx) {
        synchronized (LOCK) {
            String raw = prefs(ctx).getString(KEY_AUDIT_LOGS, "[]");
            try {
                return new JSONArray(raw);
            } catch (Throwable ignored) {
                return new JSONArray();
            }
        }
    }

    public static void clearAuditLogs(Context ctx) {
        synchronized (LOCK) {
            prefs(ctx).edit().putString(KEY_AUDIT_LOGS, "[]").apply();
        }
    }

    // ---------- İzinsiz Giriş Fotoğrafları (Yalnızca dahili filesDir/intruders) ----------

    public static File getIntruderDir(Context ctx) {
        File dir = new File(ctx.getApplicationContext().getFilesDir(), "intruders");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public static List<File> listIntruderPhotos(Context ctx) {
        File dir = getIntruderDir(ctx);
        File[] files = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                if (f.isFile() && f.getName().endsWith(".jpg") && f.length() > 0) {
                    list.add(f);
                }
            }
            Collections.sort(list, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
        }
        return list;
    }

    public static void pruneIntruderPhotos(Context ctx, int maxCount) {
        List<File> list = listIntruderPhotos(ctx);
        for (int i = maxCount; i < list.size(); i++) {
            try { list.get(i).delete(); } catch (Throwable ignored) {}
        }
    }

    public static void deleteAllIntruderPhotos(Context ctx) {
        List<File> list = listIntruderPhotos(ctx);
        for (File f : list) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }
}
