package com.erhan.kupurkasa;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

public class KasaStorage {
    public static final String PREF_NAME = "KUPUR_KASA_STORE";
    public static final String KEY_KASA_JSON = "kasa_data_json";
    public static final String BACKUP_DIR_NAME = "KupurKasa";
    public static final String PRIMARY_DATA_FILE = "kasa_verisi.json";
    public static final int[] DENOMS = new int[]{200, 100, 50, 20, 10, 5};

    public static String createDefaultJson(String widgetTheme) {
        try {
            JSONObject root = new JSONObject();
            JSONObject counts = new JSONObject();
            for (int d : DENOMS) {
                counts.put(String.valueOf(d), 0L);
            }
            root.put("counts", counts);
            root.put("history", new JSONArray());
            root.put("widgetTheme", (widgetTheme != null && !widgetTheme.isEmpty()) ? widgetTheme : "note");
            root.put("updatedAt", "");
            return root.toString();
        } catch (Exception e) {
            return "{\"counts\":{\"200\":0,\"100\":0,\"50\":0,\"20\":0,\"10\":0,\"5\":0},\"history\":[],\"widgetTheme\":\"note\",\"updatedAt\":\"\"}";
        }
    }

    public static synchronized String loadData(Context ctx) {
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String prefData = prefs.getString(KEY_KASA_JSON, "");
            if (prefData != null && !prefData.trim().isEmpty()) {
                return prefData;
            }

            // Telefon deposundaki kalıcı dosyadan kurtarmayı dene
            String publicData = readFileSafe(getPrimaryDataFile());
            if (publicData != null && !publicData.trim().isEmpty()) {
                prefs.edit().putString(KEY_KASA_JSON, publicData).commit();
                return publicData;
            }

            // İkincil uygulama içi harici klasörden dene
            String appData = readFileSafe(getAppDataFile(ctx));
            if (appData != null && !appData.trim().isEmpty()) {
                prefs.edit().putString(KEY_KASA_JSON, appData).commit();
                return appData;
            }
        } catch (Exception e) {
            // Varsayılana düş
        }
        return createDefaultJson("note");
    }

    public static synchronized boolean saveData(Context ctx, String json) {
        if (json == null || json.trim().isEmpty()) return false;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_KASA_JSON, json).commit();

            boolean publicSaved = writeFileSafe(getPrimaryDataFile(), json);
            boolean appSaved = writeFileSafe(getAppDataFile(ctx), json);

            KupurWidgetProvider.updateAllWidgets(ctx);
            return publicSaved || appSaved || true;
        } catch (Exception e) {
            return false;
        }
    }

    public static synchronized boolean clearAllPermanently(Context ctx, String cleanJson) {
        try {
            String target = (cleanJson != null && !cleanJson.trim().isEmpty())
                ? cleanJson
                : createDefaultJson("note");

            SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            prefs.edit().putString(KEY_KASA_JSON, target).commit();

            writeFileSafe(getPrimaryDataFile(), target);
            writeFileSafe(getAppDataFile(ctx), target);

            KupurWidgetProvider.updateAllWidgets(ctx);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static synchronized String createManualBackup(Context ctx, String json) {
        try {
            if (json == null || json.trim().isEmpty()) {
                json = loadData(ctx);
            }
            String timestamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(new Date());
            String fileName = "kasa_yedek_" + timestamp + ".json";

            File dir = getPublicBackupDirectory();
            if (!dir.exists()) dir.mkdirs();

            File snapshot = new File(dir, fileName);
            if (writeFileSafe(snapshot, json)) {
                writeFileSafe(getPrimaryDataFile(), json);
                return snapshot.getAbsolutePath();
            }

            File appDir = getAppBackupDirectory(ctx);
            if (!appDir.exists()) appDir.mkdirs();
            File appSnap = new File(appDir, fileName);
            if (writeFileSafe(appSnap, json)) {
                return appSnap.getAbsolutePath();
            }
            return "";
        } catch (Exception e) {
            return "";
        }
    }

    public static synchronized String listBackupFiles(Context ctx) {
        JSONArray list = new JSONArray();
        try {
            File dir = getPublicBackupDirectory();
            File[] files = dir.exists() ? dir.listFiles() : null;
            if (files == null || files.length == 0) {
                dir = getAppBackupDirectory(ctx);
                files = dir.exists() ? dir.listFiles() : null;
            }
            if (files != null) {
                Arrays.sort(files, new Comparator<File>() {
                    @Override
                    public int compare(File f1, File f2) {
                        return Long.compare(f2.lastModified(), f1.lastModified());
                    }
                });
                SimpleDateFormat sdf = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
                for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".json")) {
                        JSONObject obj = new JSONObject();
                        obj.put("name", f.getName());
                        obj.put("path", f.getAbsolutePath());
                        obj.put("size", f.length());
                        obj.put("date", sdf.format(new Date(f.lastModified())));
                        list.put(obj);
                    }
                }
            }
        } catch (Exception e) {
            // Yoksay
        }
        return list.toString();
    }

    public static synchronized String restoreBackupFile(Context ctx, String fileName) {
        try {
            if (fileName == null || fileName.contains("..") || fileName.contains("/")) {
                return "";
            }
            File f = new File(getPublicBackupDirectory(), fileName);
            if (!f.exists()) {
                f = new File(getAppBackupDirectory(ctx), fileName);
            }
            if (!f.exists()) return "";
            String content = readFileSafe(f);
            if (content != null && !content.trim().isEmpty()) {
                saveData(ctx, content);
                return content;
            }
        } catch (Exception e) {
            // Yoksay
        }
        return "";
    }

    public static String getStorageDisplayPath(Context ctx) {
        File pub = getPrimaryDataFile();
        if (pub.exists()) {
            return pub.getAbsolutePath();
        }
        File app = getAppDataFile(ctx);
        if (app.exists()) {
            return app.getAbsolutePath();
        }
        return pub.getAbsolutePath();
    }

    public static File getPublicBackupDirectory() {
        File docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
        File backupDir = new File(docsDir, BACKUP_DIR_NAME);
        if (!backupDir.exists()) {
            backupDir.mkdirs();
        }
        return backupDir;
    }

    public static File getPrimaryDataFile() {
        return new File(getPublicBackupDirectory(), PRIMARY_DATA_FILE);
    }

    public static File getAppBackupDirectory(Context ctx) {
        File extDocs = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (extDocs == null) extDocs = ctx.getFilesDir();
        File dir = new File(extDocs, BACKUP_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getAppDataFile(Context ctx) {
        return new File(getAppBackupDirectory(ctx), PRIMARY_DATA_FILE);
    }

    public static String formatTr(long value) {
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.US);
        symbols.setGroupingSeparator('.');
        DecimalFormat df = new DecimalFormat("#,##0", symbols);
        return df.format(value);
    }

    private static boolean writeFileSafe(File file, String content) {
        try {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(file);
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String readFileSafe(File file) {
        try {
            if (file == null || !file.exists() || !file.isFile()) return "";
            FileInputStream fis = new FileInputStream(file);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int len;
            while ((len = fis.read(buffer)) != -1) {
                bos.write(buffer, 0, len);
            }
            fis.close();
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
