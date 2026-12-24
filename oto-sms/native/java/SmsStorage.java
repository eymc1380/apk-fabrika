package com.erhan.otosms;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class SmsStorage {
    public static final String PREF_NAME = "OTO_SMS_STORE";
    public static final String KEY_STATE_JSON = "oto_sms_state_json";
    public static final String KEY_MEDIA_URI = "oto_sms_media_uri";
    public static final String BACKUP_DIR_NAME = "OtoSMS";
    public static final String PRIMARY_DATA_FILE = "oto_sms_verisi.json";
    public static final Object LOCK = new Object();

    public static String createDefaultJson() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("updatedAt", System.currentTimeMillis());

            JSONObject settings = new JSONObject();
            settings.put("keepAliveService", true);
            settings.put("notifyOnSend", true);
            settings.put("defaultSimId", -1);
            root.put("settings", settings);

            root.put("contacts", new JSONArray());
            root.put("groups", new JSONArray());
            root.put("tasks", new JSONArray());
            root.put("logs", new JSONArray());
            return root.toString();
        } catch (Exception e) {
            return "{\"version\":1,\"updatedAt\":0,\"settings\":{\"keepAliveService\":true,\"notifyOnSend\":true,\"defaultSimId\":-1},\"contacts\":[],\"groups\":[],\"tasks\":[],\"logs\":[]}";
        }
    }

    public static boolean isValidStateJson(String json) {
        if (json == null || json.trim().isEmpty()) return false;
        try {
            JSONObject obj = new JSONObject(json);
            return obj.has("tasks") || obj.has("contacts") || obj.has("groups");
        } catch (Exception e) {
            return false;
        }
    }

    public static String normalizeStateJson(String rawJson) {
        try {
            JSONObject obj = isValidStateJson(rawJson) ? new JSONObject(rawJson) : new JSONObject(createDefaultJson());
            if (!obj.has("version")) obj.put("version", 1);
            if (!obj.has("updatedAt")) obj.put("updatedAt", System.currentTimeMillis());
            if (!obj.has("settings") || obj.optJSONObject("settings") == null) {
                JSONObject settings = new JSONObject();
                settings.put("keepAliveService", true);
                settings.put("notifyOnSend", true);
                settings.put("defaultSimId", -1);
                obj.put("settings", settings);
            } else {
                JSONObject settings = obj.getJSONObject("settings");
                if (!settings.has("keepAliveService")) settings.put("keepAliveService", true);
                if (!settings.has("notifyOnSend")) settings.put("notifyOnSend", true);
                if (!settings.has("defaultSimId")) settings.put("defaultSimId", -1);
            }
            if (!obj.has("contacts") || obj.optJSONArray("contacts") == null) obj.put("contacts", new JSONArray());
            if (!obj.has("groups") || obj.optJSONArray("groups") == null) obj.put("groups", new JSONArray());
            if (!obj.has("tasks") || obj.optJSONArray("tasks") == null) obj.put("tasks", new JSONArray());
            if (!obj.has("logs") || obj.optJSONArray("logs") == null) obj.put("logs", new JSONArray());
            return obj.toString();
        } catch (Exception e) {
            return createDefaultJson();
        }
    }

    public static String loadState(Context ctx) {
        synchronized (LOCK) {
            try {
                SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                String prefData = prefs.getString(KEY_STATE_JSON, "");
                if (isValidStateJson(prefData)) {
                    return normalizeStateJson(prefData);
                }

                // 1. Doğrudan genel Documents/OtoSMS klasörü (silip yeniden kurulum sonrası kalıcı kurtarma)
                String publicData = readFileSafe(getPrimaryDataFile());
                if (isValidStateJson(publicData)) {
                    String normalized = normalizeStateJson(publicData);
                    prefs.edit().putString(KEY_STATE_JSON, normalized).commit();
                    return normalized;
                }

                // 2. Android 10+ MediaStore (Documents/OtoSMS/oto_sms_verisi.json)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    String mediaData = readFromMediaStore(ctx, PRIMARY_DATA_FILE);
                    if (isValidStateJson(mediaData)) {
                        String normalized = normalizeStateJson(mediaData);
                        prefs.edit().putString(KEY_STATE_JSON, normalized).commit();
                        return normalized;
                    }
                }

                // 3. Uygulama harici klasörü
                String appData = readFileSafe(getAppDataFile(ctx));
                if (isValidStateJson(appData)) {
                    String normalized = normalizeStateJson(appData);
                    prefs.edit().putString(KEY_STATE_JSON, normalized).commit();
                    return normalized;
                }
            } catch (Exception ignored) {
            }
            return createDefaultJson();
        }
    }

    public static JSONObject loadStateObject(Context ctx) {
        try {
            return new JSONObject(loadState(ctx));
        } catch (Exception e) {
            try {
                return new JSONObject(createDefaultJson());
            } catch (Exception ignored) {
                return new JSONObject();
            }
        }
    }

    public static boolean saveState(Context ctx, String json) {
        synchronized (LOCK) {
            if (!isValidStateJson(json)) return false;
            try {
                String normalized = normalizeStateJson(json);
                SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                prefs.edit().putString(KEY_STATE_JSON, normalized).commit();

                boolean publicSaved = writeFileSafe(getPrimaryDataFile(), normalized);
                boolean mediaSaved = false;
                if (!publicSaved && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    mediaSaved = writeToMediaStore(ctx, PRIMARY_DATA_FILE, normalized, true);
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Public yazıldıysa da MediaStore referansını güncel tutmaya çalış
                    writeToMediaStore(ctx, PRIMARY_DATA_FILE, normalized, true);
                }
                boolean appSaved = writeFileSafe(getAppDataFile(ctx), normalized);
                return publicSaved || mediaSaved || appSaved || true;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public static boolean saveStateObject(Context ctx, JSONObject state) {
        if (state == null) return false;
        try {
            state.put("updatedAt", System.currentTimeMillis());
            return saveState(ctx, state.toString());
        } catch (Exception e) {
            return false;
        }
    }

    public static String createManualBackup(Context ctx, String json) {
        synchronized (LOCK) {
            try {
                String payload = isValidStateJson(json) ? normalizeStateJson(json) : loadState(ctx);
                String timestamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(new Date());
                String fileName = "oto_sms_yedek_" + timestamp + ".json";

                // Önce genel Documents/OtoSMS klasörüne doğrudan yazmayı dene
                File publicDir = getPublicBackupDirectory();
                File snapshot = new File(publicDir, fileName);
                if (writeFileSafe(snapshot, payload)) {
                    writeFileSafe(getPrimaryDataFile(), payload);
                    return "Documents/" + BACKUP_DIR_NAME + "/" + fileName;
                }

                // Android 10+ MediaStore üzerinden yaz
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    if (writeToMediaStore(ctx, fileName, payload, false)) {
                        writeToMediaStore(ctx, PRIMARY_DATA_FILE, payload, true);
                        return "Documents/" + BACKUP_DIR_NAME + "/" + fileName;
                    }
                }

                // Uygulama harici klasörü fallback
                File appDir = getAppBackupDirectory(ctx);
                File appSnap = new File(appDir, fileName);
                if (writeFileSafe(appSnap, payload)) {
                    return appSnap.getAbsolutePath();
                }
                return "";
            } catch (Exception e) {
                return "";
            }
        }
    }

    public static String listBackupFiles(Context ctx) {
        synchronized (LOCK) {
            JSONArray list = new JSONArray();
            Set<String> seenNames = new HashSet<String>();
            SimpleDateFormat sdf = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
            try {
                // 1. Genel Documents/OtoSMS klasörü
                File publicDir = getPublicBackupDirectory();
                File[] publicFiles = publicDir.exists() ? publicDir.listFiles() : null;
                if (publicFiles != null) {
                    Arrays.sort(publicFiles, new Comparator<File>() {
                        @Override
                        public int compare(File f1, File f2) {
                            return Long.compare(f2.lastModified(), f1.lastModified());
                        }
                    });
                    for (File f : publicFiles) {
                        if (f.isFile() && f.getName().endsWith(".json") && !seenNames.contains(f.getName())) {
                            seenNames.add(f.getName());
                            JSONObject obj = new JSONObject();
                            obj.put("name", f.getName());
                            obj.put("path", "Documents/" + BACKUP_DIR_NAME + "/" + f.getName());
                            obj.put("size", f.length());
                            obj.put("date", sdf.format(new Date(f.lastModified())));
                            obj.put("isPrimary", PRIMARY_DATA_FILE.equals(f.getName()));
                            list.put(obj);
                        }
                    }
                }

                // 2. Android 10+ MediaStore dosyaları
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    JSONArray mediaList = listMediaStoreFiles(ctx);
                    for (int i = 0; i < mediaList.length(); i++) {
                        JSONObject item = mediaList.optJSONObject(i);
                        if (item != null) {
                            String name = item.optString("name", "");
                            if (!name.isEmpty() && !seenNames.contains(name)) {
                                seenNames.add(name);
                                list.put(item);
                            }
                        }
                    }
                }

                // 3. Uygulama içi yedek dizini
                File appDir = getAppBackupDirectory(ctx);
                File[] appFiles = appDir.exists() ? appDir.listFiles() : null;
                if (appFiles != null) {
                    Arrays.sort(appFiles, new Comparator<File>() {
                        @Override
                        public int compare(File f1, File f2) {
                            return Long.compare(f2.lastModified(), f1.lastModified());
                        }
                    });
                    for (File f : appFiles) {
                        if (f.isFile() && f.getName().endsWith(".json") && !seenNames.contains(f.getName())) {
                            seenNames.add(f.getName());
                            JSONObject obj = new JSONObject();
                            obj.put("name", f.getName());
                            obj.put("path", f.getAbsolutePath());
                            obj.put("size", f.length());
                            obj.put("date", sdf.format(new Date(f.lastModified())));
                            obj.put("isPrimary", PRIMARY_DATA_FILE.equals(f.getName()));
                            list.put(obj);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            return list.toString();
        }
    }

    public static String restoreBackupFile(Context ctx, String fileName, boolean merge) {
        synchronized (LOCK) {
            try {
                if (fileName == null || fileName.contains("..") || fileName.contains("/") || fileName.contains("\\")) {
                    return "";
                }
                String content = "";
                File publicFile = new File(getPublicBackupDirectory(), fileName);
                if (publicFile.exists()) {
                    content = readFileSafe(publicFile);
                }
                if (!isValidStateJson(content) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    content = readFromMediaStore(ctx, fileName);
                }
                if (!isValidStateJson(content)) {
                    File appFile = new File(getAppBackupDirectory(ctx), fileName);
                    if (appFile.exists()) {
                        content = readFileSafe(appFile);
                    }
                }
                if (!isValidStateJson(content)) return "";

                String finalJson = merge ? mergeJsonStates(loadState(ctx), content) : normalizeStateJson(content);
                saveState(ctx, finalJson);
                return finalJson;
            } catch (Exception e) {
                return "";
            }
        }
    }

    public static String mergeJsonStates(String currentJson, String incomingJson) {
        try {
            JSONObject base = new JSONObject(normalizeStateJson(currentJson));
            JSONObject inc = new JSONObject(normalizeStateJson(incomingJson));

            base.put("contacts", mergeArrayById(base.optJSONArray("contacts"), inc.optJSONArray("contacts")));
            base.put("groups", mergeArrayById(base.optJSONArray("groups"), inc.optJSONArray("groups")));
            base.put("tasks", mergeArrayById(base.optJSONArray("tasks"), inc.optJSONArray("tasks")));
            base.put("logs", mergeArrayById(base.optJSONArray("logs"), inc.optJSONArray("logs")));
            base.put("updatedAt", System.currentTimeMillis());
            return base.toString();
        } catch (Exception e) {
            return normalizeStateJson(incomingJson);
        }
    }

    private static JSONArray mergeArrayById(JSONArray existing, JSONArray incoming) {
        JSONArray result = new JSONArray();
        Map<String, JSONObject> map = new LinkedHashMap<String, JSONObject>();
        if (existing != null) {
            for (int i = 0; i < existing.length(); i++) {
                JSONObject item = existing.optJSONObject(i);
                if (item != null) {
                    String id = item.optString("id", "idx_" + i);
                    map.put(id, item);
                }
            }
        }
        if (incoming != null) {
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject item = incoming.optJSONObject(i);
                if (item != null) {
                    String id = item.optString("id", "inc_" + i);
                    map.put(id, item);
                }
            }
        }
        for (JSONObject item : map.values()) {
            result.put(item);
        }
        return result;
    }

    public static File prepareShareableBackupFile(Context ctx, String json) {
        try {
            String payload = isValidStateJson(json) ? normalizeStateJson(json) : loadState(ctx);
            String ts = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.getDefault()).format(new Date());
            File shareDir = new File(ctx.getCacheDir(), "backups");
            if (!shareDir.exists()) shareDir.mkdirs();
            File out = new File(shareDir, "oto_sms_yedek_" + ts + ".json");
            if (writeFileSafe(out, payload)) {
                return out;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    public static String getStorageDisplayPath(Context ctx) {
        return "Dahili Depolama / Documents/" + BACKUP_DIR_NAME + "/" + PRIMARY_DATA_FILE;
    }

    public static String readTextFromUri(Context ctx, Uri uri) {
        try {
            if (uri == null) return "";
            InputStream is = ctx.getContentResolver().openInputStream(uri);
            if (is == null) return "";
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int len;
            while ((len = is.read(buffer)) != -1) {
                bos.write(buffer, 0, len);
            }
            is.close();
            return bos.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean writeTextToUri(Context ctx, Uri uri, String content) {
        try {
            if (uri == null || content == null) return false;
            OutputStream os = ctx.getContentResolver().openOutputStream(uri, "wt");
            if (os == null) return false;
            os.write(content.getBytes("UTF-8"));
            os.flush();
            os.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean writeToMediaStore(Context ctx, String displayName, String content, boolean updatePrimary) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        try {
            ContentResolver resolver = ctx.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");
            SharedPreferences prefs = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);

            if (updatePrimary) {
                String savedUriStr = prefs.getString(KEY_MEDIA_URI, "");
                if (savedUriStr != null && !savedUriStr.isEmpty()) {
                    try {
                        Uri existing = Uri.parse(savedUriStr);
                        if (writeTextToUri(ctx, existing, content)) {
                            return true;
                        }
                    } catch (Exception ignored) {
                    }
                }
                Uri found = findMediaStoreFile(ctx, displayName);
                if (found != null && writeTextToUri(ctx, found, content)) {
                    prefs.edit().putString(KEY_MEDIA_URI, found.toString()).commit();
                    return true;
                }
            }

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/" + BACKUP_DIR_NAME);

            Uri created = resolver.insert(collection, values);
            if (created != null && writeTextToUri(ctx, created, content)) {
                if (updatePrimary) {
                    prefs.edit().putString(KEY_MEDIA_URI, created.toString()).commit();
                }
                return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static Uri findMediaStoreFile(Context ctx, String displayName) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
        Cursor cursor = null;
        try {
            ContentResolver resolver = ctx.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED};
            String selection = MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
            String[] selectionArgs = new String[]{displayName, Environment.DIRECTORY_DOCUMENTS + "/" + BACKUP_DIR_NAME + "%"};
            cursor = resolver.query(collection, projection, selection, selectionArgs, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            if (cursor != null && cursor.moveToFirst()) {
                long id = cursor.getLong(0);
                return ContentUris.withAppendedId(collection, id);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return null;
    }

    private static String readFromMediaStore(Context ctx, String displayName) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "";
        try {
            Uri uri = findMediaStoreFile(ctx, displayName);
            if (uri != null) {
                return readTextFromUri(ctx, uri);
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static JSONArray listMediaStoreFiles(Context ctx) {
        JSONArray list = new JSONArray();
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return list;
        Cursor cursor = null;
        try {
            ContentResolver resolver = ctx.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");
            String[] projection = new String[]{
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            };
            String selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
            String[] selectionArgs = new String[]{Environment.DIRECTORY_DOCUMENTS + "/" + BACKUP_DIR_NAME + "%"};
            cursor = resolver.query(collection, projection, selection, selectionArgs, MediaStore.MediaColumns.DATE_MODIFIED + " DESC");
            SimpleDateFormat sdf = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault());
            if (cursor != null) {
                while (cursor.moveToNext()) {
                    String name = cursor.getString(1);
                    if (name != null && name.endsWith(".json")) {
                        long size = cursor.getLong(2);
                        long modSec = cursor.getLong(3);
                        JSONObject obj = new JSONObject();
                        obj.put("name", name);
                        obj.put("path", "Documents/" + BACKUP_DIR_NAME + "/" + name);
                        obj.put("size", size);
                        obj.put("date", sdf.format(new Date(modSec * 1000L)));
                        obj.put("isPrimary", PRIMARY_DATA_FILE.equals(name));
                        list.put(obj);
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) cursor.close();
        }
        return list;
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
