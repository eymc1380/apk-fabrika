package com.erhan.modemturbo;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.DhcpInfo;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Gerçek Android Wi-Fi, Gateway, DNS ve komşu kanal yoğunluğu analiz motoru.
 */
public final class NetworkInspector {

    private NetworkInspector() { }

    public static boolean hasLocationPermission(Context ctx) {
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasNearbyWifiPermission(Context ctx) {
        if (Build.VERSION.SDK_INT < 33) return true;
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED;
    }

    public static JSONObject getNetworkSnapshot(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);

            boolean locOk = hasLocationPermission(ctx);
            boolean nearbyOk = hasNearbyWifiPermission(ctx);
            out.put("locationPermGranted", locOk);
            out.put("nearbyPermGranted", nearbyOk);
            out.put("canScanChannels", locOk);

            Network wifiNet = null;
            Network activeNet = cm != null ? cm.getActiveNetwork() : null;
            NetworkCapabilities activeCaps = (cm != null && activeNet != null) ? cm.getNetworkCapabilities(activeNet) : null;

            boolean connectedWifi = activeCaps != null && activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean connectedCell = activeCaps != null && activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
            boolean connectedEth = activeCaps != null && activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);

            // VPN aktifken activeNetwork VPN olabilir; altta Wi-Fi ağı varsa bul
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        wifiNet = n;
                        connectedWifi = true;
                        break;
                    }
                }
            }
            if (wifiNet == null && connectedWifi) {
                wifiNet = activeNet;
            }

            String transportLabel = connectedWifi ? "Wi-Fi"
                : (connectedEth ? "Ethernet" : (connectedCell ? "Mobil Veri" : "Bağlı Değil"));
            out.put("connectedWifi", connectedWifi);
            out.put("connectedInternet", activeCaps != null && activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            out.put("transportLabel", transportLabel);
            out.put("vpnActive", activeCaps != null && activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));

            String localIp = "";
            String gatewayIp = "";
            int prefixLen = 24;
            int mtu = 1500;
            JSONArray dnsArr = new JSONArray();
            boolean ipv6Supported = false;

            LinkProperties lp = (cm != null && wifiNet != null)
                ? cm.getLinkProperties(wifiNet)
                : (cm != null && activeNet != null ? cm.getLinkProperties(activeNet) : null);

            if (lp != null) {
                if (Build.VERSION.SDK_INT >= 29 && lp.getMtu() > 0) {
                    mtu = lp.getMtu();
                }
                for (LinkAddress la : lp.getLinkAddresses()) {
                    InetAddress addr = la.getAddress();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        localIp = addr.getHostAddress();
                        prefixLen = la.getPrefixLength();
                    } else if (!(addr instanceof Inet4Address) && !addr.isLinkLocalAddress() && !addr.isLoopbackAddress()) {
                        ipv6Supported = true;
                    }
                }
                for (RouteInfo ri : lp.getRoutes()) {
                    if (ri.isDefaultRoute() && ri.getGateway() instanceof Inet4Address) {
                        String gw = ri.getGateway().getHostAddress();
                        if (gw != null && !"0.0.0.0".equals(gw)) {
                            gatewayIp = gw;
                            break;
                        }
                    }
                }
                for (InetAddress dns : lp.getDnsServers()) {
                    if (dns != null && dns.getHostAddress() != null) {
                        dnsArr.put(dns.getHostAddress());
                    }
                }
            }

            // Yedek DhcpInfo & NetworkInterface taraması
            if (wm != null) {
                @SuppressWarnings("deprecation")
                DhcpInfo dhcp = wm.getDhcpInfo();
                if (dhcp != null) {
                    if (gatewayIp.isEmpty() && dhcp.gateway != 0) gatewayIp = intToIp(dhcp.gateway);
                    if (localIp.isEmpty() && dhcp.ipAddress != 0) localIp = intToIp(dhcp.ipAddress);
                    if (dnsArr.length() == 0) {
                        if (dhcp.dns1 != 0) dnsArr.put(intToIp(dhcp.dns1));
                        if (dhcp.dns2 != 0) dnsArr.put(intToIp(dhcp.dns2));
                    }
                }
            }

            if (localIp.isEmpty()) {
                localIp = findLocalIpv4Fallback();
            }
            if (gatewayIp.isEmpty() && !localIp.isEmpty()) {
                int lastDot = localIp.lastIndexOf('.');
                if (lastDot > 0) gatewayIp = localIp.substring(0, lastDot) + ".1";
            }

            out.put("localIp", localIp);
            out.put("gatewayIp", gatewayIp);
            out.put("prefixLength", prefixLen);
            out.put("dnsServers", dnsArr);
            out.put("mtu", mtu);
            out.put("ipv6Supported", ipv6Supported);

            // Wi-Fi bağlantı metrikleri
            String ssid = "";
            String bssid = "";
            int rssi = -127;
            int signalPct = 0;
            int freq = 0;
            int channel = 0;
            String band = "-";
            int linkMbps = 0;
            int rxMbps = 0;
            int txMbps = 0;
            String wifiStd = "Bilinmiyor";
            boolean supports5Ghz = wm != null && wm.is5GHzBandSupported();
            boolean supports6Ghz = wm != null && Build.VERSION.SDK_INT >= 30 && wm.is6GHzBandSupported();

            if (wm != null && connectedWifi) {
                @SuppressWarnings("deprecation")
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    String rawSsid = wi.getSSID();
                    if (rawSsid != null && !"<unknown ssid>".equalsIgnoreCase(rawSsid)) {
                        ssid = rawSsid.replaceAll("^\"|\"$", "");
                    }
                    String rawBssid = wi.getBSSID();
                    if (rawBssid != null && !"02:00:00:00:00:00".equals(rawBssid)) {
                        bssid = rawBssid.toUpperCase(Locale.US);
                    }
                    rssi = wi.getRssi();
                    if (rssi > -120 && rssi < 0) {
                        signalPct = Math.max(0, Math.min(100, Math.round((rssi + 95f) * 100f / 55f)));
                    }
                    freq = wi.getFrequency();
                    channel = freqToChannel(freq);
                    band = freqToBand(freq);
                    linkMbps = wi.getLinkSpeed();
                    if (Build.VERSION.SDK_INT >= 29) {
                        rxMbps = wi.getRxLinkSpeedMbps();
                        txMbps = wi.getTxLinkSpeedMbps();
                    }
                    if (Build.VERSION.SDK_INT >= 30) {
                        wifiStd = mapWifiStandard(wi.getWifiStandard());
                    }
                }
            }

            if (ssid.isEmpty()) {
                ssid = connectedWifi ? (locOk ? "Wi-Fi Ağı" : "Wi-Fi (İsim için konum izni)") : transportLabel;
            }

            out.put("ssid", ssid);
            out.put("bssid", bssid);
            out.put("rssiDbm", rssi);
            out.put("signalPct", signalPct);
            out.put("frequencyMhz", freq);
            out.put("channel", channel);
            out.put("band", band);
            out.put("linkSpeedMbps", linkMbps);
            out.put("rxLinkMbps", rxMbps);
            out.put("txLinkMbps", txMbps);
            out.put("wifiStandard", wifiStd);
            out.put("supports5Ghz", supports5Ghz);
            out.put("supports6Ghz", supports6Ghz);

            // Teşhis uyarıları
            JSONArray hints = new JSONArray();
            if (connectedWifi) {
                if ("2.4 GHz".equals(band) && supports5Ghz) {
                    hints.put(makeHint("warn",
                        "2.4 GHz Bandındasınız",
                        "Telefonunuz şu an daha kalabalık 2.4 GHz bandında bağlı. Modeminiz 5 GHz destekliyorsa 5 GHz SSID'ye geçmek hızı ciddi ölçüde artırır."));
                } else if ("5 GHz".equals(band) && channel >= 52 && channel <= 144) {
                    hints.put(makeHint("warn",
                        "5 GHz DFS Radar Kanalı (Kanal " + channel + ")",
                        "52–144 arası kanallar radar kontrolü nedeniyle anlık takılma veya kopma yapabilir. Modemden DFS dışı 36, 40, 44 veya 48 kanallarını seçmek daha kararlıdır."));
                }
                if (rssi > -120 && rssi < -72) {
                    hints.put(makeHint("warn",
                        "Wi-Fi Sinyali Zayıf (" + rssi + " dBm)",
                        "Modem ile aranızda duvar veya mesafe var. 5 GHz menzil dışında kalıyorsanız 2.4 GHz + boş kanal seçimi daha kararlı olur."));
                } else if (rssi >= -60) {
                    hints.put(makeHint("ok",
                        "Sinyal Kalitesi Güçlü (" + rssi + " dBm)",
                        linkMbps >= 400
                            ? ("Modemle Wi-Fi bağlantınız (" + linkMbps + " Mbps) zaten çok hızlı; yavaşlık varsa DNS gecikmesi, Bufferbloat veya İSS hattı belirleyicidir.")
                            : "Modemle fiziksel sinyal bağlantınız yüksek hız için uygun."));
                }
                if (linkMbps > 0 && linkMbps < 65) {
                    hints.put(makeHint("warn",
                        "Düşük Bağlantı Hızı (" + linkMbps + " Mbps)",
                        "Kanal çakışması veya 20 MHz dar kanal genişliği bağlantı hızını sınırlıyor olabilir."));
                }
            } else {
                hints.put(makeHint("info",
                    "Ev Wi-Fi Ağına Bağlı Değilsiniz",
                    "Modem analizi ve kanal optimizasyonu için ev Wi-Fi ağınıza bağlanın; yine de DNS Hızlandırıcı mobil veride de çalışır."));
            }
            out.put("hints", hints);
        } catch (Throwable e) {
            try { out.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return out;
    }

    public static JSONObject scanWifiChannels(Context ctx, boolean triggerActiveScan) {
        JSONObject out = new JSONObject();
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            boolean locOk = hasLocationPermission(ctx);
            out.put("permissionGranted", locOk);
            if (wm == null) {
                out.put("ok", false);
                out.put("error", "Wi-Fi servisi kullanılamıyor.");
                return out;
            }
            if (!locOk) {
                out.put("ok", false);
                out.put("needsPermission", true);
                out.put("error", "Çevredeki Wi-Fi kanallarını ölçmek için Konum izni gereklidir.");
                return out;
            }

            if (triggerActiveScan) {
                try {
                    @SuppressWarnings("deprecation")
                    boolean started = wm.startScan();
                    out.put("activeScanTriggered", started);
                    if (started) {
                        Thread.sleep(650);
                    }
                } catch (Throwable ignored) { }
            }

            @SuppressWarnings("deprecation")
            WifiInfo currentInfo = wm.getConnectionInfo();
            String currentBssid = currentInfo != null && currentInfo.getBSSID() != null
                ? currentInfo.getBSSID().toUpperCase(Locale.US) : "";
            int currentFreq = currentInfo != null ? currentInfo.getFrequency() : 0;
            int currentCh = freqToChannel(currentFreq);
            String currentBand = freqToBand(currentFreq);

            List<ScanResult> results = wm.getScanResults();
            if (results == null) results = Collections.emptyList();

            // 2.4 GHz kanalları (1..13) çakışma ağırlıklı hesap
            double[] load24 = new double[14];
            int[] exactCount24 = new int[14];

            int[] channels5 = new int[] { 36, 40, 44, 48, 52, 56, 60, 64, 100, 104, 108, 112, 116, 132, 136, 140, 149, 153, 157, 161, 165 };
            Map<Integer, Double> load5 = new HashMap<>();
            Map<Integer, Integer> exactCount5 = new HashMap<>();
            for (int ch5 : channels5) {
                load5.put(ch5, 0.0);
                exactCount5.put(ch5, 0);
            }

            List<ScanResult> sorted = new ArrayList<>(results);
            Collections.sort(sorted, (a, b) -> Integer.compare(b.level, a.level));

            JSONArray neighbors = new JSONArray();
            int count24 = 0;
            int count5 = 0;

            for (ScanResult sr : sorted) {
                if (sr == null) continue;
                String srBssid = sr.BSSID != null ? sr.BSSID.toUpperCase(Locale.US) : "";
                boolean isCurrent = !currentBssid.isEmpty() && currentBssid.equals(srBssid);
                int ch = freqToChannel(sr.frequency);
                String band = freqToBand(sr.frequency);
                // Sinyal gücü ne kadar yüksekse kanal o kadar meşgul edilir
                double weight = Math.max(0.15, Math.min(1.5, (sr.level + 100.0) / 40.0));

                if (!isCurrent) {
                    if (ch >= 1 && ch <= 13) {
                        count24++;
                        exactCount24[ch]++;
                        for (int c = 1; c <= 13; c++) {
                            int dist = Math.abs(c - ch);
                            double overlap = 0.0;
                            if (dist == 0) overlap = 1.0;
                            else if (dist == 1) overlap = 0.78;
                            else if (dist == 2) overlap = 0.52;
                            else if (dist == 3) overlap = 0.28;
                            else if (dist == 4) overlap = 0.12;
                            load24[c] += weight * overlap;
                        }
                    } else if (ch >= 36 && ch <= 165) {
                        count5++;
                        if (exactCount5.containsKey(ch)) {
                            exactCount5.put(ch, exactCount5.get(ch) + 1);
                            load5.put(ch, load5.get(ch) + weight);
                        }
                    }
                }

                if (neighbors.length() < 20) {
                    JSONObject nb = new JSONObject();
                    String sName = sr.SSID != null && !sr.SSID.isEmpty() ? sr.SSID : "(Gizli Ağ)";
                    nb.put("ssid", sName);
                    nb.put("bssid", srBssid);
                    nb.put("rssi", sr.level);
                    nb.put("frequency", sr.frequency);
                    nb.put("channel", ch);
                    nb.put("band", band);
                    nb.put("isCurrent", isCurrent);
                    nb.put("widthMhz", mapChannelWidth(sr));
                    neighbors.put(nb);
                }
            }

            // En boş 2.4 GHz kanalı: 1, 6, 11 (çakışmasız altın üçlü) arasından seç
            int[] preferred24 = new int[] { 1, 6, 11 };
            int best24 = 6;
            double bestLoad24 = Double.MAX_VALUE;
            for (int c : preferred24) {
                if (load24[c] < bestLoad24) {
                    bestLoad24 = load24[c];
                    best24 = c;
                }
            }

            // En boş 5 GHz kanalı: DFS olmayanlar (36, 40, 44, 48, 149..161) öncelikli
            int[] nonDfs5 = new int[] { 36, 40, 44, 48, 149, 153, 157, 161 };
            int best5 = 36;
            double bestLoad5 = Double.MAX_VALUE;
            for (int c : nonDfs5) {
                double l = load5.containsKey(c) ? load5.get(c) : 0.0;
                if (l < bestLoad5) {
                    bestLoad5 = l;
                    best5 = c;
                }
            }

            JSONArray bars24 = new JSONArray();
            for (int c = 1; c <= 13; c++) {
                int pct = (int) Math.min(100, Math.round(load24[c] * 22.0));
                JSONObject b = new JSONObject();
                b.put("channel", c);
                b.put("apCount", exactCount24[c]);
                b.put("congestionPct", pct);
                b.put("isCurrent", "2.4 GHz".equals(currentBand) && currentCh == c);
                b.put("isRecommended", c == best24);
                b.put("isNonOverlapping", c == 1 || c == 6 || c == 11);
                bars24.put(b);
            }

            JSONArray bars5 = new JSONArray();
            for (int c : channels5) {
                double l = load5.get(c);
                int pct = (int) Math.min(100, Math.round(l * 30.0));
                JSONObject b = new JSONObject();
                b.put("channel", c);
                b.put("apCount", exactCount5.get(c));
                b.put("congestionPct", pct);
                b.put("isCurrent", "5 GHz".equals(currentBand) && currentCh == c);
                b.put("isRecommended", c == best5);
                b.put("isDfs", (c >= 52 && c <= 144));
                bars5.put(b);
            }

            int curCong24 = (currentCh >= 1 && currentCh <= 13)
                ? (int) Math.min(100, Math.round(load24[currentCh] * 22.0)) : 0;
            int bestCong24 = (int) Math.min(100, Math.round(bestLoad24 * 22.0));
            int curCong5 = load5.containsKey(currentCh)
                ? (int) Math.min(100, Math.round(load5.get(currentCh) * 30.0)) : 0;
            int bestCong5 = (int) Math.min(100, Math.round(bestLoad5 * 30.0));

            out.put("ok", true);
            out.put("currentBand", currentBand);
            out.put("currentChannel", currentCh);
            out.put("currentCongestionPct", "5 GHz".equals(currentBand) ? curCong5 : curCong24);
            out.put("bestChannel24", best24);
            out.put("bestCongestion24Pct", bestCong24);
            out.put("bestChannel5", best5);
            out.put("bestCongestion5Pct", bestCong5);
            out.put("totalNeighbors", count24 + count5);
            out.put("count24", count24);
            out.put("count5", count5);
            out.put("bars24", bars24);
            out.put("bars5", bars5);
            out.put("neighbors", neighbors);

            String summary;
            if ("2.4 GHz".equals(currentBand)) {
                if (currentCh == best24 && curCong24 <= 25) {
                    summary = "2.4 GHz Kanal " + currentCh + " zaten en temiz kanallardan biri (%" + curCong24 + " yoğunluk).";
                } else {
                    summary = "Kanal " + currentCh + " %" + curCong24 + " yoğun; en temiz 2.4 GHz kanalı Kanal " + best24 + " (%" + bestCong24 + ").";
                }
            } else if ("5 GHz".equals(currentBand)) {
                summary = "5 GHz Kanal " + currentCh + " aktif (%" + curCong5 + " yoğunluk). En boş DFS-dışı kanal: " + best5 + ".";
            } else {
                summary = "Önerilen en temiz kanallar: 2.4 GHz → Kanal " + best24 + ", 5 GHz → Kanal " + best5 + ".";
            }
            out.put("summary", summary);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    public static boolean reassociateWifi(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    for (Network n : cm.getAllNetworks()) {
                        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                        if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                            cm.reportNetworkConnectivity(n, true);
                            return true;
                        }
                    }
                }
                return false;
            }
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                @SuppressWarnings("deprecation")
                boolean ok = wm.reassociate();
                return ok;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static JSONObject makeHint(String level, String title, String detail) throws Exception {
        JSONObject h = new JSONObject();
        h.put("level", level);
        h.put("title", title);
        h.put("detail", detail);
        return h;
    }

    public static int freqToChannel(int freq) {
        if (freq == 2484) return 14;
        if (freq >= 2412 && freq <= 2472) return (freq - 2412) / 5 + 1;
        if (freq >= 5180 && freq <= 5865) return (freq - 5180) / 5 + 36;
        if (freq >= 5955 && freq <= 7115) return (freq - 5955) / 5 + 1;
        return 0;
    }

    public static String freqToBand(int freq) {
        if (freq >= 2400 && freq <= 2500) return "2.4 GHz";
        if (freq >= 4900 && freq <= 5900) return "5 GHz";
        if (freq >= 5925 && freq <= 7125) return "6 GHz";
        return "-";
    }

    private static String mapWifiStandard(int std) {
        switch (std) {
            case 4: return "Wi-Fi 4 (802.11n)";
            case 5: return "Wi-Fi 5 (802.11ac)";
            case 6: return "Wi-Fi 6 (802.11ax)";
            case 7: return "Wi-Fi 6E";
            case 8: return "Wi-Fi 7 (802.11be)";
            case 1: return "Wi-Fi 1/2/3 (Legacy)";
            default: return "Wi-Fi";
        }
    }

    private static int mapChannelWidth(ScanResult sr) {
        if (Build.VERSION.SDK_INT < 23) return 20;
        switch (sr.channelWidth) {
            case ScanResult.CHANNEL_WIDTH_40MHZ: return 40;
            case ScanResult.CHANNEL_WIDTH_80MHZ: return 80;
            case ScanResult.CHANNEL_WIDTH_160MHZ: return 160;
            case ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ: return 160;
            default: return 20;
        }
    }

    private static String intToIp(int i) {
        return (i & 0xFF) + "." + ((i >> 8) & 0xFF) + "." + ((i >> 16) & 0xFF) + "." + ((i >> 24) & 0xFF);
    }

    private static String findLocalIpv4Fallback() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() != null ? ni.getName().toLowerCase(Locale.US) : "";
                if (name.contains("tun") || name.contains("rmnet") || name.contains("dummy")) continue;
                for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                    if (ia.getAddress() instanceof Inet4Address && !ia.getAddress().isLoopbackAddress()) {
                        return ia.getAddress().getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) { }
        return "";
    }
}
