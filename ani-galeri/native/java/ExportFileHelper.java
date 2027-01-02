package com.erhan.anigaleri;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import androidx.core.content.FileProvider;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

/**
 * Büyük PDF, çok sayfalı TIFF, Video, HTML Albüm ve Poster çıktılarının
 * parça parça (chunked) diske yazılıp İndirilenler/AniGaleri klasörüne kaydedilmesini
 * ve Android Paylaşım menüsüyle gönderilmesini sağlar.
 * Harici depolamadan hiçbir dosya silmez; yalnızca yeni çıktı yazar.
 */
public class ExportFileHelper {

    private static class ExportSession {
        final File cacheFile;
        final String fileName;
        final String mimeType;
        OutputStream out;

        ExportSession(File cacheFile, String fileName, String mimeType, OutputStream out) {
            this.cacheFile = cacheFile;
            this.fileName = fileName;
            this.mimeType = mimeType;
            this.out = out;
        }
    }

    private static final Map<String, ExportSession> SESSIONS = new ConcurrentHashMap<>();

    public static String beginExport(Context ctx, String fileName, String mimeType) {
        JSONObject res = new JSONObject();
        try {
            File exportsDir = new File(ctx.getCacheDir(), "exports");
            if (!exportsDir.exists()) exportsDir.mkdirs();

            // Yalnızca kendi dahili cache/exports klasöründe 6'dan fazla eski geçici dosya varsa en eskileri temizle
            cleanupOldCacheExports(exportsDir);

            String safeName = sanitizeFileName(fileName);
            String token = UUID.randomUUID().toString();
            File cacheFile = new File(exportsDir, safeName);
            if (cacheFile.exists()) {
                cacheFile = new File(exportsDir, System.currentTimeMillis() + "_" + safeName);
            }
            OutputStream os = new BufferedOutputStream(new FileOutputStream(cacheFile), 65536);
            SESSIONS.put(token, new ExportSession(cacheFile, safeName, mimeType != null ? mimeType : "application/octet-stream", os));

            res.put("ok", true);
            res.put("token", token);
            res.put("fileName", safeName);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage() != null ? t.getMessage() : "Dosya oluşturulamadı.");
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    public static String appendChunk(String token, String base64Chunk) {
        JSONObject res = new JSONObject();
        try {
            ExportSession s = SESSIONS.get(token);
            if (s == null || s.out == null) {
                res.put("ok", false);
                res.put("error", "Geçersiz aktarım oturumu.");
                return res.toString();
            }
            if (base64Chunk != null && !base64Chunk.isEmpty()) {
                byte[] decoded = Base64.decode(base64Chunk, Base64.DEFAULT);
                s.out.write(decoded);
            }
            res.put("ok", true);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage() != null ? t.getMessage() : "Veri parçası yazılamadı.");
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    public static String finishExport(Context ctx, String token, boolean saveToDownloads, boolean openShare) {
        JSONObject res = new JSONObject();
        ExportSession s = SESSIONS.remove(token);
        if (s == null) {
            try {
                res.put("ok", false);
                res.put("error", "Aktarım oturumu bulunamadı.");
            } catch (Throwable ignored) {}
            return res.toString();
        }
        try {
            if (s.out != null) {
                s.out.flush();
                s.out.close();
                s.out = null;
            }
            long sizeBytes = s.cacheFile.length();
            String savedLocation = "";

            if (saveToDownloads) {
                savedLocation = copyToPublicDownloads(ctx, s.cacheFile, s.fileName, s.mimeType);
            }

            if (openShare) {
                shareFile(ctx, s.cacheFile, s.fileName, s.mimeType);
            }

            res.put("ok", true);
            res.put("fileName", s.fileName);
            res.put("sizeBytes", sizeBytes);
            res.put("savedLocation", savedLocation);
            res.put("shared", openShare);
        } catch (Throwable t) {
            try {
                res.put("ok", false);
                res.put("error", t.getMessage() != null ? t.getMessage() : "Çıktı tamamlanamadı.");
            } catch (Throwable ignored) {}
        }
        return res.toString();
    }

    private static String copyToPublicDownloads(Context ctx, File srcFile, String displayName, String mimeType) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = ctx.getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AniGaleri");
                values.put(MediaStore.Downloads.IS_PENDING, 1);

                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (OutputStream out = resolver.openOutputStream(uri);
                         FileInputStream in = new FileInputStream(srcFile)) {
                        if (out != null) {
                            byte[] buf = new byte[32768];
                            int n;
                            while ((n = in.read(buf)) != -1) {
                                out.write(buf, 0, n);
                            }
                            out.flush();
                        }
                    }
                    values.clear();
                    values.put(MediaStore.Downloads.IS_PENDING, 0);
                    resolver.update(uri, values, null, null);
                    return "İndirilenler/AniGaleri/" + displayName;
                }
            } else {
                File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir != null) {
                    if (!dir.exists()) dir.mkdirs();
                    File dest = new File(dir, displayName);
                    try (FileInputStream in = new FileInputStream(srcFile);
                         FileOutputStream out = new FileOutputStream(dest)) {
                        byte[] buf = new byte[32768];
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            out.write(buf, 0, n);
                        }
                    }
                    return dest.getAbsolutePath();
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static void shareFile(Context ctx, File file, String title, String mimeType) {
        try {
            Uri uri = FileProvider.getUriForFile(
                ctx.getApplicationContext(),
                ctx.getPackageName() + ".fileprovider",
                file
            );
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType(mimeType != null ? mimeType : "*/*");
            intent.putExtra(Intent.EXTRA_STREAM, uri);
            intent.putExtra(Intent.EXTRA_SUBJECT, title);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(intent, "Çıktıyı Paylaş");
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
        } catch (Throwable ignored) {}
    }

    private static void cleanupOldCacheExports(File exportsDir) {
        try {
            File[] files = exportsDir.listFiles();
            if (files == null || files.length <= 6) return;
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - 6; i++) {
                try { files[i].delete(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static String sanitizeFileName(String raw) {
        String s = (raw != null && !raw.trim().isEmpty()) ? raw.trim() : "ani-galeri-cikti.bin";
        s = s.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (s.length() > 96) {
            int dot = s.lastIndexOf('.');
            String ext = dot > 0 ? s.substring(dot) : "";
            s = s.substring(0, Math.min(80, s.length())) + ext;
        }
        return s;
    }
}
