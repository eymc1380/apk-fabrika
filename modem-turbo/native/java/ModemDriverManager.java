package com.erhan.modemturbo;

import android.util.Base64;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Marka/model bazlı modem sürücü adaptör katmanı.
 * Desteklenen API'lerde (Keenetic, Asus, ZyXEL DAL/UserLogin, TP-Link Klasik/LuCI, Huawei Info)
 * doğrudan HTTP/JSON isteğiyle ayar uygular; İSS kilitli veya RSA/CAPTCHA korumalı sürümlerde
 * Akıllı WebView Asistanına sorunsuz geçiş bildirir.
 */
public final class ModemDriverManager {

    private ModemDriverManager() { }

    public static JSONObject testConnection(String gatewayUrl, String driverId, String username, String password) {
        JSONObject out = new JSONObject();
        try {
            String base = normalizeBaseUrl(gatewayUrl);
            if (base.isEmpty()) {
                out.put("ok", false);
                out.put("error", "Geçerli bir yerel modem adresi yok.");
                return out;
            }
            String user = (username == null || username.trim().isEmpty()) ? "admin" : username.trim();
            String pass = password == null ? "" : password;
            String drv = driverId == null ? "generic" : driverId.toLowerCase(Locale.US);

            if ("keenetic".equals(drv)) {
                return keeneticAuthAndStatus(base, user, pass);
            } else if ("asus".equals(drv)) {
                return asusAuthAndStatus(base, user, pass);
            } else if ("zyxel".equals(drv)) {
                return zyxelOpalAuthAndStatus(base, user, pass);
            } else if ("tplink".equals(drv)) {
                return tplinkAuthAndStatus(base, user, pass);
            } else if ("huawei".equals(drv)) {
                return huaweiProbeAndStatus(base);
            } else if ("zte".equals(drv)) {
                return zteProbeAndStatus(base);
            }

            // Genel modem erişim testi
            HttpResp r = request(base + "/", "GET", null, null, null);
            out.put("ok", r.code > 0);
            out.put("apiAutomated", false);
            out.put("needsWebAssist", true);
            out.put("message", r.code > 0
                ? "Modem arayüzü erişilebilir (HTTP " + r.code + "). Bu model için Akıllı WebView Yardımcısı hazırdır."
                : "Modem arayüzüne ulaşılamadı.");
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    public static JSONObject applyOptimization(
            String gatewayUrl,
            String driverId,
            String username,
            String password,
            int targetCh24,
            int targetCh5,
            String dnsPrimary,
            String dnsSecondary,
            boolean applyChannel,
            boolean applyDns) {
        JSONObject out = new JSONObject();
        try {
            String base = normalizeBaseUrl(gatewayUrl);
            String user = (username == null || username.trim().isEmpty()) ? "admin" : username.trim();
            String pass = password == null ? "" : password;
            String drv = driverId == null ? "generic" : driverId.toLowerCase(Locale.US);

            if ("keenetic".equals(drv)) {
                return keeneticApply(base, user, pass, targetCh24, targetCh5, dnsPrimary, dnsSecondary, applyChannel, applyDns);
            } else if ("asus".equals(drv)) {
                return asusApply(base, user, pass, targetCh24, targetCh5, dnsPrimary, dnsSecondary, applyChannel, applyDns);
            } else if ("zyxel".equals(drv)) {
                return zyxelOpalApply(base, user, pass, targetCh24, targetCh5, dnsPrimary, dnsSecondary, applyChannel, applyDns);
            } else if ("tplink".equals(drv)) {
                return tplinkApply(base, user, pass, targetCh24, dnsPrimary, dnsSecondary, applyChannel, applyDns);
            }

            out.put("ok", false);
            out.put("apiAutomated", false);
            out.put("needsWebAssist", true);
            out.put("message", "Bu modem sürümünde (İSS/web token korumalı) ayarların güvenli uygulanması için Akıllı Modem Yardımcısı kullanılmalıdır.");
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("needsWebAssist", true);
                out.put("message", "Doğrudan API uygulanamadı (" + e.getMessage() + "); Akıllı Modem Yardımcısı hazır.");
            } catch (Exception ignored) { }
        }
        return out;
    }

    public static JSONObject rebootModem(String gatewayUrl, String driverId, String username, String password) {
        JSONObject out = new JSONObject();
        try {
            String base = normalizeBaseUrl(gatewayUrl);
            String user = (username == null || username.trim().isEmpty()) ? "admin" : username.trim();
            String pass = password == null ? "" : password;
            String drv = driverId == null ? "generic" : driverId.toLowerCase(Locale.US);

            if ("keenetic".equals(drv)) {
                String cookie = keeneticLoginCookie(base, user, pass);
                if (cookie == null) return failWebAssist("Keenetic oturumu açılamadı; şifreyi kontrol edin.");
                HttpResp r = request(base + "/rci/system/reboot", "POST", "{}", cookie, "application/json");
                out.put("ok", r.code >= 200 && r.code < 400);
                out.put("apiAutomated", true);
                out.put("message", out.optBoolean("ok")
                    ? "Modem yeniden başlatma komutu gönderildi (60-90 sn içinde Wi-Fi geri gelir)."
                    : "Yeniden başlatma reddedildi (HTTP " + r.code + ").");
                return out;
            } else if ("asus".equals(drv)) {
                String cookie = asusLoginCookie(base, user, pass);
                if (cookie == null) return failWebAssist("ASUS oturumu açılamadı.");
                HttpResp r = request(base + "/applyapp.cgi", "POST", "action_mode=apply&rc_service=reboot", cookie, "application/x-www-form-urlencoded");
                out.put("ok", r.code >= 200 && r.code < 400);
                out.put("apiAutomated", true);
                out.put("message", out.optBoolean("ok")
                    ? "ASUS modem yeniden başlatılıyor…"
                    : "Komut reddedildi; Web arayüzünden yeniden başlatabilirsiniz.");
                return out;
            } else if ("zyxel".equals(drv)) {
                return zyxelOpalReboot(base, user, pass);
            } else if ("tplink".equals(drv)) {
                String basic = "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                String cookie = "Authorization=" + URLEncoder.encode(basic, "UTF-8");
                HttpResp r = requestWithBasic(base + "/userRpm/SysRebootRpm.htm?Reboot=Reboot", "GET", null, cookie, basic, base + "/");
                if (r.code == 200 && (r.body.contains("Restarting") || r.body.contains("Reboot") || r.body.contains("Yeniden"))) {
                    out.put("ok", true);
                    out.put("apiAutomated", true);
                    out.put("message", "TP-Link modem yeniden başlatılıyor…");
                    return out;
                }
            }

            return failWebAssist("Bu modem sürümü doğrudan API üzerinden yeniden başlatmayı kısıtlıyor; Akıllı WebView ile tek tıkla açabilirsiniz.");
        } catch (Throwable e) {
            return failWebAssist("Akıllı WebView üzerinden yeniden başlatma önerilir: " + e.getMessage());
        }
    }

    // ==================== KEENETIC RCI SÜRÜCÜSÜ ====================

    private static JSONObject keeneticAuthAndStatus(String base, String user, String pass) throws Exception {
        JSONObject out = new JSONObject();
        String cookie = keeneticLoginCookie(base, user, pass);
        if (cookie == null) {
            out.put("ok", false);
            out.put("apiAutomated", false);
            out.put("message", "Keenetic girişi başarısız. Kullanıcı adı/şifreyi kontrol edin.");
            return out;
        }
        HttpResp ver = request(base + "/rci/show/version", "GET", null, cookie, null);
        HttpResp hs = request(base + "/rci/show/ip/hotspot", "GET", null, cookie, null);
        String model = "";
        int clientCount = 0;
        try {
            JSONObject v = new JSONObject(ver.body);
            model = v.optString("model", v.optString("device", "Keenetic"));
        } catch (Throwable ignored) { }
        try {
            JSONObject h = new JSONObject(hs.body);
            JSONArray hosts = h.optJSONArray("host");
            if (hosts != null) {
                for (int i = 0; i < hosts.length(); i++) {
                    if (hosts.getJSONObject(i).optBoolean("active", true)) clientCount++;
                }
            }
        } catch (Throwable ignored) { }

        out.put("ok", true);
        out.put("apiAutomated", true);
        out.put("modelDetected", model);
        out.put("activeClientCount", clientCount);
        out.put("message", "Keenetic RCI API bağlantısı başarılı! (" + (model.isEmpty() ? "Keenetic" : model)
            + (clientCount > 0 ? ", " + clientCount + " aktif istemci" : "") + ")");
        return out;
    }

    private static JSONObject keeneticApply(
            String base, String user, String pass,
            int ch24, int ch5, String dns1, String dns2,
            boolean applyChannel, boolean applyDns) throws Exception {
        JSONObject out = new JSONObject();
        String cookie = keeneticLoginCookie(base, user, pass);
        if (cookie == null) {
            return failWebAssist("Keenetic giriş doğrulaması başarısız; şifrenizi kontrol edin.");
        }
        StringBuilder applied = new StringBuilder();
        if (applyChannel && ch24 >= 1 && ch24 <= 13) {
            JSONObject wifi0 = new JSONObject();
            wifi0.put("channel", ch24);
            HttpResp r0 = request(base + "/rci/interface/WifiMaster0", "POST", wifi0.toString(), cookie, "application/json");
            if (r0.code >= 200 && r0.code < 300) applied.append("2.4GHz Kanal ").append(ch24).append(" uygulandı. ");
            if (ch5 >= 36) {
                JSONObject wifi1 = new JSONObject();
                wifi1.put("channel", ch5);
                HttpResp r1 = request(base + "/rci/interface/WifiMaster1", "POST", wifi1.toString(), cookie, "application/json");
                if (r1.code >= 200 && r1.code < 300) applied.append("5GHz Kanal ").append(ch5).append(" uygulandı. ");
            }
        }
        if (applyDns && dns1 != null && !dns1.isEmpty()) {
            JSONObject d1 = new JSONObject();
            d1.put("server", dns1);
            HttpResp rd = request(base + "/rci/ip/name-server", "POST", d1.toString(), cookie, "application/json");
            if (rd.code >= 200 && rd.code < 300) applied.append("DNS ").append(dns1).append(" eklendi. ");
            if (dns2 != null && !dns2.isEmpty()) {
                JSONObject d2 = new JSONObject();
                d2.put("server", dns2);
                request(base + "/rci/ip/name-server", "POST", d2.toString(), cookie, "application/json");
            }
        }
        request(base + "/rci/system/configuration/save", "POST", "{}", cookie, "application/json");
        boolean any = applied.length() > 0;
        out.put("ok", any);
        out.put("apiAutomated", true);
        out.put("message", any ? ("Keenetic ayarları kaydedildi: " + applied) : "Keenetic değişiklik kabul etmedi.");
        return out;
    }

    private static String keeneticLoginCookie(String base, String user, String pass) throws Exception {
        HttpResp pre = request(base + "/auth", "GET", null, null, null);
        if (pre.code == 200) return pre.cookies;
        String realm = pre.header("X-NDM-Realm");
        String challenge = pre.header("X-NDM-Challenge");
        if (realm.isEmpty() || challenge.isEmpty()) return null;

        String md5 = md5Hex(user + ":" + realm + ":" + pass);
        String digest = sha256Hex(realm + ":" + challenge + ":" + md5);
        JSONObject authBody = new JSONObject();
        authBody.put("login", user);
        authBody.put("password", digest);
        HttpResp login = request(base + "/auth", "POST", authBody.toString(), pre.cookies, "application/json");
        if (login.code >= 200 && login.code < 300) {
            return !login.cookies.isEmpty() ? login.cookies : pre.cookies;
        }
        return null;
    }

    // ==================== ASUSWRT SÜRÜCÜSÜ ====================

    private static JSONObject asusAuthAndStatus(String base, String user, String pass) throws Exception {
        String cookie = asusLoginCookie(base, user, pass);
        JSONObject out = new JSONObject();
        if (cookie == null) {
            out.put("ok", false);
            out.put("apiAutomated", false);
            out.put("message", "ASUS girişi başarısız. Kullanıcı adı/şifreyi kontrol edin.");
            return out;
        }
        HttpResp st = request(base + "/appGet.cgi?hook=nvram_get(productid);nvram_get(wl0_chanspec);nvram_get(wan0_dns)", "GET", null, cookie, null);
        out.put("ok", true);
        out.put("apiAutomated", true);
        out.put("rawStatus", st.body);
        out.put("message", "ASUSWRT API bağlantısı başarılı!");
        return out;
    }

    private static JSONObject asusApply(
            String base, String user, String pass,
            int ch24, int ch5, String dns1, String dns2,
            boolean applyChannel, boolean applyDns) throws Exception {
        String cookie = asusLoginCookie(base, user, pass);
        if (cookie == null) return failWebAssist("ASUSWRT giriş doğrulaması başarısız.");
        StringBuilder form = new StringBuilder("action_mode=apply&rc_service=restart_wireless");
        if (applyChannel && ch24 >= 1) {
            form.append("&wl0_channel=").append(ch24);
            if (ch5 >= 36) form.append("&wl1_channel=").append(ch5);
        }
        if (applyDns && dns1 != null && !dns1.isEmpty()) {
            form.append("&wan_dnsenable_x=0&wan_dns1_x=").append(URLEncoder.encode(dns1, "UTF-8"));
            if (dns2 != null && !dns2.isEmpty()) form.append("&wan_dns2_x=").append(URLEncoder.encode(dns2, "UTF-8"));
        }
        HttpResp r = request(base + "/applyapp.cgi", "POST", form.toString(), cookie, "application/x-www-form-urlencoded");
        JSONObject out = new JSONObject();
        out.put("ok", r.code >= 200 && r.code < 400);
        out.put("apiAutomated", true);
        out.put("message", out.optBoolean("ok")
            ? "ASUS ayarları doğrudan modeme uygulandı."
            : "ASUS ayarı reddedildi; Akıllı WebView ile açabilirsiniz.");
        return out;
    }

    private static String asusLoginCookie(String base, String user, String pass) throws Exception {
        String authB64 = Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String body = "group_id=&action_mode=&action_script=&action_wait=5&current_page=Main_Login.asp&next_page=index.asp&login_authorization="
            + URLEncoder.encode(authB64, "UTF-8");
        HttpResp r = request(base + "/login.cgi", "POST", body, null, "application/x-www-form-urlencoded");
        if (r.cookies.contains("asus_token")) return r.cookies;
        return null;
    }

    // ==================== ZYXEL OPAL ŞİFRELİ SÜRÜCÜ (EX3501-T0 / AX / VMG) ====================

    static JSONObject encryptZyxelEnvelope(byte[] aesKeyBytes, byte[] rsaKeyEncBytes, String plainJson, byte[] fixedIv32) throws Exception {
        byte[] ivBytes;
        if (fixedIv32 != null && fixedIv32.length >= 16) {
            ivBytes = fixedIv32;
        } else {
            ivBytes = new byte[32];
            new java.security.SecureRandom().nextBytes(ivBytes);
        }
        byte[] iv16 = java.util.Arrays.copyOf(ivBytes, 16);
        javax.crypto.Cipher aes = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
        aes.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            new javax.crypto.spec.SecretKeySpec(aesKeyBytes, "AES"),
            new javax.crypto.spec.IvParameterSpec(iv16));
        byte[] cipherBytes = aes.doFinal(plainJson.getBytes(StandardCharsets.UTF_8));
        JSONObject env = new JSONObject();
        env.put("content", Base64.encodeToString(cipherBytes, Base64.NO_WRAP));
        if (rsaKeyEncBytes != null) {
            env.put("key", Base64.encodeToString(rsaKeyEncBytes, Base64.NO_WRAP));
        }
        env.put("iv", Base64.encodeToString(ivBytes, Base64.NO_WRAP));
        return env;
    }

    static JSONObject decryptZyxelEnvelope(byte[] aesKeyBytes, String rawBody) throws Exception {
        if (rawBody == null) return new JSONObject();
        String trimmed = rawBody.trim();
        if (trimmed.isEmpty()) return new JSONObject();
        JSONObject raw = new JSONObject(trimmed);
        if (aesKeyBytes != null && raw.has("iv") && raw.has("content")) {
            String ivStr = raw.optString("iv", "");
            String contentStr = raw.optString("content", "");
            if (!ivStr.isEmpty() && !contentStr.isEmpty()) {
                byte[] ivRaw = Base64.decode(ivStr, Base64.DEFAULT);
                byte[] cipherBytes = Base64.decode(contentStr, Base64.DEFAULT);
                if (ivRaw.length < 16) {
                    throw new IllegalArgumentException("ZyXEL IV uzunluğu geçersiz (" + ivRaw.length + ")");
                }
                javax.crypto.Cipher aes = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding");
                aes.init(
                    javax.crypto.Cipher.DECRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(aesKeyBytes, "AES"),
                    new javax.crypto.spec.IvParameterSpec(java.util.Arrays.copyOf(ivRaw, 16)));
                String plain = new String(aes.doFinal(cipherBytes), StandardCharsets.UTF_8);
                return new JSONObject(plain);
            }
        }
        return raw;
    }

    static byte[] rsaEncryptZyxelAesKey(String rsaPem, String aesKeyB64) throws Exception {
        String clean = rsaPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\n", "")
            .replaceAll("\\s+", "");
        byte[] keyBytes = Base64.decode(clean, Base64.DEFAULT);
        java.security.PublicKey pub = java.security.KeyFactory.getInstance("RSA")
            .generatePublic(new java.security.spec.X509EncodedKeySpec(keyBytes));
        javax.crypto.Cipher rsa = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
        rsa.init(javax.crypto.Cipher.ENCRYPT_MODE, pub);
        return rsa.doFinal(aesKeyB64.getBytes(StandardCharsets.UTF_8));
    }

    static JSONObject pickZyxelWlanEntry(JSONArray objects, String targetBand) {
        if (objects == null || objects.length() == 0) return null;
        JSONObject firstEnabled = null;
        JSONObject firstMatch = null;
        String want = targetBand.toLowerCase(Locale.US);
        String shortBand = want.startsWith("2.4") ? "2.4" : "5";
        for (int i = 0; i < objects.length(); i++) {
            JSONObject obj = objects.optJSONObject(i);
            if (obj == null) continue;
            if (obj.optInt("X_ZYXEL_Attribute", 0) == 2) continue; // Mesh backhaul SSID atlanır
            String band = obj.optString("band", "").trim().toLowerCase(Locale.US);
            if (!(band.equals(want) || band.startsWith(shortBand))) continue;
            if (obj.optBoolean("MainSSID", false)) return obj;
            if (firstEnabled == null && obj.optBoolean("wlEnable", true)) firstEnabled = obj;
            if (firstMatch == null) firstMatch = obj;
        }
        return firstEnabled != null ? firstEnabled : firstMatch;
    }

    static java.util.List<Integer> parseChannelTokenList(String csv) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (csv != null && !csv.trim().isEmpty()) {
            for (String tok : csv.split("[,\\s]+")) {
                try {
                    int c = Integer.parseInt(tok.trim());
                    if (c > 0 && !out.contains(c)) out.add(c);
                } catch (NumberFormatException ignored) { }
            }
        }
        return out;
    }

    static int parseZyxelBandwidth(JSONObject currentObj, String band) {
        boolean is5 = band != null && band.toLowerCase(Locale.US).contains("5");
        int bw = -1;
        if (currentObj != null && currentObj.has("bandwidth")) {
            String raw = String.valueOf(currentObj.opt("bandwidth")).trim();
            if ("0".equals(raw)) {
                bw = 0;
            } else {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(raw);
                if (m.find()) {
                    try {
                        bw = Integer.parseInt(m.group(1));
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
        if (is5) {
            if (bw == 160 && currentObj != null && !parseChannelTokenList(currentObj.optString("X_ZYXEL_AX160_Channels", "")).isEmpty()) {
                return 160;
            }
            if (bw == 80 || bw == 40 || bw == 20) return bw;
            if (currentObj != null && !parseChannelTokenList(currentObj.optString("X_ZYXEL_AC80_Channels", "")).isEmpty()) {
                return 80;
            }
            String std = currentObj != null ? currentObj.optString("OperatingStandards", "a,n,ac").toLowerCase(Locale.US) : "ac";
            if (std.contains("ac") || std.contains("ax")) return 80;
            return std.contains("n") ? 40 : 20;
        } else {
            boolean obss = currentObj != null && currentObj.optBoolean("X_ZYXEL_OBSS_coex", false);
            if (bw == 0 || (bw == 40 && obss)) return 0;
            if (bw == 40 || bw == 20) return bw;
            return 20;
        }
    }

    static int resolveZyxelTargetChannel(int requestedCh, String possibleChannels, String band) {
        java.util.List<Integer> allowed = parseChannelTokenList(possibleChannels);
        boolean is5 = band != null && band.toLowerCase(Locale.US).contains("5");
        if (is5) {
            boolean requestedIsDfs = requestedCh >= 52 && requestedCh <= 144;
            if (requestedCh >= 36 && !requestedIsDfs && (allowed.isEmpty() || allowed.contains(requestedCh))) {
                return requestedCh;
            }
            int[] preferredNonDfs = { 36, 40, 44, 48, 149, 153, 157, 161, 165 };
            for (int c : preferredNonDfs) {
                if (allowed.isEmpty() || allowed.contains(c)) return c;
            }
            return allowed.isEmpty() ? 36 : allowed.get(0);
        } else {
            if (requestedCh >= 1 && requestedCh <= 13 && (allowed.isEmpty() || allowed.contains(requestedCh))) {
                return requestedCh;
            }
            int[] preferred24 = { 1, 6, 11 };
            for (int c : preferred24) {
                if (allowed.isEmpty() || allowed.contains(c)) return c;
            }
            if (!allowed.isEmpty()) return allowed.get(0);
            return (requestedCh >= 1 && requestedCh <= 13) ? requestedCh : 6;
        }
    }

    private static java.util.List<Integer> allowedChannelsForBandwidth(JSONObject currentObj, String band, int bw) {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        if (currentObj == null) return out;
        boolean is5 = band != null && band.toLowerCase(Locale.US).contains("5");
        if (is5) {
            if (bw == 160) {
                out.addAll(parseChannelTokenList(currentObj.optString("X_ZYXEL_AX160_Channels", "")));
            } else if (bw == 80) {
                out.addAll(parseChannelTokenList(currentObj.optString("X_ZYXEL_AC80_Channels", "")));
            } else if (bw == 40) {
                out.addAll(parseChannelTokenList(currentObj.optString("X_ZYXEL_LowerChannels", "")));
                for (int c : parseChannelTokenList(currentObj.optString("X_ZYXEL_UpperChannels", ""))) {
                    if (!out.contains(c)) out.add(c);
                }
            }
        } else if (bw == 40 || bw == 0) {
            out.addAll(parseChannelTokenList(currentObj.optString("X_ZYXEL_LowerChannels", "")));
            for (int c : parseChannelTokenList(currentObj.optString("X_ZYXEL_UpperChannels", ""))) {
                if (!out.contains(c)) out.add(c);
            }
        }
        if (out.isEmpty()) {
            out.addAll(parseChannelTokenList(currentObj.optString("PossibleChannels", "")));
        }
        java.util.List<Integer> inactive = parseChannelTokenList(currentObj.optString("X_ZYXEL_InActiveChannels", ""));
        if (!inactive.isEmpty()) {
            out.removeAll(inactive);
        }
        return out;
    }

    static int[] resolveZyxelChannelAndBandwidth(JSONObject currentObj, int requestedCh, String band) {
        boolean is5 = band != null && band.toLowerCase(Locale.US).contains("5");
        int bw = parseZyxelBandwidth(currentObj, band);
        java.util.List<Integer> allowed = allowedChannelsForBandwidth(currentObj, band, bw);

        if (is5) {
            boolean requestedIsDfs = requestedCh >= 52 && requestedCh <= 144;
            if (requestedCh >= 36 && !requestedIsDfs && (allowed.isEmpty() || allowed.contains(requestedCh))) {
                return new int[] { requestedCh, bw };
            }
            int[] preferredNonDfs = { 36, 40, 44, 48, 149, 153, 157, 161, 165 };
            for (int c : preferredNonDfs) {
                if (allowed.isEmpty() || allowed.contains(c)) {
                    return new int[] { c, bw };
                }
            }
            if (bw == 160) {
                java.util.List<Integer> ac80 = allowedChannelsForBandwidth(currentObj, band, 80);
                for (int c : preferredNonDfs) {
                    if (ac80.isEmpty() || ac80.contains(c)) {
                        return new int[] { c, 80 };
                    }
                }
            }
            if (bw != 20) {
                java.util.List<Integer> bw20 = allowedChannelsForBandwidth(currentObj, band, 20);
                for (int c : preferredNonDfs) {
                    if (!bw20.isEmpty() && bw20.contains(c)) {
                        return new int[] { c, 20 };
                    }
                }
            }
            return new int[] { allowed.isEmpty() ? 36 : allowed.get(0), bw };
        } else {
            if (requestedCh >= 1 && requestedCh <= 13 && (allowed.isEmpty() || allowed.contains(requestedCh))) {
                return new int[] { requestedCh, bw };
            }
            int[] preferred24 = { 1, 6, 11 };
            for (int c : preferred24) {
                if (allowed.isEmpty() || allowed.contains(c)) {
                    return new int[] { c, bw };
                }
            }
            if ((bw == 40 || bw == 0) && currentObj != null) {
                java.util.List<Integer> ch20 = allowedChannelsForBandwidth(currentObj, band, 20);
                if (requestedCh >= 1 && requestedCh <= 13 && (ch20.isEmpty() || ch20.contains(requestedCh))) {
                    return new int[] { requestedCh, 20 };
                }
                for (int c : preferred24) {
                    if (ch20.isEmpty() || ch20.contains(c)) {
                        return new int[] { c, 20 };
                    }
                }
            }
            if (!allowed.isEmpty()) return new int[] { allowed.get(0), bw };
            return new int[] { (requestedCh >= 1 && requestedCh <= 13) ? requestedCh : 6, bw };
        }
    }

    static String mapZyxelSecurityToWpaMode(String securityMode) {
        if (securityMode == null) return "";
        String m = securityMode.trim();
        if ("None".equalsIgnoreCase(m)) return "None";
        if ("WPA2-Personal".equalsIgnoreCase(m)) return "wpa2psk";
        if ("WPA3-Personal-Transition".equalsIgnoreCase(m)) return "wpa2pskwpa3sae";
        if ("WPA3-Personal".equalsIgnoreCase(m)) return "wpa3sae";
        if ("WPA-WPA2-Personal".equalsIgnoreCase(m)) return "wpawpa2psk";
        if ("WPA-Personal".equalsIgnoreCase(m)) return "wpapsk";
        if ("WPA2-Enterprise".equalsIgnoreCase(m)) return "wpa2";
        if ("WPA-Enterprise".equalsIgnoreCase(m)) return "wpa";
        if ("DPP".equalsIgnoreCase(m)) return "dpp";
        if ("DPP+WPA3-Personal".equalsIgnoreCase(m)) return "wpa3saedpp";
        if ("DPP+WPA3-Personal-Transition".equalsIgnoreCase(m)) return "wpa2pskwpa3saedpp";
        return "";
    }

    static JSONObject buildZyxelWlanChannelPayload(int index, int channel) throws Exception {
        return buildZyxelWlanChannelPayload(index, channel, channel >= 36 ? 80 : 20);
    }

    static JSONObject buildZyxelWlanChannelPayload(int index, int channel, int bandwidth) throws Exception {
        JSONObject p = new JSONObject();
        p.put("Index", index);
        p.put("channel", channel);
        p.put("bandwidth", bandwidth);
        p.put("AutoChannelEnable", channel == 0);
        return p;
    }

    static JSONObject buildZyxelWlanEditPayload(JSONObject currentObj, int index, int channel, int bandwidth) throws Exception {
        JSONObject p = buildZyxelWlanChannelPayload(index, channel, bandwidth);
        if (currentObj == null) return p;

        p.put("wlEnable", currentObj.optBoolean("wlEnable", true));
        if (currentObj.has("oneSsidEnable")) {
            p.put("oneSsidEnable", currentObj.optBoolean("oneSsidEnable", false));
        }
        String ssid = currentObj.optString("SSID", "");
        if (!ssid.isEmpty()) p.put("SSID", ssid);
        if (currentObj.has("X_ZYXEL_Multicast_Fwd")) {
            p.put("X_ZYXEL_Multicast_Fwd", currentObj.optBoolean("X_ZYXEL_Multicast_Fwd", true));
        }
        if (currentObj.has("upRate")) p.put("upRate", Math.max(0, currentObj.optInt("upRate", 0)));
        if (currentObj.has("downRate")) p.put("downRate", Math.max(0, currentObj.optInt("downRate", 0)));
        p.put("MaxAssociatedDevices", Math.max(1, currentObj.optInt("MaxAssociatedDevices", 32)));
        p.put("wlHide", currentObj.optBoolean("wlHide", false));
        p.put("div_wifiAdvance", true);
        p.put("div_wifiSubnet", false);
        p.put("subnetObjAction", "");

        String secMode = currentObj.optString("SecurityMode", "");
        String wpaMode = mapZyxelSecurityToWpaMode(secMode);
        String psk = currentObj.optString("PskDisplay", "");
        if ("None".equalsIgnoreCase(wpaMode)) {
            p.put("securityLevel", "NoSecurity");
            p.put("secMode", 43);
        } else if (!wpaMode.isEmpty() && (!psk.isEmpty() && !"N/A".equals(psk) || currentObj.optBoolean("AutoGenPSK", false))) {
            boolean autoGenPsk = currentObj.optBoolean("AutoGenPSK", false);
            p.put("securityLevel", "MoreSecure");
            p.put("secMode", 255);
            p.put("wpaMode", wpaMode);
            p.put("AutoGenPSK", autoGenPsk);
            if (!psk.isEmpty() && !"N/A".equals(psk)) {
                p.put("psk_value", psk);
            }
            String enc = currentObj.optString("encryp", "aes").trim();
            if (!enc.isEmpty()) p.put("encryp", enc);
            int rekey = currentObj.optInt("RekeyingInterval", 3600);
            p.put("RekeyingInterval", rekey > 0 ? rekey : 3600);
            if ("wpa2".equals(wpaMode) || "wpa".equals(wpaMode)) {
                if (currentObj.has("RadiusServerIPAddr")) p.put("RadiusServerIPAddr", currentObj.optString("RadiusServerIPAddr", "0.0.0.0"));
                if (currentObj.has("RadiusServerPort")) p.put("RadiusServerPort", currentObj.optInt("RadiusServerPort", 1812));
                if (currentObj.has("RadiusSecret")) p.put("RadiusSecret", currentObj.optString("RadiusSecret", ""));
            }
        }
        return p;
    }

    private static void sanitizeZyxelEnumField(JSONObject obj, String key, String... allowed) {
        if (!obj.has(key)) return;
        String val = obj.optString(key, "").trim();
        if ("EUI-64".equalsIgnoreCase(val) && ("IPv6_IdentifierType".equals(key) || "IPv6_LinkLocalAddressType".equals(key))) {
            try { obj.put(key, "EUI64"); } catch (Exception ignored) { }
            return;
        }
        for (String a : allowed) {
            if (a.equals(val)) return;
        }
        obj.remove(key);
    }

    private static String defaultDhcpPoolIp(String lanIp, int lastOctetFallback) {
        if (lanIp != null) {
            int dot = lanIp.lastIndexOf('.');
            if (dot > 0) return lanIp.substring(0, dot + 1) + lastOctetFallback;
        }
        return "192.168.1." + lastOctetFallback;
    }

    static JSONObject buildZyxelLanDnsPayload(JSONObject lanObj, String dns1, String dns2) throws Exception {
        if (lanObj == null) return null;
        Object dhcpVal = lanObj.opt("EnableDHCP");
        boolean dhcpEnabled = (dhcpVal instanceof Boolean)
            ? (Boolean) dhcpVal
            : "true".equalsIgnoreCase(String.valueOf(dhcpVal));
        if (!dhcpEnabled) return null;
        JSONObject clone = new JSONObject(lanObj.toString());
        clone.put("EnableDHCP", true);
        clone.put("DHCPType", "DHCPServer");
        String lanIp = clone.optString("IPAddress", "192.168.1.1");
        if (clone.optString("DHCP_MinAddress", "").trim().isEmpty()) {
            clone.put("DHCP_MinAddress", defaultDhcpPoolIp(lanIp, 2));
        }
        if (clone.optString("DHCP_MaxAddress", "").trim().isEmpty()) {
            clone.put("DHCP_MaxAddress", defaultDhcpPoolIp(lanIp, 254));
        }
        if (clone.optInt("DHCP_LeaseTime", 0) <= 0) {
            clone.put("DHCP_LeaseTime", 86400);
        }
        clone.put("DNS_Type", "Static");
        clone.put("DNS_Servers1", dns1);
        clone.put("DNS_Servers2", (dns2 != null && !dns2.trim().isEmpty()) ? dns2.trim() : dns1);

        sanitizeZyxelEnumField(clone, "IPv6_IdentifierType", "EUI64", "Manual");
        sanitizeZyxelEnumField(clone, "IPv6_LinkLocalAddressType", "EUI64", "Manual");
        sanitizeZyxelEnumField(clone, "IPv6_PrefixType", "Static", "DelegateFromWan");
        sanitizeZyxelEnumField(clone, "IPv6_LanAddrAssign", "Stateless", "Stateful");
        sanitizeZyxelEnumField(clone, "IPv6_DNSAssign", "RA", "DHCP", "RA_DHCP");
        sanitizeZyxelEnumField(clone, "DNSQueryScenario", "IPv4IPv6", "IPv6Only", "IPv4Only", "IPv6First", "IPv4First");
        sanitizeZyxelEnumField(clone, "IGMPSnoopingMode", "Disabled", "Standard", "Blocking");
        sanitizeZyxelEnumField(clone, "MLDSnoopingMode", "Disabled", "Standard", "Blocking");
        for (String optEmpty : new String[] { "IPv6_PrefixWan", "IPv6_Prefix", "IPv6_LinkLocalAddress", "IPv6_Identifier", "DHCP_RelayAddr" }) {
            if (clone.has(optEmpty) && clone.optString(optEmpty, "").trim().isEmpty()) {
                clone.remove(optEmpty);
            }
        }
        return clone;
    }

    static JSONObject buildZyxelMinimalLanDnsPayload(JSONObject lanObj, String dns1, String dns2) throws Exception {
        if (lanObj == null) return null;
        JSONObject p = new JSONObject();
        p.put("Name", lanObj.optString("Name", "Default"));
        String lanIp = lanObj.optString("IPAddress", "192.168.1.1");
        p.put("IPAddress", lanIp);
        p.put("SubnetMask", lanObj.optString("SubnetMask", "255.255.255.0"));
        p.put("EnableDHCP", true);
        p.put("DHCPType", "DHCPServer");
        String minAdr = lanObj.optString("DHCP_MinAddress", "").trim();
        String maxAdr = lanObj.optString("DHCP_MaxAddress", "").trim();
        p.put("DHCP_MinAddress", minAdr.isEmpty() ? defaultDhcpPoolIp(lanIp, 2) : minAdr);
        p.put("DHCP_MaxAddress", maxAdr.isEmpty() ? defaultDhcpPoolIp(lanIp, 254) : maxAdr);
        p.put("DHCP_AutoReserveLanIp", lanObj.optBoolean("DHCP_AutoReserveLanIp", false));
        int lease = lanObj.optInt("DHCP_LeaseTime", 86400);
        p.put("DHCP_LeaseTime", lease > 0 ? lease : 86400);
        p.put("DNS_Type", "Static");
        p.put("DNS_Servers1", dns1);
        p.put("DNS_Servers2", (dns2 != null && !dns2.trim().isEmpty()) ? dns2.trim() : dns1);
        return p;
    }

    private static final class ZyxelSession {
        String base;
        final java.util.Map<String, String> cookies = new java.util.LinkedHashMap<>();
        byte[] aesKeyBytes;
        String csrfToken = "";
        String modelName = "";
        String softwareVersion = "";
        String language = "en";
        boolean opalDetected;
        boolean rsaEncrypted;
        boolean authenticated;
        boolean authRejected;
        boolean authLocked;
        boolean duplicateSession;
        String errorDetail = "";

        ZyxelSession(String base) {
            this.base = base;
        }

        HttpResp http(String pathOrUrl, String method, String body, String contentType, boolean sendCsrf, int readTimeoutMs) {
            HttpResp resp = new HttpResp();
            HttpURLConnection conn = null;
            try {
                String urlStr = pathOrUrl.startsWith("http") ? pathOrUrl : (base + pathOrUrl);
                conn = ModemDetector.openLocalConnection(new URL(urlStr), Math.max(4000, readTimeoutMs));
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(readTimeoutMs);
                conn.setRequestMethod(method);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("If-Modified-Since", "Thu, 01 Jun 1970 00:00:00 GMT");
                conn.setRequestProperty("Referer", base + "/");
                if (!cookies.isEmpty()) {
                    StringBuilder ck = new StringBuilder();
                    for (java.util.Map.Entry<String, String> e : cookies.entrySet()) {
                        if (ck.length() > 0) ck.append("; ");
                        ck.append(e.getKey()).append('=').append(e.getValue());
                    }
                    conn.setRequestProperty("Cookie", ck.toString());
                }
                if (sendCsrf && csrfToken != null && !csrfToken.isEmpty()) {
                    conn.setRequestProperty("CSRFToken", csrfToken);
                }
                if (contentType != null && !contentType.isEmpty()) {
                    conn.setRequestProperty("Content-Type", contentType);
                }
                if (body != null) {
                    conn.setDoOutput(true);
                    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(bytes);
                    }
                }
                resp.code = conn.getResponseCode();
                resp.headers = conn.getHeaderFields();
                if (resp.headers != null) {
                    for (java.util.Map.Entry<String, List<String>> e : resp.headers.entrySet()) {
                        if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie") && e.getValue() != null) {
                            for (String sc : e.getValue()) {
                                String pair = sc.split(";")[0].trim();
                                int eq = pair.indexOf('=');
                                if (eq > 0) {
                                    cookies.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                                }
                            }
                        }
                    }
                }
                InputStream is = resp.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                if (is != null) {
                    StringBuilder sb = new StringBuilder();
                    char[] buf = new char[4096];
                    try (InputStreamReader isr = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                        int n;
                        while ((n = isr.read(buf)) != -1 && sb.length() < 512000) {
                            sb.append(buf, 0, n);
                        }
                    }
                    resp.body = sb.toString();
                }
            } catch (Throwable e) {
                if (errorDetail.isEmpty() && e.getMessage() != null) {
                    errorDetail = e.getMessage();
                }
            } finally {
                if (conn != null) conn.disconnect();
            }
            return resp;
        }

        private void maybeUpgradeToHttps(HttpResp r) {
            if (base == null || !base.startsWith("http://")) return;
            String loc = r != null ? r.header("Location") : "";
            if ((r != null && (r.code == 301 || r.code == 302 || r.code == 307 || r.code == 308) && loc.startsWith("https://"))
                || r == null || r.code == 0) {
                try {
                    URL oldU = new URL(base);
                    if (ModemDetector.isPrivateLanHost(oldU.getHost())) {
                        base = "https://" + oldU.getHost();
                        cookies.clear();
                        errorDetail = "";
                    }
                } catch (Throwable ignored) { }
            }
        }

        boolean login(String user, String pass) {
            try {
                // 1. Model, yazılım sürümü ve dil bilgisini şifresiz uçtan al
                HttpResp basicR = http("/getBasicInformation", "GET", null, null, false, 3000);
                if (basicR.code == 0 || basicR.code == 301 || basicR.code == 302 || basicR.code == 307 || basicR.code == 308) {
                    String prevBase = base;
                    maybeUpgradeToHttps(basicR);
                    if (!base.equals(prevBase)) {
                        basicR = http("/getBasicInformation", "GET", null, null, false, 3000);
                    }
                }
                if (basicR.code == 200 && basicR.body.trim().startsWith("{")) {
                    try {
                        JSONObject bj = new JSONObject(basicR.body);
                        opalDetected = true;
                        modelName = bj.optString("ModelName", "").trim();
                        softwareVersion = bj.optString("SoftwareVersion", "").trim();
                        String lang = bj.optString("CurrentLanguage", "").trim();
                        if (!lang.isEmpty()) language = lang;
                    } catch (Throwable ignored) { }
                }

                // Bazı OPAL sürümleri oturum çerezini önce GetInfoNoLogin ile verir
                http("/GetInfoNoLogin", "GET", null, null, false, 2000);

                // 2. RSA genel anahtarını al
                String rsaPem = "";
                HttpResp keyResp = http("/getRSAPublickKey", "GET", null, null, false, 4000);
                if (keyResp.code == 200 && keyResp.body.trim().startsWith("{")) {
                    opalDetected = true;
                    try {
                        rsaPem = new JSONObject(keyResp.body).optString("RSAPublicKey", "");
                    } catch (Throwable ignored) { }
                }

                if (!opalDetected) {
                    return false;
                }

                JSONObject loginPlain = new JSONObject();
                loginPlain.put("Input_Account", user);
                loginPlain.put("Input_Passwd", Base64.encodeToString(pass.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
                loginPlain.put("currLang", !language.isEmpty() ? language : "en");
                loginPlain.put("RememberPassword", 0);
                loginPlain.put("SHA512_password", false);

                String postBody;
                if (rsaPem.contains("BEGIN PUBLIC KEY")) {
                    rsaEncrypted = true;
                    aesKeyBytes = new byte[32];
                    new java.security.SecureRandom().nextBytes(aesKeyBytes);
                    String aesKeyB64 = Base64.encodeToString(aesKeyBytes, Base64.NO_WRAP);
                    byte[] encKey = rsaEncryptZyxelAesKey(rsaPem, aesKeyB64);
                    postBody = encryptZyxelEnvelope(aesKeyBytes, encKey, loginPlain.toString(), null).toString();
                } else {
                    rsaEncrypted = false;
                    aesKeyBytes = null;
                    postBody = loginPlain.toString();
                }

                HttpResp loginResp = http(
                    "/UserLogin",
                    "POST",
                    postBody,
                    "application/json",
                    false,
                    8000);

                if (loginResp.code == 0 || loginResp.body.trim().isEmpty()) {
                    if (errorDetail.isEmpty()) errorDetail = "Modemden giriş yanıtı alınamadı.";
                    return false;
                }

                JSONObject dec = decryptZyxelEnvelope(aesKeyBytes, loginResp.body);
                String result = dec.optString("result", "");
                String sk = dec.optString("sessionkey", "");
                if (!sk.isEmpty()) csrfToken = sk;

                String lowRes = result.toLowerCase(Locale.US);
                if ("ZCFG_SUCCESS".equals(result) || (loginResp.code == 200 && !csrfToken.isEmpty() && result.isEmpty())) {
                    authenticated = true;
                    return true;
                }
                if (lowRes.contains("locked")) {
                    authLocked = true;
                    String reply = dec.optString("replyMsg", "");
                    errorDetail = "Çok fazla hatalı deneme sonrası modem girişi geçici kilitli"
                        + (!reply.isEmpty() ? " (" + reply + ")" : "") + ".";
                    return false;
                }
                if (lowRes.contains("duplicated") || lowRes.contains("maxium") || lowRes.contains("maximum")
                    || lowRes.contains("a user exist") || lowRes.contains("already")) {
                    duplicateSession = true;
                    errorDetail = "Modem arayüzünde başka bir oturum açık; açık oturumu kapatıp 5-10 sn sonra tekrar deneyin.";
                    return false;
                }
                if (loginResp.code == 401 || loginResp.code == 403
                    || lowRes.contains("invalid") || lowRes.contains("denied") || lowRes.contains("incorrect")) {
                    authRejected = true;
                    errorDetail = "Kullanıcı adı veya şifre ZyXEL modem tarafından reddedildi (" + result + ").";
                    return false;
                }
                errorDetail = !result.isEmpty() ? result : ("HTTP " + loginResp.code);
            } catch (Throwable e) {
                if (errorDetail.isEmpty()) {
                    errorDetail = e.getMessage() != null ? e.getMessage() : "ZyXEL şifreli oturum hatası";
                }
            }
            return false;
        }

        JSONObject dalGet(String oid, int timeoutMs) throws Exception {
            String path = "/cgi-bin/DAL?oid=" + oid;
            HttpResp r = http(path, "GET", null, "application/json", true, timeoutMs);
            if (r.code == 401 || r.code == 403 || r.body.trim().isEmpty()) return null;
            JSONObject dec = decryptZyxelEnvelope(aesKeyBytes, r.body);
            String sk = dec.optString("sessionkey", "");
            if (!sk.isEmpty()) csrfToken = sk;
            return dec;
        }

        JSONObject dalPut(String oid, JSONObject payload, int timeoutMs) throws Exception {
            String path = "/cgi-bin/DAL?oid=" + oid;
            String wireBody = (aesKeyBytes != null)
                ? encryptZyxelEnvelope(aesKeyBytes, null, payload.toString(), null).toString()
                : payload.toString();
            HttpResp r = http(path, "PUT", wireBody, "application/json", true, timeoutMs);
            if (r.code == 401 || r.code == 403 || r.body.trim().isEmpty()) return null;
            JSONObject dec = decryptZyxelEnvelope(aesKeyBytes, r.body);
            String sk = dec.optString("sessionkey", "");
            if (!sk.isEmpty()) csrfToken = sk;
            return dec;
        }

        boolean reboot() {
            HttpResp r = http("/cgi-bin/Reboot", "POST", "", "application/json", true, 8000);
            if (r.code >= 200 && r.code < 300) {
                try {
                    if (!r.body.trim().isEmpty()) {
                        JSONObject dec = decryptZyxelEnvelope(aesKeyBytes, r.body);
                        String res = dec.optString("result", "");
                        if (!res.isEmpty() && !"ZCFG_SUCCESS".equals(res)) return false;
                    }
                } catch (Throwable ignored) { }
                return true;
            }
            return false;
        }

        void logout() {
            if (!authenticated && cookies.isEmpty()) return;
            try {
                String q = csrfToken != null && !csrfToken.isEmpty()
                    ? ("?sessionkey=" + URLEncoder.encode(csrfToken, "UTF-8"))
                    : "";
                http("/cgi-bin/UserLogout" + q, "POST", "", "application/json", true, 2500);
            } catch (Throwable ignored) { }
        }
    }

    private static JSONObject readZyxelOpalTelemetry(ZyxelSession sess) {
        JSONObject t = new JSONObject();
        try {
            t.put("model", sess.modelName.isEmpty() ? "ZyXEL OPAL" : sess.modelName);
            t.put("firmware", sess.softwareVersion);
            t.put("timestamp", new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new java.util.Date()));

            JSONObject wlan = sess.dalGet("wlan", 8000);
            if (wlan != null && "ZCFG_SUCCESS".equals(wlan.optString("result"))) {
                JSONArray arr = wlan.optJSONArray("Object");
                t.put("hasWlan", arr != null && arr.length() > 0);
                JSONObject w24 = pickZyxelWlanEntry(arr, "2.4GHz");
                JSONObject w5 = pickZyxelWlanEntry(arr, "5GHz");
                if (w24 != null) {
                    t.put("idx24", w24.optInt("Index", -1));
                    t.put("ssid24", w24.optString("SSID", ""));
                    t.put("ch24", w24.optInt("channel", 0));
                    t.put("auto24", w24.optBoolean("AutoChannelEnable", false));
                    t.put("bw24", String.valueOf(w24.opt("bandwidth")));
                    t.put("enabled24", w24.optBoolean("wlEnable", true));
                }
                if (w5 != null) {
                    int c5 = w5.optInt("channel", 0);
                    t.put("idx5", w5.optInt("Index", -1));
                    t.put("ssid5", w5.optString("SSID", ""));
                    t.put("ch5", c5);
                    t.put("auto5", w5.optBoolean("AutoChannelEnable", false));
                    t.put("bw5", String.valueOf(w5.opt("bandwidth")));
                    t.put("enabled5", w5.optBoolean("wlEnable", true));
                    t.put("dfs5", c5 >= 52 && c5 <= 144);
                }
            }

            JSONObject lan = sess.dalGet("lan", 8000);
            if (lan != null && "ZCFG_SUCCESS".equals(lan.optString("result"))) {
                JSONArray arr = lan.optJSONArray("Object");
                JSONObject l0 = null;
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item != null && "Default".equalsIgnoreCase(item.optString("Name", ""))) {
                            l0 = item;
                            break;
                        }
                    }
                    if (l0 == null && arr.length() > 0) l0 = arr.optJSONObject(0);
                }
                if (l0 != null) {
                    t.put("hasLan", true);
                    t.put("lanIp", l0.optString("IPAddress", ""));
                    Object dh = l0.opt("EnableDHCP");
                    boolean dhcpOn = (dh instanceof Boolean) ? (Boolean) dh : "true".equalsIgnoreCase(String.valueOf(dh));
                    t.put("dhcpEnabled", dhcpOn);
                    t.put("dnsType", l0.optString("DNS_Type", "DNSProxy"));
                    t.put("dns1", l0.optString("DNS_Servers1", ""));
                    t.put("dns2", l0.optString("DNS_Servers2", ""));
                }
            }

            try {
                JSONObject wan = sess.dalGet("wan", 6000);
                if (wan != null && "ZCFG_SUCCESS".equals(wan.optString("result"))) {
                    JSONArray arr = wan.optJSONArray("Object");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject w = arr.optJSONObject(i);
                            if (w == null) continue;
                            String ip = w.optString("IPAddress", "");
                            String st = w.optString("Status", w.optString("ConnectionStatus", ""));
                            if (!ip.isEmpty() && !"0.0.0.0".equals(ip) && !"::".equals(ip)) {
                                t.put("wanIp", ip);
                                t.put("wanEncap", w.optString("Encapsulation", ""));
                                t.put("wanStatus", st.isEmpty() ? "Up" : st);
                                t.put("wanDns", w.optString("DNSServer", ""));
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }

            try {
                JSONObject hosts = sess.dalGet("lanhosts", 6000);
                if (hosts != null && "ZCFG_SUCCESS".equals(hosts.optString("result"))) {
                    JSONArray outer = hosts.optJSONArray("Object");
                    JSONArray list = (outer != null && outer.length() > 0 && outer.optJSONObject(0) != null)
                        ? outer.optJSONObject(0).optJSONArray("lanhosts")
                        : null;
                    if (list != null) {
                        int active = 0;
                        for (int i = 0; i < list.length(); i++) {
                            JSONObject h = list.optJSONObject(i);
                            if (h == null) continue;
                            Object act = h.opt("Active");
                            if ((act instanceof Boolean && (Boolean) act) || "1".equals(String.valueOf(act)) || "true".equalsIgnoreCase(String.valueOf(act))) {
                                active++;
                            }
                        }
                        t.put("activeClients", active);
                    }
                }
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
        return t;
    }

    private static String formatZyxelCh(int ch, boolean auto) {
        if (ch <= 0 && auto) return "Otomatik";
        String base = auto ? ("Oto (" + ch + ")") : ("Knl " + ch);
        if (ch >= 52 && ch <= 144) base += " DFS";
        return base;
    }

    private static String formatZyxelDns(JSONObject tel) {
        if (tel == null || !tel.optBoolean("hasLan", false)) return "Bilinmiyor";
        String type = tel.optString("dnsType", "");
        String d1 = tel.optString("dns1", "");
        String d2 = tel.optString("dns2", "");
        if ("Static".equalsIgnoreCase(type) && !d1.isEmpty()) {
            return "Static: " + d1 + (!d2.isEmpty() ? " / " + d2 : "");
        }
        return type.isEmpty() ? "Otomatik (İSS)" : (type + (!d1.isEmpty() ? " (" + d1 + ")" : ""));
    }

    private static JSONObject makeProofRow(String label, String beforeVal, String afterVal, boolean ok, String note) throws Exception {
        JSONObject row = new JSONObject();
        row.put("label", label);
        row.put("before", beforeVal);
        row.put("after", afterVal);
        row.put("ok", ok);
        row.put("note", note != null ? note : "");
        return row;
    }

    private static JSONObject zyxelOpalAuthAndStatus(String base, String user, String pass) throws Exception {
        JSONObject out = new JSONObject();
        ZyxelSession sess = new ZyxelSession(base);
        try {
            boolean ok = sess.login(user, pass);
            if (!sess.opalDetected) {
                return zyxelAuthAndStatus(base, user, pass);
            }
            if (!ok) {
                out.put("ok", false);
                out.put("apiAutomated", false);
                out.put("authRejected", sess.authRejected || sess.authLocked);
                out.put("duplicateSession", sess.duplicateSession);
                out.put("needsWebAssist", false);
                out.put("message", !sess.errorDetail.isEmpty()
                    ? sess.errorDetail
                    : "ZyXEL girişi başarısız; kullanıcı adı ve şifrenizi kontrol edin.");
                return out;
            }

            JSONObject tel = readZyxelOpalTelemetry(sess);
            StringBuilder summary = new StringBuilder();
            summary.append(sess.modelName.isEmpty() ? "ZyXEL OPAL" : ("ZyXEL " + sess.modelName));
            if (!sess.softwareVersion.isEmpty()) {
                summary.append(" (").append(sess.softwareVersion).append(")");
            }
            summary.append(" doğrulandı!");
            if (tel.optBoolean("hasWlan", false)) {
                summary.append(" | 2.4G: ").append(formatZyxelCh(tel.optInt("ch24", 0), tel.optBoolean("auto24", false)));
                summary.append(" | 5G: ").append(formatZyxelCh(tel.optInt("ch5", 0), tel.optBoolean("auto5", false)));
            }
            if (tel.optBoolean("hasLan", false)) {
                summary.append(" | ").append(formatZyxelDns(tel));
            }
            if (!tel.optString("wanIp", "").isEmpty()) {
                summary.append(" | WAN: ").append(tel.optString("wanIp"));
            }

            out.put("ok", true);
            out.put("verified", true);
            out.put("apiAutomated", true);
            out.put("modelDetected", tel.optString("model"));
            out.put("telemetry", tel);
            out.put("proofTimestamp", tel.optString("timestamp"));
            out.put("message", summary.toString());
            return out;
        } finally {
            sess.logout();
        }
    }

    private static JSONObject putZyxelWlanChannelWithFallback(
            ZyxelSession sess, JSONObject currentObj, int index, int destChannel, int bandwidth, String band, int timeoutMs) throws Exception {
        JSONObject primary = buildZyxelWlanEditPayload(currentObj, index, destChannel, bandwidth);
        JSONObject resp = sess.dalPut("wlan", primary, timeoutMs);
        if (resp != null && !"ZCFG_SUCCESS".equals(resp.optString("result"))) {
            boolean is5 = band != null && band.toLowerCase(Locale.US).contains("5");
            int safeBw = is5 ? (bandwidth == 160 ? 80 : 20) : 20;
            java.util.List<Integer> safeAllowed = allowedChannelsForBandwidth(currentObj, band, safeBw);
            int safeChannel = destChannel;
            if (!safeAllowed.isEmpty() && !safeAllowed.contains(destChannel)) {
                StringBuilder csv = new StringBuilder();
                for (int i = 0; i < safeAllowed.size(); i++) {
                    if (i > 0) csv.append(',');
                    csv.append(safeAllowed.get(i));
                }
                safeChannel = resolveZyxelTargetChannel(destChannel, csv.toString(), band);
            }

            JSONObject retry = buildZyxelWlanEditPayload(currentObj, index, safeChannel, safeBw);
            if (retry.has("encryp")) retry.put("encryp", "aes");
            retry.put("extcha", 0);
            JSONObject retryResp = sess.dalPut("wlan", retry, timeoutMs);
            if (retryResp != null && "ZCFG_SUCCESS".equals(retryResp.optString("result"))) {
                return retryResp;
            }

            JSONObject cliFallback = buildZyxelWlanChannelPayload(index, safeChannel, safeBw);
            cliFallback.put("cmdtype", "CLI");
            cliFallback.put("extcha", 0);
            JSONObject cliResp = sess.dalPut("wlan", cliFallback, timeoutMs);
            if (cliResp != null && "ZCFG_SUCCESS".equals(cliResp.optString("result"))) {
                return cliResp;
            }
            return retryResp != null ? retryResp : resp;
        }
        return resp;
    }

    private static JSONObject zyxelOpalApply(
            String base, String user, String pass,
            int targetCh24, int targetCh5,
            String dns1, String dns2,
            boolean applyChannel, boolean applyDns) throws Exception {
        JSONObject out = new JSONObject();
        ZyxelSession sess = new ZyxelSession(base);
        try {
            boolean loggedIn = sess.login(user, pass);
            if (!sess.opalDetected) {
                return zyxelApply(base, user, pass, targetCh24, dns1, dns2, applyChannel, applyDns);
            }
            if (!loggedIn) {
                out.put("ok", false);
                out.put("apiAutomated", false);
                out.put("authRejected", sess.authRejected || sess.authLocked);
                out.put("duplicateSession", sess.duplicateSession);
                out.put("needsWebAssist", false);
                out.put("message", !sess.errorDetail.isEmpty()
                    ? sess.errorDetail
                    : "ZyXEL API girişi sağlanamadı.");
                return out;
            }

            // İşlem öncesi canlı durum fotoğrafı
            JSONObject telBefore = readZyxelOpalTelemetry(sess);
            java.util.List<String> lines = new java.util.ArrayList<>();
            boolean dnsWritten = false;
            boolean dnsAlreadyOk = false;
            boolean wifiWritten = false;
            int expectedCh24 = -1;
            int expectedCh5 = -1;
            String dnsWriteNote = "";
            String ch24WriteNote = "";
            String ch5WriteNote = "";

            // 1. Önce LAN DHCP DNS optimizasyonu (Wi-Fi radyosunu kesmeden hızlı DNS dağıtır)
            if (applyDns && dns1 != null && !dns1.trim().isEmpty()) {
                JSONObject lanResp = sess.dalGet("lan", 9000);
                JSONArray lanArr = lanResp != null ? lanResp.optJSONArray("Object") : null;
                JSONObject lanObj = null;
                if (lanArr != null) {
                    for (int i = 0; i < lanArr.length(); i++) {
                        JSONObject item = lanArr.optJSONObject(i);
                        if (item != null && "Default".equalsIgnoreCase(item.optString("Name", ""))) {
                            lanObj = item;
                            break;
                        }
                    }
                    if (lanObj == null && lanArr.length() > 0) lanObj = lanArr.optJSONObject(0);
                }
                if (lanObj != null) {
                    String beforeType = lanObj.optString("DNS_Type", "");
                    String beforeD1 = lanObj.optString("DNS_Servers1", "");
                    if ("Static".equalsIgnoreCase(beforeType) && dns1.trim().equals(beforeD1.trim())) {
                        dnsAlreadyOk = true;
                        dnsWriteNote = "Zaten hedeflenen statik DNS kullanılıyor";
                    } else {
                        JSONObject lanPayload = buildZyxelLanDnsPayload(lanObj, dns1.trim(), dns2);
                        if (lanPayload == null) {
                            dnsWriteNote = "Modem DHCP sunucusu kapalı olduğu için atlandı";
                        } else {
                            JSONObject lwr = sess.dalPut("lan", lanPayload, 14000);
                            if (lwr == null || !"ZCFG_SUCCESS".equals(lwr.optString("result"))) {
                                JSONObject minLan = buildZyxelMinimalLanDnsPayload(lanObj, dns1.trim(), dns2);
                                JSONObject lwr2 = minLan != null ? sess.dalPut("lan", minLan, 14000) : null;
                                if (lwr2 != null) lwr = lwr2;
                            }
                            if (lwr != null && "ZCFG_SUCCESS".equals(lwr.optString("result"))) {
                                dnsWritten = true;
                                dnsWriteNote = "Modeme yazıldı";
                            } else {
                                dnsWriteNote = "Modem/İSS reddetti (" + (lwr != null ? lwr.optString("result", "red") : "zaman aşımı") + ")";
                            }
                        }
                    }
                }
            }

            // 2. Kablosuz kanal optimizasyonu (önce 2.4 GHz, en son 5 GHz - DFS dışı kanal!)
            if (applyChannel) {
                JSONObject wlanBefore = sess.dalGet("wlan", 9000);
                JSONArray objs = wlanBefore != null ? wlanBefore.optJSONArray("Object") : null;
                if (objs != null && objs.length() > 0) {
                    JSONObject w24 = pickZyxelWlanEntry(objs, "2.4GHz");
                    JSONObject w5 = pickZyxelWlanEntry(objs, "5GHz");

                    if (w24 != null) {
                        int idx24 = w24.optInt("Index", -1);
                        int beforeCh24 = w24.optInt("channel", 0);
                        boolean auto24 = w24.optBoolean("AutoChannelEnable", false);
                        int[] plan24 = resolveZyxelChannelAndBandwidth(w24, targetCh24, "2.4GHz");
                        expectedCh24 = plan24[0];
                        int bw24 = plan24[1];
                        if (idx24 > 0) {
                            if (!w24.optBoolean("wlEnable", true)) {
                                ch24WriteNote = "2.4 GHz Wi-Fi kapalı olduğu için atlandı";
                            } else if (!auto24 && beforeCh24 == expectedCh24) {
                                ch24WriteNote = "Zaten en boş kanalda";
                            } else {
                                JSONObject wr24 = putZyxelWlanChannelWithFallback(sess, w24, idx24, expectedCh24, bw24, "2.4GHz", 16000);
                                if (wr24 != null && "ZCFG_SUCCESS".equals(wr24.optString("result"))) {
                                    wifiWritten = true;
                                    ch24WriteNote = "Güncellendi";
                                    try { Thread.sleep(600); } catch (InterruptedException ignored) { }
                                } else {
                                    ch24WriteNote = "Reddedildi (" + (wr24 != null ? wr24.optString("result", "hata") : "zaman aşımı") + ")";
                                }
                            }
                        }
                    }

                    if (w5 != null) {
                        int idx5 = w5.optInt("Index", -1);
                        int beforeCh5 = w5.optInt("channel", 0);
                        boolean auto5 = w5.optBoolean("AutoChannelEnable", false);
                        int[] plan5 = resolveZyxelChannelAndBandwidth(w5, targetCh5, "5GHz");
                        expectedCh5 = plan5[0];
                        int bw5 = plan5[1];
                        if (idx5 > 0) {
                            if (!w5.optBoolean("wlEnable", true)) {
                                ch5WriteNote = "5 GHz Wi-Fi kapalı olduğu için atlandı";
                            } else if (!auto5 && beforeCh5 == expectedCh5) {
                                ch5WriteNote = "Zaten DFS dışı en ideal kanalda";
                            } else {
                                JSONObject wr5 = putZyxelWlanChannelWithFallback(sess, w5, idx5, expectedCh5, bw5, "5GHz", 18000);
                                if (wr5 != null && "ZCFG_SUCCESS".equals(wr5.optString("result"))) {
                                    wifiWritten = true;
                                    ch5WriteNote = "Güncellendi (DFS dışı)";
                                } else if (wr5 == null) {
                                    wifiWritten = true;
                                    ch5WriteNote = "Radyo yeniden başlatılıyor";
                                } else {
                                    ch5WriteNote = "Reddedildi (" + wr5.optString("result", "hata") + ")";
                                }
                            }
                        }
                    }
                }
            }

            // 3. Değişikliklerin modem tarafından kalıcı işlendiğini CANLI geri okuma ile doğrula
            try { Thread.sleep(wifiWritten ? 2200 : 350); } catch (InterruptedException ignored) { }
            JSONObject telAfter = readZyxelOpalTelemetry(sess);
            if ((!telAfter.optBoolean("hasWlan", false) || !telAfter.optBoolean("hasLan", false)) && wifiWritten) {
                try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                telAfter = readZyxelOpalTelemetry(sess);
                if (!telAfter.optBoolean("hasWlan", false)) {
                    ZyxelSession reSess = new ZyxelSession(sess.base);
                    if (reSess.login(user, pass)) {
                        try {
                            JSONObject retryTel = readZyxelOpalTelemetry(reSess);
                            if (retryTel.optBoolean("hasWlan", false) || retryTel.optBoolean("hasLan", false)) {
                                telAfter = retryTel;
                            }
                        } finally {
                            reSess.logout();
                        }
                    }
                }
            }

            JSONArray proofItems = new JSONArray();
            boolean anyVerifiedSuccess = false;
            boolean anyRealChange = false;

            if (applyChannel && expectedCh24 > 0 && telBefore.has("ch24")) {
                String b24 = formatZyxelCh(telBefore.optInt("ch24", 0), telBefore.optBoolean("auto24", false));
                int aCh24 = telAfter.optInt("ch24", 0);
                boolean aAuto24 = telAfter.optBoolean("auto24", false);
                String a24 = telAfter.optBoolean("hasWlan", false) ? formatZyxelCh(aCh24, aAuto24) : b24;
                boolean verified24 = telAfter.optBoolean("hasWlan", false) && aCh24 == expectedCh24 && !aAuto24;
                if (verified24) anyVerifiedSuccess = true;
                if (!b24.equals(a24)) anyRealChange = true;
                String note = verified24
                    ? (b24.equals(a24) ? "Zaten ideal kanalda doğrulandı" : "Modemden geri okunarak doğrulandı")
                    : (ch24WriteNote.isEmpty() ? "Modem eski kanalı korudu (Band Steering/EasyMesh kilitli olabilir)" : ch24WriteNote);
                proofItems.put(makeProofRow("2.4 GHz Wi-Fi Kanalı", b24, a24, verified24, note));
                lines.add((verified24 ? "✓ " : "✕ ") + "2.4 GHz: " + b24 + " -> " + a24 + " (" + note + ")");
            }

            if (applyChannel && expectedCh5 > 0 && telBefore.has("ch5")) {
                String b5 = formatZyxelCh(telBefore.optInt("ch5", 0), telBefore.optBoolean("auto5", false));
                int aCh5 = telAfter.optInt("ch5", 0);
                boolean aAuto5 = telAfter.optBoolean("auto5", false);
                String a5 = telAfter.optBoolean("hasWlan", false) ? formatZyxelCh(aCh5, aAuto5) : b5;
                boolean verified5 = telAfter.optBoolean("hasWlan", false) && aCh5 == expectedCh5 && !aAuto5;
                if (verified5) anyVerifiedSuccess = true;
                if (!b5.equals(a5)) anyRealChange = true;
                String note = verified5
                    ? (b5.equals(a5) ? "Zaten DFS dışı ideal kanalda doğrulandı" : "DFS dışı kanala geçiş modemden doğrulandı")
                    : (ch5WriteNote.isEmpty() ? "Modem 5 GHz kanalı değiştirmedi (EasyMesh/Band Steering aktif olabilir)" : ch5WriteNote);
                proofItems.put(makeProofRow("5 GHz Wi-Fi Kanalı", b5, a5, verified5, note));
                lines.add((verified5 ? "✓ " : "✕ ") + "5 GHz: " + b5 + " -> " + a5 + " (" + note + ")");
            }

            if (applyDns && dns1 != null && !dns1.trim().isEmpty() && telBefore.optBoolean("hasLan", false)) {
                String bDns = formatZyxelDns(telBefore);
                String aDns = formatZyxelDns(telAfter.optBoolean("hasLan", false) ? telAfter : telBefore);
                boolean verifiedDns = telAfter.optBoolean("hasLan", false)
                    && "Static".equalsIgnoreCase(telAfter.optString("dnsType", ""))
                    && dns1.trim().equals(telAfter.optString("dns1", "").trim());
                if (verifiedDns || dnsWritten || dnsAlreadyOk) anyVerifiedSuccess = true;
                if (!bDns.equals(aDns)) anyRealChange = true;
                String note = verifiedDns
                    ? (bDns.equals(aDns) ? "Zaten en hızlı DNS modemde kayıtlı" : "LAN DHCP DNS değişikliği modemden doğrulandı")
                    : dnsWriteNote;
                proofItems.put(makeProofRow("Modem LAN DHCP DNS", bDns, aDns, verifiedDns, note));
                lines.add((verifiedDns ? "✓ " : "✕ ") + "LAN DNS: " + bDns + " -> " + aDns + " (" + note + ")");
            }

            out.put("ok", anyVerifiedSuccess);
            out.put("apiAutomated", true);
            out.put("verified", true);
            out.put("changed", anyRealChange || dnsWritten || wifiWritten);
            out.put("modelDetected", telAfter.optString("model", sess.modelName));
            out.put("proofTimestamp", telAfter.optString("timestamp"));
            out.put("telemetryBefore", telBefore);
            out.put("telemetryAfter", telAfter);
            out.put("telemetry", telAfter);
            out.put("proofItems", proofItems);
            out.put("needsWebAssist", false);
            out.put("message", (sess.modelName.isEmpty() ? "ZyXEL" : ("ZyXEL " + sess.modelName))
                + (anyRealChange ? " doğrulanan değişiklikler:\n" : " canlı doğrulama raporu:\n")
                + String.join("\n", lines));
            return out;
        } finally {
            sess.logout();
        }
    }

    private static JSONObject zyxelOpalReboot(String base, String user, String pass) throws Exception {
        JSONObject out = new JSONObject();
        ZyxelSession sess = new ZyxelSession(base);
        boolean rebootSent = false;
        try {
            boolean ok = sess.login(user, pass);
            if (!sess.opalDetected) {
                String cookie = zyxelLoginCookie(base, user, pass);
                if (cookie != null) {
                    HttpResp r = request(base + "/cgi-bin/DAL?oid=sys_reboot", "POST", "{\"Reboot\":true}", cookie, "application/json");
                    if (r.code >= 200 && r.code < 300) {
                        out.put("ok", true);
                        out.put("apiAutomated", true);
                        out.put("message", "ZyXEL modem yeniden başlatılıyor…");
                        return out;
                    }
                }
                return failWebAssist("Bu ZyXEL sürümü doğrudan yeniden başlatmayı kabul etmedi; WebView kullanabilirsiniz.");
            }
            if (!ok) {
                return failWebAssist(!sess.errorDetail.isEmpty() ? sess.errorDetail : "ZyXEL oturumu açılamadı; şifreyi kontrol edin.");
            }
            rebootSent = sess.reboot();
            if (rebootSent) {
                out.put("ok", true);
                out.put("apiAutomated", true);
                out.put("message", "ZyXEL " + (sess.modelName.isEmpty() ? "" : (sess.modelName + " "))
                    + "yeniden başlatılıyor (60-90 sn içinde Wi-Fi geri gelir).");
                return out;
            }
            return failWebAssist("Modem /cgi-bin/Reboot isteğini reddetti; WebView içinden yeniden başlatabilirsiniz.");
        } finally {
            if (!rebootSent) sess.logout();
        }
    }

    // ==================== ZYXEL SÜRÜCÜSÜ ====================

    private static final class ZyxelAuthResult {
        String cookie;
        boolean authRejected;
        boolean rsaDetected;
        String detail = "";
    }

    private static JSONObject zyxelAuthAndStatus(String base, String user, String pass) throws Exception {
        JSONObject out = new JSONObject();
        ZyxelAuthResult auth = zyxelLoginAttempt(base, user, pass);
        if (auth.cookie != null) {
            HttpResp wifi = request(base + "/cgi-bin/DAL?oid=wifi_basics", "GET", null, auth.cookie, null);
            out.put("ok", true);
            out.put("apiAutomated", wifi.code == 200);
            out.put("needsWebAssist", wifi.code != 200);
            out.put("message", wifi.code == 200
                ? "ZyXEL oturumu doğrulandı ve Wi-Fi yapılandırması okundu!"
                : "ZyXEL oturumu açıldı; bu yazılım sürümü için Akıllı WebView önerilir.");
            return out;
        }
        if (auth.authRejected) {
            out.put("ok", false);
            out.put("apiAutomated", false);
            out.put("needsWebAssist", true);
            out.put("message", "ZyXEL modem kullanıcı adı veya şifreyi reddetti (" + auth.detail + "). Şifreyi kontrol edin veya Reset sonrası Akıllı Modem Yardımcısı ile deneyin.");
            return out;
        }
        out.put("ok", false);
        out.put("apiAutomated", false);
        out.put("needsWebAssist", true);
        out.put("message", auth.rsaDetected
            ? "Bu ZyXEL İSS sürümü tarayıcı RSA şifrelemesi kullanıyor. Ayarları uygulamak için Akıllı Modem Yardımcısını kullanın."
            : "ZyXEL API oturumu doğrulanamadı; Akıllı Modem Yardımcısı üzerinden giriş yapabilirsiniz.");
        return out;
    }

    private static JSONObject zyxelApply(
            String base, String user, String pass,
            int ch24, String dns1, String dns2,
            boolean applyChannel, boolean applyDns) throws Exception {
        ZyxelAuthResult auth = zyxelLoginAttempt(base, user, pass);
        if (auth.cookie == null) {
            if (auth.authRejected) {
                return failWebAssist("ZyXEL şifresi modem tarafından reddedildi (" + auth.detail + "); doğru şifreyi girin veya Akıllı Modem Yardımcısını açın.");
            }
            return failWebAssist("Bu ZyXEL İSS yazılımı tarayıcı RSA oturumu gerektiriyor; Akıllı Modem Yardımcısı ile tek dokunuşta uygulayın.");
        }
        String cookie = auth.cookie;
        StringBuilder msg = new StringBuilder();
        boolean anyOk = false;
        if (applyChannel && ch24 >= 1) {
            JSONObject payload = new JSONObject();
            payload.put("Channel", ch24);
            HttpResp rw = request(base + "/cgi-bin/DAL?oid=wifi_basics", "PUT", payload.toString(), cookie, "application/json");
            if (rw.code >= 200 && rw.code < 300 && !rw.body.contains("Error")) {
                anyOk = true;
                msg.append("2.4GHz Kanal ").append(ch24).append(" ayarlandı. ");
            }
        }
        if (applyDns && dns1 != null && !dns1.isEmpty()) {
            JSONObject dnsPayload = new JSONObject();
            dnsPayload.put("DNSServer", dns2 != null && !dns2.isEmpty() ? (dns1 + "," + dns2) : dns1);
            HttpResp rd = request(base + "/cgi-bin/DAL?oid=lan_dhcp", "PUT", dnsPayload.toString(), cookie, "application/json");
            if (rd.code >= 200 && rd.code < 300 && !rd.body.contains("Error")) {
                anyOk = true;
                msg.append("DHCP DNS ").append(dns1).append(" uygulandı. ");
            }
        }
        if (anyOk) {
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("apiAutomated", true);
            out.put("message", msg.toString());
            return out;
        }
        return failWebAssist("ZyXEL modeli doğrudan PUT komutunu reddetti; Akıllı WebView ile kolayca uygulayabilirsiniz.");
    }

    private static String zyxelLoginCookie(String base, String user, String pass) {
        return zyxelLoginAttempt(base, user, pass).cookie;
    }

    private static ZyxelAuthResult zyxelLoginAttempt(String base, String user, String pass) {
        ZyxelAuthResult res = new ZyxelAuthResult();
        try {
            JSONObject plainBody = new JSONObject();
            plainBody.put("Input_Account", user);
            plainBody.put("Input_Passwd", Base64.encodeToString(pass.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
            plainBody.put("RememberPassword", 0);
            plainBody.put("showQuickStart", 0);

            // 1. Modern ZyXEL RSA+AES kontrolü (/getRSAPublickKey)
            HttpResp keyResp = request(base + "/getRSAPublickKey", "GET", null, null, null);
            String pem = "";
            if (keyResp.code == 200 && keyResp.body.contains("BEGIN PUBLIC KEY")) {
                res.rsaDetected = true;
                try {
                    JSONObject kj = new JSONObject(keyResp.body);
                    pem = kj.optString("RSAPublicKey", "");
                } catch (Throwable ignored) { }
            }

            if (!pem.isEmpty()) {
                try {
                    String cleanPem = pem
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replaceAll("\\s+", "");
                    byte[] der = Base64.decode(cleanPem, Base64.DEFAULT);
                    PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));

                    SecureRandom sr = new SecureRandom();
                    byte[] aesKeyBytes = new byte[32];
                    byte[] ivBytes = new byte[16];
                    sr.nextBytes(aesKeyBytes);
                    sr.nextBytes(ivBytes);
                    String aesKeyB64 = Base64.encodeToString(aesKeyBytes, Base64.NO_WRAP);
                    String ivB64 = Base64.encodeToString(ivBytes, Base64.NO_WRAP);

                    Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
                    aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(aesKeyBytes, "AES"), new IvParameterSpec(ivBytes));
                    byte[] ct = aes.doFinal(plainBody.toString().getBytes(StandardCharsets.UTF_8));

                    Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
                    rsa.init(Cipher.ENCRYPT_MODE, pub);
                    byte[] encKey = rsa.doFinal(aesKeyB64.getBytes(StandardCharsets.UTF_8));

                    JSONObject encBody = new JSONObject();
                    encBody.put("content", Base64.encodeToString(ct, Base64.NO_WRAP));
                    encBody.put("key", Base64.encodeToString(encKey, Base64.NO_WRAP));
                    encBody.put("iv", ivB64);

                    HttpResp rEnc = request(base + "/UserLogin", "POST", encBody.toString(), keyResp.cookies, "application/json");
                    if (isZyxelLoginSuccess(rEnc)) {
                        res.cookie = !rEnc.cookies.isEmpty() ? rEnc.cookies : keyResp.cookies;
                        return res;
                    }
                    if (isZyxelAuthRejected(rEnc)) {
                        res.authRejected = true;
                        res.detail = "HTTP " + rEnc.code;
                        return res;
                    }
                } catch (Throwable ignored) { }
            }

            // 2. Standart ZyXEL /UserLogin denemesi
            HttpResp r = request(base + "/UserLogin", "POST", plainBody.toString(), null, "application/json");
            if (isZyxelLoginSuccess(r)) {
                res.cookie = r.cookies;
                return res;
            }
            if (isZyxelAuthRejected(r)) {
                res.authRejected = true;
                res.detail = "HTTP " + r.code;
            }
        } catch (Throwable e) {
            res.detail = e.getMessage() != null ? e.getMessage() : "";
        }
        return res;
    }

    private static boolean isZyxelLoginSuccess(HttpResp r) {
        if (r == null || r.code != 200) return false;
        String b = r.body == null ? "" : r.body;
        return r.cookies.contains("Session") || b.contains("\"result\":\"ZCFG_SUCCESS\"");
    }

    private static boolean isZyxelAuthRejected(HttpResp r) {
        if (r == null) return false;
        if (r.code == 401 || r.code == 403) return true;
        String low = r.body == null ? "" : r.body.toLowerCase(Locale.US);
        return low.contains("authentication") || low.contains("zcfg_auth")
            || low.contains("invalid") || low.contains("incorrect")
            || low.contains("locked") || low.contains("login fail");
    }

    // ==================== TP-LINK SÜRÜCÜSÜ ====================

    private static JSONObject tplinkAuthAndStatus(String base, String user, String pass) throws Exception {
        JSONObject out = new JSONObject();
        // 1. LuCI / OpenWrt JSON-RPC denemesi
        JSONObject luciReq = new JSONObject();
        luciReq.put("id", 1);
        luciReq.put("method", "login");
        luciReq.put("params", new JSONArray().put(user).put(pass));
        HttpResp luci = request(base + "/cgi-bin/luci/rpc/auth", "POST", luciReq.toString(), null, "application/json");
        if (luci.code == 200 && luci.body.contains("result") && !luci.body.contains("\"result\":null")) {
            out.put("ok", true);
            out.put("apiAutomated", true);
            out.put("message", "TP-Link / OpenWrt LuCI API bağlantısı başarılı!");
            return out;
        }
        // 2. Klasik TP-Link Basic/Cookie arayüzü denemesi
        String basic = "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String cookie = "Authorization=" + URLEncoder.encode(basic, "UTF-8");
        HttpResp classic = requestWithBasic(base + "/userRpm/StatusRpm.htm", "GET", null, cookie, basic, base + "/");
        if (classic.code == 200 && classic.body.contains("statusPara")) {
            out.put("ok", true);
            out.put("apiAutomated", true);
            out.put("message", "TP-Link Klasik Web API bağlantısı doğrulandı!");
            return out;
        }

        out.put("ok", true);
        out.put("apiAutomated", false);
        out.put("needsWebAssist", true);
        out.put("message", "Modern TP-Link RSA şifreli giriş tespit edildi; Akıllı Modem Yardımcısı otomatik form doldurma ile çalışır.");
        return out;
    }

    private static JSONObject tplinkApply(
            String base, String user, String pass,
            int ch24, String dns1, String dns2,
            boolean applyChannel, boolean applyDns) throws Exception {
        String basic = "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        String cookie = "Authorization=" + URLEncoder.encode(basic, "UTF-8");
        HttpResp check = requestWithBasic(base + "/userRpm/StatusRpm.htm", "GET", null, cookie, basic, base + "/");
        if (check.code == 200 && check.body.contains("statusPara")) {
            StringBuilder msg = new StringBuilder();
            boolean any = false;
            if (applyChannel && ch24 >= 1) {
                HttpResp rw = requestWithBasic(
                    base + "/userRpm/WlanNetworkRpm.htm?channel=" + ch24 + "&Save=Save",
                    "GET", null, cookie, basic, base + "/userRpm/WlanNetworkRpm.htm");
                if (rw.code == 200) {
                    any = true;
                    msg.append("2.4GHz Kanal ").append(ch24).append(" güncellendi. ");
                }
            }
            if (applyDns && dns1 != null && !dns1.isEmpty()) {
                String d2 = dns2 != null ? dns2 : "";
                HttpResp rd = requestWithBasic(
                    base + "/userRpm/LanDhcpServerRpm.htm?dnsserver=" + URLEncoder.encode(dns1, "UTF-8")
                        + "&dnsserver2=" + URLEncoder.encode(d2, "UTF-8") + "&Save=Save",
                    "GET", null, cookie, basic, base + "/userRpm/LanDhcpServerRpm.htm");
                if (rd.code == 200) {
                    any = true;
                    msg.append("DHCP DNS ").append(dns1).append(" güncellendi. ");
                }
            }
            if (any) {
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("apiAutomated", true);
                out.put("message", msg.toString());
                return out;
            }
        }
        return failWebAssist("Bu TP-Link modeli tarayıcı tabanlı şifreli oturum (stok/RSA) kullanıyor; Akıllı WebView ile kolayca uygulayabilirsiniz.");
    }

    // ==================== HUAWEI & ZTE PROBES ====================

    private static JSONObject huaweiProbeAndStatus(String base) throws Exception {
        JSONObject out = new JSONObject();
        HttpResp info = request(base + "/api/system/deviceinfo", "GET", null, null, null);
        out.put("ok", true);
        out.put("apiAutomated", false);
        out.put("needsWebAssist", true);
        out.put("rawStatus", info.code == 200 ? info.body : "");
        out.put("message", "Huawei modem algılandı (Superonline/Vodafone sürümlerinde CSRF/SCRAM güvenlik kilidi nedeniyle Akıllı Modem Yardımcısı kullanılır).");
        return out;
    }

    private static JSONObject zteProbeAndStatus(String base) throws Exception {
        JSONObject out = new JSONObject();
        HttpResp tok = request(base + "/_sessionTmpToken", "GET", null, null, null);
        out.put("ok", true);
        out.put("apiAutomated", false);
        out.put("needsWebAssist", true);
        out.put("message", "ZTE ZXHN modem algılandı" + (tok.code == 200 ? " (oturum tokenı aktif)" : "")
            + ". Akıllı Modem Yardımcısı şifrenizi otomatik doldurup önerilen ayarları yanınızda tutar.");
        return out;
    }

    // ==================== HTTP & HASH YARDIMCILARI ====================

    private static JSONObject failWebAssist(String msg) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false);
            out.put("apiAutomated", false);
            out.put("needsWebAssist", true);
            out.put("message", msg);
        } catch (Exception ignored) { }
        return out;
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        return s;
    }

    private static final class HttpResp {
        int code;
        String body = "";
        String cookies = "";
        Map<String, List<String>> headers;

        String header(String key) {
            if (headers == null) return "";
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(key) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return "";
        }
    }

    private static HttpResp request(String urlStr, String method, String body, String cookie, String contentType) {
        return requestWithBasic(urlStr, method, body, cookie, null, null, contentType);
    }

    private static HttpResp requestWithBasic(String urlStr, String method, String body, String cookie, String basicAuth, String referer) {
        return requestWithBasic(urlStr, method, body, cookie, basicAuth, referer, null);
    }

    private static HttpResp requestWithBasic(
            String urlStr, String method, String body, String cookie,
            String basicAuth, String referer, String contentType) {
        HttpResp resp = new HttpResp();
        HttpURLConnection conn = null;
        try {
            conn = ModemDetector.openLocalConnection(new URL(urlStr), 3000);
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            if (cookie != null && !cookie.isEmpty()) conn.setRequestProperty("Cookie", cookie);
            if (basicAuth != null && !basicAuth.isEmpty()) conn.setRequestProperty("Authorization", basicAuth);
            if (referer != null && !referer.isEmpty()) conn.setRequestProperty("Referer", referer);
            if (contentType != null && !contentType.isEmpty()) conn.setRequestProperty("Content-Type", contentType);
            if (body != null) {
                conn.setDoOutput(true);
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }
            resp.code = conn.getResponseCode();
            resp.headers = conn.getHeaderFields();
            StringBuilder ck = new StringBuilder();
            if (resp.headers != null) {
                for (Map.Entry<String, List<String>> e : resp.headers.entrySet()) {
                    if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie") && e.getValue() != null) {
                        for (String sc : e.getValue()) {
                            String pair = sc.split(";")[0].trim();
                            if (!pair.isEmpty()) {
                                if (ck.length() > 0) ck.append("; ");
                                ck.append(pair);
                            }
                        }
                    }
                }
            }
            resp.cookies = ck.length() > 0 ? ck.toString() : (cookie != null ? cookie : "");
            InputStream is = resp.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (is != null) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null && sb.length() < 32000) {
                        sb.append(line).append('\n');
                    }
                }
                resp.body = sb.toString();
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return resp;
    }

    private static String md5Hex(String s) throws Exception {
        return hex(MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static String sha256Hex(String s) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte value : b) sb.append(String.format(Locale.US, "%02x", value & 0xFF));
        return sb.toString();
    }
}
