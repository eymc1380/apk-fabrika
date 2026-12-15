package com.erhan.ailemguvende;

import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Uzaktan (GitHub Release / Ana Cihaz LAN / Özel URL) ve belirlenen saatte otomatik APK güncelleme yöneticisi.
 * - Device Owner modunda PackageInstaller.Session ile karşı taraf onayı olmadan tamamen sessiz kurar.
 * - Standart modda imza/paket doğrulaması yapıp sistem yükleyicisini açar.
 */
public class ApkUpdateManager {
    public interface ProgressCallback {
        void onProgress(int pct, String message);
    }

    private static volatile long ownInstallerAllowedUntilMs = 0L;
    private static volatile int autoConfirmAttemptsLeft = 0;
    private static volatile File pendingOtaApkFile = null;
    private static volatile long lastCommitResultMs = 0L;

    public static void markOwnInstallerAllowed(long durationMs) {
        if (durationMs <= 0L) {
            ownInstallerAllowedUntilMs = 0L;
            autoConfirmAttemptsLeft = 0;
            android.util.Log.i("AilemGuvendeOTA", "markOwnInstallerAllowed(0) cleared");
        } else {
            ownInstallerAllowedUntilMs = System.currentTimeMillis() + durationMs;
            autoConfirmAttemptsLeft = 4;
            android.util.Log.i("AilemGuvendeOTA", "markOwnInstallerAllowed(" + durationMs + "ms) active="
                    + (GuardianAccessibilityService.getActiveInstance() != null));
            GuardianAccessibilityService.startOtaWatcherFromAnyThread();
        }
    }

    public static boolean isOwnInstallerWindowAllowed() {
        return System.currentTimeMillis() < ownInstallerAllowedUntilMs;
    }

    public static void notifyCommitResultReceived() {
        lastCommitResultMs = System.currentTimeMillis();
    }

    public static boolean consumeAutoConfirmAttempt() {
        if (!isOwnInstallerWindowAllowed() || autoConfirmAttemptsLeft <= 0) {
            return false;
        }
        autoConfirmAttemptsLeft--;
        return true;
    }

    public static void setPendingOtaApkFile(File apkFile) {
        pendingOtaApkFile = apkFile;
    }

    public static boolean launchActivitySafely(Context ctx, Intent intent) {
        if (intent == null) return false;
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        GuardianAccessibilityService acc = GuardianAccessibilityService.getActiveInstance();
        if (acc != null) {
            try {
                acc.startActivity(intent);
                android.util.Log.i("AilemGuvendeOTA", "launchActivitySafely via AccessibilityService ok");
                return true;
            } catch (Exception e) {
                android.util.Log.w("AilemGuvendeOTA", "launchActivitySafely via Accessibility failed: " + e.getMessage());
            }
        }
        GuardianForegroundService fg = GuardianForegroundService.getActiveInstance();
        if (fg != null) {
            try {
                fg.startActivity(intent);
                android.util.Log.i("AilemGuvendeOTA", "launchActivitySafely via ForegroundService ok");
                return true;
            } catch (Exception e) {
                android.util.Log.w("AilemGuvendeOTA", "launchActivitySafely via ForegroundService failed: " + e.getMessage());
            }
        }
        if (ctx != null) {
            try {
                ctx.startActivity(intent);
                android.util.Log.i("AilemGuvendeOTA", "launchActivitySafely via Context ok");
                return true;
            } catch (Exception e) {
                android.util.Log.w("AilemGuvendeOTA", "launchActivitySafely via Context failed: " + e.getMessage());
            }
        }
        return false;
    }

    public static boolean resumePendingUpdateIfPermitted(Context ctx) {
        try {
            File f = pendingOtaApkFile;
            if (f == null || !f.exists()) return false;
            if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
                return false;
            }
            if (!verifyApkPackageAndSignature(ctx, f)) return false;
            markOwnInstallerAllowed(120_000L);
            long launchAt = System.currentTimeMillis();
            boolean launched = installViaPackageInstallerSession(ctx, f);
            if (!launched) {
                launchFileProviderInstaller(ctx, f);
            } else {
                scheduleSessionWatchdog(ctx, f, launchAt);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void scheduleSessionWatchdog(Context ctx, File apkFile, long launchedAtMs) {
        Context appCtx = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                Thread.sleep(8000L);
            } catch (InterruptedException ignored) {
                return;
            }
            if (lastCommitResultMs < launchedAtMs
                    && isOwnInstallerWindowAllowed()
                    && apkFile != null && apkFile.exists()) {
                android.util.Log.i("AilemGuvendeOTA", "scheduleSessionWatchdog firing FileProvider fallback");
                launchFileProviderInstaller(appCtx, apkFile);
            }
        }).start();
    }

    public static JSONObject checkLatestGithubRelease(Context ctx) {
        JSONObject out = new JSONObject();
        HttpURLConnection c = null;
        try {
            GuardianState st = GuardianState.get(ctx);
            String apiUrl = "https://api.github.com/repos/" + st.getGithubRepo()
                    + "/releases/tags/" + st.getGithubTag();
            c = (HttpURLConnection) new URL(apiUrl).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("User-Agent", "AilemGuvende/1.0");

            int code = c.getResponseCode();
            if (code != 200) {
                out.put("ok", false);
                out.put("error", "GitHub yanıt kodu: " + code);
                return out;
            }

            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            }
            JSONObject rel = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            JSONArray assets = rel.optJSONArray("assets");
            String apkUrl = "";
            long apkSize = 0L;
            String updatedAt = rel.optString("published_at", "");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url", "");
                        apkSize = a.optLong("size", 0L);
                        updatedAt = a.optString("updated_at", updatedAt);
                        break;
                    }
                }
            }
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            out.put("ok", !apkUrl.isEmpty());
            out.put("apkUrl", apkUrl);
            out.put("size", apkSize);
            out.put("publishedAt", updatedAt);
            out.put("releaseTitle", rel.optString("name", "Ailem Güvende"));
            out.put("currentVersionName", pi.versionName);
            out.put("currentVersionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode);
            if (apkUrl.isEmpty()) out.put("error", "Release içinde .apk dosyası bulunamadı");
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        } finally {
            if (c != null) c.disconnect();
        }
        return out;
    }

    public static JSONObject downloadAndInstall(Context ctx, String apkUrl, ProgressCallback cb) {
        JSONObject res = new JSONObject();
        GuardianState st = GuardianState.get(ctx);
        HttpURLConnection c = null;
        try {
            String urlToFetch = apkUrl == null ? "" : apkUrl.trim();
            if (urlToFetch.isEmpty() || "github".equalsIgnoreCase(urlToFetch)) {
                if (cb != null) cb.onProgress(5, "GitHub Release kontrol ediliyor…");
                JSONObject rel = checkLatestGithubRelease(ctx);
                if (!rel.optBoolean("ok", false)) {
                    String err = rel.optString("error", "Sürüm bulunamadı");
                    st.setLastUpdateStatus("Hata: " + err);
                    res.put("ok", false);
                    res.put("error", err);
                    return res;
                }
                urlToFetch = rel.optString("apkUrl", "");
            }

            st.setLastUpdateStatus("APK indiriliyor…");
            if (cb != null) cb.onProgress(10, "Yeni APK indiriliyor…");

            File dir = ctx.getExternalFilesDir("updates");
            if (dir == null || (!dir.exists() && !dir.mkdirs())) {
                dir = new File(ctx.getFilesDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
            }
            File outFile = new File(dir, "ailem-guvende-update.apk");
            if (outFile.exists()) outFile.delete();

            c = (HttpURLConnection) new URL(urlToFetch).openConnection();
            c.setInstanceFollowRedirects(true);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "AilemGuvende/1.0");
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new Exception("İndirme hatası (HTTP " + code + ")");
            }

            long total = c.getContentLengthLong();
            long got = 0L;
            int lastPct = 10;
            try (InputStream in = c.getInputStream();
                 FileOutputStream fos = new FileOutputStream(outFile, false)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    got += n;
                    if (total > 0 && cb != null) {
                        int pct = (int) Math.min(92, Math.max(12, 10 + (got * 82L) / total));
                        if (pct >= lastPct + 8) {
                            lastPct = pct;
                            cb.onProgress(pct, "APK indiriliyor %" + pct);
                        }
                    }
                }
                fos.flush();
            }

            if (cb != null) cb.onProgress(95, "İmza ve paket doğrulanıyor…");
            if (!verifyApkPackageAndSignature(ctx, outFile)) {
                outFile.delete();
                st.setLastUpdateStatus("Güvenlik reddi: APK paketi veya imzası uyuşmuyor");
                st.addTamperLog("OTA_IMZA_RED", "İmzası eşleşmeyen güncelleme APK'sı reddedildi");
                res.put("ok", false);
                res.put("error", "APK paketi veya imzası mevcut uygulama ile uyuşmuyor");
                return res;
            }

            boolean isOwner = GuardianAdminReceiver.isDeviceOwner(ctx);
            if (isOwner) {
                st.setLastUpdateStatus("Device Owner sessiz kurulumu başlatılıyor…");
                if (cb != null) cb.onProgress(100, "Sessiz kurulum başlatılıyor (onaysız)…");
                boolean committed = installViaPackageInstallerSession(ctx, outFile);
                res.put("ok", committed);
                res.put("silent", true);
                if (!committed) {
                    st.setLastUpdateStatus("Sessiz kurulum oturumu başlatılamadı");
                    res.put("error", "PackageInstaller oturumu başarısız");
                }
                return res;
            }

            // Standart Mod: Bilinmeyen kaynak izni ve sistem yükleyici
            if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
                st.setLastUpdateStatus("Bilinmeyen kaynaklardan yükleme izni bekleniyor (Erişilebilirlik açıksa 3 sn sonra onaylanır)");
                if (cb != null) cb.onProgress(100, "Yükleme izni gerekli…");
                setPendingOtaApkFile(outFile);
                markOwnInstallerAllowed(120_000L);
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + ctx.getPackageName()));
                boolean permOpened = launchActivitySafely(ctx, perm);
                if (!permOpened) {
                    launchFileProviderInstaller(ctx, outFile);
                    res.put("ok", true);
                    res.put("needsPermission", false);
                    res.put("silent", false);
                    return res;
                }
                res.put("ok", true);
                res.put("needsPermission", true);
                res.put("silent", false);
                return res;
            }

            st.setLastUpdateStatus("Kurulum penceresi açıldı (3 sn sonra otomatik onaylanır)");
            if (cb != null) cb.onProgress(100, "Kurulum başlatılıyor…");
            setPendingOtaApkFile(outFile);
            markOwnInstallerAllowed(120_000L);
            long launchAt = System.currentTimeMillis();
            boolean launched = installViaPackageInstallerSession(ctx, outFile);
            android.util.Log.i("AilemGuvendeOTA", "downloadAndInstall installViaPackageInstallerSession=" + launched);
            if (!launched) {
                launchFileProviderInstaller(ctx, outFile);
            } else {
                scheduleSessionWatchdog(ctx, outFile, launchAt);
            }
            res.put("ok", true);
            res.put("silent", false);
            return res;
        } catch (Exception e) {
            st.setLastUpdateStatus("Güncelleme hatası: " + e.getMessage());
            st.addTamperLog("OTA_HATA", String.valueOf(e.getMessage()));
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
            } catch (Exception ignored) { }
            return res;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static boolean installViaPackageInstallerSession(Context ctx, File apkFile) {
        PackageInstaller.Session session = null;
        try {
            PackageInstaller installer = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(
                    PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(ctx.getPackageName());
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            }
            int sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);

            try (InputStream in = new FileInputStream(apkFile);
                 OutputStream out = session.openWrite("base.apk", 0, apkFile.length())) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                session.fsync(out);
            }

            Intent callbackIntent = new Intent(ctx, BootAndUpdateReceiver.class);
            callbackIntent.setAction(BootAndUpdateReceiver.ACTION_OTA_COMMIT_RESULT);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 31) {
                flags |= PendingIntent.FLAG_MUTABLE;
            }
            PendingIntent pi = PendingIntent.getBroadcast(ctx, sessionId, callbackIntent, flags);
            session.commit(pi.getIntentSender());
            android.util.Log.i("AilemGuvendeOTA", "PackageInstaller session committed id=" + sessionId);
            return true;
        } catch (Exception e) {
            android.util.Log.w("AilemGuvendeOTA", "installViaPackageInstallerSession error: " + e.getMessage());
            if (session != null) {
                try { session.abandon(); } catch (Exception ignored) { }
            }
            return false;
        }
    }

    private static void launchFileProviderInstaller(Context ctx, File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", apkFile);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(apkUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            android.util.Log.i("AilemGuvendeOTA", "launchFileProviderInstaller uri=" + apkUri);
            launchActivitySafely(ctx, install);
        } catch (Exception e) {
            android.util.Log.w("AilemGuvendeOTA", "launchFileProviderInstaller error: " + e.getMessage());
        }
    }

    @SuppressWarnings("deprecation")
    private static boolean verifyApkPackageAndSignature(Context ctx, File apkFile) {
        try {
            PackageManager pm = ctx.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo newInfo = pm.getPackageArchiveInfo(apkFile.getAbsolutePath(), flags);
            if (newInfo == null || !ctx.getPackageName().equals(newInfo.packageName)) {
                return false;
            }
            PackageInfo curInfo = pm.getPackageInfo(ctx.getPackageName(), flags);
            byte[] curSig = extractPrimarySignatureBytes(curInfo);
            byte[] newSig = extractPrimarySignatureBytes(newInfo);
            if (curSig == null || newSig == null) return false;
            return java.util.Arrays.equals(curSig, newSig);
        } catch (Exception e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static byte[] extractPrimarySignatureBytes(PackageInfo pi) {
        if (pi == null) return null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            Signature[] sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs != null && sigs.length > 0) return sigs[0].toByteArray();
        }
        if (pi.signatures != null && pi.signatures.length > 0) {
            return pi.signatures[0].toByteArray();
        }
        return null;
    }
}
