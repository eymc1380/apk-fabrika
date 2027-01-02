package com.erhan.anigaleri;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Google Apps Script Web App köprüsüne CORS takılmadan güvenilir HTTPS isteği yapar.
 * Apps Script POST -> 302 -> script.googleusercontent.com GET yönlendirmesini doğru yönetir.
 */
public class DriveHttpProxy {

    public static boolean isAllowedScriptUrl(String urlStr) {
        if (urlStr == null || !urlStr.startsWith("https://")) return false;
        try {
            URL u = new URL(urlStr);
            String host = u.getHost() != null ? u.getHost().toLowerCase(Locale.US) : "";
            return host.equals("script.google.com")
                || host.equals("script.googleusercontent.com")
                || host.endsWith(".googleusercontent.com");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static JSONObject execute(String urlStr, String method, String bodyJson) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            if (!isAllowedScriptUrl(urlStr)) {
                out.put("ok", false);
                out.put("error", "Yalnızca geçerli https://script.google.com/... adresi desteklenir.");
                return out;
            }

            String curUrl = urlStr.trim();
            String curMethod = "GET".equalsIgnoreCase(method) ? "GET" : "POST";
            byte[] payload = (bodyJson != null && !bodyJson.isEmpty())
                ? bodyJson.getBytes(StandardCharsets.UTF_8)
                : null;

            int redirects = 0;
            while (true) {
                if (!isAllowedScriptUrl(curUrl)) {
                    out.put("ok", false);
                    out.put("error", "Yönlendirme adresi güvenlik kontrolünden geçemedi.");
                    return out;
                }
                URL u = new URL(curUrl);
                conn = (HttpURLConnection) u.openConnection();
                conn.setRequestMethod(curMethod);
                conn.setConnectTimeout(20000);
                conn.setReadTimeout(60000);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent", "AniGaleri-DriveBridge/1.0");
                conn.setRequestProperty("Accept", "application/json, text/plain, */*");

                if ("POST".equals(curMethod) && payload != null) {
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
                    conn.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(payload);
                        os.flush();
                    }
                }

                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.trim().isEmpty() || redirects >= 6) {
                        out.put("ok", false);
                        out.put("error", "Google Drive köprüsü yönlendirmesi tamamlanamadı.");
                        return out;
                    }
                    URL resolved = new URL(u, loc.trim());
                    curUrl = resolved.toString();
                    // Google Apps Script 302 yanıtı her zaman GET ile sonuç döndürür
                    if (code == 301 || code == 302 || code == 303) {
                        curMethod = "GET";
                        payload = null;
                    }
                    redirects++;
                    continue;
                }

                InputStream stream = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
                StringBuilder sb = new StringBuilder();
                if (stream != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            sb.append(line).append('\n');
                        }
                    }
                }
                String rawBody = sb.toString().trim();

                if (code < 200 || code >= 300) {
                    out.put("ok", false);
                    out.put("httpCode", code);
                    out.put("error", "Drive köprüsü HTTP " + code + " hatası döndürdü. Dağıtım izninin 'Herkes (Anyone)' olduğundan emin olun.");
                    return out;
                }

                if (rawBody.startsWith("<")) {
                    out.put("ok", false);
                    out.put("error", "Apps Script oturum/yetki sayfası döndürdü. Web App dağıtımında 'Erişimi olanlar: Herkes' seçeneğini seçtiğinizden emin olun.");
                    return out;
                }

                out.put("ok", true);
                out.put("httpCode", code);
                out.put("body", rawBody);
                return out;
            }
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", "Drive bağlantı hatası: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            } catch (Throwable ignored) {}
            return out;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }
}
