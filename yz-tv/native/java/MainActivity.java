package com.erhan.yztv;

import android.Manifest;
import android.app.UiModeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import com.getcapacitor.BridgeActivity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

/**
 * YZ TV ana aktivitesi.
 * WebView arayüzüne "YZNative" adlı bir köprü açar. Ağ istekleri yerelde yapıldığı için
 * M3U kaynakları ve akış testleri CORS engeline takılmaz.
 */
public class MainActivity extends BridgeActivity {
    private static final String UA_DEFAULT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final String UA_VLC = "VLC/3.0.20 LibVLC/3.0.20";

    private final ExecutorService net = Executors.newFixedThreadPool(8);
    private final Map<String, String> results = new ConcurrentHashMap<>();
    private ActivityResultLauncher<Intent> playerLauncher;
    private ActivityResultLauncher<Intent> filePickerLauncher;
    private ActivityResultLauncher<String[]> permLauncher;
    private volatile String pendingFileReqId = "";
    private volatile String pendingPermReqId = "";
    private LanSyncManager lanSync;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final WebView webView = this.getBridge().getWebView();
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        WebSettings ws = webView.getSettings();
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setMediaPlaybackRequiresUserGesture(false);
        webView.addJavascriptInterface(new Bridge(), "YZNative");

        try {
            lanSync = new LanSyncManager(this, new LanSyncManager.Callback() {
                @Override
                public void onStateSyncedFromPeer(String mergedStateJson, String peerName, String statsJson) {
                    String js = "window.onYZLanSyncState && window.onYZLanSyncState("
                        + JSONObject.quote(mergedStateJson) + ", "
                        + JSONObject.quote(peerName) + ", "
                        + JSONObject.quote(statsJson) + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }

                @Override
                public void onPeersChanged(String peersJson) {
                    String js = "window.onYZPeersChanged && window.onYZPeersChanged(" + JSONObject.quote(peersJson) + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }

                @Override
                public void onApkProgress(int pct, String message) {
                    String js = "window.onYZApkProgress && window.onYZApkProgress(" + pct + ", " + JSONObject.quote(message) + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }
            });
            lanSync.start();
        } catch (Throwable ignored) { }

        playerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Intent d = result.getData();
                    String chId = d.getStringExtra(PlayerActivity.EXTRA_CHANNEL_ID);
                    int urlIdx = d.getIntExtra(PlayerActivity.EXTRA_URL_INDEX, 0);
                    String swEng = d.getStringExtra(PlayerActivity.EXTRA_SWITCH_ENGINE);
                    String savedEng = d.getStringExtra(PlayerActivity.EXTRA_SAVED_ENGINE);
                    String delChId = d.getStringExtra(PlayerActivity.EXTRA_DELETE_CHANNEL);
                    String js = "window.onYZPlayerAction && window.onYZPlayerAction("
                        + JSONObject.quote(chId != null ? chId : "") + ", "
                        + urlIdx + ", "
                        + JSONObject.quote(swEng != null ? swEng : "") + ", "
                        + JSONObject.quote(savedEng != null ? savedEng : "") + ", "
                        + JSONObject.quote(delChId != null ? delChId : "") + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }
            }
        );

        filePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                final String reqId = pendingFileReqId;
                pendingFileReqId = "";
                if (reqId.isEmpty()) return;
                if (result.getResultCode() == RESULT_OK && result.getData() != null && result.getData().getData() != null) {
                    final Uri uri = result.getData().getData();
                    try {
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Throwable ignored) { }
                    net.execute(() -> {
                        JSONObject o = new JSONObject();
                        try (InputStream in = getContentResolver().openInputStream(uri)) {
                            if (in != null) {
                                byte[] data = readAll(in, 24 * 1024 * 1024);
                                o.put("ok", true);
                                o.put("uri", uri.toString());
                                o.put("name", queryDisplayName(uri));
                                o.put("body", new String(data, StandardCharsets.UTF_8));
                            } else {
                                o.put("ok", false);
                                o.put("error", "Dosya açılamadı");
                            }
                        } catch (Throwable e) {
                            try { o.put("ok", false); o.put("error", e.getMessage()); } catch (Exception ignored) { }
                        }
                        deliver(reqId, o.toString());
                    });
                } else {
                    deliver(reqId, "{\"ok\":false,\"canceled\":true}");
                }
            }
        );

        permLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            map -> {
                final String reqId = pendingPermReqId;
                pendingPermReqId = "";
                if (reqId.isEmpty()) return;
                boolean ok = true;
                for (Boolean b : map.values()) {
                    if (b == null || !b) ok = false;
                }
                deliver(reqId, "{\"granted\":" + ok + "}");
            }
        );

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript("(window.yzBack && window.yzBack()) ? '1' : '0'", value -> {
                    if (value == null || !value.contains("1")) {
                        finish();
                    }
                });
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (lanSync != null) {
            lanSync.onResumeCheckPendingInstall();
        }
        try {
            final WebView webView = this.getBridge() != null ? this.getBridge().getWebView() : null;
            if (webView != null) {
                webView.post(() -> webView.evaluateJavascript("window.onYZResumeSync && window.onYZResumeSync();", null));
            }
        } catch (Exception ignored) { }
    }

    private class Bridge {
        @JavascriptInterface
        public void fetchText(final String reqId, final String url, final String headersJson) {
            net.execute(() -> {
                if (isLocalSourcePath(url)) {
                    deliver(reqId, readLocalSource(url));
                } else {
                    deliver(reqId, http("GET", url, headersJson, null, 40000, -1));
                }
            });
        }

        @JavascriptInterface
        public void postJson(final String reqId, final String url, final String headersJson, final String body) {
            net.execute(() -> deliver(reqId, http("POST", url, headersJson, body, 60000, -1)));
        }

        /** Akışın gerçekten yanıt verip vermediğini kontrol eder (HLS alt listesi/segmenti dahil). */
        @JavascriptInterface
        public void probe(final String reqId, final String url, final String headersJson) {
            net.execute(() -> {
                String lower = url == null ? "" : url.trim().toLowerCase(Locale.US);
                if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")
                    || lower.startsWith("rtmp://") || lower.startsWith("rtmps://")
                    || lower.startsWith("mms://")) {
                    deliver(reqId, tcpProbe(url));
                } else {
                    deliver(reqId, probeHttp(url, headersJson));
                }
            });
        }

        @JavascriptInterface
        public String takeResult(String reqId) {
            String r = results.remove(reqId);
            return r == null ? "" : r;
        }

        @JavascriptInterface
        public String readFile(String name) {
            try {
                if ("yztv_state.json".equals(safe(name)) && lanSync != null) {
                    return lanSync.readRawStateJson();
                }
                File f = new File(getFilesDir(), safe(name));
                if (!f.exists()) return "";
                FileInputStream in = new FileInputStream(f);
                byte[] data = readAll(in, -1);
                in.close();
                return new String(data, StandardCharsets.UTF_8);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public boolean writeFile(String name, String content) {
            try {
                if ("yztv_state.json".equals(safe(name)) && lanSync != null) {
                    return lanSync.writeRawStateJson(content);
                }
                File tmp = new File(getFilesDir(), safe(name) + ".tmp");
                FileOutputStream out = new FileOutputStream(tmp, false);
                out.write((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.close();
                File dst = new File(getFilesDir(), safe(name));
                if (dst.exists()) dst.delete();
                return tmp.renameTo(dst);
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public boolean deleteFile(String name) {
            return new File(getFilesDir(), safe(name)).delete();
        }

        @JavascriptInterface
        public boolean copyText(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("YZ TV", text == null ? "" : text));
                    return true;
                }
            } catch (Exception ignored) { }
            return false;
        }

        @JavascriptInterface
        public void shareText(final String title, final String text) {
            runOnUiThread(() -> {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, title == null ? "YZ TV" : title);
                    send.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
                    startActivity(Intent.createChooser(send, title == null ? "Paylaş" : title));
                } catch (Exception ignored) { }
            });
        }

        /** Media3 / ExoPlayer tabanlı yerel oynatıcıyı açar. */
        @JavascriptInterface
        public void playNative(final String playlistJson, final int index) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                    String raw = playlistJson == null ? "[]" : playlistJson;
                    if (raw.length() > 32768) {
                        File cacheFile = new File(getCacheDir(), "active_playlist.json");
                        try (FileOutputStream out = new FileOutputStream(cacheFile, false)) {
                            out.write(raw.getBytes(StandardCharsets.UTF_8));
                        }
                        i.putExtra(PlayerActivity.EXTRA_PLAYLIST_FILE, cacheFile.getAbsolutePath());
                    } else {
                        i.putExtra(PlayerActivity.EXTRA_PLAYLIST, raw);
                    }
                    i.putExtra(PlayerActivity.EXTRA_INDEX, index);
                    playerLauncher.launch(i);
                } catch (Throwable ignored) { }
            });
        }

        /** VLC, MX Player, Just Player vb. yüklü harici oynatıcılarda açar. */
        @JavascriptInterface
        public void playExternal(final String url, final String title) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(Uri.parse(url), "video/*");
                    i.putExtra("title", title);
                    i.putExtra(Intent.EXTRA_TITLE, title);
                    startActivity(Intent.createChooser(i, "Oynatıcı seç"));
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                }
            });
        }

        @JavascriptInterface
        public boolean isTv() {
            UiModeManager m = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            boolean tvMode = m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
            boolean leanback = getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
            boolean noTouch = !getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
            return tvMode || leanback || noTouch;
        }

        @JavascriptInterface
        public String appVersion() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public String getSyncInfo() {
            try { return lanSync != null ? lanSync.getDeviceInfoJson().toString() : "{}"; }
            catch (Throwable t) { return "{}"; }
        }

        @JavascriptInterface
        public String setDeviceName(String name) {
            try { if (lanSync != null) lanSync.setDeviceName(name); } catch (Throwable ignored) { }
            return getSyncInfo();
        }

        @JavascriptInterface
        public String setSyncRole(String role) {
            try { if (lanSync != null) lanSync.setSyncRole(role); } catch (Throwable ignored) { }
            return getSyncInfo();
        }

        @JavascriptInterface
        public String getPeers() {
            try { return lanSync != null ? lanSync.getPeersJson() : "[]"; }
            catch (Throwable t) { return "[]"; }
        }

        @JavascriptInterface
        public void scanPeers(final String reqId) {
            net.execute(() -> {
                try {
                    String p = lanSync != null ? lanSync.scanPeersSync() : "[]";
                    deliver(reqId, "{\"peers\":" + p + "}");
                } catch (Throwable t) {
                    deliver(reqId, "{\"peers\":[]}");
                }
            });
        }

        @JavascriptInterface
        public void addManualPeer(final String reqId, final String host, final int port) {
            net.execute(() -> {
                try { deliver(reqId, lanSync != null ? lanSync.addManualPeer(host, port).toString() : "{}"); }
                catch (Throwable t) { deliver(reqId, "{\"ok\":false}"); }
            });
        }

        @JavascriptInterface
        public void syncPeer(final String reqId, final String ip, final int port, final String mode) {
            net.execute(() -> {
                try { deliver(reqId, lanSync != null ? lanSync.syncWithPeer(ip, port, mode).toString() : "{}"); }
                catch (Throwable t) { deliver(reqId, "{\"ok\":false}"); }
            });
        }

        @JavascriptInterface
        public void installPeerApk(final String reqId, final String ip, final int port) {
            net.execute(() -> {
                try { deliver(reqId, lanSync != null ? lanSync.downloadAndInstallApk(ip, port).toString() : "{}"); }
                catch (Throwable t) { deliver(reqId, "{\"ok\":false}"); }
            });
        }

        @JavascriptInterface
        public String saveFolderBackup(String stateJson, String m3uText, boolean isAuto) {
            try { return lanSync != null ? lanSync.saveFolderBackup(stateJson, m3uText, isAuto).toString() : "{\"ok\":false}"; }
            catch (Throwable t) { return "{\"ok\":false}"; }
        }

        @JavascriptInterface
        public String listFolderBackups() {
            try { return lanSync != null ? lanSync.listFolderBackups().toString() : "{\"ok\":false,\"files\":[]}"; }
            catch (Throwable t) { return "{\"ok\":false,\"files\":[]}"; }
        }

        @JavascriptInterface
        public String readFolderBackup(String fileName) {
            try { return lanSync != null ? lanSync.readFolderBackup(fileName).toString() : "{\"ok\":false}"; }
            catch (Throwable t) { return "{\"ok\":false}"; }
        }

        @JavascriptInterface
        public String deleteFolderBackup(String fileName) {
            try { return lanSync != null ? lanSync.deleteFolderBackup(fileName).toString() : "{\"ok\":false}"; }
            catch (Throwable t) { return "{\"ok\":false}"; }
        }

        @JavascriptInterface
        public void requestStoragePermission(final String reqId) {
            runOnUiThread(() -> {
                try {
                    if (Build.VERSION.SDK_INT >= 30) {
                        deliver(reqId, "{\"granted\":true,\"sdk\":" + Build.VERSION.SDK_INT + "}");
                        return;
                    }
                    boolean hasW = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
                    boolean hasR = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
                    if (hasW && hasR) {
                        deliver(reqId, "{\"granted\":true,\"sdk\":" + Build.VERSION.SDK_INT + "}");
                        return;
                    }
                    pendingPermReqId = reqId;
                    permLauncher.launch(new String[] {
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    });
                } catch (Throwable e) {
                    deliver(reqId, "{\"granted\":true,\"fallback\":true}");
                }
            });
        }

        @JavascriptInterface
        public void pickBackupFile(final String reqId) {
            runOnUiThread(() -> {
                try {
                    pendingFileReqId = reqId;
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    intent.setType("*/*");
                    filePickerLauncher.launch(intent);
                } catch (Throwable e) {
                    pendingFileReqId = "";
                    deliver(reqId, "{\"ok\":false,\"error\":\"Bu cihazda dosya seçici yok; Download/YZTV_Sync klasörünü kullanın.\"}");
                }
            });
        }

        @JavascriptInterface
        public void getTtsInfo(final String reqId, final String enginePkg) {
            net.execute(() -> deliver(reqId, TtsHelper.inspectDeviceTts(MainActivity.this, enginePkg)));
        }

        @JavascriptInterface
        public void testTts(final String reqId, final String text, final String optsJson) {
            net.execute(() -> {
                TtsHelper h = new TtsHelper(MainActivity.this);
                JSONObject res = new JSONObject();
                try {
                    JSONObject o = (optsJson == null || optsJson.isEmpty()) ? new JSONObject() : new JSONObject(optsJson);
                    boolean ok = h.speakBlocking(
                        text,
                        o.optString("ttsEngine", "auto"),
                        o.optString("androidTtsPkg", ""),
                        o.optString("androidTtsVoice", "auto"),
                        (float) o.optDouble("ttsRate", 1.08),
                        o.optString("geminiKey", ""),
                        o.optString("geminiVoice", "Aoede")
                    );
                    res.put("ok", ok);
                } catch (Exception e) {
                    try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
                } finally {
                    h.shutdown();
                }
                deliver(reqId, res.toString());
            });
        }
    }

    private void deliver(String reqId, String resultJson) {
        results.put(reqId, resultJson);
        final WebView webView = this.getBridge().getWebView();
        final String js = "window.onYZNative && window.onYZNative(" + JSONObject.quote(reqId) + ");";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private static String safe(String name) {
        String n = name == null ? "data" : name.replaceAll("[^A-Za-z0-9_.-]", "_");
        return n.isEmpty() ? "data" : n;
    }

    private String queryDisplayName(Uri uri) {
        if (uri == null) return "";
        try (Cursor c = getContentResolver().query(uri, new String[] { OpenableColumns.DISPLAY_NAME }, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.trim().isEmpty()) return n.trim();
            }
        } catch (Throwable ignored) { }
        String seg = uri.getLastPathSegment();
        if (seg != null && seg.contains("/")) seg = seg.substring(seg.lastIndexOf('/') + 1);
        return seg != null ? seg : "";
    }

    private static boolean isLocalSourcePath(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        String low = s.toLowerCase(Locale.US);
        return low.startsWith("file://") || low.startsWith("content://")
            || s.startsWith("/") || s.startsWith("~/")
            || low.startsWith("download/") || low.startsWith("downloads/") || low.startsWith("yztv_sync/");
    }

    private String readLocalSource(String raw) {
        JSONObject res = new JSONObject();
        long t0 = System.currentTimeMillis();
        try {
            String s = raw == null ? "" : raw.trim();
            if (s.toLowerCase(Locale.US).startsWith("content://")) {
                Uri uri = Uri.parse(s);
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in != null) {
                        byte[] data = readAll(in, 24 * 1024 * 1024);
                        res.put("status", 200);
                        res.put("finalUrl", s);
                        res.put("contentType", "audio/x-mpegurl");
                        res.put("byteLen", data.length);
                        res.put("body", new String(data, StandardCharsets.UTF_8));
                    } else {
                        res.put("status", 0);
                        res.put("error", "İçerik URI okunamadı; 📂 Dosya Seç ile tekrar ekleyin.");
                    }
                }
                res.put("ms", System.currentTimeMillis() - t0);
                return res.toString();
            }

            String path = s;
            if (s.toLowerCase(Locale.US).startsWith("file://")) {
                String parsed = Uri.parse(s).getPath();
                if (parsed != null && !parsed.isEmpty()) path = parsed;
            } else if (s.startsWith("~/")) {
                path = s.substring(2);
            }

            List<File> candidates = new ArrayList<>();
            if (path.startsWith("/")) {
                candidates.add(new File(path));
            } else {
                String low = path.toLowerCase(Locale.US);
                if (low.startsWith("download/") || low.startsWith("downloads/")) {
                    String sub = path.substring(path.indexOf('/') + 1);
                    candidates.add(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), sub));
                }
                if (low.startsWith("yztv_sync/")) {
                    String sub = path.substring(path.indexOf('/') + 1);
                    File extApp = getExternalFilesDir(null);
                    if (extApp != null) candidates.add(new File(new File(extApp, "YZTV_Sync"), sub));
                    candidates.add(new File(new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "YZTV_Sync"), sub));
                }
                candidates.add(new File(Environment.getExternalStorageDirectory(), path));
            }

            boolean sawUnreadable = false;
            for (File f : candidates) {
                if (f != null && f.isFile()) {
                    if (f.canRead()) {
                        try (FileInputStream in = new FileInputStream(f)) {
                            byte[] data = readAll(in, 24 * 1024 * 1024);
                            res.put("status", 200);
                            res.put("finalUrl", f.getAbsolutePath());
                            res.put("contentType", "audio/x-mpegurl");
                            res.put("byteLen", data.length);
                            res.put("body", new String(data, StandardCharsets.UTF_8));
                            res.put("ms", System.currentTimeMillis() - t0);
                            return res.toString();
                        }
                    } else {
                        sawUnreadable = true;
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= 29) {
                String leaf = new File(path).getName();
                if (!leaf.isEmpty()) {
                    Uri dlUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                    String[] proj = { MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME };
                    try (Cursor c = getContentResolver().query(dlUri, proj,
                        MediaStore.Downloads.DISPLAY_NAME + "=?", new String[] { leaf },
                        MediaStore.Downloads.DATE_MODIFIED + " DESC")) {
                        if (c != null && c.moveToFirst()) {
                            long id = c.getLong(0);
                            Uri itemUri = Uri.withAppendedPath(dlUri, String.valueOf(id));
                            try (InputStream in = getContentResolver().openInputStream(itemUri)) {
                                if (in != null) {
                                    byte[] data = readAll(in, 24 * 1024 * 1024);
                                    res.put("status", 200);
                                    res.put("finalUrl", itemUri.toString());
                                    res.put("contentType", "audio/x-mpegurl");
                                    res.put("byteLen", data.length);
                                    res.put("body", new String(data, StandardCharsets.UTF_8));
                                    res.put("ms", System.currentTimeMillis() - t0);
                                    return res.toString();
                                }
                            }
                        }
                    } catch (Throwable ignored) { }
                }
            }

            res.put("status", 0);
            res.put("error", sawUnreadable
                ? "Android depolama erişim kısıtı nedeniyle dosya doğrudan açılamadı; 📂 Dosya Seç butonunu kullanın."
                : ("Yerel M3U dosyası bulunamadı veya okunamadı (" + path + "); 📂 Dosya Seç ile seçebilirsiniz."));
        } catch (Throwable e) {
            try {
                res.put("status", 0);
                res.put("error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
            } catch (Exception ignored) { }
        }
        try { res.put("ms", System.currentTimeMillis() - t0); } catch (Exception ignored) { }
        return res.toString();
    }

    private String tcpProbe(String urlStr) {
        JSONObject res = new JSONObject();
        long t0 = System.currentTimeMillis();
        try (Socket sock = new Socket()) {
            URI u = new URI(urlStr.trim());
            String scheme = u.getScheme() == null ? "tcp" : u.getScheme().toUpperCase(Locale.US);
            String host = u.getHost();
            int port = u.getPort();
            if (port <= 0) {
                if ("RTSP".equals(scheme)) port = 554;
                else if ("RTSPS".equals(scheme)) port = 322;
                else if ("RTMP".equals(scheme)) port = 1935;
                else if ("RTMPS".equals(scheme)) port = 443;
                else port = 1755;
            }
            sock.connect(new InetSocketAddress(host, port), 4500);
            res.put("status", 200);
            res.put("tcpOk", true);
            res.put("protocol", scheme);
        } catch (Exception e) {
            try {
                res.put("status", 0);
                res.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (Exception ignored) { }
        }
        try { res.put("ms", System.currentTimeMillis() - t0); } catch (Exception ignored) { }
        return res.toString();
    }

    /** HLS alt liste / segment doğrulaması ve Chrome/VLC User-Agent geri dönüşü ile akışı test eder. */
    private String probeHttp(String urlStr, String headersJson) {
        try {
            JSONObject hdrs = (headersJson == null || headersJson.isEmpty()) ? new JSONObject() : new JSONObject(headersJson);
            boolean hasCustomUa = hdrs.has("User-Agent") && !hdrs.optString("User-Agent", "").trim().isEmpty();
            String usedUa = "";

            JSONObject r = httpJson("GET", urlStr, hdrs, null, 8500, 16384);
            int st = r.optInt("status", 0);
            if ((st == 400 || st == 401 || st == 403) && !hasCustomUa) {
                JSONObject vlcHdrs = new JSONObject(hdrs.toString());
                vlcHdrs.put("User-Agent", UA_VLC);
                JSONObject r2 = httpJson("GET", urlStr, vlcHdrs, null, 8500, 16384);
                int st2 = r2.optInt("status", 0);
                if (st2 >= 200 && st2 < 400) {
                    r = r2;
                    hdrs = vlcHdrs;
                    usedUa = UA_VLC;
                    st = st2;
                }
            }

            if (st >= 200 && st < 400) {
                if (!usedUa.isEmpty()) r.put("recommendedUa", usedUa);
                String body = r.optString("body", "");
                String trimmed = body.trim();
                String finalUrl = r.optString("finalUrl", urlStr);
                if (trimmed.startsWith("#EXTM3U")) {
                    List<String> children = extractHlsUris(body, finalUrl, 3);
                    if (children.isEmpty()) {
                        r.put("chainOk", false);
                        r.put("chainError", "Boş HLS çalma listesi");
                    } else {
                        boolean chainOk = false;
                        boolean allCors = r.optBoolean("cors", false);
                        String lastErr = "";
                        int tries = Math.min(2, children.size());
                        for (int i = 0; i < tries; i++) {
                            String childUrl = children.get(i);
                            JSONObject chRes = httpJson("GET", childUrl, hdrs, null, 7000, 16384);
                            int chSt = chRes.optInt("status", 0);
                            if ((chSt == 401 || chSt == 403) && !hasCustomUa && usedUa.isEmpty()) {
                                JSONObject vlcHdrs = new JSONObject(hdrs.toString());
                                vlcHdrs.put("User-Agent", UA_VLC);
                                JSONObject chAlt = httpJson("GET", childUrl, vlcHdrs, null, 7000, 16384);
                                if (chAlt.optInt("status", 0) >= 200 && chAlt.optInt("status", 0) < 400) {
                                    chRes = chAlt;
                                    hdrs = vlcHdrs;
                                    usedUa = UA_VLC;
                                    r.put("recommendedUa", usedUa);
                                    chSt = chRes.optInt("status", 0);
                                }
                            }
                            String chCt = chRes.optString("contentType", "").toLowerCase(Locale.US);
                            String chBody = chRes.optString("body", "");
                            if (chSt >= 200 && chSt < 400 && !chCt.contains("text/html") && !looksLikeHtmlOrJson(chBody)) {
                                if (chBody.trim().startsWith("#EXTM3U")) {
                                    List<String> segs = extractHlsUris(chBody, chRes.optString("finalUrl", childUrl), 2);
                                    if (segs.isEmpty()) {
                                        lastErr = "Alt HLS listesi boş";
                                    } else {
                                        JSONObject segRes = httpJson("GET", segs.get(0), hdrs, null, 6000, 512);
                                        int segSt = segRes.optInt("status", 0);
                                        String segCt = segRes.optString("contentType", "").toLowerCase(Locale.US);
                                        String segBody = segRes.optString("body", "");
                                        if (segSt >= 200 && segSt < 400 && segRes.optInt("byteLen", 0) > 0
                                            && !segCt.contains("text/html") && !looksLikeHtmlOrJson(segBody)) {
                                            chainOk = true;
                                            allCors = allCors && chRes.optBoolean("cors", false) && segRes.optBoolean("cors", false);
                                            break;
                                        }
                                        lastErr = segSt > 0 ? ("Segment HTTP " + segSt) : segRes.optString("error", "Segment erişilemiyor");
                                    }
                                } else if (chRes.optInt("byteLen", 0) > 0) {
                                    chainOk = true;
                                    allCors = allCors && chRes.optBoolean("cors", false);
                                    break;
                                } else {
                                    lastErr = "Boş akış segmenti";
                                }
                            } else {
                                lastErr = chSt > 0 ? ("Alt akış HTTP " + chSt) : chRes.optString("error", "Alt akış erişilemiyor");
                            }
                        }
                        r.put("chainOk", chainOk);
                        r.put("cors", chainOk && allCors);
                        if (!chainOk && !lastErr.isEmpty()) r.put("chainError", lastErr);
                    }
                }
            }
            return r.toString();
        } catch (Exception e) {
            return http("GET", urlStr, headersJson, null, 8500, 16384);
        }
    }

    private static List<String> extractHlsUris(String m3uBody, String baseUrl, int limit) {
        List<String> out = new ArrayList<>();
        if (m3uBody == null || m3uBody.isEmpty()) return out;
        String mapUri = null;
        String[] lines = m3uBody.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#EXT-X-MAP:") && mapUri == null) {
                Matcher m = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                if (m.find()) {
                    try { mapUri = new URL(new URL(baseUrl), m.group(1).trim()).toString(); } catch (Exception ignored) { }
                }
                continue;
            }
            if (line.startsWith("#")) continue;
            try {
                out.add(new URL(new URL(baseUrl), line).toString());
                if (out.size() >= limit) break;
            } catch (Exception ignored) { }
        }
        if (out.isEmpty() && mapUri != null) out.add(mapUri);
        return out;
    }

    private static boolean looksLikeHtmlOrJson(String s) {
        if (s == null) return false;
        String t = s.trim().toLowerCase(Locale.US);
        return t.startsWith("<!doctype") || t.startsWith("<html") || t.startsWith("{") || t.startsWith("[");
    }

    /** Yönlendirmeleri (http↔https dahil) takip eden basit HTTP istemcisi. Sonucu JSON döndürür. */
    private String http(String method, String urlStr, String headersJson, String body, int timeout, int maxBytes) {
        try {
            JSONObject headers = (headersJson == null || headersJson.isEmpty()) ? new JSONObject() : new JSONObject(headersJson);
            return httpJson(method, urlStr, headers, body, timeout, maxBytes).toString();
        } catch (Exception e) {
            return httpJson(method, urlStr, new JSONObject(), body, timeout, maxBytes).toString();
        }
    }

    private JSONObject httpJson(String method, String urlStr, JSONObject headers, String body, int timeout, int maxBytes) {
        JSONObject res = new JSONObject();
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            if (headers == null) headers = new JSONObject();
            String current = urlStr;
            int status = 0;
            for (int hop = 0; hop < 8; hop++) {
                c = (HttpURLConnection) new URL(current).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(Math.min(timeout, 12000));
                c.setReadTimeout(timeout);
                c.setRequestMethod(method);
                c.setRequestProperty("User-Agent", UA_DEFAULT);
                c.setRequestProperty("Accept", "*/*");
                c.setRequestProperty("Accept-Encoding", "gzip");
                if (maxBytes > 0) c.setRequestProperty("Connection", "close");
                Iterator<String> keys = headers.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    String v = headers.optString(k, "");
                    if (!v.isEmpty()) c.setRequestProperty(k, v);
                }
                if (body != null) {
                    c.setDoOutput(true);
                    if (!headers.has("Content-Type")) c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    OutputStream os = c.getOutputStream();
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                    os.close();
                }
                status = c.getResponseCode();
                if (status >= 300 && status < 400 && c.getHeaderField("Location") != null) {
                    current = new URL(new URL(current), c.getHeaderField("Location")).toString();
                    c.disconnect();
                    continue;
                }
                break;
            }
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = "";
            int byteLen = 0;
            if (in != null) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
                byte[] data = readAll(in, maxBytes);
                byteLen = data.length;
                try { in.close(); } catch (Exception ignored) { }
                text = new String(data, StandardCharsets.UTF_8);
            }
            String acao = c.getHeaderField("Access-Control-Allow-Origin");
            res.put("status", status);
            res.put("finalUrl", current);
            res.put("contentType", c.getContentType() == null ? "" : c.getContentType());
            res.put("cors", acao != null && !acao.trim().isEmpty());
            res.put("byteLen", byteLen);
            res.put("body", text);
        } catch (Exception e) {
            try {
                res.put("status", 0);
                res.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (Exception ignored) { }
        } finally {
            if (c != null) c.disconnect();
        }
        try { res.put("ms", System.currentTimeMillis() - t0); } catch (Exception ignored) { }
        return res;
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            bos.write(buf, 0, n);
            if (maxBytes > 0 && bos.size() >= maxBytes) break;
        }
        return bos.toByteArray();
    }

    @Override
    public void onDestroy() {
        if (lanSync != null) lanSync.stop();
        net.shutdownNow();
        super.onDestroy();
    }
}
