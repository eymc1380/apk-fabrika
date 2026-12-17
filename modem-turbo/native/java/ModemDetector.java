package com.erhan.modemturbo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ağ geçidi (Gateway) üzerinden modemin marka, model, arayüz adresi ve
 * Türkiye'deki İSS/üretici profilini SSDP/UPnP + HTTP parmak iziyle otomatik tanır.
 */
public final class ModemDetector {

    private ModemDetector() { }

    public static boolean isPrivateLanHost(String host) {
        if (host == null) return false;
        String h = host.trim();
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true;
        if (h.startsWith("172.")) {
            try {
                String[] parts = h.split("\\.");
                int second = Integer.parseInt(parts[1]);
                return second >= 16 && second <= 31;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    public static JSONObject detectModem(String gatewayIp) {
        JSONObject out = new JSONObject();
        try {
            String gw = gatewayIp == null ? "" : gatewayIp.trim();
            if (gw.isEmpty()) gw = "192.168.1.1";
            if (!isPrivateLanHost(gw)) {
                out.put("ok", false);
                out.put("error", "Geçerli bir yerel ağ geçidi (192.168.x.x / 10.x.x.x) bulunamadı.");
                return out;
            }

            // 1. SSDP / UPnP taraması ile modem üreticisi & model bilgisi
            String ssdpLocation = querySsdpLocation(gw);
            String upnpBrand = "";
            String upnpModel = "";
            String upnpFriendly = "";
            if (!ssdpLocation.isEmpty()) {
                String xml = fetchLocalUrlText(ssdpLocation, 2000);
                if (!xml.isEmpty()) {
                    upnpBrand = extractXmlTag(xml, "manufacturer");
                    upnpModel = extractXmlTag(xml, "modelName");
                    if (upnpModel.isEmpty()) upnpModel = extractXmlTag(xml, "modelNumber");
                    upnpFriendly = extractXmlTag(xml, "friendlyName");
                }
            }

            // 2. HTTP & HTTPS arayüz parmak izi
            String activeUrl = "http://" + gw;
            ProbeResult httpRes = probeHttpPage("http://" + gw);
            ProbeResult best = httpRes;
            if (!httpRes.reachable || (httpRes.body.length() < 40 && httpRes.locationHeader.startsWith("https://"))) {
                ProbeResult httpsRes = probeHttpPage("https://" + gw);
                if (httpsRes.reachable && (httpsRes.body.length() >= httpRes.body.length() || !httpRes.reachable)) {
                    best = httpsRes;
                    activeUrl = "https://" + gw;
                }
            } else if (httpRes.finalUrl != null && httpRes.finalUrl.startsWith("https://")) {
                activeUrl = "https://" + gw;
            }

            // 2b. ZyXEL OPAL (/getBasicInformation) kimliksiz model ve yazılım sorgusu
            String zyxelModel = "";
            String zyxelFw = "";
            String zyxelLang = "";
            String basicJson = fetchLocalUrlText(activeUrl + "/getBasicInformation", 1500);
            if (!basicJson.isEmpty() && basicJson.trim().startsWith("{")) {
                try {
                    JSONObject bj = new JSONObject(basicJson);
                    zyxelModel = bj.optString("ModelName", "").trim();
                    zyxelFw = bj.optString("SoftwareVersion", "").trim();
                    zyxelLang = bj.optString("CurrentLanguage", "").trim();
                } catch (Throwable ignored) { }
            }

            String combined = (upnpBrand + " " + upnpModel + " " + upnpFriendly + " "
                + zyxelModel + " " + zyxelFw + " "
                + best.serverHeader + " " + best.title + " " + best.body).toLowerCase(Locale.ROOT);

            String driverId = "generic";
            String brandName = "Bilinmeyen Modem";
            if (combined.contains("keenetic") || combined.contains("ndm")) {
                driverId = "keenetic";
                brandName = "Keenetic";
            } else if (!zyxelModel.isEmpty() || combined.contains("zyxel") || combined.contains("vmg3312")
                || combined.contains("vmg3625") || combined.contains("vmg8623") || combined.contains("vmg8825")
                || combined.contains("dx3200") || combined.contains("dx3300") || combined.contains("dx3301")
                || combined.contains("ex3301") || combined.contains("ex3501") || combined.contains("ex5601")
                || combined.contains("ax7501") || combined.contains("zhttpd")) {
                driverId = "zyxel";
                brandName = "ZyXEL";
            } else if (combined.contains("tp-link") || combined.contains("tplink") || combined.contains("archer")
                || combined.contains("td-w9970") || combined.contains("vc220") || combined.contains("ex20v")
                || combined.contains("su.min.js") || combined.contains("luci")) {
                driverId = "tplink";
                brandName = "TP-Link";
            } else if (combined.contains("huawei") || combined.contains("hg255") || combined.contains("hg658")
                || combined.contains("hg8245") || combined.contains("echolife") || combined.contains("ws_pub")) {
                driverId = "huawei";
                brandName = "Huawei";
            } else if (combined.contains("zte") || combined.contains("zxhn") || combined.contains("getpage.gch")
                || combined.contains("h168a") || combined.contains("h298a") || combined.contains("h3600")) {
                driverId = "zte";
                brandName = "ZTE";
            } else if (combined.contains("asus") || combined.contains("asuswrt") || combined.contains("main_login.asp")) {
                driverId = "asus";
                brandName = "ASUS";
            } else if (combined.contains("tenda")) {
                driverId = "generic";
                brandName = "Tenda";
            } else if (combined.contains("mercusys")) {
                driverId = "generic";
                brandName = "Mercusys";
            } else if (!upnpBrand.isEmpty()) {
                brandName = upnpBrand;
            }

            String ispHint = "Standart";
            if (combined.contains("turktelekom") || combined.contains("türk telekom") || combined.contains("ttnet")) {
                ispHint = "Türk Telekom";
            } else if (combined.contains("superonline")) {
                ispHint = "Turkcell Superonline";
            } else if (combined.contains("vodafone")) {
                ispHint = "Vodafone Net";
            } else if (combined.contains("turknet")) {
                ispHint = "TurkNet";
            }

            String modelDisplay;
            if (!zyxelModel.isEmpty()) {
                modelDisplay = zyxelModel + (!zyxelFw.isEmpty() ? " (" + zyxelFw + ")" : "");
            } else if (!upnpModel.isEmpty()) {
                modelDisplay = upnpModel;
            } else if (!best.title.isEmpty()) {
                modelDisplay = best.title;
            } else {
                modelDisplay = brandName + " Router";
            }

            out.put("ok", true);
            out.put("reachable", best.reachable || !ssdpLocation.isEmpty() || !zyxelModel.isEmpty());
            out.put("gatewayIp", gw);
            out.put("gatewayUrl", activeUrl);
            out.put("driverId", driverId);
            out.put("brandName", brandName);
            out.put("modelName", modelDisplay);
            if (!zyxelFw.isEmpty()) out.put("firmwareVersion", zyxelFw);
            if (!zyxelLang.isEmpty()) out.put("routerLanguage", zyxelLang);
            out.put("ispHint", ispHint);
            out.put("httpStatus", best.statusCode);
            out.put("serverHeader", best.serverHeader);
            out.put("pageTitle", best.title);
            out.put("directApiSupport", supportsDirectApiLevel(driverId));
            out.put("defaultCredsHints", buildDefaultCredHints(driverId, ispHint));
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static String supportsDirectApiLevel(String driverId) {
        if ("keenetic".equals(driverId) || "asus".equals(driverId)) return "Tam API Otomasyonu";
        if ("zyxel".equals(driverId)) return "Tam API (ZyXEL OPAL Şifreli) + WebView";
        if ("tplink".equals(driverId)
            || "huawei".equals(driverId) || "zte".equals(driverId)) return "Hibrit API + Akıllı Arayüz";
        return "Akıllı WebView Asistanı";
    }

    private static JSONArray buildDefaultCredHints(String driverId, String ispHint) {
        JSONArray arr = new JSONArray();
        try {
            if ("Türk Telekom".equals(ispHint) || "zyxel".equals(driverId) || "zte".equals(driverId) || "tplink".equals(driverId)) {
                arr.put("Türk Telekom: admin / turktelekom (veya ttnet)");
            }
            if ("Turkcell Superonline".equals(ispHint) || "huawei".equals(driverId)) {
                arr.put("Superonline: admin / superonline (veya modem altı şifre)");
            }
            if ("Vodafone Net".equals(ispHint)) {
                arr.put("Vodafone: vodafone / vodafone (veya admin / admin)");
            }
            if ("TurkNet".equals(ispHint)) {
                arr.put("TurkNet: admin / turknet (veya modem etiket şifresi)");
            }
            if ("zyxel".equals(driverId)) arr.put("ZyXEL Varsayılan: admin / 1234");
            if ("keenetic".equals(driverId)) arr.put("Keenetic: İlk kurulumda belirlediğiniz yönetici şifresi");
            if ("tplink".equals(driverId) || "asus".equals(driverId)) arr.put("Klasik Varsayılan: admin / admin");
            if (arr.length() == 0) {
                arr.put("Genellikle modemin altındaki etikette 'Arayüz Şifresi' olarak yazar.");
            }
        } catch (Throwable ignored) { }
        return arr;
    }

    private static String querySsdpLocation(String gatewayIp) {
        DatagramSocket sock = null;
        try {
            sock = new DatagramSocket();
            sock.setSoTimeout(900);
            String msg = "M-SEARCH * HTTP/1.1\r\n"
                + "HOST: 239.255.255.250:1900\r\n"
                + "MAN: \"ssdp:discover\"\r\n"
                + "MX: 1\r\n"
                + "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n";
            byte[] data = msg.getBytes(StandardCharsets.US_ASCII);
            sock.send(new DatagramPacket(data, data.length, InetAddress.getByName("239.255.255.250"), 1900));

            byte[] buf = new byte[2048];
            long deadline = System.currentTimeMillis() + 950;
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket dp = new DatagramPacket(buf, buf.length);
                sock.receive(dp);
                String resp = new String(dp.getData(), 0, dp.getLength(), StandardCharsets.UTF_8);
                String loc = extractHeaderValue(resp, "LOCATION");
                if (!loc.isEmpty() && loc.contains(gatewayIp)) {
                    return loc;
                }
                if (!loc.isEmpty() && isPrivateHostUrl(loc)) {
                    return loc;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (sock != null) sock.close();
        }
        return "";
    }

    private static boolean isPrivateHostUrl(String urlStr) {
        try {
            return isPrivateLanHost(new URL(urlStr).getHost());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String extractHeaderValue(String raw, String name) {
        for (String line : raw.split("\\r?\\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase(name)) {
                return line.substring(idx + 1).trim();
            }
        }
        return "";
    }

    private static String extractXmlTag(String xml, String tag) {
        Pattern p = Pattern.compile("<" + tag + "\\b[^>]*>([^<]+)</" + tag + ">", Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String fetchLocalUrlText(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            if (!isPrivateLanHost(u.getHost())) return "";
            conn = openLocalConnection(u, timeoutMs);
            if (conn.getResponseCode() >= 200 && conn.getResponseCode() < 400) {
                return readTextLimited(conn, 24000);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private static final class ProbeResult {
        boolean reachable;
        int statusCode;
        String serverHeader = "";
        String locationHeader = "";
        String finalUrl = "";
        String title = "";
        String body = "";
    }

    private static ProbeResult probeHttpPage(String urlStr) {
        ProbeResult res = new ProbeResult();
        HttpURLConnection conn = null;
        try {
            URL u = new URL(urlStr);
            conn = openLocalConnection(u, 2200);
            conn.setInstanceFollowRedirects(true);
            res.statusCode = conn.getResponseCode();
            res.reachable = res.statusCode > 0;
            res.finalUrl = conn.getURL().toString();
            String srv = conn.getHeaderField("Server");
            String loc = conn.getHeaderField("Location");
            String www = conn.getHeaderField("WWW-Authenticate");
            res.serverHeader = ((srv != null ? srv : "") + " " + (www != null ? www : "")).trim();
            res.locationHeader = loc != null ? loc : "";
            res.body = readTextLimited(conn, 24000);
            Matcher tm = Pattern.compile("<title[^>]*>([^<]+)</title>", Pattern.CASE_INSENSITIVE).matcher(res.body);
            if (tm.find()) {
                res.title = tm.group(1).replaceAll("\\s+", " ").trim();
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return res;
    }

    public static HttpURLConnection openLocalConnection(URL url, int timeoutMs) throws Exception {
        if (!isPrivateLanHost(url.getHost())) {
            throw new SecurityException("Yalnızca yerel modem IP adreslerine özel bağlantı açılabilir.");
        }
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        if (conn instanceof HttpsURLConnection) {
            HttpsURLConnection https = (HttpsURLConnection) conn;
            https.setSSLSocketFactory(createLocalSelfSignedSslFactory());
            https.setHostnameVerifier(localLanHostnameVerifier(url.getHost()));
        }
        conn.setConnectTimeout(timeoutMs);
        conn.setReadTimeout(timeoutMs);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) ModemTurbo/1.0");
        return conn;
    }

    private static HostnameVerifier localLanHostnameVerifier(String expectedHost) {
        return (hostname, session) -> hostname != null && hostname.equalsIgnoreCase(expectedHost) && isPrivateLanHost(hostname);
    }

    private static SSLSocketFactory createLocalSelfSignedSslFactory() throws Exception {
        TrustManager[] tm = new TrustManager[] {
            new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] c, String a) { }
                @Override public void checkServerTrusted(X509Certificate[] c, String a) { }
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }
        };
        SSLContext sc = SSLContext.getInstance("TLS");
        sc.init(null, tm, new SecureRandom());
        return sc.getSocketFactory();
    }

    private static String readTextLimited(HttpURLConnection conn, int maxChars) {
        try {
            java.io.InputStream is = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (is == null) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                char[] buf = new char[2048];
                int n;
                while ((n = br.read(buf)) > 0 && sb.length() < maxChars) {
                    sb.append(buf, 0, Math.min(n, maxChars - sb.length()));
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }
}
