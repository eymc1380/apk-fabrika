package com.erhan.ailemguvende;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Aynı Wi-Fi ağı üzerinde sunucusuz keşif, anlık talimat gönderimi,
 * durum çekme ve doğrudan LAN üzerinden imzalı APK sunumu yöneticisi.
 */
public class LanLinkManager {
    public static final int HTTP_PORT = 48922;
    public static final int UDP_PORT = 48921;
    private static final String SERVICE_TYPE = "_ailemguvende._tcp.";

    public interface Callback {
        JSONObject onCommandFromLan(String rawEnvelopeJson, String peerIp);
        JSONObject onLocalStatusRequested(boolean includeApps);
        void onRemoteStatusReceived(JSONObject statusJson, String channel);
        void onPeersChanged(String peersJson);
    }

    public static class PeerInfo {
        public String deviceId;
        public String deviceName;
        public String model;
        public String role;
        public String familyHash;
        public String ip;
        public int httpPort;
        public long versionCode;
        public String versionName;
        public long lastSeenAt;
    }

    private final Context ctx;
    private final GuardianState state;
    private final Callback callback;
    private final ConcurrentHashMap<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private int actualHttpPort = HTTP_PORT;
    private volatile boolean running = false;

    private NsdManager nsdManager;
    private NsdManager.RegistrationListener regListener;
    private NsdManager.DiscoveryListener discListener;

    public LanLinkManager(Context context, Callback cb) {
        this.ctx = context.getApplicationContext();
        this.state = GuardianState.get(ctx);
        this.callback = cb;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        startHttpServer();
        startUdpListener();
        startNsd();
        scheduler.scheduleWithFixedDelay(() -> {
            if (!running || !state.isLanEnabled()) return;
            pruneOldPeers();
            sendDiscoveryBurst(false);
        }, 2, 18, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) { }
        stopNsd();
        scheduler.shutdownNow();
    }

    public int getActualHttpPort() {
        return actualHttpPort;
    }

    public String getPeersJson() {
        JSONArray arr = new JSONArray();
        for (PeerInfo p : peers.values()) {
            try {
                JSONObject o = new JSONObject();
                o.put("deviceId", p.deviceId);
                o.put("deviceName", p.deviceName);
                o.put("model", p.model);
                o.put("role", p.role);
                o.put("ip", p.ip);
                o.put("httpPort", p.httpPort);
                o.put("versionCode", p.versionCode);
                o.put("versionName", p.versionName);
                o.put("lastSeenAt", p.lastSeenAt);
                o.put("apkUrl", "http://" + p.ip + ":" + p.httpPort + "/api/apk");
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr.toString();
    }

    public List<PeerInfo> getMatchingFamilyPeers() {
        List<PeerInfo> out = new ArrayList<>();
        String myFamHash = myFamilyHash();
        for (PeerInfo p : peers.values()) {
            if (!myFamHash.isEmpty() && myFamHash.equals(p.familyHash)) {
                out.add(p);
            }
        }
        return out;
    }

    public boolean sendCommandToLanTargets(JSONObject signedEnvelope) {
        if (!state.isLanEnabled() || signedEnvelope == null) return false;
        String targetId = signedEnvelope.optString("targetDeviceId", "ALL");
        boolean sent = false;
        for (PeerInfo p : getMatchingFamilyPeers()) {
            if (!"ALL".equalsIgnoreCase(targetId) && !targetId.equals(p.deviceId)) continue;
            if (GuardianState.ROLE_TARGET.equals(p.role) || "ALL".equalsIgnoreCase(targetId)) {
                JSONObject resp = postJson(p.ip, p.httpPort, "/api/command", signedEnvelope.toString());
                if (resp != null && resp.optBoolean("ok", false)) {
                    sent = true;
                    JSONObject st = resp.optJSONObject("status");
                    if (st != null && callback != null) {
                        callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    }
                }
            }
        }
        return sent;
    }

    public void pushStatusToLanMasters(JSONObject statusJson) {
        if (!state.isLanEnabled() || statusJson == null) return;
        pool.execute(() -> {
            for (PeerInfo p : getMatchingFamilyPeers()) {
                if (GuardianState.ROLE_MASTER.equals(p.role)) {
                    postJson(p.ip, p.httpPort, "/api/status", statusJson.toString());
                }
            }
        });
    }

    public void pollTargetsStatusNow() {
        pool.execute(() -> {
            for (PeerInfo p : getMatchingFamilyPeers()) {
                if (GuardianState.ROLE_TARGET.equals(p.role)) {
                    JSONObject st = getJson(p.ip, p.httpPort, "/api/status");
                    if (st != null && callback != null) {
                        callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    }
                }
            }
        });
    }

    public JSONObject probeHostHttp(String ip, int port) {
        JSONObject info = getJson(ip, port, "/api/info");
        if (info != null && "ailemguvende".equals(info.optString("app"))) {
            recordPeerFromJson(info, ip);
            if (callback != null) callback.onPeersChanged(getPeersJson());
            return info;
        }
        return null;
    }

    public String getLocalApkServeUrl() {
        String ip = getLocalIpv4();
        if (ip == null || ip.isEmpty()) return "";
        return "http://" + ip + ":" + actualHttpPort + "/api/apk";
    }

    private String myFamilyHash() {
        String fam = state.getFamilyId();
        return fam.isEmpty() ? "" : GuardianCrypto.sha256Hex("FAM|" + fam).substring(0, 16);
    }

    private JSONObject getDeviceInfoJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "ailemguvende");
            o.put("deviceId", state.getDeviceId());
            o.put("deviceName", state.getDeviceName());
            o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("role", state.getRole());
            o.put("familyHash", myFamilyHash());
            o.put("httpPort", actualHttpPort);
            try {
                android.content.pm.PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
                o.put("versionName", pi.versionName);
                o.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode);
            } catch (Exception ignored) { }
        } catch (Exception ignored) { }
        return o;
    }

    // ---------------- Gömülü HTTP Sunucu ----------------

    private void startHttpServer() {
        pool.execute(() -> {
            try {
                serverSocket = new ServerSocket();
                serverSocket.setReuseAddress(true);
                try {
                    serverSocket.bind(new InetSocketAddress(HTTP_PORT));
                    actualHttpPort = HTTP_PORT;
                } catch (Exception e) {
                    serverSocket.bind(new InetSocketAddress(0));
                    actualHttpPort = serverSocket.getLocalPort();
                }
                while (running) {
                    final Socket sock = serverSocket.accept();
                    pool.execute(() -> handleHttpClient(sock));
                }
            } catch (Exception ignored) { }
        });
    }

    private void handleHttpClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(15000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
            int p3 = 0, p2 = 0, p1 = 0, b;
            while ((b = in.read()) != -1) {
                hdrBuf.write(b);
                if (p3 == '\r' && p2 == '\n' && p1 == '\r' && b == '\n') break;
                p3 = p2; p2 = p1; p1 = b;
                if (hdrBuf.size() > 16384) return;
            }
            String hdrText = new String(hdrBuf.toByteArray(), StandardCharsets.UTF_8);
            String[] lines = hdrText.split("\r\n");
            if (lines.length == 0) return;
            String[] parts = lines[0].split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) path = path.substring(0, qIdx);

            int contentLen = 0;
            for (int i = 1; i < lines.length; i++) {
                int col = lines[i].indexOf(':');
                if (col > 0 && lines[i].substring(0, col).trim().equalsIgnoreCase("Content-Length")) {
                    try { contentLen = Integer.parseInt(lines[i].substring(col + 1).trim()); } catch (Exception ignored) { }
                }
            }

            if ("GET".equals(method) && "/api/info".equals(path)) {
                sendJson(out, 200, getDeviceInfoJson().toString());
            } else if ("GET".equals(method) && "/api/status".equals(path)) {
                JSONObject st = callback != null ? callback.onLocalStatusRequested(true) : new JSONObject();
                sendJson(out, 200, st.toString());
            } else if ("POST".equals(method) && "/api/command".equals(path)) {
                byte[] body = readFixed(in, Math.min(contentLen, 2 * 1024 * 1024));
                String raw = new String(body, StandardCharsets.UTF_8);
                JSONObject resp = callback != null
                        ? callback.onCommandFromLan(raw, s.getInetAddress().getHostAddress())
                        : new JSONObject().put("ok", false);
                sendJson(out, 200, resp.toString());
            } else if ("POST".equals(method) && "/api/status".equals(path)) {
                byte[] body = readFixed(in, Math.min(contentLen, 4 * 1024 * 1024));
                JSONObject st = new JSONObject(new String(body, StandardCharsets.UTF_8));
                if (st.optString("familyId", "").equalsIgnoreCase(state.getFamilyId()) && callback != null) {
                    callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                }
                sendJson(out, 200, "{\"ok\":true}");
            } else if ("GET".equals(method) && "/api/apk".equals(path)) {
                String src = ctx.getApplicationInfo().sourceDir;
                File apk = src == null ? null : new File(src);
                if (apk == null || !apk.exists()) {
                    sendJson(out, 404, "{\"error\":\"APK bulunamadı\"}");
                    return;
                }
                String hdr = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: application/vnd.android.package-archive\r\n"
                        + "Content-Length: " + apk.length() + "\r\n"
                        + "Content-Disposition: attachment; filename=\"ailem-guvende-signed.apk\"\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                try (FileInputStream fis = new FileInputStream(apk)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
                }
                out.flush();
            } else {
                sendJson(out, 404, "{\"error\":\"Not Found\"}");
            }
        } catch (Exception ignored) { }
    }

    // ---------------- UDP + mDNS Cihaz Keşfi ----------------

    private void startUdpListener() {
        pool.execute(() -> {
            try {
                udpSocket = new DatagramSocket(null);
                udpSocket.setReuseAddress(true);
                udpSocket.setBroadcast(true);
                udpSocket.bind(new InetSocketAddress(UDP_PORT));
                byte[] buf = new byte[4096];
                while (running) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    udpSocket.receive(pkt);
                    if (!state.isLanEnabled()) continue;
                    String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                    JSONObject o = new JSONObject(txt);
                    if (!"ailemguvende".equals(o.optString("app"))) continue;
                    String remId = o.optString("deviceId", "");
                    if (remId.isEmpty() || state.getDeviceId().equals(remId)) continue;
                    String ip = pkt.getAddress().getHostAddress();
                    boolean changed = recordPeerFromJson(o, ip);
                    if (o.optBoolean("wantReply", false)) {
                        JSONObject reply = getDeviceInfoJson();
                        reply.put("wantReply", false);
                        byte[] rb = reply.toString().getBytes(StandardCharsets.UTF_8);
                        udpSocket.send(new DatagramPacket(rb, rb.length, pkt.getAddress(), UDP_PORT));
                    }
                    if (changed && callback != null) callback.onPeersChanged(getPeersJson());
                }
            } catch (Exception ignored) { }
        });
    }

    public void sendDiscoveryBurst(boolean wantReply) {
        if (!state.isLanEnabled()) return;
        pool.execute(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    lock = wm.createMulticastLock("ailem_guvende_udp");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
                JSONObject info = getDeviceInfoJson();
                info.put("wantReply", wantReply);
                byte[] data = info.toString().getBytes(StandardCharsets.UTF_8);
                try (DatagramSocket ds = new DatagramSocket()) {
                    ds.setBroadcast(true);
                    List<InetAddress> targets = new ArrayList<>();
                    targets.add(InetAddress.getByName("255.255.255.255"));
                    Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        NetworkInterface nif = ifaces.nextElement();
                        if (nif.isLoopback() || !nif.isUp()) continue;
                        for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                            InetAddress bc = ia.getBroadcast();
                            if (bc != null) targets.add(bc);
                        }
                    }
                    for (InetAddress addr : targets) {
                        try { ds.send(new DatagramPacket(data, data.length, addr, UDP_PORT)); } catch (Exception ignored) { }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (lock != null && lock.isHeld()) {
                    try { lock.release(); } catch (Exception ignored) { }
                }
            }
        });
    }

    private void startNsd() {
        try {
            nsdManager = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null) return;
            String id = state.getDeviceId();
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("AG-" + id.substring(0, Math.min(8, id.length())));
            info.setServiceType(SERVICE_TYPE);
            info.setPort(actualHttpPort);
            regListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo n) { }
                @Override public void onRegistrationFailed(NsdServiceInfo n, int err) { }
                @Override public void onServiceUnregistered(NsdServiceInfo n) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo n, int err) { }
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, regListener);

            discListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String regType) { }
                @Override public void onServiceFound(NsdServiceInfo service) {
                    if (!service.getServiceType().contains("_ailemguvende")) return;
                    if (service.getServiceName().contains(id.substring(0, Math.min(6, id.length())))) return;
                    try {
                        nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo s, int err) { }
                            @Override public void onServiceResolved(NsdServiceInfo s) {
                                if (s.getHost() != null) {
                                    final String ip = s.getHost().getHostAddress();
                                    final int p = s.getPort();
                                    pool.execute(() -> probeHostHttp(ip, p));
                                }
                            }
                        });
                    } catch (Exception ignored) { }
                }
                @Override public void onServiceLost(NsdServiceInfo service) { }
                @Override public void onDiscoveryStopped(String serviceType) { }
                @Override public void onStartDiscoveryFailed(String serviceType, int err) { }
                @Override public void onStopDiscoveryFailed(String serviceType, int err) { }
            };
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discListener);
        } catch (Exception ignored) { }
    }

    private void stopNsd() {
        if (nsdManager == null) return;
        try { if (regListener != null) nsdManager.unregisterService(regListener); } catch (Exception ignored) { }
        try { if (discListener != null) nsdManager.stopServiceDiscovery(discListener); } catch (Exception ignored) { }
    }

    private boolean recordPeerFromJson(JSONObject o, String ip) {
        String id = o.optString("deviceId", "");
        if (id.isEmpty() || state.getDeviceId().equals(id)) return false;
        PeerInfo existing = peers.get(id);
        PeerInfo p = existing != null ? existing : new PeerInfo();
        boolean changed = existing == null
                || !ip.equals(p.ip)
                || !o.optString("role", "").equals(p.role)
                || p.versionCode != o.optLong("versionCode", 0L);
        p.deviceId = id;
        p.deviceName = o.optString("deviceName", ip);
        p.model = o.optString("model", "");
        p.role = o.optString("role", "");
        p.familyHash = o.optString("familyHash", "");
        p.ip = ip;
        p.httpPort = o.optInt("httpPort", HTTP_PORT);
        p.versionCode = o.optLong("versionCode", 0L);
        p.versionName = o.optString("versionName", "");
        p.lastSeenAt = System.currentTimeMillis();
        peers.put(id, p);
        return changed;
    }

    private void pruneOldPeers() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PeerInfo>> it = peers.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().lastSeenAt > 120000L) {
                it.remove();
            }
        }
    }

    private static JSONObject getJson(String ip, int port, String path) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + path).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            if (c.getResponseCode() == 200) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                }
                return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
    }

    private static JSONObject postJson(String ip, int port, String path, String jsonBody) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + path).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(4000);
            c.setReadTimeout(8000);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = c.getOutputStream()) {
                out.write(jsonBody.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            if (c.getResponseCode() == 200) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                }
                return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        byte[] data = (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " OK\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static byte[] readFixed(InputStream in, int len) throws Exception {
        byte[] buf = new byte[Math.max(0, len)];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) break;
            off += n;
        }
        return off == len ? buf : Arrays.copyOf(buf, off);
    }

    public static String getLocalIpv4() {
        try {
            String fallback = "";
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (nif.isLoopback() || !nif.isUp()) continue;
                String name = nif.getName().toLowerCase(Locale.US);
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("ap")) return host;
                        if (fallback.isEmpty()) fallback = host;
                    }
                }
            }
            return fallback;
        } catch (Exception e) {
            return "";
        }
    }
}
