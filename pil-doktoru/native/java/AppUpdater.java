package com.erhan.pildoktoru;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import androidx.core.content.FileProvider;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro — Tarayıcısız Uygulama İçi Tek-Tık Güncelleyici (v1.3.0).
 *
 * - GitHub Releases API üzerinden son imzalı sürümü kontrol eder.
 * - APK'yı yalnızca uygulamanın kendi dahili cache klasörüne (cache/updates) indirir;
 *   kişisel depolama yollarına kesinlikle dokunmaz.
 * - İndirilen APK paket adını doğrular ve Android Paket Yükleyiciyi FileProvider ile açar.
 */
public class AppUpdater {
    public static final String RELEASE_API_URL =
        "https://api.github.com/repos/eymc1380/apk-fabrika/releases/tags/pil-doktoru-latest";
    private static final String USER_AGENT = "PilDoktoruPro-Updater";
    private static final Pattern SEMVER_PATTERN = Pattern.compile("(\\d+\\.\\d+\\.\\d+)");
    private static final AtomicBoolean DOWNLOADING = new AtomicBoolean(false);
    private static volatile File lastDownloadedApk = null;

    public interface ProgressListener {
        void onProgress(int pct, long downloadedBytes, long totalBytes, String statusText);
    }

    public static boolean canInstallPackages(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < 26) return true;
            return ctx.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getInstalledVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null && pi.versionName != null && !pi.versionName.trim().isEmpty()) {
                return pi.versionName.trim();
            }
        } catch (Throwable ignored) {}
        return "1.3.0";
    }

    public static long getInstalledVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi != null) {
                if (Build.VERSION.SDK_INT >= 28) return pi.getLongVersionCode();
                return pi.versionCode;
            }
        } catch (Throwable ignored) {}
        return 0L;
    }

    public static String getAppVersionJson(Context ctx) {
        JSONObject obj = new JSONObject();
        try {
            obj.put("versionName", getInstalledVersionName(ctx));
            obj.put("versionCode", getInstalledVersionCode(ctx));
            obj.put("canInstall", canInstallPackages(ctx));
            obj.put("cachedApkReady", isCachedApkValid(ctx, lastDownloadedApk));
        } catch (Throwable ignored) {}
        return obj.toString();
    }

    public static String extractSemver(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Matcher m = SEMVER_PATTERN.matcher(raw);
        if (m.find()) return m.group(1);
        return "";
    }

    public static int compareSemver(String a, String b) {
        int[] pa = parseSemverParts(a);
        int[] pb = parseSemverParts(b);
        for (int i = 0; i < 3; i++) {
            if (pa[i] != pb[i]) return pa[i] > pb[i] ? 1 : -1;
        }
        return 0;
    }

    private static int[] parseSemverParts(String v) {
        int[] out = new int[] { 0, 0, 0 };
        String clean = extractSemver(v);
        if (clean.isEmpty()) return out;
        String[] parts = clean.split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (Throwable ignored) {}
        }
        return out;
    }

    public static boolean isAllowedDownloadUrl(String urlStr) {
        if (urlStr == null || !urlStr.startsWith("https://")) return false;
        try {
            URL u = new URL(urlStr);
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            return host.equals("github.com")
                || host.endsWith(".github.com")
                || host.equals("githubusercontent.com")
                || host.endsWith(".githubusercontent.com");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static JSONObject checkForUpdate(Context ctx) {
        JSONObject out = new JSONObject();
        String currentVersion = getInstalledVersionName(ctx);
        long currentCode = getInstalledVersionCode(ctx);
        HttpURLConnection conn = null;
        try {
            out.put("currentVersion", currentVersion);
            out.put("currentCode", currentCode);
            out.put("canInstall", canInstallPackages(ctx));
            out.put("checkedAt", System.currentTimeMillis());

            URL url = new URL(RELEASE_API_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", USER_AGENT + "/" + currentVersion);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");

            int code = conn.getResponseCode();
            if (code != 200) {
                out.put("ok", false);
                out.put("error", code == 403
                    ? "GitHub API hız sınırına ulaşıldı. Birkaç dakika sonra tekrar deneyin."
                    : ("Sunucu yanıt kodu: HTTP " + code));
                return out;
            }

            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            } finally {
                try { br.close(); } catch (Throwable ignored) {}
            }

            JSONObject rel = new JSONObject(sb.toString());
            String releaseTitle = rel.optString("name", "");
            String notes = rel.optString("body", "");
            String updatedAt = rel.optString("published_at", "");

            JSONArray assets = rel.optJSONArray("assets");
            JSONObject bestAsset = null;
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (!name.toLowerCase(Locale.US).endsWith(".apk")) continue;
                    bestAsset = a;
                    if (name.toLowerCase(Locale.US).startsWith("pil-doktoru-v")) {
                        break;
                    }
                }
            }

            if (bestAsset == null) {
                out.put("ok", false);
                out.put("error", "Yayınlanan sürümde imzalı APK dosyası bulunamadı.");
                return out;
            }

            String assetName = bestAsset.optString("name", "pil-doktoru-update.apk");
            String downloadUrl = bestAsset.optString("browser_download_url", "");
            long sizeBytes = bestAsset.optLong("size", 0L);
            String assetUpdated = bestAsset.optString("updated_at", updatedAt);

            String latestVersion = extractSemver(assetName);
            if (latestVersion.isEmpty()) latestVersion = extractSemver(releaseTitle);
            if (latestVersion.isEmpty()) latestVersion = currentVersion;

            boolean hasUpdate = compareSemver(latestVersion, currentVersion) > 0;

            out.put("ok", true);
            out.put("latestVersion", latestVersion);
            out.put("hasUpdate", hasUpdate);
            out.put("assetName", assetName);
            out.put("downloadUrl", downloadUrl);
            out.put("sizeBytes", sizeBytes);
            out.put("releaseTitle", releaseTitle);
            out.put("notes", notes);
            out.put("updatedAt", assetUpdated);
            out.put("cachedApkReady", isCachedApkValid(ctx, lastDownloadedApk));
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", "Bağlantı kurulamadı. İnternet bağlantınızı kontrol edip tekrar deneyin.");
                out.put("detail", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            } catch (Throwable ignored) {}
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
        return out;
    }

    public static JSONObject downloadAndInstall(Context ctx, String downloadUrl, String fileName, ProgressListener listener) {
        JSONObject out = new JSONObject();
        if (!DOWNLOADING.compareAndSet(false, true)) {
            try {
                out.put("ok", false);
                out.put("error", "İndirme zaten devam ediyor.");
            } catch (Throwable ignored) {}
            return out;
        }

        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream fos = null;
        File partFile = null;
        try {
            if (!isAllowedDownloadUrl(downloadUrl)) {
                out.put("ok", false);
                out.put("error", "Geçersiz veya güvenilmeyen indirme adresi.");
                return out;
            }

            Context appCtx = ctx.getApplicationContext();
            File updatesDir = new File(appCtx.getCacheDir(), "updates");
            if (!updatesDir.exists()) updatesDir.mkdirs();

            // Eski geçici APK dosyalarını temizle (yalnızca kendi dahili cache/updates klasörü)
            File[] existing = updatesDir.listFiles();
            if (existing != null) {
                for (File f : existing) {
                    try { f.delete(); } catch (Throwable ignored) {}
                }
            }
            lastDownloadedApk = null;

            String safeName = sanitizeApkName(fileName);
            File finalApk = new File(updatesDir, safeName);
            partFile = new File(updatesDir, safeName + ".part");

            emitProgress(listener, 0, 0L, 0L, "Sunucuya bağlanılıyor...");

            // GitHub -> objects.githubusercontent.com yönlendirmelerini güvenli şekilde elle takip et
            String curUrl = downloadUrl;
            int redirects = 0;
            while (true) {
                if (!isAllowedDownloadUrl(curUrl)) {
                    out.put("ok", false);
                    out.put("error", "Yönlendirme adresi güvenlik doğrulamasından geçemedi.");
                    return out;
                }
                URL u = new URL(curUrl);
                conn = (HttpURLConnection) u.openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(25000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", USER_AGENT + "/" + getInstalledVersionName(appCtx));
                conn.setRequestProperty("Accept", "application/octet-stream, */*");

                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.trim().isEmpty() || redirects >= 6) {
                        out.put("ok", false);
                        out.put("error", "İndirme yönlendirmesi tamamlanamadı.");
                        return out;
                    }
                    URL resolved = new URL(u, loc.trim());
                    curUrl = resolved.toString();
                    redirects++;
                    continue;
                }
                if (code != 200) {
                    out.put("ok", false);
                    out.put("error", "APK indirilemedi (HTTP " + code + ").");
                    return out;
                }
                break;
            }

            long totalBytes = Build.VERSION.SDK_INT >= 24
                ? conn.getContentLengthLong()
                : conn.getContentLength();

            in = conn.getInputStream();
            fos = new FileOutputStream(partFile);
            byte[] buf = new byte[16384];
            long downloaded = 0L;
            long lastEmitTs = 0L;
            int lastEmitPct = -1;

            int read;
            while ((read = in.read(buf)) != -1) {
                fos.write(buf, 0, read);
                downloaded += read;
                long now = System.currentTimeMillis();
                int pct = totalBytes > 0
                    ? (int) Math.min(99, Math.round((downloaded * 100.0) / totalBytes))
                    : 0;
                if (now - lastEmitTs >= 160 || pct - lastEmitPct >= 3) {
                    lastEmitTs = now;
                    lastEmitPct = pct;
                    emitProgress(listener, pct, downloaded, totalBytes, "İndiriliyor...");
                }
            }
            fos.flush();
            fos.close();
            fos = null;
            in.close();
            in = null;

            if (downloaded < 500_000L || (totalBytes > 0 && downloaded < totalBytes)) {
                try { partFile.delete(); } catch (Throwable ignored) {}
                out.put("ok", false);
                out.put("error", "İndirme yarım kaldı. Lütfen tekrar deneyin.");
                return out;
            }

            if (finalApk.exists()) finalApk.delete();
            if (!partFile.renameTo(finalApk)) {
                out.put("ok", false);
                out.put("error", "İndirilen paket hazırlanamadı.");
                return out;
            }
            partFile = null;

            emitProgress(listener, 100, downloaded, totalBytes > 0 ? totalBytes : downloaded, "APK paketi doğrulanıyor...");

            // Paket adını doğrula (bozuk veya başka uygulama APK'sını engelle)
            if (!isCachedApkValid(appCtx, finalApk)) {
                try { finalApk.delete(); } catch (Throwable ignored) {}
                out.put("ok", false);
                out.put("error", "İndirilen APK paketi doğrulanamadı (paket uyuşmazlığı veya bozuk dosya).");
                return out;
            }

            lastDownloadedApk = finalApk;
            out.put("ok", true);
            out.put("downloadedBytes", downloaded);
            out.put("fileName", finalApk.getName());

            if (!canInstallPackages(appCtx)) {
                out.put("needsPermission", true);
                out.put("installedLaunched", false);
                out.put("message", "APK indirildi! Kurulumu başlatmak için 'Bilinmeyen Uygulamaları Yükle' iznini açın.");
                return out;
            }

            boolean launched = launchApkInstaller(ctx, finalApk);
            out.put("needsPermission", false);
            out.put("installedLaunched", launched);
            out.put("message", launched
                ? "Android Paket Yükleyici açıldı. 'Güncelle' butonuna basarak kurulumu tamamlayın."
                : "Paket yükleyici başlatılamadı.");
            if (!launched) {
                out.put("ok", false);
                out.put("error", "Android Paket Yükleyici başlatılamadı.");
            }
        } catch (Throwable t) {
            if (partFile != null && partFile.exists()) {
                try { partFile.delete(); } catch (Throwable ignored) {}
            }
            try {
                out.put("ok", false);
                out.put("error", "İndirme sırasında hata oluştu: " + (t.getMessage() != null ? t.getMessage() : "Bağlantı kesildi"));
            } catch (Throwable ignored) {}
        } finally {
            if (fos != null) { try { fos.close(); } catch (Throwable ignored) {} }
            if (in != null) { try { in.close(); } catch (Throwable ignored) {} }
            if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) {} }
            DOWNLOADING.set(false);
        }
        return out;
    }

    public static JSONObject installCachedApk(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();
            File apk = lastDownloadedApk;
            if (!isCachedApkValid(appCtx, apk)) {
                // Diskteki son geçerli APK'yı kontrol et
                apk = findValidCachedApk(appCtx);
                lastDownloadedApk = apk;
            }
            if (apk == null) {
                out.put("ok", false);
                out.put("error", "İndirilmiş hazır APK bulunamadı. Önce indirmeyi başlatın.");
                return out;
            }
            if (!canInstallPackages(appCtx)) {
                out.put("ok", false);
                out.put("needsPermission", true);
                out.put("error", "Kurulum izni henüz verilmedi.");
                return out;
            }
            boolean launched = launchApkInstaller(ctx, apk);
            out.put("ok", launched);
            out.put("installedLaunched", launched);
            out.put("fileName", apk.getName());
            if (!launched) out.put("error", "Android Paket Yükleyici açılamadı.");
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getMessage() != null ? t.getMessage() : "Kurulum başlatılamadı.");
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static boolean launchApkInstaller(Context ctx, File apkFile) {
        try {
            Uri uri = FileProvider.getUriForFile(
                ctx.getApplicationContext(),
                ctx.getPackageName() + ".fileprovider",
                apkFile
            );
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isCachedApkValid(Context ctx, File apkFile) {
        if (apkFile == null || !apkFile.exists() || apkFile.length() < 500_000L) return false;
        try {
            PackageInfo info = ctx.getPackageManager().getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
            return info != null && ctx.getPackageName().equals(info.packageName);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File findValidCachedApk(Context ctx) {
        File updatesDir = new File(ctx.getCacheDir(), "updates");
        File[] files = updatesDir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            if (f.getName().endsWith(".apk") && isCachedApkValid(ctx, f)) {
                return f;
            }
        }
        return null;
    }

    private static String sanitizeApkName(String raw) {
        String s = (raw != null && !raw.trim().isEmpty()) ? raw.trim() : "pil-doktoru-update.apk";
        s = s.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!s.endsWith(".apk")) s = s + ".apk";
        if (s.length() > 64) s = "pil-doktoru-update.apk";
        return s;
    }

    private static void emitProgress(ProgressListener listener, int pct, long downloaded, long total, String status) {
        if (listener == null) return;
        try {
            listener.onProgress(pct, downloaded, total, status);
        } catch (Throwable ignored) {}
    }
}
