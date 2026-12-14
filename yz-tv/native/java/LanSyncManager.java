package com.erhan.yztv;

import android.app.UiModeManager;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Aynı Wi-Fi ağı üzerinden cihaz keşfi, kanal senkronizasyonu (yeni eskiyi günceller),
 * tarih/saat/cihaz uyumlu klasör yedekleme ve ağ üzerinden APK güncelleme yöneticisi.
 */
public class LanSyncManager {
    public static final int HTTP_PORT = 47892;
    public static final int UDP_PORT = 47891;
    private static final int MAX_BACKUPS = 4;
    private static final long AUTO_BACKUP_COOLDOWN_MS = 5 * 60 * 1000L;
    private static final String SERVICE_TYPE = "_yztv._tcp.";

    public interface Callback {
        void onStateSyncedFromPeer(String mergedStateJson, String peerName, String statsJson);
        void onPeersChanged(String peersJson);
        void onApkProgress(int pct, String message);
    }

    public static class PeerInfo {
        public String deviceId;
        public String deviceName;
        public String model;
        public String ip;
        public int httpPort;
        public boolean isTv;
        public String versionName;
        public long versionCode;
        public int channelCount;
        public long latestUpdatedAt;
        public String stateHash;
        public String syncRole;
        public boolean canServeApk;
        public long lastSeenAt;
        public boolean manual;
    }

    private final Context ctx;
    private final Callback callback;
    private final SharedPreferences prefs;
    private final String deviceId;
    private final boolean tvDevice;
    private final String versionName;
    private final long versionCode;

    private final ConcurrentHashMap<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final Object stateLock = new Object();

    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private int actualHttpPort = HTTP_PORT;
    private volatile boolean running = false;
    private final ExecutorService serverPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private NsdManager nsdManager;
    private NsdManager.RegistrationListener regListener;
    private NsdManager.DiscoveryListener discListener;
    private volatile String pendingInstallApkPath = null;
    private volatile long lastAutoSnapshotAt = 0;

    public LanSyncManager(Context context, Callback cb) {
        this.ctx = context.getApplicationContext();
        this.callback = cb;
        this.prefs = ctx.getSharedPreferences("yztv_lan", Context.MODE_PRIVATE);

        String id = prefs.getString("deviceId", "");
        if (id == null || id.isEmpty()) {
            id = "dev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            prefs.edit().putString("deviceId", id).apply();
        }
        this.deviceId = id;
        this.tvDevice = detectTv(ctx);

        String vn = "1.5.0";
        long vc = 1;
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) vn = pi.versionName;
            vc = Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception ignored) { }
        this.versionName = vn;
        this.versionCode = vc;
    }

    private static boolean detectTv(Context c) {
        UiModeManager m = (UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
        boolean tvMode = m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
        boolean leanback = c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
        return tvMode || leanback;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getDeviceName() {
        String custom = prefs.getString("deviceName", "");
        if (custom != null && !custom.trim().isEmpty()) return custom.trim();
        String model = Build.MODEL == null ? "Cihaz" : Build.MODEL.trim();
        return tvDevice ? ("TV - " + model) : model;
    }

    public void setDeviceName(String name) {
        String clean = name == null ? "" : name.trim();
        prefs.edit().putString("deviceName", clean).apply();
        sendDiscoveryBurst(false);
    }

    public static String normalizeSyncRole(String role) {
        if ("master".equalsIgnoreCase(role)) return "master";
        if ("receiver".equalsIgnoreCase(role)) return "receiver";
        return "both";
    }

    public String getSyncRole() {
        return normalizeSyncRole(prefs.getString("syncRole", "both"));
    }

    public void setSyncRole(String role) {
        String norm = normalizeSyncRole(role);
        prefs.edit().putString("syncRole", norm).apply();
        sendDiscoveryBurst(false);
    }

    public String readRawStateJson() {
        synchronized (stateLock) {
            try {
                File f = new File(ctx.getFilesDir(), "yztv_state.json");
                if (!f.exists()) return "";
                return readFileUtf8(f);
            } catch (Exception e) {
                return "";
            }
        }
    }

    public boolean writeRawStateJson(String content) {
        synchronized (stateLock) {
            try {
                File tmp = new File(ctx.getFilesDir(), "yztv_state.json.tmp");
                writeFileBytes(tmp, (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
                File dst = new File(ctx.getFilesDir(), "yztv_state.json");
                if (dst.exists()) dst.delete();
                boolean ok = tmp.renameTo(dst);
                if (content != null && !content.isEmpty()) {
                    try {
                        JSONObject st = new JSONObject(content);
                        JSONObject sets = st.optJSONObject("settings");
                        if (sets != null && sets.has("syncRole")) {
                            prefs.edit().putString("syncRole", normalizeSyncRole(sets.optString("syncRole", "both"))).apply();
                        }
                    } catch (Exception ignored) { }
                }
                return ok;
            } catch (Exception e) {
                return false;
            }
        }
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        try { startHttpServer(); } catch (Throwable ignored) { }
        try { startUdpListener(); } catch (Throwable ignored) { }
        serverPool.execute(() -> {
            try { startNsd(); } catch (Throwable ignored) { }
        });
        scheduler.scheduleAtFixedRate(() -> {
            if (!running) return;
            try {
                pruneOldPeers();
                sendDiscoveryBurst(false);
            } catch (Throwable ignored) { }
        }, 1, 10, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        running = false;
        stopNsd();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) { }
        scheduler.shutdownNow();
        serverPool.shutdownNow();
    }

    public void onResumeCheckPendingInstall() {
        String p = pendingInstallApkPath;
        if (p != null && Build.VERSION.SDK_INT >= 26 && ctx.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApkPath = null;
            launchApkInstaller(new File(p));
        }
    }

    // ---------------- Klasör Yedekleme & Veriyolu ----------------
    public File getSyncDir() {
        try {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) {
                File dir = new File(ext, "YZTV_Sync");
                if ((dir.exists() || dir.mkdirs()) && dir.canWrite()) {
                    return dir;
                }
            }
        } catch (Throwable ignored) { }
        File internal = new File(ctx.getFilesDir(), "YZTV_Sync");
        try {
            if (!internal.exists()) internal.mkdirs();
        } catch (Throwable ignored) { }
        return internal;
    }

    public String getPublicFolderDisplay() {
        return "Download/YZTV_Sync";
    }

    public JSONObject saveFolderBackup(String stateJson, String m3uText, boolean isAuto) {
        JSONObject out = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            if (isAuto && (now - lastAutoSnapshotAt) < AUTO_BACKUP_COOLDOWN_MS) {
                File dir = getSyncDir();
                writeFileBytes(new File(dir, "yztv_sync_latest.json"), (stateJson == null ? "{}" : stateJson).getBytes(StandardCharsets.UTF_8));
                if (m3uText != null && !m3uText.isEmpty()) {
                    writeFileBytes(new File(dir, "yztv_kanallar_latest.m3u"), m3uText.getBytes(StandardCharsets.UTF_8));
                }
                out.put("ok", true);
                out.put("fileName", "yztv_sync_latest.json");
                out.put("folderPath", dir.getAbsolutePath());
                out.put("publicFolderPath", getPublicFolderDisplay());
                return out;
            }
            if (isAuto) lastAutoSnapshotAt = now;

            JSONObject st = (stateJson == null || stateJson.isEmpty()) ? new JSONObject() : new JSONObject(stateJson);
            JSONArray chs = st.optJSONArray("channels");
            int cnt = chs == null ? 0 : chs.length();
            String ts = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date(now));
            String safeDev = sanitizeFileSegment(getDeviceName());
            String prefix = isAuto ? "otoyedek_" : "";
            final String jsonName = ts + "_" + prefix + safeDev + "_" + cnt + "kanal.json";
            final String m3uName = ts + "_" + safeDev + "_" + cnt + "kanal.m3u";

            File dir = getSyncDir();
            final byte[] jsonBytes = st.toString(2).getBytes(StandardCharsets.UTF_8);
            writeFileBytes(new File(dir, jsonName), jsonBytes);
            writeFileBytes(new File(dir, "yztv_sync_latest.json"), jsonBytes);

            final byte[] m3uBytes = (m3uText != null && !m3uText.isEmpty()) ? m3uText.getBytes(StandardCharsets.UTF_8) : null;
            if (m3uBytes != null) {
                writeFileBytes(new File(dir, "yztv_kanallar_latest.m3u"), m3uBytes);
                if (!isAuto) {
                    writeFileBytes(new File(dir, m3uName), m3uBytes);
                }
            }

            pruneOldSnapshots(dir, MAX_BACKUPS);

            final boolean manualCopy = !isAuto;
            serverPool.execute(() -> {
                if (manualCopy) {
                    mirrorToDownloads(jsonName, "application/json", jsonBytes);
                    if (m3uBytes != null) mirrorToDownloads(m3uName, "audio/x-mpegurl", m3uBytes);
                }
                mirrorToDownloads("yztv_sync_latest.json", "application/json", jsonBytes);
                pruneDownloadsSnapshots(MAX_BACKUPS);
            });

            out.put("ok", true);
            out.put("fileName", jsonName);
            out.put("folderPath", dir.getAbsolutePath());
            out.put("publicFolderPath", getPublicFolderDisplay());
        } catch (Throwable e) {
            try { out.put("ok", false); out.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return out;
    }

    private void mirrorToDownloads(String fileName, String mime, byte[] data) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver cr = ctx.getContentResolver();
                String relPath = Environment.DIRECTORY_DOWNLOADS + "/YZTV_Sync";
                try {
                    cr.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                        new String[] { fileName, relPath + "/" });
                } catch (Throwable ignored) { }
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = cr.openOutputStream(uri)) {
                        if (os != null) os.write(data);
                    }
                }
            } else {
                if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
                File pub = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YZTV_Sync");
                if ((pub.exists() || pub.mkdirs()) && pub.canWrite()) {
                    writeFileBytes(new File(pub, fileName), data);
                }
            }
        } catch (Throwable ignored) { }
    }

    private void pruneDownloadsSnapshots(int maxKeep) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver cr = ctx.getContentResolver();
                String relPath = Environment.DIRECTORY_DOWNLOADS + "/YZTV_Sync%";
                String[] proj = new String[] { MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME };
                List<Long> jsonIds = new ArrayList<>();
                List<Long> m3uIds = new ArrayList<>();
                try (Cursor cur = cr.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    proj,
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    new String[] { relPath },
                    MediaStore.MediaColumns.DATE_MODIFIED + " DESC, " + MediaStore.MediaColumns.DISPLAY_NAME + " DESC"
                )) {
                    if (cur != null) {
                        while (cur.moveToNext()) {
                            long id = cur.getLong(0);
                            String name = cur.getString(1);
                            if (name == null || name.equals("yztv_sync_latest.json") || name.equals("yztv_kanallar_latest.m3u")) continue;
                            if (name.endsWith(".json")) jsonIds.add(id);
                            else if (name.endsWith(".m3u")) m3uIds.add(id);
                        }
                    }
                }
                for (int i = maxKeep; i < jsonIds.size(); i++) {
                    try { cr.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, jsonIds.get(i)), null, null); } catch (Throwable ignored) { }
                }
                for (int i = maxKeep; i < m3uIds.size(); i++) {
                    try { cr.delete(ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, m3uIds.get(i)), null, null); } catch (Throwable ignored) { }
                }
            } else {
                if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) return;
                File pub = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YZTV_Sync");
                if (pub.exists()) pruneOldSnapshots(pub, maxKeep);
            }
        } catch (Throwable ignored) { }
    }

    private static void pruneOldSnapshots(File dir, int maxKeep) {
        try {
            File[] jsonList = dir.listFiles((d, name) -> name.endsWith(".json") && !name.equals("yztv_sync_latest.json"));
            if (jsonList != null && jsonList.length > maxKeep) {
                Arrays.sort(jsonList, (a, b) -> {
                    int c = Long.compare(b.lastModified(), a.lastModified());
                    return c != 0 ? c : b.getName().compareTo(a.getName());
                });
                for (int i = maxKeep; i < jsonList.length; i++) {
                    String base = jsonList[i].getName().replaceFirst("\\.json$", "");
                    jsonList[i].delete();
                    new File(dir, base + ".m3u").delete();
                }
            }
            File[] m3uList = dir.listFiles((d, name) -> name.endsWith(".m3u") && !name.equals("yztv_kanallar_latest.m3u"));
            if (m3uList != null && m3uList.length > maxKeep) {
                Arrays.sort(m3uList, (a, b) -> {
                    int c = Long.compare(b.lastModified(), a.lastModified());
                    return c != 0 ? c : b.getName().compareTo(a.getName());
                });
                for (int i = maxKeep; i < m3uList.length; i++) {
                    m3uList[i].delete();
                }
            }
        } catch (Throwable ignored) { }
    }

    public JSONObject listFolderBackups() {
        JSONObject res = new JSONObject();
        try {
            File dir = getSyncDir();
            pruneOldSnapshots(dir, MAX_BACKUPS);
            File[] files = dir.listFiles((d, name) -> name.endsWith(".json") || name.endsWith(".m3u"));
            List<File> sorted = files == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(files));
            Collections.sort(sorted, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));

            JSONArray arr = new JSONArray();
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
            for (File f : sorted) {
                JSONObject item = new JSONObject();
                item.put("name", f.getName());
                item.put("size", f.length());
                item.put("modifiedAt", f.lastModified());
                item.put("dateStr", fmt.format(new Date(f.lastModified())));
                arr.put(item);
            }
            res.put("ok", true);
            res.put("folderPath", dir.getAbsolutePath());
            res.put("publicFolderPath", getPublicFolderDisplay());
            res.put("files", arr);
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return res;
    }

    public JSONObject readFolderBackup(String fileName) {
        JSONObject res = new JSONObject();
        try {
            String safe = new File(fileName).getName();
            File f = new File(getSyncDir(), safe);
            if (!f.exists()) {
                res.put("ok", false);
                res.put("error", "Dosya bulunamadı");
                return res;
            }
            res.put("ok", true);
            res.put("fileName", safe);
            res.put("body", readFileUtf8(f));
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return res;
    }

    public JSONObject deleteFolderBackup(String fileName) {
        JSONObject res = new JSONObject();
        try {
            String safe = new File(fileName).getName();
            File f = new File(getSyncDir(), safe);
            res.put("ok", f.exists() && f.delete());
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return res;
    }

    // ---------------- Bilgi & Durum ----------------
    public JSONObject getDeviceInfoJson() {
        JSONObject o = new JSONObject();
        try {
            JSONObject st = readLocalStateObj();
            JSONArray chs = st.optJSONArray("channels");
            int count = chs == null ? 0 : chs.length();
            long latestUpd = computeLatestUpdatedAt(st);
            String apkPath = ctx.getApplicationInfo().sourceDir;
            boolean hasApk = apkPath != null && new File(apkPath).exists();

            o.put("app", "yztv");
            o.put("deviceId", deviceId);
            o.put("deviceName", getDeviceName());
            o.put("model", Build.MODEL == null ? "" : Build.MODEL);
            o.put("isTv", tvDevice);
            o.put("versionName", versionName);
            o.put("versionCode", versionCode);
            o.put("ip", getLocalIpv4());
            o.put("httpPort", actualHttpPort);
            o.put("channelCount", count);
            o.put("latestUpdatedAt", latestUpd);
            o.put("stateHash", computeStateHash(st));
            o.put("syncRole", getSyncRole());
            o.put("folderPath", getSyncDir().getAbsolutePath());
            o.put("publicFolderPath", getPublicFolderDisplay());
            o.put("canServeApk", hasApk);
        } catch (Exception ignored) { }
        return o;
    }

    public String getPeersJson() {
        pruneOldPeers();
        JSONArray arr = new JSONArray();
        List<PeerInfo> list = new ArrayList<>(peers.values());
        Collections.sort(list, (a, b) -> a.deviceName.compareToIgnoreCase(b.deviceName));
        for (PeerInfo p : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("deviceId", p.deviceId);
                o.put("deviceName", p.deviceName);
                o.put("model", p.model);
                o.put("ip", p.ip);
                o.put("httpPort", p.httpPort);
                o.put("isTv", p.isTv);
                o.put("versionName", p.versionName);
                o.put("versionCode", p.versionCode);
                o.put("channelCount", p.channelCount);
                o.put("latestUpdatedAt", p.latestUpdatedAt);
                o.put("stateHash", p.stateHash == null ? "" : p.stateHash);
                o.put("syncRole", normalizeSyncRole(p.syncRole));
                o.put("canServeApk", p.canServeApk);
                o.put("lastSeenAt", p.lastSeenAt);
                o.put("isNewerApk", isRemoteApkNewer(p.versionCode, p.versionName));
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr.toString();
    }

    private boolean isRemoteApkNewer(long peerVc, String peerVn) {
        if (peerVc > versionCode) return true;
        if (peerVc == versionCode && peerVn != null) {
            return compareSemver(peerVn, versionName) > 0;
        }
        return false;
    }

    private static int compareSemver(String a, String b) {
        String[] pa = (a == null ? "" : a).split("[^0-9]+");
        String[] pb = (b == null ? "" : b).split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = (i < pa.length && !pa[i].isEmpty()) ? parseIntSafe(pa[i]) : 0;
            int vb = (i < pb.length && !pb[i].isEmpty()) ? parseIntSafe(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    // ---------------- Durum Birleştirme (Ekleme/Silme Tarih-Saat & Yeni Eskiye Göre) ----------------
    private JSONObject readLocalStateObj() {
        synchronized (stateLock) {
            try {
                File f = new File(ctx.getFilesDir(), "yztv_state.json");
                if (f.exists()) return new JSONObject(readFileUtf8(f));
            } catch (Exception ignored) { }
            return new JSONObject();
        }
    }

    private void writeLocalStateObj(JSONObject st) {
        synchronized (stateLock) {
            try {
                File dst = new File(ctx.getFilesDir(), "yztv_state.json");
                File tmp = new File(ctx.getFilesDir(), "yztv_state.json.tmp");
                writeFileBytes(tmp, st.toString().getBytes(StandardCharsets.UTF_8));
                if (dst.exists()) dst.delete();
                tmp.renameTo(dst);
            } catch (Exception ignored) { }
        }
    }

    public JSONObject mergeWithRemoteState(JSONObject remoteState, String mode, String fromName) {
        JSONObject summary = new JSONObject();
        try {
            synchronized (stateLock) {
                JSONObject local = readLocalStateObj();
                String localRole = getSyncRole();
                boolean forceReplace = "replace".equalsIgnoreCase(mode);
                boolean masterPush = "master_push".equalsIgnoreCase(mode);

                // Ana Cihaz (Gönderici): otomatik gelen çift yönlü / master_push istekleriyle kendi listesini ezmez
                if ("master".equals(localRole) && !forceReplace) {
                    summary.put("ok", true);
                    summary.put("added", 0);
                    summary.put("updated", 0);
                    summary.put("deleted", 0);
                    summary.put("changed", false);
                    summary.put("metaChanged", false);
                    summary.put("authoritative", true);
                    summary.put("state", local);
                    return summary;
                }

                int added = 0, updated = 0, deleted = 0;

                if (forceReplace || masterPush) {
                    String beforeHash = computeStateHash(local);
                    JSONArray oldCh = local.optJSONArray("channels");
                    JSONArray remCh = remoteState.optJSONArray("channels");
                    JSONArray remTomb = remoteState.optJSONArray("tombstones");

                    java.util.Set<String> oldKeys = new java.util.HashSet<>();
                    if (oldCh != null) {
                        for (int i = 0; i < oldCh.length(); i++) {
                            JSONObject oc = oldCh.optJSONObject(i);
                            if (oc != null) oldKeys.add(channelKey(oc));
                        }
                    }
                    java.util.Set<String> newKeys = new java.util.HashSet<>();
                    if (remCh != null) {
                        for (int i = 0; i < remCh.length(); i++) {
                            JSONObject rc = remCh.optJSONObject(i);
                            if (rc != null) newKeys.add(channelKey(rc));
                        }
                    }
                    for (String k : newKeys) if (!oldKeys.contains(k)) added++;
                    for (String k : oldKeys) if (!newKeys.contains(k)) deleted++;

                    if (remCh != null) local.put("channels", remCh);
                    if (remTomb != null) local.put("tombstones", remTomb);
                    JSONArray remSrc = remoteState.optJSONArray("sources");
                    boolean srcChanged = remSrc != null && remSrc.length() > 0 && mergeSourcesInto(local, remSrc);

                    String afterHash = computeStateHash(local);
                    boolean changed = !beforeHash.equals(afterHash) || srcChanged || forceReplace;
                    if (changed) {
                        long nextTs = Math.max(System.currentTimeMillis(), local.optLong("lastSyncAt", 0) + 1);
                        local.put("lastSyncAt", nextTs);
                        writeLocalStateObj(local);
                        saveFolderBackup(local.toString(), buildM3u(local.optJSONArray("channels")), true);
                    }
                    summary.put("ok", true);
                    summary.put("added", added);
                    summary.put("updated", updated);
                    summary.put("deleted", deleted);
                    summary.put("changed", changed);
                    summary.put("metaChanged", changed);
                    summary.put("state", local);
                    return summary;
                }

                long now = System.currentTimeMillis();
                long cutoff = now - (90L * 24 * 3600 * 1000);
                String beforeTombsSig = computeTombstonesSig(local.optJSONArray("tombstones"));

                // 1) Tombstone (silme geçmişi) birleştir - hem isim (n:) hem id (i:) hem URL (u:) bazlı indeksle
                Map<String, JSONObject> canonTombs = new LinkedHashMap<>();
                collectCanonicalTombstones(local.optJSONArray("tombstones"), canonTombs, cutoff);
                collectCanonicalTombstones(remoteState.optJSONArray("tombstones"), canonTombs, cutoff);
                Map<String, JSONObject> tombLookup = buildTombstoneLookup(canonTombs);
                java.util.Set<JSONObject> supersededTombs = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

                // 2) Kanalları eşle: silme tarihi (deletedAt) vs ekleme tarihi (addedAt) karşılaştır, yeni olan korunur
                JSONArray locArr = local.optJSONArray("channels");
                JSONArray remArr = remoteState.optJSONArray("channels");
                Map<String, JSONObject> byKey = new LinkedHashMap<>();
                if (locArr != null) {
                    for (int i = 0; i < locArr.length(); i++) {
                        JSONObject c = locArr.optJSONObject(i);
                        if (c == null) continue;
                        String key = channelKey(c);
                        if (isDeletedByTombstone(c, key, tombLookup, supersededTombs)) {
                            deleted++;
                            continue;
                        }
                        if (c.optLong("addedAt", 0) <= 0) {
                            c.put("addedAt", getChannelAddedAt(c));
                        }
                        byKey.put(key, c);
                    }
                }
                if (remArr != null) {
                    for (int i = 0; i < remArr.length(); i++) {
                        JSONObject rc = remArr.optJSONObject(i);
                        if (rc == null) continue;
                        String key = channelKey(rc);
                        if (isDeletedByTombstone(rc, key, tombLookup, supersededTombs)) continue;
                        long rcAdded = getChannelAddedAt(rc);
                        JSONObject lc = byKey.get(key);
                        if (lc == null) {
                            JSONObject copy = new JSONObject(rc.toString());
                            copy.put("addedAt", rcAdded);
                            if (copy.optLong("updatedAt", 0) <= 0) copy.put("updatedAt", rcAdded);
                            byKey.put(key, copy);
                            added++;
                        } else {
                            long lcAdded = getChannelAddedAt(lc);
                            long mergedAdded = Math.max(lcAdded, rcAdded);
                            long lu = getChannelUpdatedAt(lc);
                            long ru = getChannelUpdatedAt(rc);
                            JSONObject merged = new JSONObject((ru >= lu ? rc : lc).toString());
                            JSONObject older = ru >= lu ? lc : rc;
                            // Linkleri birleştir (çalışan ve yeni test edilmiş linkler korunur)
                            merged.put("urls", mergeUrlArrays(merged.optJSONArray("urls"), older.optJSONArray("urls")));
                            if (merged.optString("logo", "").isEmpty() && !older.optString("logo", "").isEmpty()) {
                                merged.put("logo", older.optString("logo", ""));
                            }
                            merged.put("addedAt", mergedAdded);
                            merged.put("updatedAt", Math.max(Math.max(lu, ru), mergedAdded));
                            byKey.put(key, merged);
                            if (ru > lu || rcAdded > lcAdded) updated++;
                        }
                    }
                }

                JSONArray newCh = new JSONArray();
                for (JSONObject c : byKey.values()) newCh.put(c);
                JSONArray newTombs = new JSONArray();
                for (JSONObject t : canonTombs.values()) {
                    if (supersededTombs.contains(t)) continue;
                    if (t.optLong("deletedAt", 0) >= cutoff) newTombs.put(t);
                }

                String afterTombsSig = computeTombstonesSig(newTombs);
                boolean tombChanged = !beforeTombsSig.equals(afterTombsSig);
                boolean srcChanged = remoteState.optJSONArray("sources") != null
                    && mergeSourcesInto(local, remoteState.optJSONArray("sources"));
                boolean chChanged = (added > 0 || updated > 0 || deleted > 0 || srcChanged);

                local.put("channels", newCh);
                local.put("tombstones", newTombs);
                if (chChanged || tombChanged) {
                    long nextTs = Math.max(now, local.optLong("lastSyncAt", 0) + 1);
                    local.put("lastSyncAt", nextTs);
                    writeLocalStateObj(local);
                    saveFolderBackup(local.toString(), buildM3u(newCh), true);
                } else {
                    local.put("lastSyncAt", now);
                }
                summary.put("ok", true);
                summary.put("added", added);
                summary.put("updated", updated);
                summary.put("deleted", deleted);
                summary.put("changed", chChanged);
                summary.put("metaChanged", tombChanged);
                summary.put("state", local);
            }
        } catch (Exception e) {
            try { summary.put("ok", false); summary.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return summary;
    }

    private static boolean mergeSourcesInto(JSONObject local, JSONArray remoteSources) throws Exception {
        if (remoteSources == null) return false;
        JSONArray loc = local.optJSONArray("sources");
        if (loc == null) loc = new JSONArray();
        Map<String, JSONObject> map = new LinkedHashMap<>();
        for (int i = 0; i < loc.length(); i++) {
            JSONObject s = loc.optJSONObject(i);
            if (s != null && !s.optString("url", "").isEmpty()) map.put(s.optString("url"), s);
        }
        boolean changed = false;
        for (int i = 0; i < remoteSources.length(); i++) {
            JSONObject rs = remoteSources.optJSONObject(i);
            if (rs == null) continue;
            String u = rs.optString("url", "");
            if (!u.isEmpty() && !map.containsKey(u)) {
                map.put(u, rs);
                changed = true;
            }
        }
        if (changed) {
            JSONArray out = new JSONArray();
            for (JSONObject s : map.values()) out.put(s);
            local.put("sources", out);
        }
        return changed;
    }

    private static String tombstoneCanonicalKey(JSONObject t) {
        if (t == null) return "";
        String nk = t.optString("nameKey", "").trim();
        if (!nk.isEmpty()) return "n:" + nk;
        String uk = t.optString("urlKey", "").trim();
        if (!uk.isEmpty()) return "u:" + uk;
        String id = t.optString("id", "").trim();
        if (!id.isEmpty()) return "i:" + id;
        return "";
    }

    private static void collectCanonicalTombstones(JSONArray arr, Map<String, JSONObject> canonMap, long cutoff) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject raw = arr.optJSONObject(i);
            if (raw == null) continue;
            long delAt = raw.optLong("deletedAt", 0);
            if (delAt < cutoff) continue;
            String ck = tombstoneCanonicalKey(raw);
            if (ck.isEmpty()) continue;
            try {
                JSONObject copy = new JSONObject(raw.toString());
                JSONObject prev = canonMap.get(ck);
                if (prev == null) {
                    canonMap.put(ck, copy);
                } else {
                    long prevDel = prev.optLong("deletedAt", 0);
                    if (delAt > prevDel) {
                        if (copy.optString("id", "").isEmpty() && !prev.optString("id", "").isEmpty()) copy.put("id", prev.optString("id", ""));
                        if (copy.optString("nameKey", "").isEmpty() && !prev.optString("nameKey", "").isEmpty()) copy.put("nameKey", prev.optString("nameKey", ""));
                        if (copy.optString("urlKey", "").isEmpty() && !prev.optString("urlKey", "").isEmpty()) copy.put("urlKey", prev.optString("urlKey", ""));
                        canonMap.put(ck, copy);
                    } else {
                        if (prev.optString("id", "").isEmpty() && !copy.optString("id", "").isEmpty()) prev.put("id", copy.optString("id", ""));
                        if (prev.optString("nameKey", "").isEmpty() && !copy.optString("nameKey", "").isEmpty()) prev.put("nameKey", copy.optString("nameKey", ""));
                        if (prev.optString("urlKey", "").isEmpty() && !copy.optString("urlKey", "").isEmpty()) prev.put("urlKey", copy.optString("urlKey", ""));
                    }
                }
            } catch (Exception ignored) { }
        }
    }

    private static void putTombLookupMax(Map<String, JSONObject> map, String lookupKey, JSONObject tomb) {
        if (lookupKey == null || lookupKey.isEmpty() || tomb == null) return;
        JSONObject prev = map.get(lookupKey);
        if (prev == null || tomb.optLong("deletedAt", 0) > prev.optLong("deletedAt", 0)) {
            map.put(lookupKey, tomb);
        }
    }

    private static Map<String, JSONObject> buildTombstoneLookup(Map<String, JSONObject> canonMap) {
        Map<String, JSONObject> lookup = new HashMap<>();
        for (JSONObject t : canonMap.values()) {
            String nk = t.optString("nameKey", "").trim();
            String id = t.optString("id", "").trim();
            String uk = t.optString("urlKey", "").trim();
            if (!nk.isEmpty()) putTombLookupMax(lookup, "n:" + nk, t);
            if (!id.isEmpty()) putTombLookupMax(lookup, "i:" + id, t);
            if (!uk.isEmpty()) putTombLookupMax(lookup, "u:" + uk, t);
        }
        return lookup;
    }

    private static boolean isDeletedByTombstone(JSONObject ch, String key, Map<String, JSONObject> tombLookup, java.util.Set<JSONObject> supersededObjs) {
        if (tombLookup == null || tombLookup.isEmpty()) return false;
        long chAdded = getChannelAddedAt(ch);
        List<JSONObject> matches = new ArrayList<>();
        long maxDel = 0;

        JSONObject tKey = tombLookup.get(key);
        if (tKey != null) {
            matches.add(tKey);
            maxDel = Math.max(maxDel, tKey.optLong("deletedAt", 0));
        }
        String nk = cleanName(ch.optString("name", ""));
        if (!nk.isEmpty()) {
            JSONObject tn = tombLookup.get("n:" + nk);
            if (tn != null) {
                matches.add(tn);
                maxDel = Math.max(maxDel, tn.optLong("deletedAt", 0));
            }
        }
        String id = ch.optString("id", "");
        if (!id.isEmpty()) {
            JSONObject ti = tombLookup.get("i:" + id);
            if (ti != null) {
                matches.add(ti);
                maxDel = Math.max(maxDel, ti.optLong("deletedAt", 0));
            }
        }
        JSONArray urls = ch.optJSONArray("urls");
        if (urls != null) {
            for (int i = 0; i < urls.length(); i++) {
                JSONObject uo = urls.optJSONObject(i);
                String u = uo == null ? "" : uo.optString("url", "").trim();
                if (!u.isEmpty()) {
                    JSONObject tu = tombLookup.get("u:" + u);
                    if (tu != null) {
                        matches.add(tu);
                        maxDel = Math.max(maxDel, tu.optLong("deletedAt", 0));
                    }
                }
            }
        }

        if (matches.isEmpty()) return false;
        if (maxDel > chAdded) return true; // Silme daha yeni
        if (supersededObjs != null) supersededObjs.addAll(matches); // Ekleme daha yeni -> eski tombstone geçersiz
        return false;
    }

    private static String computeTombstonesSig(JSONArray tombs) {
        if (tombs == null || tombs.length() == 0) return "";
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < tombs.length(); i++) {
            JSONObject t = tombs.optJSONObject(i);
            if (t == null) continue;
            parts.add(tombstoneCanonicalKey(t) + ":" + t.optLong("deletedAt", 0));
        }
        Collections.sort(parts);
        return String.join("|", parts);
    }

    private static JSONArray mergeUrlArrays(JSONArray a, JSONArray b) {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        for (JSONArray src : new JSONArray[] { a, b }) {
            if (src == null) continue;
            for (int i = 0; i < src.length(); i++) {
                JSONObject u = src.optJSONObject(i);
                if (u == null) continue;
                String url = u.optString("url", "");
                if (url.isEmpty()) continue;
                JSONObject prev = map.get(url);
                if (prev == null || u.optLong("lastCheck", 0) > prev.optLong("lastCheck", 0)) {
                    map.put(url, u);
                }
            }
        }
        List<JSONObject> list = new ArrayList<>(map.values());
        Collections.sort(list, (x, y) -> Boolean.compare(y.optBoolean("ok", false), x.optBoolean("ok", false)));
        JSONArray out = new JSONArray();
        for (JSONObject u : list) out.put(u);
        return out;
    }

    private static long getChannelAddedAt(JSONObject ch) {
        long a = ch.optLong("addedAt", 0);
        if (a > 0) return a;
        return ch.optLong("updatedAt", 0);
    }

    private static long getChannelUpdatedAt(JSONObject ch) {
        return Math.max(ch.optLong("updatedAt", 0), ch.optLong("addedAt", 0));
    }

    private static String channelKey(JSONObject ch) {
        String n = cleanName(ch.optString("name", ""));
        if (!n.isEmpty()) return "n:" + n;
        JSONArray u = ch.optJSONArray("urls");
        if (u != null && u.length() > 0) return "u:" + u.optJSONObject(0).optString("url", "");
        return "i:" + ch.optString("id", "");
    }

    private static String cleanName(String s) {
        if (s == null) return "";
        String folded = s
            .replaceAll("(?i)\\((?:1440p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd)\\)", " ")
            .replaceAll("\\[[^\\]]*\\]", " ")
            .replace('İ', 'i').replace('I', 'i').replace('ı', 'i')
            .replace('Ş', 's').replace('ş', 's')
            .replace('Ğ', 'g').replace('ğ', 'g')
            .replace('Ü', 'u').replace('ü', 'u')
            .replace('Ö', 'o').replace('ö', 'o')
            .replace('Ç', 'c').replace('ç', 'c');
        String norm = Normalizer.normalize(folded, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return norm.toLowerCase(Locale.US).replaceAll("[^a-z0-9]", "");
    }

    private static String buildM3u(JSONArray chs) {
        StringBuilder sb = new StringBuilder("#EXTM3U\n");
        if (chs != null) {
            for (int i = 0; i < chs.length(); i++) {
                JSONObject c = chs.optJSONObject(i);
                if (c == null) continue;
                JSONArray urls = c.optJSONArray("urls");
                if (urls == null || urls.length() == 0) continue;
                String u = urls.optJSONObject(0).optString("url", "");
                if (u.isEmpty()) continue;
                sb.append("#EXTINF:-1 tvg-logo=\"").append(c.optString("logo", ""))
                  .append("\" group-title=\"").append(c.optString("group", "Genel"))
                  .append("\",").append(c.optString("name", "Kanal")).append('\n').append(u).append('\n');
            }
        }
        return sb.toString();
    }

    private static long computeLatestUpdatedAt(JSONObject st) {
        long max = st.optLong("lastSyncAt", 0);
        JSONArray chs = st.optJSONArray("channels");
        if (chs != null) {
            for (int i = 0; i < chs.length(); i++) {
                JSONObject c = chs.optJSONObject(i);
                if (c != null) max = Math.max(max, getChannelUpdatedAt(c));
            }
        }
        return max;
    }

    private static String computeStateHash(JSONObject st) {
        try {
            JSONArray chs = st.optJSONArray("channels");
            List<String> keys = new ArrayList<>();
            if (chs != null) {
                for (int i = 0; i < chs.length(); i++) {
                    JSONObject c = chs.optJSONObject(i);
                    if (c != null) keys.add(channelKey(c) + ":" + getChannelAddedAt(c) + ":" + getChannelUpdatedAt(c) + ":" + c.optString("engine", ""));
                }
            }
            JSONArray tombs = st.optJSONArray("tombstones");
            if (tombs != null) {
                for (int i = 0; i < tombs.length(); i++) {
                    JSONObject t = tombs.optJSONObject(i);
                    if (t != null) keys.add("del:" + tombstoneCanonicalKey(t) + ":" + t.optLong("deletedAt", 0));
                }
            }
            Collections.sort(keys);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] dig = md.digest(String.join("|", keys).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 6 && i < dig.length; i++) hex.append(String.format("%02x", dig[i]));
            return hex.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------- Ağda Aktif İşlemler: Tarama, Transfer, APK Güncelleme ----------------
    public String scanPeersSync() {
        sendDiscoveryBurst(true);
        try {
            String myIp = getLocalIpv4();
            if (myIp != null && myIp.contains(".")) {
                String prefix = myIp.substring(0, myIp.lastIndexOf('.') + 1);
                ExecutorService probePool = Executors.newFixedThreadPool(24);
                for (int i = 1; i <= 254; i++) {
                    final String targetIp = prefix + i;
                    if (targetIp.equals(myIp)) continue;
                    probePool.execute(() -> probeHostHttp(targetIp, HTTP_PORT));
                }
                probePool.shutdown();
                probePool.awaitTermination(2500, TimeUnit.MILLISECONDS);
                probePool.shutdownNow();
            }
        } catch (Exception ignored) { }
        String json = getPeersJson();
        if (callback != null) callback.onPeersChanged(json);
        return json;
    }

    public JSONObject addManualPeer(String host, int port) {
        JSONObject info = probeHostHttp(host, port > 0 ? port : HTTP_PORT);
        JSONObject out = new JSONObject();
        try {
            if (info != null && "yztv".equals(info.optString("app"))) {
                PeerInfo p = peers.get(info.optString("deviceId"));
                if (p != null) p.manual = true;
                out.put("ok", true);
                out.put("peer", info);
                if (callback != null) callback.onPeersChanged(getPeersJson());
            } else {
                out.put("ok", false);
                out.put("error", "Cihaza ulaşılamadı veya YZ TV çalışmıyor");
            }
        } catch (Exception ignored) { }
        return out;
    }

    private JSONObject probeHostHttp(String ip, int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/info").openConnection();
            c.setConnectTimeout(360);
            c.setReadTimeout(700);
            c.setRequestMethod("GET");
            if (c.getResponseCode() == 200) {
                String body = new String(readStreamBytes(c.getInputStream()), StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(body);
                if ("yztv".equals(o.optString("app"))) {
                    recordPeerFromJson(o, ip);
                    return o;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
    }

    public JSONObject syncWithPeer(String ip, int port, String mode) {
        JSONObject res = new JSONObject();
        HttpURLConnection c = null;
        try {
            int p = port > 0 ? port : HTTP_PORT;
            String localRole = getSyncRole();
            if ("pull".equalsIgnoreCase(mode)) {
                c = (HttpURLConnection) new URL("http://" + ip + ":" + p + "/api/state").openConnection();
                c.setConnectTimeout(4500);
                c.setReadTimeout(12000);
                if (c.getResponseCode() >= 200 && c.getResponseCode() < 300) {
                    JSONObject rem = new JSONObject(new String(readStreamBytes(c.getInputStream()), StandardCharsets.UTF_8));
                    String peerRole = normalizeSyncRole(rem.optString("syncRole", "both"));
                    String applyMode = ("master".equals(peerRole) && !"master".equals(localRole)) ? "master_push" : "sync";
                    return mergeWithRemoteState(rem, applyMode, ip);
                }
                res.put("ok", false);
                res.put("error", "HTTP " + c.getResponseCode());
                return res;
            }

            String effMode = (mode == null || mode.isEmpty())
                ? ("master".equals(localRole) ? "master_push" : "sync")
                : mode;

            JSONObject local = readLocalStateObj();
            JSONObject payload = new JSONObject();
            payload.put("mode", effMode);
            payload.put("fromDeviceId", deviceId);
            payload.put("fromDeviceName", getDeviceName());
            payload.put("fromSyncRole", localRole);
            payload.put("payload", local);

            c = (HttpURLConnection) new URL("http://" + ip + ":" + p + "/api/sync").openConnection();
            c.setConnectTimeout(4500);
            c.setReadTimeout(15000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setDoOutput(true);
            try (OutputStream os = c.getOutputStream()) {
                os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (c.getResponseCode() >= 200 && c.getResponseCode() < 300) {
                JSONObject resp = new JSONObject(new String(readStreamBytes(c.getInputStream()), StandardCharsets.UTF_8));
                JSONObject remoteMerged = resp.optJSONObject("merged");
                boolean remoteAuth = resp.optBoolean("authoritative", false);
                if (remoteMerged != null && !"replace".equalsIgnoreCase(effMode) && !"master_push".equalsIgnoreCase(effMode)) {
                    String mergeBackMode = (remoteAuth && !"master".equals(localRole)) ? "master_push" : "sync";
                    return mergeWithRemoteState(remoteMerged, mergeBackMode, ip);
                }
                res.put("ok", true);
                res.put("added", resp.optInt("added", 0));
                res.put("updated", resp.optInt("updated", 0));
                res.put("deleted", resp.optInt("deleted", 0));
                res.put("changed", false);
                return res;
            }
            res.put("ok", false);
            res.put("error", "HTTP " + c.getResponseCode());
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        } finally {
            if (c != null) c.disconnect();
        }
        return res;
    }

    public JSONObject downloadAndInstallApk(String ip, int port) {
        JSONObject res = new JSONObject();
        HttpURLConnection c = null;
        try {
            int p = port > 0 ? port : HTTP_PORT;
            if (callback != null) callback.onApkProgress(5, "APK paketi isteniyor…");
            c = (HttpURLConnection) new URL("http://" + ip + ":" + p + "/api/apk").openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(30000);
            int code = c.getResponseCode();
            if (code < 200 || code >= 300) {
                res.put("ok", false);
                res.put("error", "APK indirilemedi (HTTP " + code + ")");
                return res;
            }
            long total = c.getContentLengthLong();
            File dir = ctx.getExternalCacheDir() != null ? ctx.getExternalCacheDir() : ctx.getCacheDir();
            File apkOut = new File(dir, "yztv_lan_update.apk");
            try (InputStream in = new BufferedInputStream(c.getInputStream());
                 FileOutputStream fos = new FileOutputStream(apkOut, false)) {
                byte[] buf = new byte[32768];
                int n;
                long got = 0;
                int lastPct = 5;
                while ((n = in.read(buf)) != -1) {
                    fos.write(buf, 0, n);
                    got += n;
                    if (total > 0 && callback != null) {
                        int pct = (int) Math.min(98, Math.max(5, (got * 100L) / total));
                        if (pct >= lastPct + 8) {
                            lastPct = pct;
                            callback.onApkProgress(pct, "Ağdan APK indiriliyor %" + pct);
                        }
                    }
                }
            }
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(apkOut.getAbsolutePath(), 0);
            if (pi == null || !ctx.getPackageName().equals(pi.packageName)) {
                apkOut.delete();
                res.put("ok", false);
                res.put("error", "İndirilen APK geçersiz");
                return res;
            }
            if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
                pendingInstallApkPath = apkOut.getAbsolutePath();
                if (callback != null) callback.onApkProgress(100, "Bilinmeyen kaynak izni bekleniyor…");
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + ctx.getPackageName()));
                perm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(perm);
                res.put("ok", true);
                res.put("needsPermission", true);
                return res;
            }
            if (callback != null) callback.onApkProgress(100, "Kurulum başlatılıyor…");
            launchApkInstaller(apkOut);
            res.put("ok", true);
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        } finally {
            if (c != null) c.disconnect();
        }
        return res;
    }

    private void launchApkInstaller(File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", apkFile);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(apkUri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(install);
        } catch (Exception ignored) { }
    }

    // ---------------- Gömülü HTTP Sunucusu ----------------
    private void startHttpServer() {
        serverPool.execute(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                try {
                    serverSocket.bind(new InetSocketAddress(HTTP_PORT));
                    actualHttpPort = HTTP_PORT;
                } catch (Exception e) {
                    serverSocket.bind(new InetSocketAddress(0));
                    actualHttpPort = serverSocket.getLocalPort();
                }
                while (running) {
                    final Socket sock = serverSocket.accept();
                    serverPool.execute(() -> handleHttpClient(sock));
                }
            } catch (Exception ignored) { }
        });
    }

    private void handleHttpClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(15000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
            int prev3 = 0, prev2 = 0, prev1 = 0, b;
            while ((b = in.read()) != -1) {
                hdrBuf.write(b);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
                prev3 = prev2; prev2 = prev1; prev1 = b;
                if (hdrBuf.size() > 16384) return;
            }
            String headerText = new String(hdrBuf.toByteArray(), StandardCharsets.UTF_8);
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) return;
            String[] reqParts = lines[0].split(" ");
            if (reqParts.length < 2) return;
            String method = reqParts[0].toUpperCase(Locale.US);
            String path = reqParts[1];
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) path = path.substring(0, qIdx);

            int contentLen = 0;
            for (int i = 1; i < lines.length; i++) {
                int col = lines[i].indexOf(':');
                if (col > 0 && lines[i].substring(0, col).trim().equalsIgnoreCase("Content-Length")) {
                    contentLen = parseIntSafe(lines[i].substring(col + 1).trim());
                }
            }

            if ("GET".equals(method) && "/api/info".equals(path)) {
                sendJson(out, 200, getDeviceInfoJson().toString());
            } else if ("GET".equals(method) && "/api/state".equals(path)) {
                JSONObject st = readLocalStateObj();
                st.put("deviceId", deviceId);
                st.put("deviceName", getDeviceName());
                st.put("versionCode", versionCode);
                st.put("versionName", versionName);
                st.put("syncRole", getSyncRole());
                sendJson(out, 200, st.toString());
            } else if ("POST".equals(method) && "/api/sync".equals(path)) {
                byte[] bodyBytes = readFixed(in, Math.min(contentLen, 8 * 1024 * 1024));
                JSONObject req = new JSONObject(new String(bodyBytes, StandardCharsets.UTF_8));
                String mode = req.optString("mode", "sync");
                String fromName = req.optString("fromDeviceName", sock.getInetAddress().getHostAddress());
                JSONObject payload = req.optJSONObject("payload");
                if (payload == null) payload = req;
                JSONObject merged = mergeWithRemoteState(payload, mode, fromName);
                JSONObject resp = new JSONObject();
                resp.put("ok", merged.optBoolean("ok", true));
                resp.put("added", merged.optInt("added", 0));
                resp.put("updated", merged.optInt("updated", 0));
                resp.put("deleted", merged.optInt("deleted", 0));
                resp.put("changed", merged.optBoolean("changed", false));
                resp.put("metaChanged", merged.optBoolean("metaChanged", false));
                resp.put("authoritative", merged.optBoolean("authoritative", false));
                resp.put("merged", merged.optJSONObject("state"));
                sendJson(out, 200, resp.toString());
                if ((merged.optBoolean("changed", false) || merged.optBoolean("metaChanged", false))
                    && callback != null && merged.optJSONObject("state") != null) {
                    callback.onStateSyncedFromPeer(merged.optJSONObject("state").toString(), fromName, resp.toString());
                }
            } else if ("GET".equals(method) && "/api/apk".equals(path)) {
                String src = ctx.getApplicationInfo().sourceDir;
                File apk = src == null ? null : new File(src);
                if (apk == null || !apk.exists()) {
                    sendJson(out, 404, "{\"error\":\"APK bulunamadı\"}");
                    return;
                }
                String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/vnd.android.package-archive\r\n"
                    + "Content-Length: " + apk.length() + "\r\n"
                    + "Content-Disposition: attachment; filename=\"yz-tv-signed.apk\"\r\n"
                    + "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                try (FileInputStream fis = new FileInputStream(apk)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
                }
                out.flush();
            } else {
                sendJson(out, 404, "{\"error\":\"Not Found\"}");
            }
        } catch (Exception ignored) { }
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        byte[] data = (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " OK\r\n"
            + "Content-Type: application/json; charset=utf-8\r\n"
            + "Content-Length: " + data.length + "\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static byte[] readFixed(InputStream in, int len) throws Exception {
        byte[] buf = new byte[Math.max(0, len)];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off == len ? buf : Arrays.copyOf(buf, off);
    }

    // ---------------- UDP & NSD (mDNS) Cihaz Keşfi ----------------
    private void startUdpListener() {
        serverPool.execute(() -> {
            try {
                udpSocket = new DatagramSocket(null);
                udpSocket.setReuseAddress(true);
                udpSocket.setBroadcast(true);
                udpSocket.bind(new InetSocketAddress(UDP_PORT));
                byte[] buf = new byte[4096];
                while (running) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    udpSocket.receive(pkt);
                    String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                    JSONObject o = new JSONObject(txt);
                    if (!"yztv".equals(o.optString("app"))) continue;
                    String remId = o.optString("deviceId", "");
                    if (remId.isEmpty() || deviceId.equals(remId)) continue;
                    String remIp = pkt.getAddress().getHostAddress();
                    boolean changed = recordPeerFromJson(o, remIp);
                    if (o.optBoolean("wantReply", false)) {
                        JSONObject reply = getDeviceInfoJson();
                        reply.put("wantReply", false);
                        byte[] rb = reply.toString().getBytes(StandardCharsets.UTF_8);
                        udpSocket.send(new DatagramPacket(rb, rb.length, pkt.getAddress(), UDP_PORT));
                    }
                    if (changed && callback != null) callback.onPeersChanged(getPeersJson());
                }
            } catch (Exception ignored) { }
        });
    }

    public void sendDiscoveryBurst(boolean wantReply) {
        serverPool.execute(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    lock = wm.createMulticastLock("yztv_udp");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
                JSONObject info = getDeviceInfoJson();
                info.put("wantReply", wantReply);
                byte[] data = info.toString().getBytes(StandardCharsets.UTF_8);
                try (DatagramSocket ds = new DatagramSocket()) {
                    ds.setBroadcast(true);
                    List<InetAddress> targets = new ArrayList<>();
                    targets.add(InetAddress.getByName("255.255.255.255"));
                    Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        NetworkInterface nif = ifaces.nextElement();
                        if (nif.isLoopback() || !nif.isUp()) continue;
                        for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                            InetAddress bc = ia.getBroadcast();
                            if (bc != null) targets.add(bc);
                        }
                    }
                    for (InetAddress addr : targets) {
                        try { ds.send(new DatagramPacket(data, data.length, addr, UDP_PORT)); } catch (Exception ignored) { }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (lock != null && lock.isHeld()) {
                    try { lock.release(); } catch (Exception ignored) { }
                }
            }
        });
    }

    private void startNsd() {
        try {
            nsdManager = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("YZTV-" + deviceId.substring(0, Math.min(8, deviceId.length())));
            info.setServiceType(SERVICE_TYPE);
            info.setPort(actualHttpPort);
            regListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo n) { }
                @Override public void onRegistrationFailed(NsdServiceInfo n, int err) { }
                @Override public void onServiceUnregistered(NsdServiceInfo n) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo n, int err) { }
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener);

            discListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) { }
                @Override public void onServiceFound(NsdServiceInfo service) {
                    if (!service.getServiceType().contains("_yztv") || service.getServiceName().contains(deviceId.substring(0, 6))) return;
                    try {
                        nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo s, int err) { }
                            @Override public void onServiceResolved(NsdServiceInfo s) {
                                if (s.getHost() != null) {
                                    final String ip = s.getHost().getHostAddress();
                                    final int p = s.getPort();
                                    serverPool.execute(() -> {
                                        if (probeHostHttp(ip, p) != null && callback != null) {
                                            callback.onPeersChanged(getPeersJson());
                                        }
                                    });
                                }
                            }
                        });
                    } catch (Exception ignored) { }
                }
                @Override public void onServiceLost(NsdServiceInfo service) { }
                @Override public void onDiscoveryStopped(String serviceType) { }
                @Override public void onStartDiscoveryFailed(String serviceType, int err) { }
                @Override public void onStopDiscoveryFailed(String serviceType, int err) { }
            };
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener);
        } catch (Exception ignored) { }
    }

    private void stopNsd() {
        if (nsdManager == null) return;
        try { if (regListener != null) nsdManager.unregisterService(regListener); } catch (Exception ignored) { }
        try { if (discListener != null) nsdManager.stopServiceDiscovery(discListener); } catch (Exception ignored) { }
    }

    private boolean recordPeerFromJson(JSONObject o, String ip) {
        String id = o.optString("deviceId", "");
        if (id.isEmpty() || deviceId.equals(id)) return false;
        PeerInfo existing = peers.get(id);
        PeerInfo p = existing != null ? existing : new PeerInfo();
        String rRole = normalizeSyncRole(o.optString("syncRole", "both"));
        boolean changed = existing == null
            || p.versionCode != o.optLong("versionCode", 0)
            || !o.optString("stateHash", "").equals(p.stateHash)
            || !rRole.equals(p.syncRole)
            || p.channelCount != o.optInt("channelCount", 0);
        p.deviceId = id;
        p.deviceName = o.optString("deviceName", ip);
        p.model = o.optString("model", "");
        p.ip = ip;
        p.httpPort = o.optInt("httpPort", HTTP_PORT);
        p.isTv = o.optBoolean("isTv", false);
        p.versionName = o.optString("versionName", "");
        p.versionCode = o.optLong("versionCode", 0);
        p.channelCount = o.optInt("channelCount", 0);
        p.latestUpdatedAt = o.optLong("latestUpdatedAt", 0);
        p.stateHash = o.optString("stateHash", "");
        p.syncRole = rRole;
        p.canServeApk = o.optBoolean("canServeApk", false);
        p.lastSeenAt = System.currentTimeMillis();
        peers.put(id, p);
        return changed;
    }

    private void pruneOldPeers() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PeerInfo>> it = peers.entrySet().iterator();
        while (it.hasNext()) {
            PeerInfo p = it.next().getValue();
            if (!p.manual && (now - p.lastSeenAt) > 120000L) it.remove();
        }
    }

    public static String getLocalIpv4() {
        try {
            String fallback = "";
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif.isLoopback() || !nif.isUp()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) return host;
                        if (fallback.isEmpty()) fallback = host;
                    }
                }
            }
            return fallback;
        } catch (Exception e) {
            return "";
        }
    }

    private static String sanitizeFileSegment(String s) {
        if (s == null) return "Cihaz";
        String clean = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
            .replace('ı', 'i').replace('İ', 'I').replaceAll("[^A-Za-z0-9_-]", "_");
        clean = clean.replaceAll("_+", "_").replaceAll("^_|_$", "");
        return clean.isEmpty() ? "Cihaz" : clean.substring(0, Math.min(24, clean.length()));
    }

    private static void writeFileBytes(File f, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(f, false)) {
            fos.write(data);
            fos.flush();
        }
    }

    private static String readFileUtf8(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            return new String(readStreamBytes(fis), StandardCharsets.UTF_8);
        }
    }

    private static byte[] readStreamBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }
}
