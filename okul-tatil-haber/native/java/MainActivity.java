package com.erhan.okultatilhaber;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private static final int REQ_NOTIF_PERM = 3001;
    private static final String PREFS_NAME = "OkulTatilHaberPrefs";
    private static final String PREFS_KEY_DATA = "app_data_json";
    private static final String DATA_FILE_NAME = "okul_tatil_data.json";
    private static final String CHANNEL_ID = "okul_tatil_channel";

    private static final Object GOOGLE_NEWS_LOCK = new Object();
    private static long lastGoogleNewsRequestMs = 0L;

    private final ExecutorService feedExecutor = Executors.newFixedThreadPool(6);
    private final AtomicInteger notifIdCounter = new AtomicInteger(100);

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        createNotificationChannel();
        requestNotificationPermissionIfNeeded();

        WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public void fetchFeedAsync(final String requestId, final String urlString) {
                feedExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        fetchFeedInternal(requestId, urlString);
                    }
                });
            }

            @JavascriptInterface
            public void postJsonAsync(final String requestId, final String urlString, final String headersJson, final String bodyJson) {
                feedExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        executeHttpPost(requestId, urlString, headersJson, bodyJson);
                    }
                });
            }

            @JavascriptInterface
            public String loadAppData() {
                return readStoredData();
            }

            @JavascriptInterface
            public boolean saveAppData(String json) {
                return writeStoredData(json);
            }

            @JavascriptInterface
            public boolean sendNotification(String title, String message) {
                return showLocalNotification(title, message);
            }

            @JavascriptInterface
            public void requestNotificationPermission() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        requestNotificationPermissionIfNeeded();
                    }
                });
            }

            @JavascriptInterface
            public void shareNews(final String title, final String url) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String shareBody = (title != null ? title : "") +
                                (url != null && !url.isEmpty() ? "\n\n" + url : "");
                            Intent sendIntent = new Intent(Intent.ACTION_SEND);
                            sendIntent.setType("text/plain");
                            sendIntent.putExtra(Intent.EXTRA_SUBJECT, title != null ? title : "Okul Tatili Haberi");
                            sendIntent.putExtra(Intent.EXTRA_TEXT, shareBody.trim());
                            startActivity(Intent.createChooser(sendIntent, "Haberi Paylaş"));
                        } catch (Exception e) {
                            // Yoksay
                        }
                    }
                });
            }

            @JavascriptInterface
            public void openExternalUrl(final String url) {
                if (url == null || url.trim().isEmpty()) return;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent browserIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
                            startActivity(browserIntent);
                        } catch (Exception e) {
                            // Yoksay
                        }
                    }
                });
            }

            @JavascriptInterface
            public void copyToClipboard(String text) {
                try {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData clip = ClipData.newPlainText("Okul Tatili Haber", text != null ? text : "");
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(clip);
                    }
                } catch (Exception e) {
                    // Yoksay
                }
            }

        }, "AndroidBridge");
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        feedExecutor.shutdownNow();
    }

    private void fetchFeedInternal(String requestId, String urlString) {
        if (urlString != null && urlString.contains("news.google.com")) {
            synchronized (GOOGLE_NEWS_LOCK) {
                long now = System.currentTimeMillis();
                long elapsed = now - lastGoogleNewsRequestMs;
                if (elapsed < 350L) {
                    try {
                        Thread.sleep(350L - elapsed);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
                executeHttpFetch(requestId, urlString);
                lastGoogleNewsRequestMs = System.currentTimeMillis();
            }
            return;
        }
        executeHttpFetch(requestId, urlString);
    }

    private void executeHttpFetch(String requestId, String urlString) {
        HttpURLConnection conn = null;
        try {
            String currentUrl = urlString;
            int status = 0;
            String contentType = "";
            String contentEncoding = "";
            byte[] rawBytes = new byte[0];

            for (int redirect = 0; redirect < 4; redirect++) {
                URL url = new URL(currentUrl);
                conn = (HttpURLConnection) url.openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(15000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
                conn.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, */*;q=0.8");
                conn.setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7");
                conn.setRequestProperty("Accept-Encoding", "gzip");

                status = conn.getResponseCode();
                if (status == HttpURLConnection.HTTP_MOVED_PERM ||
                    status == HttpURLConnection.HTTP_MOVED_TEMP ||
                    status == HttpURLConnection.HTTP_SEE_OTHER ||
                    status == 307 || status == 308) {
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (location == null || location.isEmpty()) break;
                    URL nextUrl = new URL(url, location);
                    currentUrl = nextUrl.toExternalForm();
                    continue;
                }

                contentType = conn.getContentType() != null ? conn.getContentType() : "";
                contentEncoding = conn.getContentEncoding() != null ? conn.getContentEncoding() : "";

                InputStream stream = (status >= 200 && status < 400)
                    ? conn.getInputStream()
                    : conn.getErrorStream();

                if (stream != null) {
                    if ("gzip".equalsIgnoreCase(contentEncoding.trim())) {
                        stream = new GZIPInputStream(stream);
                    }
                    rawBytes = readAllBytes(stream);
                    stream.close();
                }
                break;
            }

            String decoded = decodeTurkishAware(rawBytes, contentType);
            dispatchFeedResult(requestId, status, decoded, "");
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            dispatchFeedResult(requestId, 0, "", msg);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private void executeHttpPost(String requestId, String urlString, String headersJson, String bodyJson) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlString);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(35000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "gzip");

            if (headersJson != null && !headersJson.trim().isEmpty()) {
                try {
                    JSONObject hdrs = new JSONObject(headersJson);
                    Iterator<String> keys = hdrs.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        String v = hdrs.optString(k, "");
                        if (!k.isEmpty() && !v.isEmpty()) {
                            conn.setRequestProperty(k, v);
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            byte[] outBytes = (bodyJson != null ? bodyJson : "{}").getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(outBytes.length);
            OutputStream os = conn.getOutputStream();
            os.write(outBytes);
            os.flush();
            os.close();

            int status = conn.getResponseCode();
            String contentType = conn.getContentType() != null ? conn.getContentType() : "";
            String contentEncoding = conn.getContentEncoding() != null ? conn.getContentEncoding() : "";

            InputStream stream = (status >= 200 && status < 400)
                ? conn.getInputStream()
                : conn.getErrorStream();

            byte[] rawBytes = new byte[0];
            if (stream != null) {
                if ("gzip".equalsIgnoreCase(contentEncoding.trim())) {
                    stream = new GZIPInputStream(stream);
                }
                rawBytes = readAllBytes(stream);
                stream.close();
            }

            String decoded = decodeTurkishAware(rawBytes, contentType);
            dispatchFeedResult(requestId, status, decoded, "");
        } catch (Exception e) {
            String msg = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
            dispatchFeedResult(requestId, 0, "", msg);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private byte[] readAllBytes(InputStream is) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int read;
        int total = 0;
        final int maxBytes = 4 * 1024 * 1024;
        while ((read = is.read(chunk, 0, chunk.length)) != -1) {
            buffer.write(chunk, 0, read);
            total += read;
            if (total >= maxBytes) break;
        }
        return buffer.toByteArray();
    }

    private String decodeTurkishAware(byte[] bytes, String contentType) {
        if (bytes == null || bytes.length == 0) return "";

        String detected = extractCharsetFromHeader(contentType);
        if (detected == null) {
            int probeLen = Math.min(bytes.length, 512);
            String asciiHead = new String(bytes, 0, probeLen, StandardCharsets.ISO_8859_1);
            detected = extractCharsetFromXmlHead(asciiHead);
        }

        if (detected != null) {
            try {
                String norm = normalizeCharsetName(detected);
                return new String(bytes, Charset.forName(norm));
            } catch (Exception ignored) {
                // Fallback below
            }
        }

        String utf8Text = new String(bytes, StandardCharsets.UTF_8);
        if (!utf8Text.contains("\uFFFD")) {
            return utf8Text;
        }

        try {
            return new String(bytes, Charset.forName("windows-1254"));
        } catch (Exception e) {
            try {
                return new String(bytes, Charset.forName("ISO-8859-9"));
            } catch (Exception e2) {
                return utf8Text;
            }
        }
    }

    private String extractCharsetFromHeader(String contentType) {
        if (contentType == null) return null;
        Matcher m = Pattern.compile("charset=[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE).matcher(contentType);
        return m.find() ? m.group(1) : null;
    }

    private String extractCharsetFromXmlHead(String head) {
        if (head == null) return null;
        Matcher m = Pattern.compile("encoding=[\"']([A-Za-z0-9_\\-]+)[\"']", Pattern.CASE_INSENSITIVE).matcher(head);
        if (m.find()) return m.group(1);
        Matcher m2 = Pattern.compile("charset=[\"']?([A-Za-z0-9_\\-]+)", Pattern.CASE_INSENSITIVE).matcher(head);
        return m2.find() ? m2.group(1) : null;
    }

    private String normalizeCharsetName(String cs) {
        String lower = cs.trim().toLowerCase(Locale.US);
        if (lower.equals("iso-8859-9") || lower.equals("latin5")) return "ISO-8859-9";
        if (lower.equals("windows-1254") || lower.equals("cp1254")) return "windows-1254";
        if (lower.equals("utf8") || lower.equals("utf-8")) return "UTF-8";
        return cs.trim();
    }

    private void dispatchFeedResult(final String requestId, final int status, final String body, final String error) {
        if (this.getBridge() == null || this.getBridge().getWebView() == null) return;
        final WebView webView = this.getBridge().getWebView();
        final String jsCall = "window.onNativeFeedResult && window.onNativeFeedResult(" +
            JSONObject.quote(requestId != null ? requestId : "") + ", " +
            status + ", " +
            JSONObject.quote(body != null ? body : "") + ", " +
            JSONObject.quote(error != null ? error : "") + ");";
        webView.post(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript(jsCall, null);
            }
        });
    }

    private synchronized String readStoredData() {
        try {
            File file = new File(getFilesDir(), DATA_FILE_NAME);
            if (file.exists() && file.length() > 0) {
                FileInputStream fis = new FileInputStream(file);
                byte[] data = readAllBytes(fis);
                fis.close();
                String text = new String(data, StandardCharsets.UTF_8);
                if (!text.trim().isEmpty()) {
                    return text;
                }
            }
        } catch (Exception ignored) {
        }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        return prefs.getString(PREFS_KEY_DATA, "");
    }

    private synchronized boolean writeStoredData(String json) {
        if (json == null) return false;
        boolean ok = false;
        try {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            prefs.edit().putString(PREFS_KEY_DATA, json).apply();
            ok = true;
        } catch (Exception ignored) {
        }
        try {
            File file = new File(getFilesDir(), DATA_FILE_NAME);
            FileOutputStream fos = new FileOutputStream(file, false);
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            fos.close();
            ok = true;
        } catch (Exception ignored) {
        }
        return ok;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Okul Tatili Son Dakika",
                NotificationManager.IMPORTANCE_HIGH
            );
            channel.setDescription("Takip edilen illerde okul tatili veya eğitime ara kararı bildirimi");
            channel.enableVibration(true);
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    private boolean showLocalNotification(String title, String message) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return false;
                }
            }
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return false;

            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, openIntent, flags);

            int iconRes = getApplicationInfo().icon;
            if (iconRes == 0) {
                iconRes = android.R.drawable.ic_dialog_info;
            }

            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(iconRes)
                .setContentTitle(title != null ? title : "Okul Tatili Haberi")
                .setContentText(message != null ? message : "")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message != null ? message : ""))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pendingIntent);

            manager.notify(notifIdCounter.incrementAndGet(), builder.build());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIF_PERM);
            }
        }
    }
}
