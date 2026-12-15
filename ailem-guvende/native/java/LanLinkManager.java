package com.erhan.ailemguvende;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.util.Base64;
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
import java.security.KeyPair;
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
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Aynı Wi-Fi / LAN ağı üzerinde sunucusuz keşif (UDP + mDNS + /24 Alt Ağ Taraması),
 * tek tıkla ECDH şifreli eşleştirme onayı, anlık talimat gönderimi,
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
        void onPairRequestsChanged();
        void onPairingCompleted(boolean ok, String message);
    }

    public static class PeerInfo {
        public String deviceId;
        public String deviceName;
        public String model;
        public String role;
        public String familyId;
        public String familyHash;
        public String keyCheck;
        public long masterCreatedAtMs;
        public String ip;
        public int httpPort;
        public long versionCode;
        public String versionName;
        public long lastSeenAt;
    }

    public static class InboundPairRequest {
        public String requestId;
        public String deviceId;
        public String deviceName;
        public String model;
        public String ip;
        public String pairPin;
        public String clientPubKeyB64;
        public String status; // pending | approved | rejected
        public String masterPubKeyB64;
        public String encryptedBundle;
        public long createdAtMs;
    }

    public static class OutboundPairSession {
        public boolean active;
        public String status; // pending | approved | rejected | error
        public String requestId;
        public String pairPin;
        public String masterIp;
        public int masterPort;
        public String masterName;
        public String message;
    }

    private final Context ctx;
    private final GuardianState state;
    private final Callback callback;
    private final ConcurrentHashMap<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, InboundPairRequest> inboundRequests = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean subnetScanning = new AtomicBoolean(false);

    private volatile long lastSubnetScanMs = 0L;
    private volatile OutboundPairSession outboundPair = null;
    private volatile String lastCommandError = "";

    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;
    private int actualHttpPort = HTTP_PORT;
    private volatile boolean running = false;

    public String getLastCommandError() {
        return lastCommandError;
    }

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
            pruneOldPairRequests();
            sendDiscoveryBurst(false);
            if (!state.isConfigured() || getLanMasterPeers().isEmpty()) {
                long now = System.currentTimeMillis();
                if (now - lastSubnetScanMs > 25_000L) {
                    scanLocalSubnetAsync();
                }
            }
        }, 1, 12, TimeUnit.SECONDS);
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

    public void discoverNow() {
        sendDiscoveryBurst(true);
        scanLocalSubnetAsync();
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
                o.put("familyId", p.familyId == null ? "" : p.familyId);
                o.put("keyCheck", p.keyCheck == null ? "" : p.keyCheck);
                o.put("masterCreatedAtMs", p.masterCreatedAtMs);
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

    public List<PeerInfo> getLanMasterPeers() {
        List<PeerInfo> out = new ArrayList<>();
        for (PeerInfo p : peers.values()) {
            if (GuardianState.ROLE_MASTER.equals(p.role)) {
                out.add(p);
            }
        }
        return out;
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
        lastCommandError = "";
        java.util.Set<String> triedIds = new java.util.HashSet<>();
        java.util.Set<String> triedEndpoints = new java.util.HashSet<>();

        for (PeerInfo p : getMatchingFamilyPeers()) {
            if (!"ALL".equalsIgnoreCase(targetId) && !targetId.equals(p.deviceId)) continue;
            if (GuardianState.ROLE_TARGET.equals(p.role) || "ALL".equalsIgnoreCase(targetId)) {
                triedIds.add(p.deviceId);
                String ep = p.ip + ":" + p.httpPort;
                triedEndpoints.add(ep);
                JSONObject resp = postJson(p.ip, p.httpPort, "/api/command", signedEnvelope.toString());
                if (resp != null && resp.optBoolean("ok", false)) {
                    sent = true;
                    JSONObject st = resp.optJSONObject("status");
                    if (st != null && callback != null) {
                        callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    }
                } else if (resp != null && !resp.optBoolean("ignored", false) && !resp.optString("error", "").isEmpty()) {
                    lastCommandError = (p.deviceName != null ? p.deviceName : p.ip) + ": " + resp.optString("error");
                }
            }
        }

        // peers önbelleği süresi dolmuşsa veya UDP engelliyse kayıtlı hedef IP'lere doğrudan gönder
        JSONArray savedTargets = state.getPairedTargetsList();
        for (int i = 0; i < savedTargets.length(); i++) {
            JSONObject t = savedTargets.optJSONObject(i);
            if (t == null) continue;
            String tid = t.optString("deviceId", "");
            if (tid.isEmpty() || triedIds.contains(tid)) continue;
            if (!"ALL".equalsIgnoreCase(targetId) && !targetId.equals(tid)) continue;
            String tip = t.optString("localIp", "");
            int tport = t.optInt("httpPort", HTTP_PORT);
            if (tport <= 0) tport = HTTP_PORT;
            String ep = tip + ":" + tport;
            if (tip.isEmpty() || triedEndpoints.contains(ep)) continue;
            triedIds.add(tid);
            triedEndpoints.add(ep);
            JSONObject resp = postJson(tip, tport, "/api/command", signedEnvelope.toString());
            if (resp != null && resp.optBoolean("ok", false)) {
                sent = true;
                JSONObject st = resp.optJSONObject("status");
                if (st != null && callback != null) {
                    callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                }
                probeHostHttp(tip, tport);
            } else if (resp != null && !resp.optBoolean("ignored", false) && !resp.optString("error", "").isEmpty()) {
                lastCommandError = t.optString("deviceName", tip) + ": " + resp.optString("error");
            }
        }
        return sent;
    }

    public void pushStatusToLanMasters(JSONObject statusJson) {
        if (!state.isLanEnabled() || statusJson == null) return;
        pool.execute(() -> {
            java.util.Set<String> tried = new java.util.HashSet<>();
            for (PeerInfo p : getMatchingFamilyPeers()) {
                if (GuardianState.ROLE_MASTER.equals(p.role)) {
                    tried.add(p.ip + ":" + p.httpPort);
                    postJson(p.ip, p.httpPort, "/api/status", statusJson.toString());
                }
            }
            String mIp = state.getLastMasterIp();
            int mPort = state.getLastMasterPort();
            String ep = mIp + ":" + mPort;
            if (!mIp.isEmpty() && !tried.contains(ep)) {
                postJson(mIp, mPort, "/api/status", statusJson.toString());
            }
        });
    }

    public void pollTargetsStatusNow() {
        pool.execute(() -> {
            java.util.Set<String> triedIds = new java.util.HashSet<>();
            java.util.Set<String> triedEndpoints = new java.util.HashSet<>();
            for (PeerInfo p : getMatchingFamilyPeers()) {
                if (GuardianState.ROLE_TARGET.equals(p.role)) {
                    triedIds.add(p.deviceId);
                    triedEndpoints.add(p.ip + ":" + p.httpPort);
                    JSONObject st = getJson(p.ip, p.httpPort, "/api/status");
                    if (st != null && callback != null) {
                        callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    }
                }
            }
            JSONArray saved = state.getPairedTargetsList();
            for (int i = 0; i < saved.length(); i++) {
                JSONObject t = saved.optJSONObject(i);
                if (t == null) continue;
                String tid = t.optString("deviceId", "");
                String tip = t.optString("localIp", "");
                int tport = t.optInt("httpPort", HTTP_PORT);
                if (tport <= 0) tport = HTTP_PORT;
                String ep = tip + ":" + tport;
                if (tid.isEmpty() || tip.isEmpty() || triedIds.contains(tid) || triedEndpoints.contains(ep)) continue;
                triedIds.add(tid);
                triedEndpoints.add(ep);
                JSONObject st = getJson(tip, tport, "/api/status");
                if (st != null && callback != null) {
                    callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    probeHostHttp(tip, tport);
                }
            }
        });
    }

    public JSONObject probeHostHttp(String ip, int port) {
        JSONObject info = getJsonFast(ip, port, "/api/info", 550, 1200);
        if (info != null && "ailemguvende".equals(info.optString("app"))) {
            boolean ch = recordPeerFromJson(info, ip);
            if (GuardianState.ROLE_MASTER.equals(state.getRole())) {
                postJson(ip, port, "/api/master-announce", getDeviceInfoJson().toString());
            }
            if (ch && callback != null) callback.onPeersChanged(getPeersJson());
            return info;
        }
        return null;
    }

    public JSONObject probeAndSyncManualIp(String rawHost) {
        JSONObject res = new JSONObject();
        try {
            String clean = rawHost == null ? "" : rawHost.trim();
            String ip = clean;
            int port = HTTP_PORT;
            int col = clean.lastIndexOf(':');
            if (col > 0 && col < clean.length() - 1) {
                ip = clean.substring(0, col).trim();
                try { port = Integer.parseInt(clean.substring(col + 1).trim()); } catch (Exception ignored) { }
            }
            if (ip.isEmpty()) {
                res.put("ok", false);
                res.put("error", "Geçerli bir IP adresi yazın.");
                return res;
            }
            JSONObject info = getJsonFast(ip, port, "/api/info", 2500, 3500);
            if (info == null || !"ailemguvende".equals(info.optString("app"))) {
                res.put("ok", false);
                res.put("error", ip + ":" + port + " adresinde Ailem Güvende'ye ulaşılamadı. Cihazın aynı Wi-Fi ağında olduğundan ve uygulamanın en az bir kez açıldığından emin olun.");
                return res;
            }

            boolean changed = recordPeerFromJson(info, ip);
            if (GuardianState.ROLE_MASTER.equals(state.getRole())) {
                postJson(ip, port, "/api/master-announce", getDeviceInfoJson().toString());
            }
            if (changed && callback != null) callback.onPeersChanged(getPeersJson());

            String peerName = info.optString("deviceName", ip);
            String peerRole = info.optString("role", "");
            String peerFamHash = info.optString("familyHash", "");
            String peerKeyCheck = info.optString("keyCheck", "");
            String peerFam = info.optString("familyId", "");
            String myFamHash = myFamilyHash();
            String myKey = myKeyCheck();

            res.put("ok", true);
            res.put("deviceName", peerName);
            res.put("role", peerRole);
            res.put("ip", ip);
            res.put("httpPort", info.optInt("httpPort", port));

            if (GuardianState.ROLE_TARGET.equals(peerRole) && !myFamHash.isEmpty() && myFamHash.equals(peerFamHash)) {
                if (!myKey.isEmpty() && !peerKeyCheck.isEmpty() && !myKey.equals(peerKeyCheck)) {
                    res.put("matched", false);
                    res.put("reason", "key_mismatch");
                    res.put("message", peerName + " (" + ip + ") aynı Aile Kodunda ancak ŞİFRESİ/ANAHTARI UYUŞMUYOR! Komutlar bu yüzden reddedilir; o cihazı 'Ana Cihaza Bağlan' ile yeniden eşleştirin.");
                    return res;
                }
                JSONObject st = getJsonFast(ip, info.optInt("httpPort", port), "/api/status", 2500, 5000);
                if (st != null && callback != null) {
                    callback.onRemoteStatusReceived(st, "Wi-Fi LAN");
                    res.put("matched", true);
                    res.put("message", peerName + " (" + ip + ") başarıyla eklendi ve durumu çekildi.");
                    return res;
                }
                res.put("matched", true);
                res.put("message", peerName + " bulundu ancak durum cevabı okunamadı; tekrar deneyin.");
                return res;
            }

            res.put("matched", false);
            if (GuardianState.ROLE_UNCONFIGURED.equals(peerRole)) {
                res.put("reason", "unconfigured");
                res.put("message", peerName + " (" + ip + ") bulundu ama henüz kurulumu yapılmamış. Ana Cihaz bilgisi cihaza gönderildi; şimdi o cihazda 'Ana Cihaza Bağlan ve Onay İste'ye basın.");
            } else if (GuardianState.ROLE_MASTER.equals(peerRole)) {
                res.put("reason", "duplicate_master");
                res.put("message", peerName + " (" + ip + ") yanlışlıkla 'Ana Cihaz' modunda kurulmuş! İki yönetici çalışmaz; o cihazda 'Hedef Cihaz Moduna Geç' veya 'Feragat Et' butonunu kullanın.");
            } else {
                res.put("reason", "family_mismatch");
                res.put("message", peerName + " (" + ip + ") farklı bir Aile Kodunda (" + (peerFam.isEmpty() ? "-" : peerFam) + "). Eşitlemek için bu cihazdaki Eşleştirme Kodu ile yeniden Hedef Cihaz olarak bağlayın.");
            }
        } catch (Exception e) {
            try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
        }
        return res;
    }

    public void scanLocalSubnetAsync() {
        if (!state.isLanEnabled() || subnetScanning.getAndSet(true)) return;
        lastSubnetScanMs = System.currentTimeMillis();
        pool.execute(() -> {
            ExecutorService scanPool = Executors.newFixedThreadPool(24);
            try {
                String myIp = getLocalIpv4();
                if (myIp == null || !myIp.contains(".")) return;
                String prefix = myIp.substring(0, myIp.lastIndexOf('.') + 1);
                for (int i = 1; i <= 254; i++) {
                    final String candidate = prefix + i;
                    if (candidate.equals(myIp)) continue;
                    scanPool.execute(() -> probeHostHttp(candidate, HTTP_PORT));
                }
                scanPool.shutdown();
                scanPool.awaitTermination(8, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            } finally {
                scanPool.shutdownNow();
                subnetScanning.set(false);
            }
        });
    }

    public String getLocalApkServeUrl() {
        String ip = getLocalIpv4();
        if (ip == null || ip.isEmpty()) return "";
        return "http://" + ip + ":" + actualHttpPort + "/api/apk";
    }

    // ---------------- ECDH Tek Tıkla LAN Eşleştirme ----------------

    public JSONArray getInboundPairRequestsJson() {
        pruneOldPairRequests();
        JSONArray arr = new JSONArray();
        for (InboundPairRequest r : inboundRequests.values()) {
            if (!"pending".equals(r.status)) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("requestId", r.requestId);
                o.put("deviceId", r.deviceId);
                o.put("deviceName", r.deviceName);
                o.put("model", r.model);
                o.put("ip", r.ip);
                o.put("pairPin", r.pairPin);
                o.put("createdAtMs", r.createdAtMs);
                arr.put(o);
            } catch (Exception ignored) { }
        }
        return arr;
    }

    public boolean approvePairRequest(String requestId) {
        if (!GuardianState.ROLE_MASTER.equals(state.getRole()) || !state.isMasterSessionActive()) {
            return false;
        }
        InboundPairRequest req = inboundRequests.get(requestId);
        if (req == null || !"pending".equals(req.status)) return false;
        try {
            JSONObject bundle = state.exportPairingBundle();
            if (!bundle.has("familyId")) return false;
            KeyPair kp = GuardianCrypto.generateEcdhKeyPair();
            String masterPubB64 = Base64.encodeToString(kp.getPublic().getEncoded(), Base64.NO_WRAP);
            String wrapAesB64 = GuardianCrypto.deriveEcdhAesKeyB64(kp.getPrivate(), req.clientPubKeyB64, req.pairPin);
            String enc = GuardianCrypto.encryptAesGcm(bundle.toString(), wrapAesB64);

            req.masterPubKeyB64 = masterPubB64;
            req.encryptedBundle = enc;
            req.status = "approved";
            state.addTamperLog("ESLESME_ONAY", req.deviceName + " (" + req.ip + ") Hedef Cihaz olarak onaylandı");
            if (callback != null) callback.onPairRequestsChanged();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean rejectPairRequest(String requestId) {
        if (!GuardianState.ROLE_MASTER.equals(state.getRole()) || !state.isMasterSessionActive()) {
            return false;
        }
        InboundPairRequest req = inboundRequests.get(requestId);
        if (req == null) return false;
        req.status = "rejected";
        if (callback != null) callback.onPairRequestsChanged();
        return true;
    }

    public JSONObject requestLanPairing(String masterIp, int masterPort, String deviceName) {
        JSONObject out = new JSONObject();
        try {
            final String cleanName = (deviceName == null || deviceName.trim().isEmpty())
                    ? state.getDeviceName() : deviceName.trim();
            final KeyPair kp = GuardianCrypto.generateEcdhKeyPair();
            final String pubB64 = Base64.encodeToString(kp.getPublic().getEncoded(), Base64.NO_WRAP);
            final String requestId = UUID.randomUUID().toString();
            final String pairPin = GuardianCrypto.generateFourDigitPin();

            JSONObject body = new JSONObject();
            body.put("requestId", requestId);
            body.put("deviceId", state.getDeviceId());
            body.put("deviceName", cleanName);
            body.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            body.put("clientPubKeyB64", pubB64);
            body.put("pairPin", pairPin);

            int port = masterPort > 0 ? masterPort : HTTP_PORT;
            JSONObject resp = postJson(masterIp, port, "/api/pair-request", body.toString());
            if (resp == null || !resp.optBoolean("ok", false)) {
                out.put("ok", false);
                out.put("error", resp != null ? resp.optString("error", "Ana cihaz yanıt vermedi") : "Ana cihaza ulaşılamadı");
                return out;
            }

            OutboundPairSession sess = new OutboundPairSession();
            sess.active = true;
            sess.status = "pending";
            sess.requestId = requestId;
            sess.pairPin = pairPin;
            sess.masterIp = masterIp;
            sess.masterPort = port;
            sess.masterName = resp.optString("masterName", masterIp);
            sess.message = "Ana cihazdan onay bekleniyor (Kod: " + pairPin + ")";
            outboundPair = sess;

            pool.execute(() -> pollOutboundPairingLoop(sess, kp, cleanName));

            out.put("ok", true);
            out.put("requestId", requestId);
            out.put("pairPin", pairPin);
            out.put("masterName", sess.masterName);
        } catch (Exception e) {
            try {
                out.put("ok", false);
                out.put("error", e.getMessage());
            } catch (Exception ignored) { }
        }
        return out;
    }

    public JSONObject getOutboundPairStateJson() {
        JSONObject o = new JSONObject();
        OutboundPairSession s = outboundPair;
        try {
            if (s == null) {
                o.put("active", false);
                return o;
            }
            o.put("active", s.active);
            o.put("status", s.status);
            o.put("requestId", s.requestId);
            o.put("pairPin", s.pairPin);
            o.put("masterIp", s.masterIp);
            o.put("masterName", s.masterName);
            o.put("message", s.message);
        } catch (Exception ignored) { }
        return o;
    }

    private void pollOutboundPairingLoop(OutboundPairSession sess, KeyPair kp, String deviceName) {
        long deadline = System.currentTimeMillis() + 180_000L;
        while (running && sess.active && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(1500);
                JSONObject st = getJson(sess.masterIp, sess.masterPort, "/api/pair-status?requestId=" + sess.requestId);
                if (st == null) continue;
                String status = st.optString("status", "pending");
                if ("approved".equals(status)) {
                    String masterPub = st.optString("masterPubKeyB64", "");
                    String encBundle = st.optString("encryptedBundle", "");
                    String aesKey = GuardianCrypto.deriveEcdhAesKeyB64(kp.getPrivate(), masterPub, sess.pairPin);
                    String plain = GuardianCrypto.decryptAesGcm(encBundle, aesKey);
                    JSONObject bundle = new JSONObject(plain);
                    boolean applied = state.applyPairedTargetBundle(bundle, deviceName);
                    if (applied) {
                        state.setLastMasterEndpoint(sess.masterIp, sess.masterPort);
                    }
                    sess.active = false;
                    sess.status = applied ? "approved" : "error";
                    sess.message = applied ? "Ana cihaz onayladı! Hedef Cihaz kuruldu." : "Anahtar paketi uygulanamadı.";
                    if (callback != null) callback.onPairingCompleted(applied, sess.message);
                    return;
                } else if ("rejected".equals(status)) {
                    sess.active = false;
                    sess.status = "rejected";
                    sess.message = "Ana cihaz eşleşme isteğini reddetti.";
                    if (callback != null) callback.onPairingCompleted(false, sess.message);
                    return;
                }
            } catch (Exception e) {
                // Geçici ağ hatasında tekrar dene
            }
        }
        if (sess.active) {
            sess.active = false;
            sess.status = "error";
            sess.message = "Onay süresi doldu. Tekrar deneyin.";
            if (callback != null) callback.onPairingCompleted(false, sess.message);
        }
    }

    private void pruneOldPairRequests() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, InboundPairRequest>> it = inboundRequests.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().createdAtMs > 240_000L) {
                it.remove();
            }
        }
    }

    private String myFamilyHash() {
        String fam = state.getFamilyId();
        return fam.isEmpty() ? "" : GuardianCrypto.sha256Hex("FAM|" + fam).substring(0, 16);
    }

    private String myKeyCheck() {
        String hmac = state.getHmacKeyB64();
        return hmac.isEmpty() ? "" : GuardianCrypto.sha256Hex("KEYCHK|" + hmac).substring(0, 12);
    }

    private JSONObject getDeviceInfoJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "ailemguvende");
            o.put("deviceId", state.getDeviceId());
            o.put("deviceName", state.getDeviceName());
            o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("role", state.getRole());
            o.put("familyId", state.isConfigured() ? state.getFamilyId() : "");
            o.put("familyHash", myFamilyHash());
            o.put("keyCheck", myKeyCheck());
            o.put("masterCreatedAtMs", GuardianState.ROLE_MASTER.equals(state.getRole()) ? state.getMasterCreatedAtMs() : 0L);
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
            String rawTarget = parts[1];
            String query = "";
            String path = rawTarget;
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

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
            } else if ("POST".equals(method) && "/api/pair-request".equals(path)) {
                if (!GuardianState.ROLE_MASTER.equals(state.getRole())) {
                    sendJson(out, 403, "{\"ok\":false,\"error\":\"Bu cihaz Ana Cihaz değil\"}");
                    return;
                }
                byte[] body = readFixed(in, Math.min(contentLen, 65536));
                JSONObject reqJson = new JSONObject(new String(body, StandardCharsets.UTF_8));
                InboundPairRequest pr = new InboundPairRequest();
                pr.requestId = reqJson.optString("requestId", UUID.randomUUID().toString());
                pr.deviceId = reqJson.optString("deviceId", "");
                pr.deviceName = reqJson.optString("deviceName", "Yeni Cihaz");
                pr.model = reqJson.optString("model", "");
                pr.ip = s.getInetAddress().getHostAddress();
                pr.pairPin = reqJson.optString("pairPin", "0000");
                pr.clientPubKeyB64 = reqJson.optString("clientPubKeyB64", "");
                pr.status = "pending";
                pr.createdAtMs = System.currentTimeMillis();
                if (pr.deviceId.isEmpty() || pr.clientPubKeyB64.isEmpty()) {
                    sendJson(out, 400, "{\"ok\":false,\"error\":\"Eksik eşleşme bilgisi\"}");
                    return;
                }
                inboundRequests.put(pr.requestId, pr);
                if (callback != null) callback.onPairRequestsChanged();
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("masterName", state.getDeviceName());
                sendJson(out, 200, resp.toString());
            } else if ("GET".equals(method) && "/api/pair-status".equals(path)) {
                String reqId = extractQueryParam(query, "requestId");
                InboundPairRequest pr = inboundRequests.get(reqId);
                JSONObject resp = new JSONObject();
                if (pr == null) {
                    resp.put("status", "not_found");
                } else {
                    resp.put("status", pr.status);
                    if ("approved".equals(pr.status)) {
                        resp.put("masterPubKeyB64", pr.masterPubKeyB64);
                        resp.put("encryptedBundle", pr.encryptedBundle);
                    }
                }
                sendJson(out, 200, resp.toString());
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
            } else if ("POST".equals(method) && "/api/master-announce".equals(path)) {
                byte[] body = readFixed(in, Math.min(contentLen, 65536));
                JSONObject info = new JSONObject(new String(body, StandardCharsets.UTF_8));
                if ("ailemguvende".equals(info.optString("app"))) {
                    String remIp = s.getInetAddress().getHostAddress();
                    boolean changed = recordPeerFromJson(info, remIp);
                    String myFamHash = myFamilyHash();
                    if (!myFamHash.isEmpty() && myFamHash.equals(info.optString("familyHash", ""))) {
                        state.setLastMasterEndpoint(remIp, info.optInt("httpPort", HTTP_PORT));
                    }
                    if (callback != null && (changed || !state.isConfigured())) {
                        callback.onPeersChanged(getPeersJson());
                    }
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
        String newRole = o.optString("role", "");
        String newFam = o.optString("familyId", "");
        String newKeyChk = o.optString("keyCheck", "");
        boolean changed = existing == null
                || !ip.equals(p.ip)
                || !newRole.equals(p.role)
                || !newFam.equals(p.familyId)
                || !newKeyChk.equals(p.keyCheck == null ? "" : p.keyCheck)
                || p.versionCode != o.optLong("versionCode", 0L);
        p.deviceId = id;
        p.deviceName = o.optString("deviceName", ip);
        p.model = o.optString("model", "");
        p.role = newRole;
        p.familyId = newFam;
        p.familyHash = o.optString("familyHash", "");
        p.keyCheck = newKeyChk;
        p.masterCreatedAtMs = o.optLong("masterCreatedAtMs", 0L);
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

    private static String extractQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(pair.substring(0, eq))) {
                return pair.substring(eq + 1);
            }
        }
        return "";
    }

    private static JSONObject getJson(String ip, int port, String path) {
        return getJsonFast(ip, port, path, 4000, 6000);
    }

    private static JSONObject getJsonFast(String ip, int port, String path, int connMs, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + path).openConnection();
            c.setConnectTimeout(connMs);
            c.setReadTimeout(readMs);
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
            int code = c.getResponseCode();
            if (code >= 200 && code < 500) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                InputStream stream = code < 400 ? c.getInputStream() : c.getErrorStream();
                if (stream != null) {
                    try (InputStream in = stream) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    }
                    return new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                }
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
