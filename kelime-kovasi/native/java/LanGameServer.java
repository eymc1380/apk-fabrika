package com.erhan.kelimekovasi;

import android.content.Context;
import android.content.SharedPreferences;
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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Aynı Wi-Fi ağı üzerinde sunucusuz oda keşfi (UDP + mDNS + /24 Alt Ağ Taraması),
 * gömülü HTTP oyun sunucusu (APK + tarayıcı istemcileri için) ve APK paylaşım yöneticisi.
 */
public class LanGameServer {
    public static final int HTTP_PORT = 49152;
    public static final int UDP_PORT = 49151;
    private static final String SERVICE_TYPE = "_kelimekovasi._tcp.";

    public static class DiscoveredRoom {
        public String deviceId;
        public String roomId;
        public String roomName;
        public String hostName;
        public String ip;
        public int httpPort;
        public int playerCount;
        public String phase;
        public long lastSeenAt;
    }

    private final Context ctx;
    private final SharedPreferences prefs;
    private final String deviceId;

    private final ConcurrentHashMap<String, DiscoveredRoom> discoveredRooms = new ConcurrentHashMap<>();
    private final ExecutorService serverPool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private int actualHttpPort = HTTP_PORT;
    private volatile boolean running = false;
    private volatile GameRoomEngine activeRoom = null;

    private NsdManager nsdManager;
    private NsdManager.RegistrationListener regListener;
    private NsdManager.DiscoveryListener discListener;

    public LanGameServer(Context context) {
        this.ctx = context.getApplicationContext();
        this.prefs = ctx.getSharedPreferences("KelimeKovasiLan", Context.MODE_PRIVATE);
        String id = prefs.getString("deviceId", "");
        if (id == null || id.isEmpty()) {
            id = "dev_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            prefs.edit().putString("deviceId", id).apply();
        }
        this.deviceId = id;
    }

    public String getDeviceId() {
        return deviceId;
    }

    public String getDeviceName() {
        String model = Build.MODEL == null ? "Android" : Build.MODEL.trim();
        return model.isEmpty() ? "Android" : model;
    }

    public int getActualHttpPort() {
        return actualHttpPort;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        startHttpServer();
        startUdpListener();
        serverPool.execute(this::startNsd);
        scheduler.scheduleWithFixedDelay(() -> {
            if (!running) return;
            try {
                GameRoomEngine room = activeRoom;
                if (room != null) {
                    room.checkTurnTimeout(System.currentTimeMillis());
                }
            } catch (Throwable ignored) { }
        }, 500, 500, TimeUnit.MILLISECONDS);
        scheduler.scheduleWithFixedDelay(() -> {
            if (!running) return;
            try {
                pruneRooms();
                if (activeRoom != null) {
                    sendDiscoveryBurst(false);
                }
            } catch (Throwable ignored) { }
        }, 1, 5, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        running = false;
        activeRoom = null;
        stopNsd();
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) { }
        scheduler.shutdownNow();
        serverPool.shutdownNow();
    }

    public JSONObject startHostRoom(String configJson) {
        JSONObject out = new JSONObject();
        try {
            if (!running) start();
            JSONObject cfg = new JSONObject(configJson == null ? "{}" : configJson);
            String roomName = cfg.optString("roomName", "Kelime Kovası Odası");
            String hostId = cfg.optString("hostId", "host_1");
            String hostName = cfg.optString("hostName", getDeviceName());
            JSONObject rules = cfg.optJSONObject("rules");
            JSONArray words = cfg.optJSONArray("words");

            GameRoomEngine room = new GameRoomEngine(roomName, hostId, rules, words);
            room.addOrReconnectPlayer(hostId, hostName, true);
            activeRoom = room;
            sendDiscoveryBurst(false);

            String ip = getLocalIpv4();
            String joinUrl = (ip != null && !ip.isEmpty())
                ? ("http://" + ip + ":" + actualHttpPort)
                : ("http://127.0.0.1:" + actualHttpPort);
            boolean canApk = canServeApk();

            out.put("ok", true);
            out.put("baseUrl", "http://127.0.0.1:" + actualHttpPort);
            out.put("joinUrl", joinUrl);
            out.put("canServeApk", canApk);
            out.put("state", room.getPublicState(hostId, joinUrl, canApk));
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage() != null ? e.getMessage() : "Oda başlatılamadı");
            } catch (Exception ignored) { }
        }
        return out;
    }

    public void stopHostRoom() {
        activeRoom = null;
        sendDiscoveryBurst(false);
    }

    public String scanRoomsSync() {
        sendDiscoveryBurst(true);
        try {
            String myIp = getLocalIpv4();
            if (myIp != null && myIp.contains(".")) {
                String prefix = myIp.substring(0, myIp.lastIndexOf('.') + 1);
                ExecutorService probePool = Executors.newFixedThreadPool(28);
                for (int i = 1; i <= 254; i++) {
                    final String targetIp = prefix + i;
                    if (targetIp.equals(myIp)) continue;
                    probePool.execute(() -> probeHostHttp(targetIp, HTTP_PORT));
                }
                probePool.shutdown();
                probePool.awaitTermination(2200, TimeUnit.MILLISECONDS);
                probePool.shutdownNow();
            }
        } catch (Exception ignored) { }
        pruneRooms();
        JSONArray arr = new JSONArray();
        for (DiscoveredRoom r : discoveredRooms.values()) {
            try {
                JSONObject o = new JSONObject();
                o.put("deviceId", r.deviceId);
                o.put("roomId", r.roomId);
                o.put("roomName", r.roomName);
                o.put("hostName", r.hostName);
                o.put("ip", r.ip);
                o.put("httpPort", r.httpPort);
                o.put("playerCount", r.playerCount);
                o.put("phase", r.phase);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr.toString();
    }

    private void probeHostHttp(String ip, int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/info").openConnection();
            c.setConnectTimeout(320);
            c.setReadTimeout(600);
            if (c.getResponseCode() == 200) {
                String body = new String(readStreamBytes(c.getInputStream()), StandardCharsets.UTF_8);
                JSONObject o = new JSONObject(body);
                if ("kelimekovasi".equals(o.optString("app")) && o.optBoolean("hasActiveRoom", false)) {
                    recordDiscoveredRoom(o, ip);
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public String httpGet(String urlStr) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setConnectTimeout(3500);
            c.setReadTimeout(6000);
            int code = c.getResponseCode();
            InputStream stream = code < 400 ? c.getInputStream() : c.getErrorStream();
            if (stream != null) {
                return new String(readStreamBytes(stream), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return "";
    }

    public String httpPost(String urlStr, String jsonBody) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(3500);
            c.setReadTimeout(8000);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] outBytes = (jsonBody == null ? "{}" : jsonBody).getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = c.getOutputStream()) {
                os.write(outBytes);
                os.flush();
            }
            int code = c.getResponseCode();
            InputStream stream = code < 400 ? c.getInputStream() : c.getErrorStream();
            if (stream != null) {
                return new String(readStreamBytes(stream), StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return "";
    }

    private boolean canServeApk() {
        try {
            String src = ctx.getApplicationInfo().sourceDir;
            return src != null && new File(src).exists();
        } catch (Exception e) {
            return false;
        }
    }

    private JSONObject buildInfoJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "kelimekovasi");
            o.put("deviceId", deviceId);
            o.put("ip", getLocalIpv4());
            o.put("httpPort", actualHttpPort);
            GameRoomEngine r = activeRoom;
            if (r == null) {
                o.put("hasActiveRoom", false);
            } else {
                synchronized (r) {
                    String hostName = getDeviceName();
                    for (GameRoomEngine.Player p : r.players) {
                        if (p.id.equals(r.hostId)) {
                            hostName = p.name;
                            break;
                        }
                    }
                    o.put("hasActiveRoom", true);
                    o.put("roomId", r.roomId);
                    o.put("roomName", r.roomName);
                    o.put("hostName", hostName);
                    o.put("playerCount", r.players.size());
                    o.put("phase", r.phase);
                }
            }
        } catch (Exception ignored) { }
        return o;
    }

    private String currentJoinUrl() {
        String ip = getLocalIpv4();
        if (ip == null || ip.isEmpty()) return "http://127.0.0.1:" + actualHttpPort;
        return "http://" + ip + ":" + actualHttpPort;
    }

    // ---------------- Gömülü HTTP Sunucusu ----------------
    private void startHttpServer() {
        serverPool.execute(() -> {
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
                    serverPool.execute(() -> handleHttpClient(sock));
                }
            } catch (Exception ignored) { }
        });
    }

    private void handleHttpClient(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(12000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
            int prev3 = 0, prev2 = 0, prev1 = 0, b;
            while ((b = in.read()) != -1) {
                hdrBuf.write(b);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
                prev3 = prev2; prev2 = prev1; prev1 = b;
                if (hdrBuf.size() > 16384) return;
            }
            String headerText = new String(hdrBuf.toByteArray(), StandardCharsets.UTF_8);
            String[] lines = headerText.split("\r\n");
            if (lines.length == 0) return;
            String[] reqParts = lines[0].split(" ");
            if (reqParts.length < 2) return;

            String method = reqParts[0].toUpperCase(Locale.US);
            String rawTarget = reqParts[1];
            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

            if ("OPTIONS".equals(method)) {
                String pre = "HTTP/1.1 204 No Content\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n"
                    + "Access-Control-Allow-Headers: Content-Type\r\n"
                    + "Connection: close\r\n\r\n";
                out.write(pre.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }

            int contentLen = 0;
            for (int i = 1; i < lines.length; i++) {
                int col = lines[i].indexOf(':');
                if (col > 0 && lines[i].substring(0, col).trim().equalsIgnoreCase("Content-Length")) {
                    contentLen = parseIntSafe(lines[i].substring(col + 1).trim());
                }
            }

            if ("GET".equals(method) && "/api/info".equals(path)) {
                sendJson(out, 200, buildInfoJson().toString());
                return;
            }

            if ("GET".equals(method) && "/api/room/state".equals(path)) {
                GameRoomEngine r = activeRoom;
                if (r == null) {
                    sendJson(out, 200, "{\"ok\":false,\"closed\":true,\"error\":\"Aktif oda bulunmuyor.\"}");
                    return;
                }
                String playerId = extractQueryParam(query, "playerId");
                int clientV = parseIntSafe(extractQueryParam(query, "v"), -1);
                if (!playerId.isEmpty()) r.heartbeat(playerId);
                r.checkTurnTimeout(System.currentTimeMillis());

                JSONObject resp = new JSONObject();
                synchronized (r) {
                    if (clientV == r.version) {
                        resp.put("ok", true);
                        resp.put("unchanged", true);
                        resp.put("version", r.version);
                        resp.put("serverNowMs", System.currentTimeMillis());
                    } else {
                        resp.put("ok", true);
                        resp.put("unchanged", false);
                        resp.put("state", r.getPublicState(playerId, currentJoinUrl(), canServeApk()));
                    }
                }
                sendJson(out, 200, resp.toString());
                return;
            }

            if ("POST".equals(method) && path.startsWith("/api/room/")) {
                byte[] bodyBytes = readFixed(in, Math.min(contentLen, 2 * 1024 * 1024));
                String bodyStr = new String(bodyBytes, StandardCharsets.UTF_8);
                JSONObject body = bodyStr.trim().isEmpty() ? new JSONObject() : new JSONObject(bodyStr);

                GameRoomEngine r = activeRoom;
                if ("/api/room/stop".equals(path)) {
                    stopHostRoom();
                    sendJson(out, 200, "{\"ok\":true}");
                    return;
                }
                if (r == null) {
                    sendJson(out, 404, "{\"ok\":false,\"closed\":true,\"error\":\"Aktif oda bulunmuyor.\"}");
                    return;
                }

                String actorId = body.optString("playerId", "");
                boolean isHost = actorId.equals(r.hostId);
                JSONObject result = new JSONObject().put("ok", false).put("error", "Bilinmeyen işlem");

                if ("/api/room/join".equals(path)) {
                    result = r.addOrReconnectPlayer(actorId, body.optString("name", ""), false);
                } else if ("/api/room/leave".equals(path)) {
                    result = r.removePlayer(actorId);
                } else if ("/api/room/kick".equals(path)) {
                    result = isHost ? r.removePlayer(body.optString("targetId", ""))
                        : new JSONObject().put("ok", false).put("error", "Sadece kurucu oyuncu çıkarabilir.");
                } else if ("/api/room/categories".equals(path)) {
                    result = isHost ? r.setSelectedCategories(body.optJSONArray("categories"))
                        : new JSONObject().put("ok", false).put("error", "Sadece kurucu değiştirebilir.");
                } else if ("/api/room/add-word".equals(path)) {
                    result = r.addWordToPool(body.optString("hint", ""), body.optString("word", ""), actorId);
                } else if ("/api/room/start".equals(path)) {
                    result = isHost ? r.startMatch()
                        : new JSONObject().put("ok", false).put("error", "Sadece kurucu başlatabilir.");
                } else if ("/api/room/letter".equals(path)) {
                    result = r.pickLetter(actorId, body.optString("letter", ""));
                } else if ("/api/room/guess".equals(path)) {
                    result = r.guessWord(actorId, body.optString("guess", ""));
                } else if ("/api/room/pass".equals(path)) {
                    result = r.passTurn(actorId, isHost && body.optBoolean("forceByHost", false), false);
                } else if ("/api/room/next".equals(path)) {
                    result = isHost ? r.proceedFromRoundEnd()
                        : new JSONObject().put("ok", false).put("error", "Sadece kurucu devam ettirebilir.");
                } else if ("/api/room/reset".equals(path)) {
                    result = isHost ? r.resetToLobby()
                        : new JSONObject().put("ok", false).put("error", "Sadece kurucu sıfırlayabilir.");
                }

                if (!result.optBoolean("ok", false)) {
                    sendJson(out, 400, result.toString());
                    return;
                }
                result.put("state", r.getPublicState(actorId, currentJoinUrl(), canServeApk()));
                sendJson(out, 200, result.toString());
                return;
            }

            if ("GET".equals(method) && "/api/apk".equals(path)) {
                String src = ctx.getApplicationInfo().sourceDir;
                File apk = src == null ? null : new File(src);
                if (apk == null || !apk.exists()) {
                    sendJson(out, 404, "{\"error\":\"APK bulunamadı\"}");
                    return;
                }
                String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: application/vnd.android.package-archive\r\n"
                    + "Content-Length: " + apk.length() + "\r\n"
                    + "Content-Disposition: attachment; filename=\"kelime-kovasi.apk\"\r\n"
                    + "Connection: close\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                try (FileInputStream fis = new FileInputStream(apk)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = fis.read(buf)) != -1) out.write(buf, 0, n);
                }
                out.flush();
                return;
            }

            if ("GET".equals(method)) {
                serveAssetFile(out, path);
                return;
            }

            sendJson(out, 404, "{\"error\":\"Not Found\"}");
        } catch (Exception ignored) { }
    }

    private void serveAssetFile(OutputStream out, String path) {
        try {
            String clean = "/".equals(path) ? "index.html" : path.replaceFirst("^/+", "");
            if (clean.contains("..")) {
                sendJson(out, 403, "{\"error\":\"Forbidden\"}");
                return;
            }
            byte[] data;
            try (InputStream is = ctx.getAssets().open("public/" + clean)) {
                data = readStreamBytes(is);
            }
            String mime = "application/octet-stream";
            if (clean.endsWith(".html")) mime = "text/html; charset=utf-8";
            else if (clean.endsWith(".css")) mime = "text/css; charset=utf-8";
            else if (clean.endsWith(".js")) mime = "application/javascript; charset=utf-8";
            else if (clean.endsWith(".json")) mime = "application/json; charset=utf-8";
            else if (clean.endsWith(".svg")) mime = "image/svg+xml";
            else if (clean.endsWith(".png")) mime = "image/png";

            String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: " + mime + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.US_ASCII));
            out.write(data);
            out.flush();
        } catch (Exception e) {
            try { sendJson(out, 404, "{\"error\":\"Not Found\"}"); } catch (Exception ignored) { }
        }
    }

    // ---------------- UDP + mDNS Cihaz Keşfi ----------------
    private void startUdpListener() {
        serverPool.execute(() -> {
            try {
                udpSocket = new DatagramSocket(null);
                udpSocket.setReuseAddress(true);
                udpSocket.setBroadcast(true);
                udpSocket.bind(new InetSocketAddress(UDP_PORT));
                byte[] buf = new byte[4096];
                while (running) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    udpSocket.receive(pkt);
                    String txt = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                    JSONObject o = new JSONObject(txt);
                    if (!"kelimekovasi".equals(o.optString("app"))) continue;
                    String remId = o.optString("deviceId", "");
                    if (remId.isEmpty() || deviceId.equals(remId)) continue;
                    String ip = pkt.getAddress().getHostAddress();
                    if (o.optBoolean("hasActiveRoom", false)) {
                        recordDiscoveredRoom(o, ip);
                    } else {
                        discoveredRooms.remove(remId);
                    }
                    if (o.optBoolean("wantReply", false) && activeRoom != null) {
                        JSONObject reply = buildInfoJson();
                        reply.put("wantReply", false);
                        byte[] rb = reply.toString().getBytes(StandardCharsets.UTF_8);
                        udpSocket.send(new DatagramPacket(rb, rb.length, pkt.getAddress(), UDP_PORT));
                    }
                }
            } catch (Exception ignored) { }
        });
    }

    public void sendDiscoveryBurst(boolean wantReply) {
        serverPool.execute(() -> {
            WifiManager.MulticastLock lock = null;
            try {
                WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    lock = wm.createMulticastLock("kelime_kovasi_udp");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
                JSONObject info = buildInfoJson();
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
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("KK-" + deviceId.substring(0, Math.min(8, deviceId.length())));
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
                    if (!service.getServiceType().contains("_kelimekovasi")) return;
                    if (service.getServiceName().contains(deviceId.substring(0, Math.min(6, deviceId.length())))) return;
                    try {
                        nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                            @Override public void onResolveFailed(NsdServiceInfo s, int err) { }
                            @Override public void onServiceResolved(NsdServiceInfo s) {
                                if (s.getHost() != null) {
                                    final String ip = s.getHost().getHostAddress();
                                    final int p = s.getPort();
                                    serverPool.execute(() -> probeHostHttp(ip, p));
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

    private void recordDiscoveredRoom(JSONObject o, String ip) {
        String id = o.optString("deviceId", ip);
        if (deviceId.equals(id)) return;
        DiscoveredRoom r = new DiscoveredRoom();
        r.deviceId = id;
        r.roomId = o.optString("roomId", "");
        r.roomName = o.optString("roomName", "Kelime Odası");
        r.hostName = o.optString("hostName", ip);
        r.ip = ip;
        r.httpPort = o.optInt("httpPort", HTTP_PORT);
        r.playerCount = o.optInt("playerCount", 1);
        r.phase = o.optString("phase", "lobby");
        r.lastSeenAt = System.currentTimeMillis();
        discoveredRooms.put(id, r);
    }

    private void pruneRooms() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, DiscoveredRoom>> it = discoveredRooms.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().lastSeenAt > 30000L) it.remove();
        }
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        byte[] data = (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8);
        String statusText = code == 200 ? "OK" : (code == 400 ? "Bad Request" : (code == 403 ? "Forbidden" : "Not Found"));
        String hdr = "HTTP/1.1 " + code + " " + statusText + "\r\n"
            + "Content-Type: application/json; charset=utf-8\r\n"
            + "Content-Length: " + data.length + "\r\n"
            + "Access-Control-Allow-Origin: *\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                try {
                    return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                } catch (Exception e) {
                    return pair.substring(eq + 1);
                }
            }
        }
        return "";
    }

    private static int parseIntSafe(String s) {
        return parseIntSafe(s, 0);
    }

    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s); } catch (Exception e) { return def; }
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

    private static byte[] readStreamBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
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
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) return host;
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
