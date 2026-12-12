package com.erhan.yztv;

import android.app.UiModeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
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
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

/**
 * YZ TV ana aktivitesi.
 * WebView arayüzüne "YZNative" adlı bir köprü açar. Ağ istekleri yerelde yapıldığı için
 * M3U kaynakları ve akış testleri CORS engeline takılmaz.
 */
public class MainActivity extends BridgeActivity {
    private static final String UA_DEFAULT =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36 YZTV/1.0";

    private final ExecutorService net = Executors.newFixedThreadPool(8);
    private final Map<String, String> results = new ConcurrentHashMap<>();
    private ActivityResultLauncher<Intent> playerLauncher;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final WebView webView = this.getBridge().getWebView();
        WebSettings ws = webView.getSettings();
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setMediaPlaybackRequiresUserGesture(false);
        webView.addJavascriptInterface(new Bridge(), "YZNative");

        playerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Intent d = result.getData();
                    String chId = d.getStringExtra(PlayerActivity.EXTRA_CHANNEL_ID);
                    int urlIdx = d.getIntExtra(PlayerActivity.EXTRA_URL_INDEX, 0);
                    String swEng = d.getStringExtra(PlayerActivity.EXTRA_SWITCH_ENGINE);
                    String savedEng = d.getStringExtra(PlayerActivity.EXTRA_SAVED_ENGINE);
                    String js = "window.onYZPlayerAction && window.onYZPlayerAction("
                        + JSONObject.quote(chId != null ? chId : "") + ", "
                        + urlIdx + ", "
                        + JSONObject.quote(swEng != null ? swEng : "") + ", "
                        + JSONObject.quote(savedEng != null ? savedEng : "") + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }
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

    private class Bridge {
        @JavascriptInterface
        public void fetchText(final String reqId, final String url, final String headersJson) {
            net.execute(() -> deliver(reqId, http("GET", url, headersJson, null, 40000, -1)));
        }

        @JavascriptInterface
        public void postJson(final String reqId, final String url, final String headersJson, final String body) {
            net.execute(() -> deliver(reqId, http("POST", url, headersJson, body, 60000, -1)));
        }

        /** Akışın gerçekten yanıt verip vermediğini kontrol eder (HTTP için ilk 4 KB, RTSP/RTMP için TCP port testi). */
        @JavascriptInterface
        public void probe(final String reqId, final String url, final String headersJson) {
            net.execute(() -> {
                String lower = url == null ? "" : url.trim().toLowerCase(Locale.US);
                if (lower.startsWith("rtsp://") || lower.startsWith("rtsps://")
                    || lower.startsWith("rtmp://") || lower.startsWith("rtmps://")
                    || lower.startsWith("mms://")) {
                    deliver(reqId, tcpProbe(url));
                } else {
                    deliver(reqId, http("GET", url, headersJson, null, 9000, 4096));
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
                Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                i.putExtra(PlayerActivity.EXTRA_PLAYLIST, playlistJson);
                i.putExtra(PlayerActivity.EXTRA_INDEX, index);
                playerLauncher.launch(i);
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
            return tvMode || leanback;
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

    /** Yönlendirmeleri (http↔https dahil) takip eden basit HTTP istemcisi. Sonucu JSON döndürür. */
    private String http(String method, String urlStr, String headersJson, String body, int timeout, int maxBytes) {
        JSONObject res = new JSONObject();
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = null;
        try {
            JSONObject headers = (headersJson == null || headersJson.isEmpty()) ? new JSONObject() : new JSONObject(headersJson);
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
            if (in != null) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
                byte[] data = readAll(in, maxBytes);
                try { in.close(); } catch (Exception ignored) { }
                text = new String(data, StandardCharsets.UTF_8);
            }
            String acao = c.getHeaderField("Access-Control-Allow-Origin");
            res.put("status", status);
            res.put("finalUrl", current);
            res.put("contentType", c.getContentType() == null ? "" : c.getContentType());
            res.put("cors", acao != null && !acao.trim().isEmpty());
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
        return res.toString();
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
        net.shutdownNow();
        super.onDestroy();
    }
}
