package com.erhan.ailemguvende;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import javax.crypto.Cipher;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ana Cihaz (Telefon) üzerinden TV / Hedef Cihazın Wi-Fi ADB (TCP 5555) portuna bağlanıp
 * Device Owner / Device Admin, Erişilebilirlik, Pil Muafiyeti, Overlay, Kullanım İstatistikleri ve
 * Dosya izinlerini bilgisayar olmadan tek tıkla veren saf Java ADB istemcisi.
 */
public class AdbWifiClient {
    private static final int CMD_SYNC = 0x434e5953;
    private static final int CMD_CNXN = 0x4e584e43;
    private static final int CMD_OPEN = 0x4e45504f;
    private static final int CMD_OKAY = 0x59414b4f;
    private static final int CMD_CLSE = 0x45534c43;
    private static final int CMD_WRTE = 0x45545257;
    private static final int CMD_AUTH = 0x48545541;

    private static final int AUTH_TOKEN = 1;
    private static final int AUTH_SIGNATURE = 2;
    private static final int AUTH_RSAPUBLICKEY = 3;

    private static final int ADB_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 4096;

    // RFC 3447 SHA-1 DigestInfo ASN.1 DER ön eki (20 byte token için)
    private static final byte[] SHA1_DIGEST_INFO_PREFIX = new byte[]{
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
            0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    };

    private static final String PREFS = "ailem_adb_keys";

    private static class AdbPacket {
        int command;
        int arg0;
        int arg1;
        byte[] payload;
    }

    public static JSONObject provisionTargetPermissions(Context ctx, String hostIp, int port, String pkgName) {
        JSONObject res = new JSONObject();
        JSONArray steps = new JSONArray();
        Socket sock = null;
        try {
            if (hostIp == null || hostIp.trim().isEmpty()) {
                res.put("ok", false);
                res.put("error", "Hedef IP adresi boş.");
                return res;
            }
            int targetPort = port > 0 ? port : 5555;
            KeyPair kp = getOrCreateRsaKeyPair(ctx);

            sock = new Socket();
            sock.connect(new InetSocketAddress(hostIp.trim(), targetPort), 6000);
            sock.setSoTimeout(25000);

            InputStream in = sock.getInputStream();
            OutputStream out = sock.getOutputStream();

            // 1) CNXN başlat
            writePacket(out, CMD_CNXN, ADB_VERSION, MAX_PAYLOAD, "host::\0".getBytes(StandardCharsets.UTF_8));

            boolean authed = false;
            boolean sentSig = false;
            boolean sentPub = false;
            for (int i = 0; i < 8; i++) {
                AdbPacket p = readPacket(in);
                if (p == null) throw new Exception("Bağlantı kesildi");
                if (p.command == CMD_CNXN) {
                    authed = true;
                    break;
                } else if (p.command == CMD_AUTH && p.arg0 == AUTH_TOKEN) {
                    if (!sentSig) {
                        sentSig = true;
                        byte[] sig = signAdbToken(p.payload, kp.getPrivate());
                        writePacket(out, CMD_AUTH, AUTH_SIGNATURE, 0, sig);
                    } else if (!sentPub) {
                        sentPub = true;
                        // TV ekranında "Hata Ayıklamaya İzin Ver" penceresi çıkar
                        sock.setSoTimeout(45000);
                        byte[] pubBytes = (encodeAdbPublicKey((RSAPublicKey) kp.getPublic()) + " ailemguvende@master\0")
                                .getBytes(StandardCharsets.UTF_8);
                        writePacket(out, CMD_AUTH, AUTH_RSAPUBLICKEY, 0, pubBytes);
                    } else {
                        throw new Exception("TV ekranında 'Hata Ayıklamaya İzin Ver' onayı verilmedi.");
                    }
                }
            }
            if (!authed) {
                throw new Exception("TV hata ayıklama onayı zaman aşımına uğradı. TV ekranındaki pencereye 'İzin Ver' deyip tekrar deneyin.");
            }

            sock.setSoTimeout(15000);

            // 2) Tüm izin komutlarını tek tek çalıştır ve sonuçlarını topla
            int localStreamId = 10;

            String rOverlay = runShell(in, out, localStreamId++, "appops set " + pkgName + " SYSTEM_ALERT_WINDOW allow");
            steps.put("Üstte Gösterme (Overlay): " + cleanOut(rOverlay, "Verildi"));

            String rUsage = runShell(in, out, localStreamId++, "appops set " + pkgName + " GET_USAGE_STATS allow");
            steps.put("Kullanım İstatistikleri: " + cleanOut(rUsage, "Verildi"));

            String rFiles = runShell(in, out, localStreamId++,
                    "appops set " + pkgName + " MANAGE_EXTERNAL_STORAGE allow; "
                    + "pm grant " + pkgName + " android.permission.READ_EXTERNAL_STORAGE; "
                    + "pm grant " + pkgName + " android.permission.WRITE_EXTERNAL_STORAGE");
            steps.put("Tüm Dosyalar İzni: " + cleanOut(rFiles, "Verildi"));

            String rInstall = runShell(in, out, localStreamId++, "appops set " + pkgName + " REQUEST_INSTALL_PACKAGES allow");
            steps.put("APK Yükleme İzni: " + cleanOut(rInstall, "Verildi"));

            String rBat = runShell(in, out, localStreamId++, "dumpsys deviceidle whitelist +" + pkgName);
            steps.put("Pil Muafiyeti: " + cleanOut(rBat, "Eklendi"));

            String rNotif = runShell(in, out, localStreamId++, "pm grant " + pkgName + " android.permission.POST_NOTIFICATIONS");
            steps.put("Bildirim İzni: " + cleanOut(rNotif, "Tamam"));

            String rRestricted = runShell(in, out, localStreamId++,
                    "cmd appops set " + pkgName + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null; "
                    + "appops set " + pkgName + " ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null");
            steps.put("Kısıtlı Ayarlar İzni: " + cleanOut(rRestricted, "Açıldı"));

            // Erişilebilirlik servisini mevcut servisleri bozmadan Java içinde birleştirerek yaz
            String comp = pkgName + "/com.erhan.ailemguvende.GuardianAccessibilityService";
            String shortComp = pkgName + "/.GuardianAccessibilityService";
            String curAcc = runShell(in, out, localStreamId++, "settings get secure enabled_accessibility_services").trim();
            String nextAcc;
            if (curAcc.isEmpty() || "null".equalsIgnoreCase(curAcc)) {
                nextAcc = comp;
            } else if (curAcc.contains(comp) || curAcc.contains(shortComp)) {
                nextAcc = curAcc;
            } else {
                nextAcc = curAcc + ":" + comp;
            }
            String rAcc = runShell(in, out, localStreamId++,
                    "settings put secure enabled_accessibility_services '" + nextAcc.replace("'", "") + "' && settings put secure accessibility_enabled 1");
            steps.put("Erişilebilirlik Servisi: " + cleanOut(rAcc, "Aktif edildi"));

            // Önce Device Owner dene (silinmezlik + sessiz OTA); hesap varsa Device Admin aktif et
            String adminComp = pkgName + "/.GuardianAdminReceiver";
            String rOwner = runShell(in, out, localStreamId++, "dpm set-device-owner " + adminComp);
            boolean ownerOk = rOwner.toLowerCase().contains("success");
            if (ownerOk) {
                steps.put("Cihaz Sahibi (Device Owner): BAŞARILI — Kesin silinmezlik ve sessiz güncelleme aktif!");
            } else {
                String rAdmin = runShell(in, out, localStreamId++, "dpm set-active-admin " + adminComp);
                boolean adminOk = rAdmin.toLowerCase().contains("success");
                if (adminOk) {
                    steps.put("Cihaz Yöneticisi (Device Admin): BAŞARILI! (Device Owner için TV'de açık Google hesapları geçici kaldırılmalıdır: " + rOwner.trim() + ")");
                } else {
                    steps.put("Cihaz Yöneticisi / Owner: " + rOwner.trim() + " | " + rAdmin.trim());
                }
            }

            // Durum yenileme için servisi uyandır
            runShell(in, out, localStreamId++,
                    "am start-foreground-service -n " + pkgName + "/.GuardianForegroundService || am startservice -n " + pkgName + "/.GuardianForegroundService");

            res.put("ok", true);
            res.put("deviceOwnerGranted", ownerOk);
            res.put("steps", steps);
        } catch (java.net.ConnectException ce) {
            try {
                res.put("ok", false);
                res.put("error", "TV'nin 5555 portu kapalı (Bağlantı reddedildi). Eski Android TV kutularında 'USB Hata Ayıklama' ağa açmaz; 'Ağ Üzerinden Hata Ayıklama' yoksa bilgisayardan USB ile tek seferlik 'adb tcpip 5555' veya doğrudan PC'den dpm komutu gerekir.");
                res.put("steps", steps);
            } catch (Exception ignored) { }
        } catch (java.net.SocketTimeoutException ste) {
            try {
                res.put("ok", false);
                res.put("error", "TV yanıt vermedi (Zaman aşımı). IP adresini veya TV ekranında 'Hata Ayıklamaya İzin Ver' onay penceresini kontrol edin.");
                res.put("steps", steps);
            } catch (Exception ignored) { }
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("error", e.getMessage());
                res.put("steps", steps);
            } catch (Exception ignored) { }
        } finally {
            if (sock != null) {
                try { sock.close(); } catch (Exception ignored) { }
            }
        }
        return res;
    }

    private static String cleanOut(String raw, String fallbackOk) {
        if (raw == null || raw.trim().isEmpty()) return fallbackOk;
        String t = raw.trim();
        if (t.length() > 120) t = t.substring(0, 120) + "…";
        return t;
    }

    private static String runShell(InputStream in, OutputStream out, int localId, String cmd) throws Exception {
        byte[] dest = ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8);
        writePacket(out, CMD_OPEN, localId, 0, dest);

        int remoteId = 0;
        StringBuilder sb = new StringBuilder();
        while (true) {
            AdbPacket p = readPacket(in);
            if (p == null) break;
            if (p.command == CMD_OKAY && p.arg1 == localId) {
                remoteId = p.arg0;
            } else if (p.command == CMD_WRTE && p.arg1 == localId) {
                if (p.payload != null && p.payload.length > 0) {
                    sb.append(new String(p.payload, StandardCharsets.UTF_8));
                }
                if (remoteId != 0) {
                    writePacket(out, CMD_OKAY, localId, remoteId, new byte[0]);
                }
            } else if (p.command == CMD_CLSE && p.arg1 == localId) {
                if (remoteId != 0) {
                    writePacket(out, CMD_CLSE, localId, remoteId, new byte[0]);
                }
                break;
            }
        }
        return sb.toString();
    }

    private static void writePacket(OutputStream out, int cmd, int arg0, int arg1, byte[] payload) throws Exception {
        byte[] data = payload == null ? new byte[0] : payload;
        int sum = 0;
        for (byte b : data) sum += (b & 0xFF);
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(data.length);
        hdr.putInt(sum);
        hdr.putInt(cmd ^ 0xFFFFFFFF);
        out.write(hdr.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static AdbPacket readPacket(InputStream in) throws Exception {
        byte[] hdrBytes = readExact(in, 24);
        if (hdrBytes == null) return null;
        ByteBuffer bb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        AdbPacket p = new AdbPacket();
        p.command = bb.getInt();
        p.arg0 = bb.getInt();
        p.arg1 = bb.getInt();
        int len = bb.getInt();
        bb.getInt(); // data_check
        bb.getInt(); // magic
        if (len > 0) {
            if (len > 1024 * 1024) throw new Exception("Geçersiz ADB paket boyutu");
            p.payload = readExact(in, len);
        } else {
            p.payload = new byte[0];
        }
        return p;
    }

    private static byte[] readExact(InputStream in, int len) throws Exception {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) return off == 0 ? null : buf;
            off += n;
        }
        return buf;
    }

    private static synchronized KeyPair getOrCreateRsaKeyPair(Context ctx) throws Exception {
        SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String privB64 = sp.getString("priv", "");
        String pubB64 = sp.getString("pub", "");
        if (!privB64.isEmpty() && !pubB64.isEmpty()) {
            KeyFactory kf = KeyFactory.getInstance("RSA");
            PrivateKey priv = kf.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(privB64, Base64.NO_WRAP)));
            java.security.PublicKey pub = kf.generatePublic(new X509EncodedKeySpec(Base64.decode(pubB64, Base64.NO_WRAP)));
            return new KeyPair(pub, priv);
        }
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();
        sp.edit()
                .putString("priv", Base64.encodeToString(kp.getPrivate().getEncoded(), Base64.NO_WRAP))
                .putString("pub", Base64.encodeToString(kp.getPublic().getEncoded(), Base64.NO_WRAP))
                .apply();
        return kp;
    }

    public static byte[] signAdbToken(byte[] token, PrivateKey privateKey) throws Exception {
        byte[] digestInfo = new byte[SHA1_DIGEST_INFO_PREFIX.length + token.length];
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.length);
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.length, token.length);
        Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, privateKey);
        return cipher.doFinal(digestInfo);
    }

    /**
     * Android libcrypto_utils android_pubkey_encode birebir uyumlu 524-byte ADB RSA public key çıktısı.
     */
    public static String encodeAdbPublicKey(RSAPublicKey pub) {
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0 = n.mod(r32);
        BigInteger n0inv = n0.modInverse(r32).negate().mod(r32);

        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        byte[] nBytesLe = toFixedLittleEndian(n, 256);
        byte[] rrBytesLe = toFixedLittleEndian(rr, 256);

        ByteBuffer bb = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(64); // 2048 / 32
        bb.putInt(n0inv.intValue());
        bb.put(nBytesLe);
        bb.put(rrBytesLe);
        bb.putInt(pub.getPublicExponent().intValue());

        return Base64.encodeToString(bb.array(), Base64.NO_WRAP);
    }

    private static byte[] toFixedLittleEndian(BigInteger v, int len) {
        byte[] be = v.toByteArray();
        byte[] le = new byte[len];
        for (int i = 0; i < len && i < be.length; i++) {
            le[i] = be[be.length - 1 - i];
        }
        return le;
    }
}
