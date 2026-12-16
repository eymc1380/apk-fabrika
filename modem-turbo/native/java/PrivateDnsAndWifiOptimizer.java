package com.erhan.modemturbo;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.os.Build;
import android.provider.Settings;
import java.net.InetAddress;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Telefon tarafındaki Android Özel DNS (DoT) durumunu okur,
 * en hızlı DNS sunucu adresini panoya hazırlar, sistem ağ ayar panelini açar
 * ve Wi-Fi bağlantı tazeleme / DNS soket ısıtma işlemlerini yürütür.
 */
public final class PrivateDnsAndWifiOptimizer {

    private PrivateDnsAndWifiOptimizer() { }

    public static JSONObject getPrivateDnsStatus(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            boolean supported = Build.VERSION.SDK_INT >= 28;
            boolean active = false;
            String serverName = "";

            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null && supported) {
                Network activeNet = cm.getActiveNetwork();
                LinkProperties lp = activeNet != null ? cm.getLinkProperties(activeNet) : null;
                if (lp != null) {
                    active = lp.isPrivateDnsActive();
                    if (lp.getPrivateDnsServerName() != null) {
                        serverName = lp.getPrivateDnsServerName();
                    }
                }
            }

            out.put("supported", supported);
            out.put("active", active);
            out.put("serverName", serverName);
            out.put("dotPresets", getDotPresets());
        } catch (Throwable e) {
            try { out.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return out;
    }

    public static JSONArray getDotPresets() {
        JSONArray arr = new JSONArray();
        try {
            arr.put(dotItem("cloudflare", "Cloudflare Turbo", "one.one.one.one", "1.1.1.1", "En düşük ping & hızlı yanıt"));
            arr.put(dotItem("adguard", "AdGuard Reklam Engelleyici", "dns.adguard-dns.com", "94.140.14.14", "Sayfaları hafifletir, reklamları keser"));
            arr.put(dotItem("google", "Google Public DNS", "dns.google", "8.8.8.8", "Yüksek kararlılık"));
            arr.put(dotItem("quad9", "Quad9 Güvenlik", "dns.quad9.net", "9.9.9.9", "Zararlı site koruması"));
        } catch (Throwable ignored) { }
        return arr;
    }

    private static JSONObject dotItem(String id, String name, String dotHost, String ipv4, String desc) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("dotHost", dotHost);
        o.put("ipv4", ipv4);
        o.put("desc", desc);
        return o;
    }

    public static String mapIpToDotHost(String dnsIdOrIp) {
        if (dnsIdOrIp == null) return "one.one.one.one";
        String v = dnsIdOrIp.trim().toLowerCase(Locale.US);
        if ("adguard".equals(v) || "94.140.14.14".equals(v)) return "dns.adguard-dns.com";
        if ("google".equals(v) || "8.8.8.8".equals(v)) return "dns.google";
        if ("quad9".equals(v) || "9.9.9.9".equals(v)) return "dns.quad9.net";
        return "one.one.one.one";
    }

    public static boolean copyText(Context ctx, String label, String text) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label, text));
                return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    public static Intent buildOpenNetworkSettingsIntent() {
        if (Build.VERSION.SDK_INT >= 29) {
            return new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY);
        }
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS);
    }

    public static Intent buildOpenPrivateDnsFallbackIntent() {
        return new Intent(Settings.ACTION_WIRELESS_SETTINGS);
    }

    /**
     * Sık kullanılan alan adlarının DNS çözümlemesini önden tazeler (soket ısındırma)
     * ve isteğe bağlı olarak Wi-Fi bağlantısını tazeler.
     */
    public static JSONObject runPhoneSideQuickOptimize(Context ctx, boolean refreshWifiLink) {
        JSONObject out = new JSONObject();
        try {
            boolean reassociated = false;
            if (refreshWifiLink) {
                reassociated = NetworkInspector.reassociateWifi(ctx);
            }
            String[] popular = new String[] {
                "google.com", "youtube.com", "cloudflare.com", "whatsapp.com", "instagram.com"
            };
            int warmed = 0;
            for (String host : popular) {
                try {
                    InetAddress.getAllByName(host);
                    warmed++;
                } catch (Throwable ignored) { }
            }
            out.put("ok", true);
            out.put("reassociated", reassociated);
            out.put("dnsWarmedCount", warmed);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }
}
