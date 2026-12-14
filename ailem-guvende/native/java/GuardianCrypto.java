package com.erhan.ailemguvende;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;

/**
 * Ailem Güvende kriptografik yardımcıları:
 * - PBKDF2-HMAC-SHA256 ile Ana Şifre doğrulama ve anahtar türetme
 * - Komut dosyaları (talimat.json) için HMAC-SHA256 imza ve sahtecilik koruması
 * - İnternet tüneli için AES-256-GCM uçtan uca şifreleme
 * - Çevrimdışı 8 haneli süreli kurtarma / erken açma kodu üretme ve doğrulama
 */
public final class GuardianCrypto {
    private static final int PBKDF2_ITERATIONS = 12000;
    private static final int GCM_TAG_BITS = 128;
    private static final int GCM_IV_LEN = 12;
    private static final SecureRandom RNG = new SecureRandom();

    private GuardianCrypto() { }

    public static class DerivedFamilyKeys {
        public String familyId;
        public String aesKeyB64;
        public String hmacKeyB64;
        public String topicPrefix;
    }

    public static String normalizeFamilyId(String familyId) {
        if (familyId == null) return "";
        return familyId.trim().toUpperCase(Locale.US).replaceAll("\\s+", "");
    }

    public static String generateFamilyId() {
        int p1 = 1000 + RNG.nextInt(9000);
        int p2 = 1000 + RNG.nextInt(9000);
        return "AG-" + p1 + "-" + p2;
    }

    public static String randomSaltB64() {
        byte[] b = new byte[16];
        RNG.nextBytes(b);
        return Base64.encodeToString(b, Base64.NO_WRAP);
    }

    public static String hashPassword(String password, String saltB64) {
        if (password == null) password = "";
        byte[] salt = Base64.decode(saltB64, Base64.NO_WRAP);
        byte[] dk = pbkdf2HmacSha256(password.toCharArray(), salt, PBKDF2_ITERATIONS, 32);
        return Base64.encodeToString(dk, Base64.NO_WRAP);
    }

    public static boolean verifyPassword(String enteredPassword, String saltB64, String expectedHashB64) {
        if (enteredPassword == null || saltB64 == null || expectedHashB64 == null || expectedHashB64.isEmpty()) {
            return false;
        }
        String calc = hashPassword(enteredPassword, saltB64);
        return constantTimeEquals(calc, expectedHashB64);
    }

    public static String hashAppPin(String familyId, String pin) {
        if (pin == null || pin.trim().isEmpty()) return "";
        String normFam = normalizeFamilyId(familyId);
        return sha256Hex("AG-APPPIN|" + normFam + "|" + pin.trim());
    }

    public static boolean verifyAppPin(String familyId, String enteredPin, String expectedPinHash) {
        if (enteredPin == null || expectedPinHash == null || expectedPinHash.isEmpty()) return false;
        String calc = hashAppPin(familyId, enteredPin);
        return constantTimeEquals(calc, expectedPinHash);
    }

    public static DerivedFamilyKeys deriveFamilyKeys(String familyId, String masterPassword) {
        String normFam = normalizeFamilyId(familyId);
        String pass = masterPassword == null ? "" : masterPassword;
        byte[] salt = ("AGv1|" + normFam).getBytes(StandardCharsets.UTF_8);
        byte[] dk = pbkdf2HmacSha256(pass.toCharArray(), salt, PBKDF2_ITERATIONS, 64);

        byte[] aes = new byte[32];
        byte[] hmac = new byte[32];
        System.arraycopy(dk, 0, aes, 0, 32);
        System.arraycopy(dk, 32, hmac, 0, 32);

        DerivedFamilyKeys res = new DerivedFamilyKeys();
        res.familyId = normFam;
        res.aesKeyB64 = Base64.encodeToString(aes, Base64.NO_WRAP);
        res.hmacKeyB64 = Base64.encodeToString(hmac, Base64.NO_WRAP);
        res.topicPrefix = "ag-" + sha256Hex("AG-TOPIC|" + normFam + "|" + res.hmacKeyB64).substring(0, 22);
        return res;
    }

    public static JSONObject createSignedCommand(
            String familyId,
            String hmacKeyB64,
            String fromDeviceId,
            String fromDeviceName,
            String targetDeviceId,
            String cmd,
            JSONObject params,
            long seq) throws Exception {
        String normFam = normalizeFamilyId(familyId);
        String commandId = java.util.UUID.randomUUID().toString();
        long issuedAt = System.currentTimeMillis();
        String target = (targetDeviceId == null || targetDeviceId.trim().isEmpty()) ? "ALL" : targetDeviceId.trim();
        String paramsJson = params == null ? "{}" : params.toString();

        String canonical = normFam + "\n" + target + "\n" + commandId + "\n" + seq + "\n" + issuedAt + "\n" + cmd + "\n" + paramsJson;
        String sig = hmacSha256B64Url(hmacKeyB64, canonical);

        JSONObject env = new JSONObject();
        env.put("v", 1);
        env.put("familyId", normFam);
        env.put("fromDeviceId", fromDeviceId == null ? "" : fromDeviceId);
        env.put("fromDeviceName", fromDeviceName == null ? "Ana Cihaz" : fromDeviceName);
        env.put("targetDeviceId", target);
        env.put("commandId", commandId);
        env.put("seq", seq);
        env.put("issuedAt", issuedAt);
        env.put("cmd", cmd);
        env.put("paramsJson", paramsJson);
        env.put("hmac", sig);
        return env;
    }

    public static boolean verifySignedCommand(JSONObject env, String expectedFamilyId, String hmacKeyB64) {
        if (env == null || hmacKeyB64 == null || hmacKeyB64.isEmpty()) return false;
        try {
            String fam = normalizeFamilyId(env.optString("familyId", ""));
            if (!fam.equals(normalizeFamilyId(expectedFamilyId))) return false;
            String target = env.optString("targetDeviceId", "");
            String commandId = env.optString("commandId", "");
            long seq = env.optLong("seq", -1);
            long issuedAt = env.optLong("issuedAt", -1);
            String cmd = env.optString("cmd", "");
            String paramsJson = env.optString("paramsJson", "{}");
            String providedHmac = env.optString("hmac", "");
            if (commandId.isEmpty() || cmd.isEmpty() || seq < 0 || issuedAt <= 0 || providedHmac.isEmpty()) {
                return false;
            }
            String canonical = fam + "\n" + target + "\n" + commandId + "\n" + seq + "\n" + issuedAt + "\n" + cmd + "\n" + paramsJson;
            String expectedHmac = hmacSha256B64Url(hmacKeyB64, canonical);
            return constantTimeEquals(providedHmac, expectedHmac);
        } catch (Exception e) {
            return false;
        }
    }

    public static String signPayloadString(String hmacKeyB64, String rawJson) {
        try {
            return hmacSha256B64Url(hmacKeyB64, rawJson == null ? "" : rawJson);
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean verifyPayloadString(String hmacKeyB64, String rawJson, String sig) {
        if (hmacKeyB64 == null || hmacKeyB64.isEmpty() || sig == null || sig.isEmpty()) return false;
        String expected = signPayloadString(hmacKeyB64, rawJson);
        return constantTimeEquals(expected, sig);
    }

    public static String encryptAesGcm(String plaintext, String aesKeyB64) throws Exception {
        byte[] key = Base64.decode(aesKeyB64, Base64.NO_WRAP);
        byte[] iv = new byte[GCM_IV_LEN];
        RNG.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] ct = cipher.doFinal((plaintext == null ? "" : plaintext).getBytes(StandardCharsets.UTF_8));
        byte[] out = new byte[GCM_IV_LEN + ct.length];
        System.arraycopy(iv, 0, out, 0, GCM_IV_LEN);
        System.arraycopy(ct, 0, out, GCM_IV_LEN, ct.length);
        return "AG1." + Base64.encodeToString(out, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    public static String decryptAesGcm(String token, String aesKeyB64) throws Exception {
        if (token == null || !token.startsWith("AG1.")) {
            throw new IllegalArgumentException("Geçersiz şifreli paket");
        }
        byte[] raw = Base64.decode(token.substring(4), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        if (raw.length <= GCM_IV_LEN + 16) {
            throw new IllegalArgumentException("Eksik şifreli veri");
        }
        byte[] iv = new byte[GCM_IV_LEN];
        byte[] ct = new byte[raw.length - GCM_IV_LEN];
        System.arraycopy(raw, 0, iv, 0, GCM_IV_LEN);
        System.arraycopy(raw, GCM_IV_LEN, ct, 0, ct.length);

        byte[] key = Base64.decode(aesKeyB64, Base64.NO_WRAP);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(GCM_TAG_BITS, iv));
        byte[] pt = cipher.doFinal(ct);
        return new String(pt, StandardCharsets.UTF_8);
    }

    /**
     * Çevrimdışı 8 haneli tek kullanımlık açma/süre kodu.
     * optionIdx:
     *   0 = Ekran kilidini tamamen aç
     *   1 = 15 dk geçici aç
     *   2 = 30 dk geçici aç
     *   3 = 60 dk geçici aç
     *   4 = 120 dk geçici aç
     *   5 = Tüm uygulama şifrelerini 30 dk çöz
     */
    public static String generateOfflineCode(String familyId, String hmacKeyB64, int optionIdx, long epochMs) {
        if (optionIdx < 0 || optionIdx > 9 || hmacKeyB64 == null || hmacKeyB64.isEmpty()) return "";
        try {
            long slot = epochMs / (10L * 60L * 1000L);
            String msg = "OFFLINE|" + normalizeFamilyId(familyId) + "|" + slot + "|" + optionIdx;
            byte[] key = Base64.decode(hmacKeyB64, Base64.NO_WRAP);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] digest = mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
            int num = ((digest[0] & 0x7F) << 24)
                    | ((digest[1] & 0xFF) << 16)
                    | ((digest[2] & 0xFF) << 8)
                    | (digest[3] & 0xFF);
            int seven = num % 10000000;
            return optionIdx + String.format(Locale.US, "%07d", seven);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * Girilen 8 haneli çevrimdışı kodu ±1 zaman penceresinde doğrular.
     * Geçerliyse optionIdx (0..5), geçersizse -1 döner.
     */
    public static int verifyOfflineCode(String familyId, String hmacKeyB64, String code) {
        if (code == null) return -1;
        String clean = code.replaceAll("[^0-9]", "");
        if (clean.length() != 8) return -1;
        int opt = clean.charAt(0) - '0';
        if (opt < 0 || opt > 5) return -1;
        long now = System.currentTimeMillis();
        for (int delta = -1; delta <= 1; delta++) {
            String candidate = generateOfflineCode(familyId, hmacKeyB64, opt, now + delta * 10L * 60L * 1000L);
            if (constantTimeEquals(clean, candidate)) {
                return opt;
            }
        }
        return -1;
    }

    public static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] b = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            return bytesToHex(b);
        } catch (Exception e) {
            return "";
        }
    }

    public static String sha256Hex(byte[] input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return bytesToHex(md.digest(input == null ? new byte[0] : input));
        } catch (Exception e) {
            return "";
        }
    }

    private static String hmacSha256B64Url(String hmacKeyB64, String msg) throws Exception {
        byte[] key = Base64.decode(hmacKeyB64, Base64.NO_WRAP);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        byte[] res = mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(res, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    /**
     * Tüm Android sürümlerinde (API 24+) birebir aynı sonucu veren RFC 2898 PBKDF2-HMAC-SHA256.
     */
    private static byte[] pbkdf2HmacSha256(char[] password, byte[] salt, int iterations, int dkLen) {
        try {
            byte[] passBytes = new String(password).getBytes(StandardCharsets.UTF_8);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(passBytes, "HmacSHA256"));
            int hLen = 32;
            int l = (dkLen + hLen - 1) / hLen;
            byte[] out = new byte[l * hLen];
            byte[] blockIndex = new byte[4];
            for (int i = 1; i <= l; i++) {
                blockIndex[0] = (byte) (i >>> 24);
                blockIndex[1] = (byte) (i >>> 16);
                blockIndex[2] = (byte) (i >>> 8);
                blockIndex[3] = (byte) i;

                mac.reset();
                mac.update(salt);
                mac.update(blockIndex);
                byte[] u = mac.doFinal();
                byte[] t = new byte[hLen];
                System.arraycopy(u, 0, t, 0, hLen);

                for (int c = 2; c <= iterations; c++) {
                    mac.reset();
                    u = mac.doFinal(u);
                    for (int k = 0; k < hLen; k++) {
                        t[k] ^= u[k];
                    }
                }
                System.arraycopy(t, 0, out, (i - 1) * hLen, hLen);
            }
            byte[] trimmed = new byte[dkLen];
            System.arraycopy(out, 0, trimmed, 0, dkLen);
            return trimmed;
        } catch (Exception e) {
            throw new RuntimeException("PBKDF2 hatası", e);
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        if (x.length != y.length) return false;
        int diff = 0;
        for (int i = 0; i < x.length; i++) {
            diff |= x[i] ^ y[i];
        }
        return diff == 0;
    }

    private static String bytesToHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte value : b) {
            sb.append(Character.forDigit((value >> 4) & 0xF, 16));
            sb.append(Character.forDigit(value & 0xF, 16));
        }
        return sb.toString();
    }

    public static java.security.KeyPair generateEcdhKeyPair() throws Exception {
        java.security.KeyPairGenerator kpg = java.security.KeyPairGenerator.getInstance("EC");
        kpg.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"), RNG);
        return kpg.generateKeyPair();
    }

    public static String deriveEcdhAesKeyB64(
            java.security.PrivateKey localPrivate,
            String peerPublicX509B64,
            String pairPin) throws Exception {
        byte[] peerBytes = Base64.decode(peerPublicX509B64, Base64.NO_WRAP);
        java.security.KeyFactory kf = java.security.KeyFactory.getInstance("EC");
        java.security.PublicKey peerPub = kf.generatePublic(new java.security.spec.X509EncodedKeySpec(peerBytes));

        javax.crypto.KeyAgreement ka = javax.crypto.KeyAgreement.getInstance("ECDH");
        ka.init(localPrivate);
        ka.doPhase(peerPub, true);
        byte[] secret = ka.generateSecret();

        MessageDigest md = MessageDigest.getInstance("SHA-256");
        md.update(("AG-PAIR|" + (pairPin == null ? "" : pairPin) + "|").getBytes(StandardCharsets.UTF_8));
        md.update(secret);
        byte[] aesKey = md.digest();
        return Base64.encodeToString(aesKey, Base64.NO_WRAP);
    }

    public static String generateFourDigitPin() {
        return String.format(Locale.US, "%04d", 1000 + RNG.nextInt(9000));
    }
}
