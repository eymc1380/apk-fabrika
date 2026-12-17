package com.erhan.modemturbo;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Modem kullanıcı adı/şifresi ve uygulama ayarları için Android Keystore AES-256-GCM şifreli yerel depo.
 * Kimlik bilgileri asla cihaz dışına gönderilmez.
 */
public final class LocalCryptoStore {
    private static final String PREF_NAME = "modem_turbo_prefs";
    private static final String KEY_ALIAS = "modem_turbo_aes_key_v1";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";

    private final SharedPreferences prefs;

    public LocalCryptoStore(Context ctx) {
        this.prefs = ctx.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    public void saveModemCredentials(String gatewayUrl, String brandDriver, String username, String password) {
        JSONObject existing = loadModemCredentials();
        String curPass = existing.optString("password", "");
        String nextPass = (password == null || password.isEmpty()) ? curPass : password;
        boolean keepVerified = !nextPass.isEmpty() && nextPass.equals(curPass) && existing.optBoolean("verifiedOk", false);
        saveModemCredentials(gatewayUrl, brandDriver, username, nextPass, keepVerified);
    }

    public void saveModemCredentials(String gatewayUrl, String brandDriver, String username, String password, boolean verifiedOk) {
        try {
            JSONObject existing = loadModemCredentials();
            String finalPass = (password == null || password.isEmpty()) ? existing.optString("password", "") : password;
            JSONObject obj = new JSONObject();
            obj.put("gatewayUrl", gatewayUrl == null ? "" : gatewayUrl.trim());
            obj.put("brandDriver", brandDriver == null ? "generic" : brandDriver.trim());
            obj.put("username", (username == null || username.trim().isEmpty()) ? "admin" : username.trim());
            obj.put("password", finalPass);
            obj.put("verifiedOk", !finalPass.isEmpty() && verifiedOk);
            obj.put("savedAt", System.currentTimeMillis());
            String enc = encryptString(obj.toString());
            prefs.edit().putString("modem_creds_enc", enc).commit();
        } catch (Throwable ignored) { }
    }

    public JSONObject loadModemCredentials() {
        try {
            String enc = prefs.getString("modem_creds_enc", "");
            if (enc == null || enc.isEmpty()) return new JSONObject();
            String plain = decryptString(enc);
            return new JSONObject(plain);
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    public void clearModemCredentials() {
        prefs.edit().remove("modem_creds_enc").commit();
    }

    public void saveLastSnapshot(String key, String jsonStr) {
        prefs.edit().putString("snap_" + key, jsonStr == null ? "" : jsonStr).apply();
    }

    public String loadLastSnapshot(String key) {
        return prefs.getString("snap_" + key, "");
    }

    public void appendOptimizationLog(String title, String detail, boolean ok) {
        try {
            JSONArray arr = getOptimizationLogs();
            JSONArray next = new JSONArray();
            JSONObject entry = new JSONObject();
            entry.put("ts", System.currentTimeMillis());
            entry.put("title", title);
            entry.put("detail", detail);
            entry.put("ok", ok);
            next.put(entry);
            for (int i = 0; i < Math.min(24, arr.length()); i++) {
                next.put(arr.get(i));
            }
            prefs.edit().putString("opt_logs", next.toString()).apply();
        } catch (Throwable ignored) { }
    }

    public JSONArray getOptimizationLogs() {
        try {
            String raw = prefs.getString("opt_logs", "[]");
            return new JSONArray(raw);
        } catch (Throwable ignored) {
            return new JSONArray();
        }
    }

    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(ANDROID_KEYSTORE);
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            KeyStore.Entry e = ks.getEntry(KEY_ALIAS, null);
            if (e instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) e).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build();
        kg.init(spec);
        return kg.generateKey();
    }

    private String encryptString(String plain) throws Exception {
        SecretKey key = getOrCreateKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        ByteBuffer bb = ByteBuffer.allocate(4 + iv.length + ct.length);
        bb.putInt(iv.length);
        bb.put(iv);
        bb.put(ct);
        return Base64.encodeToString(bb.array(), Base64.NO_WRAP);
    }

    private String decryptString(String b64) throws Exception {
        byte[] all = Base64.decode(b64, Base64.NO_WRAP);
        ByteBuffer bb = ByteBuffer.wrap(all);
        int ivLen = bb.getInt();
        if (ivLen <= 0 || ivLen > 32) throw new IllegalArgumentException("Invalid IV");
        byte[] iv = new byte[ivLen];
        bb.get(iv);
        byte[] ct = new byte[bb.remaining()];
        bb.get(ct);
        SecretKey key = getOrCreateKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] pt = cipher.doFinal(ct);
        return new String(pt, StandardCharsets.UTF_8);
    }
}
