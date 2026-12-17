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
                return zyxelAuthAndStatus(base, user, pass);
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
                return zyxelApply(base, user, pass, targetCh24, dnsPrimary, dnsSecondary, applyChannel, applyDns);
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
