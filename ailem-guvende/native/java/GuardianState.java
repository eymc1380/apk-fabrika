package com.erhan.ailemguvende;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ailem Güvende kalıcı durum deposu:
 * - Rol (unconfigured / master / target), Başlangıç Şifresi doğrulama ve bakım izin penceresi
 * - Saat manipülasyonuna dayanıklı (monotonic elapsedRealtime) kilit zamanlayıcı
 * - Uygulama bazlı şifre kuralları ve Muaf (Beyaz Liste) uygulamalar
 * - Uyku saatleri, çoklu bağlantı yolları, OTA güncelleme planı ve kurcalama günlükleri
 */
public class GuardianState {
    private static final String PREFS_NAME = "ailem_guvende_state";
    private static final Object LOCK = new Object();

    public static final String ROLE_UNCONFIGURED = "unconfigured";
    public static final String ROLE_MASTER = "master";
    public static final String ROLE_TARGET = "target";

    public static final Set<String> SYSTEM_EMERGENCY_PACKAGES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "com.android.dialer",
            "com.google.android.dialer",
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.android.incallui",
            "com.android.phone",
            "com.android.server.telecom",
            "com.android.emergency",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.samsung.android.app.contacts"
    )));

    private static volatile GuardianState instance;

    private final Context ctx;
    private final SharedPreferences prefs;

    // Bellek içi geçici oturum süreleri (uygulama kapanınca otomatik kilitlenir)
    private volatile long masterUnlockedUntilMs = 0L;
    private volatile long maintenanceUnlockedUntilMs = 0L;
    private volatile String activeSessionUnlockedPkg = "";
    private volatile long lastElapsedTickMs = 0L;
    private volatile long failedPinAttempts = 0L;
    private volatile long pinCooldownUntilMs = 0L;

    public static boolean isDigitsOnly(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    public static class AppLockRule {
        public String packageName;
        public String appName;
        public boolean locked;
        public String pinHash;       // Boş ise Ana Şifre ile açılır
        public boolean pinNumericOnly;
        public long tempUnlockUntilMs;
        public int dailyLimitMin;    // 0 = günlük kota yok
        public long usedTodayMs;
        public String usedDayKey;
        public int maxVolumePct = -1; // -1 = genel cihaz ayarı, 0 = sessiz, 1..100 = ses sınırı %

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("packageName", packageName);
                o.put("appName", appName == null ? packageName : appName);
                o.put("locked", locked);
                o.put("pinHash", pinHash == null ? "" : pinHash);
                o.put("hasCustomPin", pinHash != null && !pinHash.isEmpty());
                o.put("pinNumericOnly", pinNumericOnly);
                o.put("tempUnlockUntilMs", tempUnlockUntilMs);
                o.put("dailyLimitMin", dailyLimitMin);
                o.put("usedTodayMs", usedTodayMs);
                o.put("usedDayKey", usedDayKey == null ? "" : usedDayKey);
                o.put("maxVolumePct", maxVolumePct);
            } catch (Exception ignored) { }
            return o;
        }

        public static AppLockRule fromJson(JSONObject o) {
            AppLockRule r = new AppLockRule();
            r.packageName = o.optString("packageName", "");
            r.appName = o.optString("appName", r.packageName);
            r.locked = o.optBoolean("locked", false);
            r.pinHash = o.optString("pinHash", "");
            r.pinNumericOnly = o.optBoolean("pinNumericOnly", false);
            r.tempUnlockUntilMs = o.optLong("tempUnlockUntilMs", 0L);
            r.dailyLimitMin = o.optInt("dailyLimitMin", 0);
            r.usedTodayMs = o.optLong("usedTodayMs", 0L);
            r.usedDayKey = o.optString("usedDayKey", "");
            r.maxVolumePct = o.optInt("maxVolumePct", -1);
            return r;
        }
    }

    private GuardianState(Context context) {
        this.ctx = context.getApplicationContext();
        this.prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        ensureDefaults();
    }

    public static GuardianState get(Context context) {
        if (instance == null) {
            synchronized (LOCK) {
                if (instance == null) {
                    instance = new GuardianState(context);
                }
            }
        }
        return instance;
    }

    private void ensureDefaults() {
        synchronized (LOCK) {
            SharedPreferences.Editor ed = prefs.edit();
            boolean changed = false;
            if (prefs.getString("deviceId", "").isEmpty()) {
                ed.putString("deviceId", UUID.randomUUID().toString());
                changed = true;
            }
            if (prefs.getString("deviceName", "").isEmpty()) {
                String model = Build.MODEL == null ? "Android" : Build.MODEL.trim();
                ed.putString("deviceName", model);
                changed = true;
            }
            if (prefs.getString("localFolderPath", "").isEmpty()) {
                File docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
                File defDir = new File(docs, "AilemGuvende");
                ed.putString("localFolderPath", defDir.getAbsolutePath());
                changed = true;
            }
            if (!prefs.contains("tunnelBaseUrl")) {
                ed.putString("tunnelBaseUrl", "https://ntfy.sh");
                changed = true;
            }
            if (!prefs.contains("githubRepo")) {
                ed.putString("githubRepo", "eymc1380/apk-fabrika");
                changed = true;
            }
            if (!prefs.contains("githubTag")) {
                ed.putString("githubTag", "ailem-guvende-latest");
                changed = true;
            }
            if (!prefs.contains("whitelistJson")) {
                JSONArray wl = new JSONArray();
                wl.put("com.android.dialer");
                wl.put("com.google.android.dialer");
                wl.put("com.samsung.android.dialer");
                wl.put("com.android.mms");
                wl.put("com.google.android.apps.messaging");
                ed.putString("whitelistJson", wl.toString());
                changed = true;
            }
            if (changed) ed.apply();
        }
    }

    // ---------------- Kimlik, Rol ve Şifre Doğrulama ----------------

    public String getRole() {
        return prefs.getString("role", ROLE_UNCONFIGURED);
    }

    public String getDeviceId() {
        return prefs.getString("deviceId", "");
    }

    public String getDeviceName() {
        return prefs.getString("deviceName", Build.MODEL);
    }

    public void setDeviceName(String name) {
        if (name == null || name.trim().isEmpty()) return;
        prefs.edit().putString("deviceName", name.trim()).apply();
    }

    public String getFamilyId() {
        return prefs.getString("familyId", "");
    }

    public String getAesKeyB64() {
        return prefs.getString("aesKeyB64", "");
    }

    public String getHmacKeyB64() {
        return prefs.getString("hmacKeyB64", "");
    }

    public String getTopicPrefix() {
        return prefs.getString("topicPrefix", "");
    }

    public boolean isConfigured() {
        return !ROLE_UNCONFIGURED.equals(getRole())
                && !getFamilyId().isEmpty()
                && !getHmacKeyB64().isEmpty()
                && !prefs.getString("masterPassHash", "").isEmpty();
    }

    /**
     * İlk kurulum veya Ana/Hedef Cihaz eşleştirme.
     * Ana Cihaz olarak sayılabilmesi için başlangıç şifresinin doğru girilmiş olması zorunludur.
     */
    public boolean configureDevice(String role, String familyId, String masterPassword, String deviceName) {
        synchronized (LOCK) {
            if (masterPassword == null || masterPassword.trim().length() < 4) return false;
            String normFam = GuardianCrypto.normalizeFamilyId(familyId);
            if (normFam.isEmpty()) normFam = GuardianCrypto.generateFamilyId();

            String salt = GuardianCrypto.randomSaltB64();
            String passHash = GuardianCrypto.hashPassword(masterPassword, salt);
            GuardianCrypto.DerivedFamilyKeys keys = GuardianCrypto.deriveFamilyKeys(normFam, masterPassword);

            SharedPreferences.Editor ed = prefs.edit();
            ed.putString("role", ROLE_MASTER.equals(role) ? ROLE_MASTER : ROLE_TARGET);
            ed.putString("familyId", keys.familyId);
            ed.putString("masterSalt", salt);
            ed.putString("masterPassHash", passHash);
            ed.putBoolean("masterPassNumericOnly", isDigitsOnly(masterPassword != null ? masterPassword.trim() : ""));
            ed.putString("aesKeyB64", keys.aesKeyB64);
            ed.putString("hmacKeyB64", keys.hmacKeyB64);
            ed.putString("topicPrefix", keys.topicPrefix);
            if (ROLE_MASTER.equals(role)) {
                ed.putLong("masterCreatedAtMs", System.currentTimeMillis());
            }
            if (deviceName != null && !deviceName.trim().isEmpty()) {
                ed.putString("deviceName", deviceName.trim());
            }
            ed.remove("appliedCmdIds");
            ed.remove("lastAppliedSeq");
            ed.remove("lastTunnelMsgId");
            ed.remove("lastFileSourceHash");
            ed.apply();

            if (ROLE_MASTER.equals(role)) {
                masterUnlockedUntilMs = System.currentTimeMillis() + 15L * 60L * 1000L;
                maintenanceUnlockedUntilMs = 0L;
            } else {
                masterUnlockedUntilMs = 0L;
                // İlk kurulumda izinleri sorunsuz verebilmek için 10 dk kurulum penceresi
                maintenanceUnlockedUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L;
            }
            addTamperLog("KURULUM", "Cihaz '" + (ROLE_MASTER.equals(role) ? "Ana Cihaz" : "Hedef Cihaz") + "' olarak ayarlandı");
            return true;
        }
    }

    public boolean isMasterPasswordNumericOnly() {
        return prefs.getBoolean("masterPassNumericOnly", false);
    }

    public boolean isPinScreenNumericPreferred(String mode, String lockedPkg) {
        if (LockScreenActivity.MODE_APP_LOCK.equals(mode) && lockedPkg != null && !lockedPkg.isEmpty()) {
            AppLockRule r = getAppLocks().get(lockedPkg);
            if (r != null && r.pinHash != null && !r.pinHash.isEmpty()) {
                return r.pinNumericOnly;
            }
        }
        return isMasterPasswordNumericOnly();
    }

    public long getMasterCreatedAtMs() {
        return prefs.getLong("masterCreatedAtMs", 0L);
    }

    public JSONObject exportPairingBundle() {
        synchronized (LOCK) {
            JSONObject o = new JSONObject();
            try {
                if (!ROLE_MASTER.equals(getRole()) || !isMasterSessionActive()) return o;
                o.put("familyId", getFamilyId());
                o.put("masterSalt", prefs.getString("masterSalt", ""));
                o.put("masterPassHash", prefs.getString("masterPassHash", ""));
                o.put("masterPassNumericOnly", isMasterPasswordNumericOnly());
                o.put("aesKeyB64", getAesKeyB64());
                o.put("hmacKeyB64", getHmacKeyB64());
                o.put("topicPrefix", getTopicPrefix());
                o.put("tunnelBaseUrl", getTunnelBaseUrl());
                o.put("customFileUrl", getCustomFileUrl());
                o.put("customStatusUrl", getCustomStatusUrl());
                o.put("localFolderPath", getLocalFolderPath());
                o.put("lanEnabled", isLanEnabled());
                o.put("tunnelEnabled", isTunnelEnabled());
            } catch (Exception ignored) { }
            return o;
        }
    }

    public boolean applyPairedTargetBundle(JSONObject bundle, String deviceName) {
        synchronized (LOCK) {
            if (bundle == null) return false;
            String fam = GuardianCrypto.normalizeFamilyId(bundle.optString("familyId", ""));
            String salt = bundle.optString("masterSalt", "");
            String passHash = bundle.optString("masterPassHash", "");
            String aes = bundle.optString("aesKeyB64", "");
            String hmac = bundle.optString("hmacKeyB64", "");
            String topic = bundle.optString("topicPrefix", "");
            if (fam.isEmpty() || salt.isEmpty() || passHash.isEmpty() || aes.isEmpty() || hmac.isEmpty()) {
                return false;
            }
            SharedPreferences.Editor ed = prefs.edit();
            ed.putString("role", ROLE_TARGET);
            ed.putString("familyId", fam);
            ed.putString("masterSalt", salt);
            ed.putString("masterPassHash", passHash);
            if (bundle.has("masterPassNumericOnly")) {
                ed.putBoolean("masterPassNumericOnly", bundle.optBoolean("masterPassNumericOnly", false));
            }
            ed.putString("aesKeyB64", aes);
            ed.putString("hmacKeyB64", hmac);
            ed.putString("topicPrefix", topic);
            ed.putString("tunnelBaseUrl", bundle.optString("tunnelBaseUrl", "https://ntfy.sh"));
            ed.putString("customFileUrl", bundle.optString("customFileUrl", ""));
            ed.putString("customStatusUrl", bundle.optString("customStatusUrl", ""));
            String lfp = bundle.optString("localFolderPath", "");
            if (!lfp.isEmpty()) ed.putString("localFolderPath", lfp);
            ed.putBoolean("lanEnabled", bundle.optBoolean("lanEnabled", true));
            ed.putBoolean("tunnelEnabled", bundle.optBoolean("tunnelEnabled", true));
            if (deviceName != null && !deviceName.trim().isEmpty()) {
                ed.putString("deviceName", deviceName.trim());
            }
            ed.remove("appliedCmdIds");
            ed.remove("lastAppliedSeq");
            ed.remove("lastTunnelMsgId");
            ed.remove("lastFileSourceHash");
            ed.apply();

            masterUnlockedUntilMs = 0L;
            maintenanceUnlockedUntilMs = System.currentTimeMillis() + 10L * 60L * 1000L;
            addTamperLog("ESLESME", "Ana Cihaz onayı ile Hedef Cihaz olarak bağlandı (" + fam + ")");
            return true;
        }
    }

    public boolean verifyMasterPassword(String enteredPassword) {
        synchronized (LOCK) {
            long now = System.currentTimeMillis();
            if (now < pinCooldownUntilMs) {
                return false;
            }
            String salt = prefs.getString("masterSalt", "");
            String hash = prefs.getString("masterPassHash", "");
            boolean ok = GuardianCrypto.verifyPassword(enteredPassword, salt, hash);
            if (ok) {
                failedPinAttempts = 0;
                pinCooldownUntilMs = 0;
                prefs.edit().putBoolean("masterPassNumericOnly",
                        isDigitsOnly(enteredPassword != null ? enteredPassword.trim() : "")).apply();
            } else {
                failedPinAttempts++;
                if (failedPinAttempts >= 3) {
                    long sec = Math.min(300L, 15L * (failedPinAttempts - 2));
                    pinCooldownUntilMs = now + sec * 1000L;
                }
                addTamperLog("YANLIS_SIFRE", "Başarısız yönetici şifresi denemesi (#" + failedPinAttempts + ")");
            }
            return ok;
        }
    }

    public long getPinCooldownRemainingSec() {
        long rem = pinCooldownUntilMs - System.currentTimeMillis();
        return rem > 0 ? (rem + 999) / 1000 : 0;
    }

    /**
     * Ana Cihaz oturumunu şifre ile açar; şifre girilmedikçe Ana Cihaz yetkisi verilmez.
     */
    public boolean unlockMasterSession(String enteredPassword, int minutes) {
        if (!verifyMasterPassword(enteredPassword)) return false;
        masterUnlockedUntilMs = System.currentTimeMillis() + Math.max(1, minutes) * 60_000L;
        return true;
    }

    public void lockMasterSessionNow() {
        masterUnlockedUntilMs = 0L;
    }

    public boolean isMasterSessionActive() {
        return ROLE_MASTER.equals(getRole()) && System.currentTimeMillis() < masterUnlockedUntilMs;
    }

    /**
     * Hedef cihazda Ayarlar/Yönetici bakımı için geçici yönetici izni verir.
     */
    public boolean unlockMaintenanceWindow(String enteredPassword, int minutes) {
        if (!verifyMasterPassword(enteredPassword)) return false;
        maintenanceUnlockedUntilMs = System.currentTimeMillis() + Math.max(1, minutes) * 60_000L;
        addTamperLog("BAKIM_IZNI", minutes + " dk yönetici bakım izni verildi");
        return true;
    }

    public void lockMaintenanceWindow() {
        maintenanceUnlockedUntilMs = 0L;
    }

    public boolean isMaintenanceWindowActive() {
        return System.currentTimeMillis() < maintenanceUnlockedUntilMs;
    }

    public long getMaintenanceRemainingSec() {
        long rem = maintenanceUnlockedUntilMs - System.currentTimeMillis();
        return rem > 0 ? (rem + 999) / 1000 : 0;
    }

    public boolean changeMasterPassword(String oldPassword, String newPassword) {
        synchronized (LOCK) {
            if (!verifyMasterPassword(oldPassword)) return false;
            if (newPassword == null || newPassword.trim().length() < 4) return false;
            String role = getRole();
            return configureDevice(role, getFamilyId(), newPassword, getDeviceName());
        }
    }

    public boolean switchRoleWithPassword(String targetRole, String password) {
        synchronized (LOCK) {
            if (!verifyMasterPassword(password)) return false;
            String norm = ROLE_MASTER.equals(targetRole) ? ROLE_MASTER : ROLE_TARGET;
            prefs.edit()
                    .putString("role", norm)
                    .remove("appliedCmdIds")
                    .remove("lastAppliedSeq")
                    .remove("lastTunnelMsgId")
                    .apply();
            if (ROLE_MASTER.equals(norm)) {
                masterUnlockedUntilMs = System.currentTimeMillis() + 15L * 60L * 1000L;
            } else {
                masterUnlockedUntilMs = 0L;
            }
            addTamperLog("ROL_DEGISIMI", "Cihaz rolü '" + norm + "' olarak değiştirildi");
            return true;
        }
    }

    // ---------------- Ekran Kilidi & Saat Manipülasyonuna Dayanıklı Sayaç ----------------

    public boolean isScreenLocked() {
        return prefs.getBoolean("screenLocked", false);
    }

    public long getLockDurationMs() {
        return prefs.getLong("lockDurationMs", 0L);
    }

    public long getLockRemainingMs() {
        synchronized (LOCK) {
            if (!isScreenLocked()) return 0L;
            long dur = prefs.getLong("lockDurationMs", 0L);
            if (dur <= 0L) return -1L; // Süresiz (manuel açılana kadar)
            long rem = prefs.getLong("lockRemainingMs", 0L);
            if (lastElapsedTickMs > 0L) {
                long nowElapsed = SystemClock.elapsedRealtime();
                if (nowElapsed >= lastElapsedTickMs) {
                    rem = Math.max(0L, rem - (nowElapsed - lastElapsedTickMs));
                }
            }
            return rem;
        }
    }

    public String getLockMessage() {
        return prefs.getString("lockMessage", "Cihaz yönetici tarafından kilitlendi.");
    }

    public void startScreenLock(int durationMinutes, String message) {
        synchronized (LOCK) {
            long durMs = durationMinutes > 0 ? durationMinutes * 60_000L : 0L;
            long now = System.currentTimeMillis();
            lastElapsedTickMs = SystemClock.elapsedRealtime();
            prefs.edit()
                    .putBoolean("screenLocked", true)
                    .putLong("lockDurationMs", durMs)
                    .putLong("lockRemainingMs", durMs)
                    .putLong("lockStartedAtMs", now)
                    .putLong("lockUntilWallMs", durMs > 0 ? now + durMs : 0L)
                    .putString("lockMessage", (message == null || message.trim().isEmpty())
                            ? "Cihaz yönetici tarafından kilitlendi." : message.trim())
                    .apply();
            addTamperLog("EKRAN_KILIT", durationMinutes > 0 ? (durationMinutes + " dk kilit başlatıldı") : "Süresiz kilit başlatıldı");
        }
    }

    public void extendScreenLock(int deltaMinutes) {
        synchronized (LOCK) {
            if (!isScreenLocked()) {
                if (deltaMinutes > 0) startScreenLock(deltaMinutes, getLockMessage());
                return;
            }
            long dur = prefs.getLong("lockDurationMs", 0L);
            if (dur <= 0L) return; // Süresiz kilit
            long currentRem = Math.max(0L, getLockRemainingMs());
            long updated = Math.max(0L, currentRem + deltaMinutes * 60_000L);
            lastElapsedTickMs = SystemClock.elapsedRealtime();
            if (updated == 0L) {
                unlockScreen("Süre sıfırlandı");
                return;
            }
            prefs.edit()
                    .putLong("lockDurationMs", Math.max(dur, updated))
                    .putLong("lockRemainingMs", updated)
                    .putLong("lockUntilWallMs", System.currentTimeMillis() + updated)
                    .apply();
            addTamperLog("SURE_GUNCELLEME", (deltaMinutes >= 0 ? "+" : "") + deltaMinutes + " dk güncellendi");
        }
    }

    /**
     * ForegroundService her saniye bu metodu çağırır; sistem saati ileri alınsa bile monotonic süreyi eksiltir.
     * Süre dolduysa true döner.
     */
    public boolean tickLockTimer() {
        synchronized (LOCK) {
            if (!isScreenLocked()) {
                lastElapsedTickMs = 0L;
                return false;
            }
            long dur = prefs.getLong("lockDurationMs", 0L);
            if (dur <= 0L) return false; // Süresiz

            long nowElapsed = SystemClock.elapsedRealtime();
            if (lastElapsedTickMs <= 0L || nowElapsed < lastElapsedTickMs) {
                lastElapsedTickMs = nowElapsed;
                return false;
            }
            long delta = nowElapsed - lastElapsedTickMs;
            lastElapsedTickMs = nowElapsed;
            long rem = Math.max(0L, prefs.getLong("lockRemainingMs", 0L) - delta);
            prefs.edit().putLong("lockRemainingMs", rem).apply();
            if (rem <= 0L) {
                unlockScreen("Süre tamamlandı");
                return true;
            }
            return false;
        }
    }

    public void unlockScreen(String reason) {
        synchronized (LOCK) {
            lastElapsedTickMs = 0L;
            prefs.edit()
                    .putBoolean("screenLocked", false)
                    .putLong("lockDurationMs", 0L)
                    .putLong("lockRemainingMs", 0L)
                    .putLong("lockUntilWallMs", 0L)
                    .apply();
            addTamperLog("KILIT_ACILDI", reason == null ? "Yönetici kilidi açtı" : reason);
        }
    }

    // ---------------- Muaf (Beyaz Liste) Uygulamalar ----------------

    public Set<String> getWhitelistPackages() {
        synchronized (LOCK) {
            Set<String> set = new LinkedHashSet<>();
            try {
                JSONArray arr = new JSONArray(prefs.getString("whitelistJson", "[]"));
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "").trim();
                    if (!p.isEmpty()) set.add(p);
                }
            } catch (Exception ignored) { }
            return set;
        }
    }

    public JSONArray getWhitelistJsonArray() {
        JSONArray arr = new JSONArray();
        for (String p : getWhitelistPackages()) arr.put(p);
        return arr;
    }

    public boolean isWhitelisted(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        if (ctx.getPackageName().equals(packageName)) return true;
        if (SYSTEM_EMERGENCY_PACKAGES.contains(packageName)) return true;
        return getWhitelistPackages().contains(packageName);
    }

    public void setPackageWhitelisted(String packageName, boolean exempt) {
        if (packageName == null || packageName.trim().isEmpty()) return;
        synchronized (LOCK) {
            Set<String> set = getWhitelistPackages();
            if (exempt) {
                set.add(packageName.trim());
                // Beyaz listeye alınan uygulamanın kilidini de otomatik çöz
                Map<String, AppLockRule> rules = getAppLocks();
                AppLockRule r = rules.get(packageName.trim());
                if (r != null && r.locked) {
                    r.locked = false;
                    saveAppLocks(rules);
                }
            } else {
                set.remove(packageName.trim());
            }
            JSONArray arr = new JSONArray();
            for (String s : set) arr.put(s);
            prefs.edit().putString("whitelistJson", arr.toString()).apply();
            addTamperLog("BEYAZ_LISTE", packageName + (exempt ? " muaf tutuldu" : " muafiyetten çıkarıldı"));
        }
    }

    public void replaceWhitelist(JSONArray pkgs) {
        if (pkgs == null) return;
        synchronized (LOCK) {
            Set<String> set = new LinkedHashSet<>();
            for (int i = 0; i < pkgs.length(); i++) {
                String p = pkgs.optString(i, "").trim();
                if (!p.isEmpty()) set.add(p);
            }
            JSONArray clean = new JSONArray();
            for (String s : set) clean.put(s);
            prefs.edit().putString("whitelistJson", clean.toString()).apply();

            Map<String, AppLockRule> rules = getAppLocks();
            boolean rulesChanged = false;
            for (String s : set) {
                AppLockRule r = rules.get(s);
                if (r != null && r.locked) {
                    r.locked = false;
                    rulesChanged = true;
                }
            }
            if (rulesChanged) saveAppLocks(rules);
        }
    }

    // ---------------- Uygulama Bazlı Şifre / Kilit & Tek Tuşla Çözme ----------------

    public Map<String, AppLockRule> getAppLocks() {
        synchronized (LOCK) {
            Map<String, AppLockRule> map = new LinkedHashMap<>();
            try {
                JSONObject root = new JSONObject(prefs.getString("appLocksJson", "{}"));
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o != null) {
                        AppLockRule r = AppLockRule.fromJson(o);
                        if (r.packageName.isEmpty()) r.packageName = k;
                        map.put(k, r);
                    }
                }
            } catch (Exception ignored) { }
            return map;
        }
    }

    public void saveAppLocks(Map<String, AppLockRule> map) {
        synchronized (LOCK) {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, AppLockRule> e : map.entrySet()) {
                try {
                    root.put(e.getKey(), e.getValue().toJson());
                } catch (Exception ignored) { }
            }
            prefs.edit().putString("appLocksJson", root.toString()).apply();
        }
    }

    public void setAppLockRule(String packageName, String appName, boolean locked, String plainPinOrEmpty, int dailyLimitMin) {
        setAppLockRule(packageName, appName, locked, plainPinOrEmpty, dailyLimitMin, -2);
    }

    public void setAppLockRule(String packageName, String appName, boolean locked, String plainPinOrEmpty, int dailyLimitMin, int maxVolumePct) {
        if (packageName == null || packageName.trim().isEmpty()) return;
        synchronized (LOCK) {
            String pkg = packageName.trim();
            if (locked && isWhitelisted(pkg)) {
                // Muaf listesindeyse kilitlemeden önce muafiyetten çıkar
                setPackageWhitelisted(pkg, false);
            }
            Map<String, AppLockRule> map = getAppLocks();
            AppLockRule r = map.get(pkg);
            if (r == null) {
                r = new AppLockRule();
                r.packageName = pkg;
                r.usedDayKey = todayKey();
            }
            if (appName != null && !appName.trim().isEmpty()) r.appName = appName.trim();
            r.locked = locked;
            if (plainPinOrEmpty != null) {
                String trimmedPin = plainPinOrEmpty.trim();
                r.pinHash = trimmedPin.isEmpty()
                        ? ""
                        : GuardianCrypto.hashAppPin(getFamilyId(), trimmedPin);
                r.pinNumericOnly = !trimmedPin.isEmpty() && isDigitsOnly(trimmedPin);
            }
            if (dailyLimitMin >= 0) r.dailyLimitMin = dailyLimitMin;
            if (maxVolumePct >= -1) r.maxVolumePct = Math.min(100, maxVolumePct);
            if (locked) r.tempUnlockUntilMs = 0L;
            map.put(pkg, r);
            saveAppLocks(map);
            addTamperLog("UYGULAMA_KILIT", (r.appName != null ? r.appName : pkg) + (locked ? " şifrelendi" : " kilidi kaldırıldı"));
        }
    }

    public void setAppAudioLimit(String packageName, String appName, int maxVolumePct) {
        if (packageName == null || packageName.trim().isEmpty()) return;
        synchronized (LOCK) {
            String pkg = packageName.trim();
            Map<String, AppLockRule> map = getAppLocks();
            AppLockRule r = map.get(pkg);
            if (r == null) {
                r = new AppLockRule();
                r.packageName = pkg;
                r.locked = false;
                r.usedDayKey = todayKey();
            }
            if (appName != null && !appName.trim().isEmpty()) r.appName = appName.trim();
            int clamped = maxVolumePct < 0 ? -1 : Math.min(100, maxVolumePct);
            r.maxVolumePct = clamped;
            map.put(pkg, r);
            saveAppLocks(map);
            String desc = clamped < 0 ? "ses sınırı kaldırıldı" : (clamped == 0 ? "sessiz moda alındı" : ("ses sınırı %" + clamped + " yapıldı"));
            addTamperLog("UYGULAMA_SES", (r.appName != null ? r.appName : pkg) + " " + desc);
        }
    }

    /**
     * Ana cihazdan tek tuşla uygulama şifresi çözme:
     * packageName = "*" ise tüm uygulamaları çözer.
     * tempMinutes <= 0 ise kalıcı çözer; > 0 ise belirtilen dakika kadar serbest bırakır.
     */
    public void unlockAppOneTap(String packageName, int tempMinutes) {
        synchronized (LOCK) {
            Map<String, AppLockRule> map = getAppLocks();
            long now = System.currentTimeMillis();
            boolean all = "*".equals(packageName);
            for (AppLockRule r : map.values()) {
                if (all || r.packageName.equals(packageName)) {
                    if (tempMinutes > 0) {
                        r.tempUnlockUntilMs = now + tempMinutes * 60_000L;
                    } else {
                        r.locked = false;
                        r.tempUnlockUntilMs = 0L;
                    }
                }
            }
            saveAppLocks(map);
            if (!all && packageName != null) {
                activeSessionUnlockedPkg = packageName;
            }
            addTamperLog("TEK_TUS_COZ", (all ? "Tüm uygulamalar" : packageName)
                    + (tempMinutes > 0 ? (" " + tempMinutes + " dk serbest") : " tek tuşla çözüldü"));
        }
    }

    public boolean shouldPromptAppLock(String packageName) {
        if (packageName == null || packageName.isEmpty()) return false;
        if (isWhitelisted(packageName)) return false;
        if (isMaintenanceWindowActive()) return false;
        if (packageName.equals(activeSessionUnlockedPkg)) return false;

        Map<String, AppLockRule> map = getAppLocks();
        AppLockRule r = map.get(packageName);
        if (r == null) return false;
        long now = System.currentTimeMillis();
        if (r.tempUnlockUntilMs > 0L && now < r.tempUnlockUntilMs) {
            return false;
        }
        if (r.dailyLimitMin > 0) {
            String today = todayKey();
            long used = today.equals(r.usedDayKey) ? r.usedTodayMs : 0L;
            if (used >= r.dailyLimitMin * 60_000L) return true;
        }
        return r.locked;
    }

    public boolean verifyAppUnlockPin(String packageName, String enteredPin) {
        if (verifyMasterPassword(enteredPin)) {
            activeSessionUnlockedPkg = packageName;
            return true;
        }
        Map<String, AppLockRule> map = getAppLocks();
        AppLockRule r = map.get(packageName);
        if (r != null && r.pinHash != null && !r.pinHash.isEmpty()) {
            if (GuardianCrypto.verifyAppPin(getFamilyId(), enteredPin, r.pinHash)) {
                boolean num = isDigitsOnly(enteredPin != null ? enteredPin.trim() : "");
                if (r.pinNumericOnly != num) {
                    r.pinNumericOnly = num;
                    map.put(packageName, r);
                    saveAppLocks(map);
                }
                activeSessionUnlockedPkg = packageName;
                return true;
            }
        }
        return false;
    }

    public void clearSessionAppUnlock() {
        activeSessionUnlockedPkg = "";
    }

    public void setActiveSessionUnlockedPkg(String pkg) {
        activeSessionUnlockedPkg = pkg == null ? "" : pkg;
    }

    public String getActiveSessionUnlockedPkg() {
        return activeSessionUnlockedPkg;
    }

    public void addAppUsageMs(String packageName, long deltaMs) {
        if (packageName == null || deltaMs <= 0) return;
        synchronized (LOCK) {
            Map<String, AppLockRule> map = getAppLocks();
            AppLockRule r = map.get(packageName);
            if (r == null || r.dailyLimitMin <= 0) return;
            String today = todayKey();
            if (!today.equals(r.usedDayKey)) {
                r.usedDayKey = today;
                r.usedTodayMs = 0L;
            }
            r.usedTodayMs += deltaMs;
            map.put(packageName, r);
            saveAppLocks(map);
        }
    }

    // ---------------- Ses Sınırlandırma / Sessiz Ayarları ----------------

    public JSONObject getAudioPolicy() {
        try {
            String raw = prefs.getString("audioPolicyJson", "");
            if (!raw.isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) { }
        JSONObject def = new JSONObject();
        try {
            def.put("mode", "none"); // none | limit | mute
            def.put("maxVolumePct", 100);
            def.put("muteOnLock", true);
        } catch (Exception ignored) { }
        return def;
    }

    public void setAudioPolicy(String mode, int maxVolumePct, boolean muteOnLock) {
        try {
            String cleanMode = "mute".equalsIgnoreCase(mode) ? "mute"
                    : ("limit".equalsIgnoreCase(mode) ? "limit" : "none");
            int pct = "mute".equals(cleanMode) ? 0 : Math.max(0, Math.min(100, maxVolumePct));
            if ("none".equals(cleanMode)) pct = 100;
            JSONObject o = new JSONObject();
            o.put("mode", cleanMode);
            o.put("maxVolumePct", pct);
            o.put("muteOnLock", muteOnLock);
            prefs.edit().putString("audioPolicyJson", o.toString()).apply();
            String lbl = "mute".equals(cleanMode) ? "Tam Sessiz (%0)"
                    : ("limit".equals(cleanMode) ? ("Maks %" + pct + " Ses Sınırı") : "Ses Sınırı Kaldırıldı");
            addTamperLog("SES_KURALI", lbl + (muteOnLock ? " (Kilitli ekranda sessiz)" : ""));
        } catch (Exception ignored) { }
    }

    public int getEffectiveMaxVolumePct(String foregroundPkg, boolean lockActive) {
        JSONObject ap = getAudioPolicy();
        String mode = ap.optString("mode", "none");
        boolean muteOnLock = ap.optBoolean("muteOnLock", true);
        int globalMax = "mute".equals(mode) ? 0
                : ("limit".equals(mode) ? Math.max(0, Math.min(100, ap.optInt("maxVolumePct", 50))) : -1);

        if (lockActive && muteOnLock) {
            return 0;
        }
        if (foregroundPkg != null && !foregroundPkg.isEmpty()) {
            AppLockRule r = getAppLocks().get(foregroundPkg);
            if (r != null && r.maxVolumePct >= 0) {
                int appCap = Math.min(100, r.maxVolumePct);
                return globalMax >= 0 ? Math.min(globalMax, appCap) : appCap;
            }
        }
        return globalMax;
    }

    // ---------------- Uyku Saatleri & Koruma Ayarları ----------------

    public JSONObject getSleepSchedule() {
        try {
            String raw = prefs.getString("sleepScheduleJson", "");
            if (!raw.isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) { }
        JSONObject def = new JSONObject();
        try {
            def.put("enabled", false);
            def.put("startHHMM", "22:00");
            def.put("endHHMM", "07:30");
        } catch (Exception ignored) { }
        return def;
    }

    public void setSleepSchedule(boolean enabled, String startHHMM, String endHHMM) {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("startHHMM", startHHMM == null ? "22:00" : startHHMM);
            o.put("endHHMM", endHHMM == null ? "07:30" : endHHMM);
            prefs.edit().putString("sleepScheduleJson", o.toString()).apply();
            addTamperLog("UYKU_PLANI", enabled ? ("Aktif (" + startHHMM + " - " + endHHMM + ")") : "Kapalı");
        } catch (Exception ignored) { }
    }

    public boolean isInSleepWindowNow() {
        JSONObject s = getSleepSchedule();
        if (!s.optBoolean("enabled", false)) return false;
        int startMin = parseHhmmMinutes(s.optString("startHHMM", "22:00"));
        int endMin = parseHhmmMinutes(s.optString("endHHMM", "07:30"));
        if (startMin < 0 || endMin < 0 || startMin == endMin) return false;
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
        if (startMin < endMin) {
            return nowMin >= startMin && nowMin < endMin;
        } else {
            return nowMin >= startMin || nowMin < endMin;
        }
    }

    public boolean isBlockSettingsTamper() {
        return prefs.getBoolean("blockSettingsTamper", true);
    }

    public boolean isBlockUninstall() {
        return prefs.getBoolean("blockUninstall", true);
    }

    public boolean isBlockFactoryResetIfOwner() {
        return prefs.getBoolean("blockFactoryResetIfOwner", true);
    }

    public void setProtectionFlags(boolean blockSettings, boolean blockUninstall, boolean blockReset) {
        prefs.edit()
                .putBoolean("blockSettingsTamper", blockSettings)
                .putBoolean("blockUninstall", blockUninstall)
                .putBoolean("blockFactoryResetIfOwner", blockReset)
                .apply();
    }

    // ---------------- Çoklu Bağlantı & Dosya Yolu Ayarları ----------------

    public String getLocalFolderPath() {
        return prefs.getString("localFolderPath", "");
    }

    public void setLocalFolderPath(String path) {
        if (path == null) path = "";
        prefs.edit().putString("localFolderPath", path.trim()).apply();
    }

    public String getSafTreeUri() {
        return prefs.getString("safTreeUri", "");
    }

    public void setSafTreeUri(String uri) {
        prefs.edit().putString("safTreeUri", uri == null ? "" : uri.trim()).apply();
    }

    public boolean isLanEnabled() {
        return prefs.getBoolean("lanEnabled", true);
    }

    public boolean isTunnelEnabled() {
        return prefs.getBoolean("tunnelEnabled", true);
    }

    public String getTunnelBaseUrl() {
        return prefs.getString("tunnelBaseUrl", "https://ntfy.sh");
    }

    public String getCustomFileUrl() {
        return prefs.getString("customFileUrl", "");
    }

    public String getCustomStatusUrl() {
        return prefs.getString("customStatusUrl", "");
    }

    public String getCustomFileAuth() {
        return prefs.getString("customFileAuth", "");
    }

    public void setConnectionConfig(boolean lan, boolean tunnel, String tunnelBase, String customFileUrl, String customStatusUrl, String customAuth) {
        prefs.edit()
                .putBoolean("lanEnabled", lan)
                .putBoolean("tunnelEnabled", tunnel)
                .putString("tunnelBaseUrl", (tunnelBase == null || tunnelBase.trim().isEmpty()) ? "https://ntfy.sh" : tunnelBase.trim().replaceAll("/+$", ""))
                .putString("customFileUrl", customFileUrl == null ? "" : customFileUrl.trim())
                .putString("customStatusUrl", customStatusUrl == null ? "" : customStatusUrl.trim())
                .putString("customFileAuth", customAuth == null ? "" : customAuth.trim())
                .apply();
    }

    // ---------------- Tekrar Saldırısı (Replay) Koruması ----------------

    public long nextOutboundSeq() {
        synchronized (LOCK) {
            long prev = prefs.getLong("lastOutboundSeq", 0L);
            long next = Math.max(System.currentTimeMillis(), prev + 1L);
            prefs.edit().putLong("lastOutboundSeq", next).apply();
            return next;
        }
    }

    public boolean hasProcessedCommand(String commandId, long seq) {
        synchronized (LOCK) {
            if (commandId == null || commandId.isEmpty()) return true;
            try {
                JSONArray arr = new JSONArray(prefs.getString("appliedCmdIds", "[]"));
                for (int i = 0; i < arr.length(); i++) {
                    if (commandId.equals(arr.optString(i))) return true;
                }
            } catch (Exception ignored) { }
            long maxSeq = prefs.getLong("lastAppliedSeq", 0L);
            // Çok eski (replay) paketleri engelle
            return seq > 0 && maxSeq > 0 && seq + 60_000L < maxSeq;
        }
    }

    public void markCommandProcessed(String commandId, long seq) {
        synchronized (LOCK) {
            try {
                JSONArray arr = new JSONArray(prefs.getString("appliedCmdIds", "[]"));
                arr.put(commandId);
                JSONArray trimmed = new JSONArray();
                int start = Math.max(0, arr.length() - 60);
                for (int i = start; i < arr.length(); i++) trimmed.put(arr.getString(i));
                long maxSeq = Math.max(prefs.getLong("lastAppliedSeq", 0L), seq);
                prefs.edit()
                        .putString("appliedCmdIds", trimmed.toString())
                        .putLong("lastAppliedSeq", maxSeq)
                        .apply();
            } catch (Exception ignored) { }
        }
    }

    public boolean markOfflineCodeUsedIfNew(String code) {
        synchronized (LOCK) {
            try {
                JSONArray arr = new JSONArray(prefs.getString("usedOfflineCodes", "[]"));
                long now = System.currentTimeMillis();
                JSONArray fresh = new JSONArray();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    if (now - o.optLong("ts", 0L) < 25L * 60L * 1000L) {
                        if (code.equals(o.optString("code"))) return false;
                        fresh.put(o);
                    }
                }
                JSONObject item = new JSONObject();
                item.put("code", code);
                item.put("ts", now);
                fresh.put(item);
                prefs.edit().putString("usedOfflineCodes", fresh.toString()).apply();
                return true;
            } catch (Exception e) {
                return true;
            }
        }
    }

    // ---------------- OTA Güncelleme Durumu & Planı ----------------

    public String getScheduledUpdateHHMM() {
        return prefs.getString("scheduledUpdateHHMM", "");
    }

    public String getPendingUpdateUrl() {
        return prefs.getString("pendingUpdateUrl", "");
    }

    public long getPendingUpdateVersionCode() {
        return prefs.getLong("pendingUpdateVersionCode", 0L);
    }

    public String getLastUpdateStatus() {
        return prefs.getString("lastUpdateStatus", "Güncelleme beklenmiyor");
    }

    public String getLastUpdateAppliedDay() {
        return prefs.getString("lastUpdateAppliedDay", "");
    }

    public void setScheduledUpdate(String url, long versionCode, String hhmm) {
        prefs.edit()
                .putString("pendingUpdateUrl", url == null ? "" : url.trim())
                .putLong("pendingUpdateVersionCode", versionCode)
                .putString("scheduledUpdateHHMM", hhmm == null ? "" : hhmm.trim())
                .apply();
    }

    public void setLastUpdateStatus(String status) {
        prefs.edit().putString("lastUpdateStatus", status == null ? "" : status).apply();
    }

    public void markScheduledUpdateRunToday() {
        prefs.edit().putString("lastUpdateAppliedDay", todayKey()).apply();
    }

    public String getGithubRepo() {
        return prefs.getString("githubRepo", "eymc1380/apk-fabrika");
    }

    public String getGithubTag() {
        return prefs.getString("githubTag", "ailem-guvende-latest");
    }

    // ---------------- Kurcalama & Aktivite Günlükleri ----------------

    public void addTamperLog(String type, String message) {
        synchronized (LOCK) {
            try {
                JSONArray arr = new JSONArray(prefs.getString("tamperLogsJson", "[]"));
                JSONObject row = new JSONObject();
                row.put("ts", System.currentTimeMillis());
                row.put("time", new SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(new Date()));
                row.put("type", type);
                row.put("message", message);

                JSONArray next = new JSONArray();
                next.put(row);
                for (int i = 0; i < Math.min(79, arr.length()); i++) {
                    next.put(arr.get(i));
                }
                prefs.edit().putString("tamperLogsJson", next.toString()).apply();
            } catch (Exception ignored) { }
        }
    }

    public JSONArray getTamperLogs() {
        try {
            return new JSONArray(prefs.getString("tamperLogsJson", "[]"));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    // ---------------- Ana Cihazdaki Eşleştirilmiş Hedef Cihaz Önbelleği ----------------

    public void upsertPairedTarget(JSONObject statusJson, String channel) {
        if (statusJson == null) return;
        String tid = statusJson.optString("deviceId", "");
        if (tid.isEmpty() || tid.equals(getDeviceId())) return;
        synchronized (LOCK) {
            try {
                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                JSONObject prev = all.optJSONObject(tid);
                if (prev != null) {
                    JSONArray newApps = statusJson.optJSONArray("installedApps");
                    if (newApps == null || newApps.length() == 0) {
                        JSONArray oldApps = prev.optJSONArray("installedApps");
                        if (oldApps != null && oldApps.length() > 0) {
                            statusJson.put("installedApps", oldApps);
                        }
                    }
                    if (statusJson.optString("localIp", "").isEmpty() && !prev.optString("localIp", "").isEmpty()) {
                        statusJson.put("localIp", prev.optString("localIp", ""));
                    }
                    if (statusJson.optInt("httpPort", 0) <= 0 && prev.optInt("httpPort", 0) > 0) {
                        statusJson.put("httpPort", prev.optInt("httpPort", LanLinkManager.HTTP_PORT));
                    }
                }
                JSONObject aliases = new JSONObject(prefs.getString("targetAliasesJson", "{}"));
                String pendingAlias = aliases.optString(tid, "").trim();
                if (!pendingAlias.isEmpty()) {
                    if (pendingAlias.equals(statusJson.optString("deviceName", "").trim())) {
                        aliases.remove(tid);
                        prefs.edit().putString("targetAliasesJson", aliases.toString()).apply();
                    } else {
                        statusJson.put("deviceName", pendingAlias);
                    }
                }
                statusJson.put("lastSeenAt", System.currentTimeMillis());
                if (channel != null && !channel.isEmpty()) statusJson.put("lastChannel", channel);
                all.put(tid, statusJson);
                prefs.edit().putString("pairedTargetsJson", all.toString()).apply();
            } catch (Exception ignored) { }
        }
    }

    public boolean removePairedTarget(String deviceId) {
        if (deviceId == null || deviceId.trim().isEmpty()) return false;
        String tid = deviceId.trim();
        synchronized (LOCK) {
            try {
                pendingAppChunks.remove(tid);
                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                boolean existed = all.has(tid);
                all.remove(tid);
                JSONObject aliases = new JSONObject(prefs.getString("targetAliasesJson", "{}"));
                aliases.remove(tid);
                prefs.edit()
                        .putString("pairedTargetsJson", all.toString())
                        .putString("targetAliasesJson", aliases.toString())
                        .apply();
                if (existed) addTamperLog("HEDEF_SILINDI", "Eski/seçili hedef kaydı silindi (" + tid.substring(0, Math.min(8, tid.length())) + ")");
                return existed;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public boolean renamePairedTarget(String deviceId, String newName) {
        if (deviceId == null || deviceId.trim().isEmpty() || newName == null || newName.trim().isEmpty()) return false;
        String tid = deviceId.trim();
        String cleanName = newName.trim();
        synchronized (LOCK) {
            try {
                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                JSONObject target = all.optJSONObject(tid);
                if (target != null) {
                    target.put("deviceName", cleanName);
                    all.put(tid, target);
                }
                JSONObject aliases = new JSONObject(prefs.getString("targetAliasesJson", "{}"));
                aliases.put(tid, cleanName);
                prefs.edit()
                        .putString("pairedTargetsJson", all.toString())
                        .putString("targetAliasesJson", aliases.toString())
                        .apply();
                addTamperLog("HEDEF_ADI", "Hedef cihaz yeniden adlandırıldı: " + cleanName);
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public boolean updatePairedTargetIp(String deviceId, String newIp, int port) {
        if (deviceId == null || deviceId.trim().isEmpty()) return false;
        String tid = deviceId.trim();
        synchronized (LOCK) {
            try {
                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                JSONObject target = all.optJSONObject(tid);
                if (target == null) return false;
                if (newIp != null && !newIp.trim().isEmpty()) {
                    target.put("localIp", newIp.trim());
                }
                if (port > 0) {
                    target.put("httpPort", port);
                }
                all.put(tid, target);
                prefs.edit().putString("pairedTargetsJson", all.toString()).apply();
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    private final Map<String, Map<Integer, JSONArray>> pendingAppChunks = new HashMap<>();

    public void upsertTargetAppsChunk(JSONObject chunkJson, String channel) {
        if (chunkJson == null) return;
        String tid = chunkJson.optString("deviceId", "");
        if (tid.isEmpty() || tid.equals(getDeviceId())) return;
        int idx = chunkJson.optInt("chunkIndex", 0);
        int total = chunkJson.optInt("totalChunks", 1);
        JSONArray apps = chunkJson.optJSONArray("apps");
        if (apps == null || total <= 0) return;

        synchronized (LOCK) {
            try {
                Map<Integer, JSONArray> map = pendingAppChunks.get(tid);
                if (map == null || idx == 0) {
                    map = new HashMap<>();
                    pendingAppChunks.put(tid, map);
                }
                map.put(idx, apps);
                if (map.size() < total) return;

                JSONArray merged = new JSONArray();
                for (int i = 0; i < total; i++) {
                    JSONArray part = map.get(i);
                    if (part == null) return;
                    for (int j = 0; j < part.length(); j++) {
                        JSONObject raw = part.optJSONObject(j);
                        if (raw == null) continue;
                        JSONObject item = new JSONObject();
                        item.put("packageName", raw.optString("p", raw.optString("packageName", "")));
                        item.put("appName", raw.optString("n", raw.optString("appName", "")));
                        item.put("isSystem", raw.optInt("s", raw.optBoolean("isSystem", false) ? 1 : 0) == 1);
                        merged.put(item);
                    }
                }
                pendingAppChunks.remove(tid);

                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                JSONObject prev = all.optJSONObject(tid);
                if (prev == null) prev = new JSONObject();
                prev.put("deviceId", tid);
                prev.put("installedApps", merged);
                prev.put("lastSeenAt", System.currentTimeMillis());
                if (channel != null && !channel.isEmpty()) prev.put("lastChannel", channel);
                all.put(tid, prev);
                prefs.edit().putString("pairedTargetsJson", all.toString()).apply();
            } catch (Exception ignored) { }
        }
    }

    public JSONArray getPairedTargetsList() {
        synchronized (LOCK) {
            JSONArray out = new JSONArray();
            try {
                JSONObject all = new JSONObject(prefs.getString("pairedTargetsJson", "{}"));
                Iterator<String> it = all.keys();
                while (it.hasNext()) {
                    JSONObject item = all.optJSONObject(it.next());
                    if (item != null) out.put(item);
                }
            } catch (Exception ignored) { }
            return out;
        }
    }

    public void setLastFileSourceHash(String hash) {
        prefs.edit().putString("lastFileSourceHash", hash == null ? "" : hash).apply();
    }

    public String getLastFileSourceHash() {
        return prefs.getString("lastFileSourceHash", "");
    }

    public void setLastTunnelMsgId(String id) {
        prefs.edit().putString("lastTunnelMsgId", id == null ? "" : id).apply();
    }

    public String getLastTunnelMsgId() {
        return prefs.getString("lastTunnelMsgId", "");
    }

    public void setLastMasterEndpoint(String ip, int port) {
        if (ip == null || ip.trim().isEmpty()) return;
        prefs.edit()
                .putString("lastMasterIp", ip.trim())
                .putInt("lastMasterPort", port > 0 ? port : LanLinkManager.HTTP_PORT)
                .apply();
    }

    public String getLastMasterIp() {
        return prefs.getString("lastMasterIp", "");
    }

    public int getLastMasterPort() {
        return prefs.getInt("lastMasterPort", LanLinkManager.HTTP_PORT);
    }

    private static int parseHhmmMinutes(String hhmm) {
        try {
            String[] p = hhmm.trim().split(":");
            int h = Integer.parseInt(p[0]);
            int m = Integer.parseInt(p[1]);
            if (h < 0 || h > 23 || m < 0 || m > 59) return -1;
            return h * 60 + m;
        } catch (Exception e) {
            return -1;
        }
    }

    public static String todayKey() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
    }
}
