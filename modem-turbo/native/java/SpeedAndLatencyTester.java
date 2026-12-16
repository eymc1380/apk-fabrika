package com.erhan.modemturbo;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Gerçek DNS gecikme yarışı, Modem (LAN) vs İnternet (WAN) ping ayrımı,
 * indirme/yükleme hızı ve Bufferbloat ölçüm motoru.
 */
public final class SpeedAndLatencyTester {

    public interface ProgressListener {
        void onProgress(String phase, int pct, String detail);
    }

    private SpeedAndLatencyTester() { }

    public static final class DnsProfile {
        public final String id;
        public final String name;
        public final String primary;
        public final String secondary;
        public final String tag;

        public DnsProfile(String id, String name, String primary, String secondary, String tag) {
            this.id = id;
            this.name = name;
            this.primary = primary;
            this.secondary = secondary;
            this.tag = tag;
        }
    }

    public static List<DnsProfile> getBuiltinDnsProfiles(String modemGatewayDns) {
        List<DnsProfile> list = new ArrayList<>();
        list.add(new DnsProfile("cloudflare", "Cloudflare Turbo", "1.1.1.1", "1.0.0.1", "Genel Hız & Düşük Ping"));
        list.add(new DnsProfile("google", "Google Public DNS", "8.8.8.8", "8.8.4.4", "Yüksek Kararlılık"));
        list.add(new DnsProfile("adguard", "AdGuard DNS", "94.140.14.14", "94.140.15.15", "Reklam & İzleyici Engelleyici"));
        list.add(new DnsProfile("quad9", "Quad9 Güvenlik", "9.9.9.9", "149.112.112.112", "Zararlı Site Korumalı"));
        list.add(new DnsProfile("opendns", "Cisco OpenDNS", "208.67.222.222", "208.67.220.220", "Stabil Kurumsal DNS"));
        if (modemGatewayDns != null && !modemGatewayDns.trim().isEmpty()
            && !modemGatewayDns.startsWith("10.215.173.")) {
            list.add(new DnsProfile("isp", "Mevcut Modem / İSS DNS", modemGatewayDns.trim(), modemGatewayDns.trim(), "Varsayılan"));
        }
        return list;
    }

    /**
     * Tüm DNS sunucularına gerçek UDP:53 A-kaydı sorgusu göndererek milisaniye bazında hız ölçer.
     */
    public static JSONObject benchmarkDnsServers(String currentGatewayOrIspDns) {
        JSONObject out = new JSONObject();
        try {
            List<DnsProfile> profiles = getBuiltinDnsProfiles(currentGatewayOrIspDns);
            List<JSONObject> rows = new ArrayList<>();
            String[] testDomains = new String[] { "cloudflare.com", "google.com", "wikipedia.org" };

            for (DnsProfile p : profiles) {
                List<Double> samples = new ArrayList<>();
                int fails = 0;
                for (int i = 0; i < 3; i++) {
                    double ms = queryUdpDnsMs(p.primary, testDomains[i % testDomains.length], 1400);
                    if (ms >= 0) samples.add(ms);
                    else fails++;
                }
                JSONObject row = new JSONObject();
                row.put("id", p.id);
                row.put("name", p.name);
                row.put("primary", p.primary);
                row.put("secondary", p.secondary);
                row.put("tag", p.tag);
                if (samples.isEmpty()) {
                    row.put("avgMs", 9999);
                    row.put("minMs", 9999);
                    row.put("lossPct", 100);
                    row.put("reachable", false);
                } else {
                    Collections.sort(samples);
                    double sum = 0;
                    for (double s : samples) sum += s;
                    double avg = sum / samples.size();
                    row.put("avgMs", Math.round(avg * 10.0) / 10.0);
                    row.put("minMs", Math.round(samples.get(0) * 10.0) / 10.0);
                    row.put("lossPct", Math.round(fails * 100.0 / 3.0));
                    row.put("reachable", true);
                }
                rows.add(row);
            }

            Collections.sort(rows, (a, b) -> Double.compare(a.optDouble("avgMs", 9999), b.optDouble("avgMs", 9999)));
            JSONArray arr = new JSONArray();
            JSONObject winner = null;
            JSONObject ispRow = null;
            for (JSONObject r : rows) {
                arr.put(r);
                if (winner == null && r.optBoolean("reachable", false) && !"isp".equals(r.optString("id"))) {
                    winner = r;
                }
                if ("isp".equals(r.optString("id"))) ispRow = r;
            }
            if (winner == null && !rows.isEmpty() && rows.get(0).optBoolean("reachable", false)) {
                winner = rows.get(0);
            }

            out.put("ok", true);
            out.put("results", arr);
            out.put("recommended", winner != null ? winner : new JSONObject());
            if (winner != null && ispRow != null && ispRow.optBoolean("reachable", false)) {
                double gain = ispRow.optDouble("avgMs", 0) - winner.optDouble("avgMs", 0);
                out.put("estimatedGainMs", Math.round(gain * 10.0) / 10.0);
            }
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    /**
     * Modem (LAN) ve İnternet (WAN) gecikmesini ayrı ayrı ölçer; gecikmenin ev Wi-Fi'ından mı
     * yoksa İSS hattından mı kaynaklandığını tespit eder.
     */
    public static JSONObject measureLatencyProfile(String gatewayIp) {
        JSONObject out = new JSONObject();
        try {
            double lanAvg = -1, lanJitter = 0;
            int lanLoss = 100;
            if (gatewayIp != null && !gatewayIp.trim().isEmpty()) {
                double[] lan = measureGatewayRtt(gatewayIp.trim(), 6);
                lanAvg = lan[0];
                lanJitter = lan[1];
                lanLoss = (int) lan[2];
            }

            double[] wan = measureTcpRtt("1.1.1.1", 443, 6, 1500);
            if (wan[0] < 0) {
                wan = measureTcpRtt("8.8.8.8", 443, 6, 1500);
            }
            double wanAvg = wan[0];
            double wanJitter = wan[1];
            int wanLoss = (int) wan[2];

            String diagnosis;
            String diagnosisLevel;
            if (wanAvg < 0) {
                diagnosisLevel = "warn";
                diagnosis = "İnternet çıkışına ulaşılamadı; yalnızca yerel modem ağı aktif görünüyor.";
            } else if (lanAvg > 18 || lanJitter > 12) {
                diagnosisLevel = "warn";
                diagnosis = "Gecikme ev içi Wi-Fi/Modem ayağında (" + Math.round(lanAvg)
                    + " ms, jitter " + Math.round(lanJitter) + " ms). Kanal değişikliği veya 5 GHz büyük fark yaratır.";
            } else if (wanAvg - Math.max(0, lanAvg) > 65) {
                diagnosisLevel = "warn";
                diagnosis = "Ev içi Wi-Fi çok hızlı (" + (lanAvg >= 0 ? Math.round(lanAvg) + " ms" : "temiz")
                    + "), ancak dış İSS hattı yüksek ping veriyor (" + Math.round(wanAvg) + " ms).";
            } else {
                diagnosisLevel = "ok";
                diagnosis = "Hem ev içi Wi-Fi (" + (lanAvg >= 0 ? Math.round(lanAvg) + " ms" : "-")
                    + ") hem dış internet gecikmesi (" + Math.round(wanAvg) + " ms) gayet sağlıklı.";
            }

            out.put("ok", true);
            out.put("lanAvgMs", lanAvg >= 0 ? Math.round(lanAvg * 10.0) / 10.0 : -1);
            out.put("lanJitterMs", Math.round(lanJitter * 10.0) / 10.0);
            out.put("lanLossPct", lanLoss);
            out.put("wanAvgMs", wanAvg >= 0 ? Math.round(wanAvg * 10.0) / 10.0 : -1);
            out.put("wanJitterMs", Math.round(wanJitter * 10.0) / 10.0);
            out.put("wanLossPct", wanLoss);
            out.put("diagnosis", diagnosis);
            out.put("diagnosisLevel", diagnosisLevel);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    /**
     * Gerçek indirme + yükleme hızı ve yük altında Bufferbloat testi.
     */
    public static JSONObject runSpeedAndBufferbloatTest(ProgressListener listener) {
        JSONObject out = new JSONObject();
        try {
            if (listener != null) listener.onProgress("idle", 10, "Boşta ping ölçülüyor…");
            double[] idle = measureTcpRtt("1.1.1.1", 443, 5, 1400);
            double idleMs = idle[0] >= 0 ? idle[0] : 0;

            if (listener != null) listener.onProgress("download", 25, "İndirme hızı ve yük altında Bufferbloat ölçülüyor…");
            final List<Double> loadedSamples = Collections.synchronizedList(new ArrayList<>());
            final AtomicBoolean downloading = new AtomicBoolean(true);

            Thread pingMonitor = new Thread(() -> {
                while (downloading.get()) {
                    double ms = singleTcpRtt("1.1.1.1", 443, 1500);
                    if (ms >= 0) loadedSamples.add(ms);
                    try { Thread.sleep(220); } catch (InterruptedException ignored) { break; }
                }
            });
            pingMonitor.start();

            double downloadMbps = measureDownloadMbps(listener);
            downloading.set(false);
            try { pingMonitor.join(800); } catch (InterruptedException ignored) { }

            if (listener != null) listener.onProgress("upload", 75, "Yükleme hızı ölçülüyor…");
            double uploadMbps = measureUploadMbps();

            double loadedMs = idleMs;
            if (!loadedSamples.isEmpty()) {
                double sum = 0;
                for (double d : loadedSamples) sum += d;
                loadedMs = sum / loadedSamples.size();
            }
            double bloatDelta = Math.max(0, loadedMs - idleMs);
            String grade = bloatGrade(bloatDelta);

            if (listener != null) listener.onProgress("done", 100, "Test tamamlandı.");

            out.put("ok", downloadMbps > 0 || uploadMbps > 0 || idleMs > 0);
            out.put("downloadMbps", Math.round(downloadMbps * 10.0) / 10.0);
            out.put("uploadMbps", Math.round(uploadMbps * 10.0) / 10.0);
            out.put("idlePingMs", Math.round(idleMs * 10.0) / 10.0);
            out.put("loadedPingMs", Math.round(loadedMs * 10.0) / 10.0);
            out.put("bloatDeltaMs", Math.round(bloatDelta * 10.0) / 10.0);
            out.put("bloatGrade", grade);
        } catch (Throwable e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static double measureDownloadMbps(ProgressListener listener) {
        String[] urls = new String[] {
            "https://speed.cloudflare.com/__down?bytes=12000000",
            "https://speed.hetzner.de/10MB.bin"
        };
        for (String u : urls) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(4500);
                conn.setRequestProperty("User-Agent", "ModemTurbo/1.0");
                conn.setRequestProperty("Cache-Control", "no-store");
                if (conn.getResponseCode() < 200 || conn.getResponseCode() >= 400) continue;

                long startNs = System.nanoTime();
                long measureStartNs = 0;
                long measuredBytes = 0;
                byte[] buf = new byte[32768];
                try (InputStream in = conn.getInputStream()) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        long now = System.nanoTime();
                        double elapsedSec = (now - startNs) / 1e9;
                        // İlk 350ms TCP slow-start ısınması sonrası ölçüm daha gerçekçidir
                        if (elapsedSec >= 0.35) {
                            if (measureStartNs == 0) measureStartNs = now;
                            measuredBytes += n;
                        }
                        if (elapsedSec >= 3.6) break;
                        if (listener != null) {
                            int p = Math.min(72, 28 + (int) (elapsedSec * 12));
                            listener.onProgress("download", p, "İndirme hızı ölçülüyor…");
                        }
                    }
                }
                long endNs = System.nanoTime();
                if (measuredBytes > 0 && measureStartNs > 0) {
                    double sec = Math.max(0.2, (endNs - measureStartNs) / 1e9);
                    return (measuredBytes * 8.0) / (sec * 1_000_000.0);
                }
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        return 0;
    }

    private static double measureUploadMbps() {
        HttpURLConnection conn = null;
        try {
            byte[] payload = new byte[1500 * 1024]; // 1.5 MB yükleme testi
            new Random(42).nextBytes(payload);
            conn = (HttpURLConnection) new URL("https://speed.cloudflare.com/__up").openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setFixedLengthStreamingMode(payload.length);

            long t0 = System.nanoTime();
            long sent = 0;
            try (OutputStream out = conn.getOutputStream()) {
                int off = 0;
                while (off < payload.length) {
                    int chunk = Math.min(32768, payload.length - off);
                    out.write(payload, off, chunk);
                    off += chunk;
                    sent += chunk;
                    if ((System.nanoTime() - t0) / 1e9 > 3.2) break;
                }
                out.flush();
            }
            int code = conn.getResponseCode();
            long t1 = System.nanoTime();
            if (code >= 200 && code < 400 && sent > 0) {
                double sec = Math.max(0.15, (t1 - t0) / 1e9);
                return (sent * 8.0) / (sec * 1_000_000.0);
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return 0;
    }

    private static String bloatGrade(double deltaMs) {
        if (deltaMs <= 12) return "A+";
        if (deltaMs <= 30) return "A";
        if (deltaMs <= 60) return "B";
        if (deltaMs <= 130) return "C";
        return "D";
    }

    private static double[] measureGatewayRtt(String gatewayIp, int count) {
        int[] candidatePorts = new int[] { 80, 443, 53 };
        int workingPort = -1;
        for (int p : candidatePorts) {
            if (singleTcpRtt(gatewayIp, p, 450) >= 0) {
                workingPort = p;
                break;
            }
        }
        if (workingPort > 0) {
            return measureTcpRtt(gatewayIp, workingPort, count, 700);
        }
        // ICMP isReachable fallback
        List<Double> rtts = new ArrayList<>();
        int fails = 0;
        try {
            InetAddress addr = InetAddress.getByName(gatewayIp);
            for (int i = 0; i < count; i++) {
                long t0 = System.nanoTime();
                boolean ok = addr.isReachable(700);
                double ms = (System.nanoTime() - t0) / 1e6;
                if (ok) rtts.add(ms);
                else fails++;
            }
        } catch (Throwable ignored) {
            fails = count;
        }
        return summarizeRtt(rtts, fails, count);
    }

    private static double[] measureTcpRtt(String host, int port, int count, int timeoutMs) {
        List<Double> rtts = new ArrayList<>();
        int fails = 0;
        for (int i = 0; i < count; i++) {
            double ms = singleTcpRtt(host, port, timeoutMs);
            if (ms >= 0) rtts.add(ms);
            else fails++;
        }
        return summarizeRtt(rtts, fails, count);
    }

    private static double[] summarizeRtt(List<Double> rtts, int fails, int total) {
        if (rtts.isEmpty()) return new double[] { -1, 0, 100 };
        double sum = 0;
        for (double r : rtts) sum += r;
        double avg = sum / rtts.size();
        double jitterSum = 0;
        for (int i = 1; i < rtts.size(); i++) {
            jitterSum += Math.abs(rtts.get(i) - rtts.get(i - 1));
        }
        double jitter = rtts.size() > 1 ? jitterSum / (rtts.size() - 1) : 0;
        double loss = fails * 100.0 / Math.max(1, total);
        return new double[] { avg, jitter, loss };
    }

    private static double singleTcpRtt(String host, int port, int timeoutMs) {
        try (Socket s = new Socket()) {
            long t0 = System.nanoTime();
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return (System.nanoTime() - t0) / 1e6;
        } catch (Throwable e) {
            return -1;
        }
    }

    public static double queryUdpDnsMs(String dnsIp, String domain, int timeoutMs) {
        DatagramSocket sock = null;
        try {
            byte[] query = buildDnsQuery(domain);
            sock = new DatagramSocket();
            sock.setSoTimeout(timeoutMs);
            InetAddress dst = InetAddress.getByName(dnsIp);
            DatagramPacket req = new DatagramPacket(query, query.length, dst, 53);
            byte[] respBuf = new byte[512];
            DatagramPacket resp = new DatagramPacket(respBuf, respBuf.length);

            long t0 = System.nanoTime();
            sock.send(req);
            sock.receive(resp);
            long t1 = System.nanoTime();
            if (resp.getLength() >= 12 && respBuf[0] == query[0] && respBuf[1] == query[1]) {
                return (t1 - t0) / 1e6;
            }
            return -1;
        } catch (Throwable e) {
            return -1;
        } finally {
            if (sock != null) sock.close();
        }
    }

    public static byte[] buildDnsQuery(String domain) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int txId = new Random().nextInt(0xFFFF);
        out.write((txId >> 8) & 0xFF);
        out.write(txId & 0xFF);
        // Flags: Standard Query + Recursion Desired (0x0100)
        out.write(0x01); out.write(0x00);
        // QDCOUNT = 1, ANCOUNT = 0, NSCOUNT = 0, ARCOUNT = 0
        out.write(0x00); out.write(0x01);
        out.write(0x00); out.write(0x00);
        out.write(0x00); out.write(0x00);
        out.write(0x00); out.write(0x00);
        for (String label : domain.split("\\.")) {
            byte[] lb = label.getBytes("US-ASCII");
            out.write(lb.length & 0xFF);
            out.write(lb);
        }
        out.write(0x00); // root
        out.write(0x00); out.write(0x01); // QTYPE = A
        out.write(0x00); out.write(0x01); // QCLASS = IN
        return out.toByteArray();
    }
}
