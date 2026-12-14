package com.erhan.ailemguvende;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.FileObserver;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Cihazdaki yerel talimat dosya yolunu (talimat.json & durum.json) yönetir:
 * - Seçilen SAF klasörü (content://), genel Documents/AilemGuvende yolu veya uygulama içi yedek klasör
 * - FileObserver ile milisaniyeler içinde değişiklik algılama
 * - Ana cihazdan gelen (LAN veya Şifreli İnternet Tüneli) komutları da önce bu dosya yoluna yazar
 */
public class FileCommandChannel {
    public static final String CMD_FILE_NAME = "talimat.json";
    public static final String STATUS_FILE_NAME = "durum.json";

    public interface OnFileCommandListener {
        void onCommandFileChanged(String rawJson, String sourcePath);
    }

    private final Context ctx;
    private final GuardianState state;
    private OnFileCommandListener listener;
    private FileObserver observer;
    private String observedDirPath = "";

    public FileCommandChannel(Context context) {
        this.ctx = context.getApplicationContext();
        this.state = GuardianState.get(ctx);
    }

    public void setListener(OnFileCommandListener l) {
        this.listener = l;
    }

    public String getActiveDisplayPath() {
        String saf = state.getSafTreeUri();
        if (saf != null && !saf.isEmpty()) {
            return "SAF Klasörü (" + saf + ")";
        }
        File dir = resolveDirectDirectory();
        return new File(dir, CMD_FILE_NAME).getAbsolutePath();
    }

    public File resolveDirectDirectory() {
        String custom = state.getLocalFolderPath();
        if (custom != null && !custom.isEmpty() && canWriteDirectStorage()) {
            File f = new File(custom);
            if (f.exists() || f.mkdirs()) {
                if (f.canWrite()) return f;
            }
        }
        File ext = ctx.getExternalFilesDir("AilemGuvende");
        if (ext != null && (ext.exists() || ext.mkdirs())) {
            return ext;
        }
        File internal = new File(ctx.getFilesDir(), "AilemGuvende");
        if (!internal.exists()) internal.mkdirs();
        return internal;
    }

    public boolean canWriteDirectStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return true;
    }

    public synchronized void startWatching() {
        stopWatching();
        File dir = resolveDirectDirectory();
        observedDirPath = dir.getAbsolutePath();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                observer = new FileObserver(dir, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.CREATE) {
                    @Override
                    public void onEvent(int event, String path) {
                        if (CMD_FILE_NAME.equals(path)) {
                            pollNow();
                        }
                    }
                };
            } else {
                observer = createLegacyObserver(observedDirPath);
            }
            observer.startWatching();
        } catch (Exception ignored) { }
    }

    @SuppressWarnings("deprecation")
    private FileObserver createLegacyObserver(String dirPath) {
        return new FileObserver(dirPath, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.CREATE) {
            @Override
            public void onEvent(int event, String path) {
                if (CMD_FILE_NAME.equals(path)) {
                    pollNow();
                }
            }
        };
    }

    public synchronized void stopWatching() {
        if (observer != null) {
            try { observer.stopWatching(); } catch (Exception ignored) { }
            observer = null;
        }
    }

    public void ensureWatcherMatchesDir() {
        File dir = resolveDirectDirectory();
        if (!dir.getAbsolutePath().equals(observedDirPath)) {
            startWatching();
        }
    }

    public boolean writeCommandFile(JSONObject signedEnvelope) {
        if (signedEnvelope == null) return false;
        String raw = signedEnvelope.toString();
        String hash = GuardianCrypto.sha256Hex(raw);
        state.setLastFileSourceHash(hash);

        boolean ok = writeTextToTarget(CMD_FILE_NAME, raw);
        // Uygulama içi yedek kopya daima tutulur
        writeInternalBackup(CMD_FILE_NAME, raw);
        return ok;
    }

    public boolean writeStatusFile(JSONObject statusJson) {
        if (statusJson == null) return false;
        String raw = statusJson.toString();
        boolean ok = writeTextToTarget(STATUS_FILE_NAME, raw);
        writeInternalBackup(STATUS_FILE_NAME, raw);
        return ok;
    }

    public String readCommandFileText() {
        String saf = state.getSafTreeUri();
        if (saf != null && !saf.isEmpty()) {
            String s = readFromSafTree(saf, CMD_FILE_NAME);
            if (s != null && !s.isEmpty()) return s;
        }
        File f = new File(resolveDirectDirectory(), CMD_FILE_NAME);
        if (f.exists() && f.isFile()) {
            return readFileUtf8(f);
        }
        File backup = new File(new File(ctx.getFilesDir(), "AilemGuvende"), CMD_FILE_NAME);
        if (backup.exists() && backup.isFile()) {
            return readFileUtf8(backup);
        }
        return "";
    }

    public String readStatusFileText() {
        String saf = state.getSafTreeUri();
        if (saf != null && !saf.isEmpty()) {
            String s = readFromSafTree(saf, STATUS_FILE_NAME);
            if (s != null && !s.isEmpty()) return s;
        }
        File f = new File(resolveDirectDirectory(), STATUS_FILE_NAME);
        if (f.exists() && f.isFile()) {
            return readFileUtf8(f);
        }
        return "";
    }

    public void pollNow() {
        try {
            ensureWatcherMatchesDir();
            String raw = readCommandFileText();
            if (raw == null || raw.trim().isEmpty()) return;
            String hash = GuardianCrypto.sha256Hex(raw);
            if (hash.equals(state.getLastFileSourceHash())) {
                return;
            }
            state.setLastFileSourceHash(hash);
            if (listener != null) {
                listener.onCommandFileChanged(raw, getActiveDisplayPath());
            }
        } catch (Exception ignored) { }
    }

    private boolean writeTextToTarget(String fileName, String content) {
        String saf = state.getSafTreeUri();
        if (saf != null && !saf.isEmpty()) {
            if (writeToSafTree(saf, fileName, content)) return true;
        }
        try {
            File dir = resolveDirectDirectory();
            File tmp = new File(dir, fileName + ".tmp");
            File dst = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(tmp, false)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fos = new FileOutputStream(dst, false)) {
                    fos.write(content.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                tmp.delete();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void writeInternalBackup(String fileName, String content) {
        try {
            File dir = new File(ctx.getFilesDir(), "AilemGuvende");
            if (!dir.exists()) dir.mkdirs();
            File dst = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(dst, false)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Exception ignored) { }
    }

    private String readFromSafTree(String treeUriStr, String fileName) {
        try {
            Uri treeUri = Uri.parse(treeUriStr);
            Uri docUri = findChildDocument(treeUri, fileName);
            if (docUri == null) return "";
            ContentResolver cr = ctx.getContentResolver();
            try (InputStream in = cr.openInputStream(docUri)) {
                if (in == null) return "";
                return new String(readAllBytes(in), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return "";
        }
    }

    private boolean writeToSafTree(String treeUriStr, String fileName, String content) {
        try {
            Uri treeUri = Uri.parse(treeUriStr);
            ContentResolver cr = ctx.getContentResolver();
            Uri docUri = findChildDocument(treeUri, fileName);
            if (docUri == null) {
                Uri parentDoc = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri, DocumentsContract.getTreeDocumentId(treeUri));
                docUri = DocumentsContract.createDocument(cr, parentDoc, "application/json", fileName);
            }
            if (docUri == null) return false;
            try (ParcelFileDescriptor pfd = cr.openFileDescriptor(docUri, "wt");
                 OutputStream out = pfd != null ? new FileOutputStream(pfd.getFileDescriptor()) : null) {
                if (out == null) return false;
                out.write(content.getBytes(StandardCharsets.UTF_8));
                out.flush();
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    private Uri findChildDocument(Uri treeUri, String targetName) {
        ContentResolver cr = ctx.getContentResolver();
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri, DocumentsContract.getTreeDocumentId(treeUri));
        String[] projection = new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME
        };
        try (Cursor c = cr.query(childrenUri, projection, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String docId = c.getString(0);
                    String name = c.getString(1);
                    if (targetName.equalsIgnoreCase(name)) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static String readFileUtf8(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            return new String(readAllBytes(fis), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] readAllBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
