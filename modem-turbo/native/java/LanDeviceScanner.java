package com.erhan.modemturbo;

import java.io.BufferedReader;
import java.io.FileReader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Yerel ağdaki (/24) aktif cihazları keşfeden tarayıcı.
 */
public final class LanDeviceScanner {

    private LanDeviceScanner() { }

    public static JSONObject scanSubnet(String localIp, String gatewayIp) {
        JSONObject out = new JSONObject();
        try {
            String baseIp = !localIp.isEmpty() ? localIp : gatewayIp;
            int dot = baseIp.lastIndexOf('.');
            if (dot <= 0) {
                out.put("ok", false);
                out.put("error", "Yerel Wi-Fi IP adresi alınamadı.");
                return out;
            }
            String prefix = baseIp.substring(0, dot + 1);

            ExecutorService pool = Executors.newFixedThreadPool(28);
            List<Callable<JSONObject>> tasks = new ArrayList<>();
            for (int host = 1; host <= 254; host++) {
                final String ip = prefix + host;
                tasks.add(() -> probeHost(ip, ip.equals(localIp), ip.equals(gatewayIp)));
            }

            List<Future<JSONObject>> futures = pool.invokeAll(tasks);
            pool.shutdown();

            Map<String, String> arpMacs = readArpMacMap();
            List<JSONObject> devices = new ArrayList<>();
            for (Future<JSONObject> f : futures) {
                try {
                    JSONObject dev = f.get();
                    if (dev != null) {
                        String ip = dev.optString("ip");
                        String mac = arpMacs.getOrDefault(ip, "");
                        dev.put("mac", mac);
                        if (!mac.isEmpty() && dev.optString("vendor").isEmpty()) {
                            dev.put("vendor", lookupOuiVendor(mac));
                        }
                        devices.add(dev);
                    }
                } catch (Throwable ignored) { }
            }

            Collections.sort(devices, (a, b) -> {
                if (a.optBoolean("isGateway") != b.optBoolean("isGateway")) {
                    return a.optBoolean("isGateway") ? -1 : 1;
                }
                if (a.optBoolean("isSelf") != b.optBoolean("isSelf")) {
                    return a.optBoolean("isSelf") ? -1 : 1;
                }
                return compareIp(a.optString("ip"), b.optString("ip"));
            });

            JSONArray arr = new JSONArray();
            for (JSONObject d : devices) arr.put(d);

            out.put("ok", true);
            out.put("subnet", prefix + "0/24");
            out.put("count", arr.length());
            out.put("devices", arr);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static JSONObject probeHost(String ip, boolean isSelf, boolean isGateway) {
        try {
            if (isSelf) {
                JSONObject self = new JSONObject();
                self.put("ip", ip);
                self.put("isSelf", true);
                self.put("isGateway", false);
                self.put("name", "Bu Telefon");
                self.put("type", "phone");
                self.put("vendor", android.os.Build.MANUFACTURER);
                self.put("rttMs", 0);
                return self;
            }

            // Hafif UDP dokunuşu (ARP tablosunu uyandırmak için)
            try (DatagramSocket ds = new DatagramSocket()) {
                byte[] b = new byte[] { 0 };
                ds.send(new DatagramPacket(b, 1, InetAddress.getByName(ip), 5353));
            } catch (Throwable ignored) { }

            int[] ports = new int[] { 80, 443, 62078, 8008, 8080, 445, 22, 554, 53 };
            List<Integer> openPorts = new ArrayList<>();
            long bestRtt = -1;
            for (int p : ports) {
                try (Socket s = new Socket()) {
                    long t0 = System.nanoTime();
                    s.connect(new InetSocketAddress(ip, p), 140);
                    long rtt = Math.round((System.nanoTime() - t0) / 1e6);
                    if (bestRtt < 0 || rtt < bestRtt) bestRtt = rtt;
                    openPorts.add(p);
                    if (!isGateway && openPorts.size() >= 2) break;
                } catch (Throwable ignored) { }
            }

            boolean reachable = !openPorts.isEmpty();
            if (!reachable) {
                try {
                    InetAddress addr = InetAddress.getByName(ip);
                    long t0 = System.nanoTime();
                    if (addr.isReachable(160)) {
                        reachable = true;
                        bestRtt = Math.round((System.nanoTime() - t0) / 1e6);
                    }
                } catch (Throwable ignored) { }
            }

            if (!reachable && !isGateway) return null;

            String hostName = "";
            try {
                String resolved = InetAddress.getByName(ip).getHostName();
                if (resolved != null && !resolved.equals(ip)) hostName = resolved;
            } catch (Throwable ignored) { }

            String type = inferType(isGateway, openPorts, hostName);
            String label = isGateway ? "Ana Modem / Router"
                : (!hostName.isEmpty() ? hostName : labelForType(type));

            JSONObject obj = new JSONObject();
            obj.put("ip", ip);
            obj.put("isSelf", false);
            obj.put("isGateway", isGateway);
            obj.put("name", label);
            obj.put("type", type);
            obj.put("vendor", "");
            obj.put("rttMs", Math.max(0, bestRtt));
            obj.put("openPorts", new JSONArray(openPorts));
            return obj;
        } catch (Throwable e) {
            return null;
        }
    }

    private static String inferType(boolean isGateway, List<Integer> ports, String hostName) {
        if (isGateway) return "router";
        String lower = hostName != null ? hostName.toLowerCase(Locale.US) : "";
        if (ports.contains(62078) || lower.contains("iphone") || lower.contains("ipad") || lower.contains("apple")) return "apple";
        if (ports.contains(8008) || lower.contains("tv") || lower.contains("chromecast") || lower.contains("tizen") || lower.contains("webos")) return "tv";
        if (ports.contains(554)) return "camera";
        if (ports.contains(445) || ports.contains(22) || lower.contains("desktop") || lower.contains("laptop") || lower.contains("pc")) return "pc";
        if (lower.contains("galaxy") || lower.contains("redmi") || lower.contains("xiaomi") || lower.contains("android")) return "phone";
        return "device";
    }

    private static String labelForType(String type) {
        switch (type) {
            case "apple": return "Apple Cihazı (iPhone/iPad)";
            case "tv": return "Akıllı TV / Medya Kutusu";
            case "camera": return "IP Kamera / Akıllı Cihaz";
            case "pc": return "Bilgisayar / NAS";
            case "phone": return "Akıllı Telefon";
            default: return "Bağlı Ağ Cihazı";
        }
    }

    private static Map<String, String> readArpMacMap() {
        Map<String, String> map = new HashMap<>();
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/net/arp"))) {
            String line;
            br.readLine();
            while ((line = br.readLine()) != null) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 4) {
                    String ip = parts[0];
                    String mac = parts[3].toUpperCase(Locale.US);
                    if (!"00:00:00:00:00:00".equals(mac) && mac.length() == 17) {
                        map.put(ip, mac);
                    }
                }
            }
        } catch (Throwable ignored) { }
        return map;
    }

    private static String lookupOuiVendor(String mac) {
        String p = mac.substring(0, 8).toUpperCase(Locale.US);
        if (p.startsWith("28:6C:07") || p.startsWith("64:CC:2E") || p.startsWith("F8:A4:5F")) return "Xiaomi";
        if (p.startsWith("AC:BC:32") || p.startsWith("3C:06:30") || p.startsWith("F0:18:98")) return "Apple";
        if (p.startsWith("CC:2D:83") || p.startsWith("50:C7:BF") || p.startsWith("D8:07:B6")) return "TP-Link";
        if (p.startsWith("E4:18:6B") || p.startsWith("B0:BE:76") || p.startsWith("EC:43:F6")) return "ZyXEL";
        if (p.startsWith("00:E0:FC") || p.startsWith("48:46:FB") || p.startsWith("70:72:3C")) return "Huawei";
        if (p.startsWith("50:0B:91") || p.startsWith("38:A4:ED")) return "Keenetic / ZyXEL";
        return "";
    }

    private static int compareIp(String a, String b) {
        try {
            String[] pa = a.split("\\.");
            String[] pb = b.split("\\.");
            for (int i = 0; i < 4; i++) {
                int cmp = Integer.compare(Integer.parseInt(pa[i]), Integer.parseInt(pb[i]));
                if (cmp != 0) return cmp;
            }
        } catch (Throwable ignored) { }
        return a.compareTo(b);
    }
}
