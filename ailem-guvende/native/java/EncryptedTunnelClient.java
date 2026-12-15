package com.erhan.ailemguvende;

import android.content.Context;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/**
 * Firebase/veritabanı kurmadan çalışan çoklu internet aktarım istemcisi:
 * 1) Uçtan uca AES-256-GCM şifreli anonim tünel (ntfy.sh veya kendi ntfy sunucunuz)
 * 2) Özel WebDAV / HTTP dosya URL'si (PUT/GET)
 * Gelen geçerli talimatları cihazdaki yerel talimat.json dosya yoluna yazar.
 */
public class EncryptedTunnelClient {
    public interface Callback {
        void onCommandEnvelopeReceived(String rawEnvelopeJson, String channelName);
        void onTargetStatusReceived(JSONObject statusJson, String channelName);
        void onTargetAppsChunkReceived(JSONObject chunkJson, String channelName);
    }

    private final Context ctx;
    private final GuardianState state;
    private final Callback callback;
    private final ExecutorService ioPool = Executors.newCachedThreadPool();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile HttpURLConnection activeSseConn;
    private volatile String lastCustomCmdHash = "";
    private volatile String lastCustomStatusHash = "";

    public EncryptedTunnelClient(Context context, Callback cb) {
        this.ctx = context.getApplicationContext();
        this.state = GuardianState.get(ctx);
        this.callback = cb;
    }

    public void start() {
        if (running.getAndSet(true)) return;
        ioPool.execute(this::sseLoop);
    }

    public void stop() {
        running.set(false);
        HttpURLConnection c = activeSseConn;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    public void restartStream() {
        HttpURLConnection c = activeSseConn;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    public String getCommandTopic() {
        String p = state.getTopicPrefix();
        return p.isEmpty() ? "" : (p + "-cmd");
    }

    public String getStatusTopic() {
        String p = state.getTopicPrefix();
        return p.isEmpty() ? "" : (p + "-status");
    }

    public boolean publishEncryptedCommand(JSONObject signedEnvelope) {
        if (!state.isConfigured() || signedEnvelope == null) return false;
        boolean anyOk = false;
        try {
            String encrypted = GuardianCrypto.encryptAesGcm(signedEnvelope.toString(), state.getAesKeyB64());
            if (state.isTunnelEnabled() && !getCommandTopic().isEmpty()) {
                String url = state.getTunnelBaseUrl() + "/" + getCommandTopic();
                if (httpPostText(url, encrypted, "")) anyOk = true;
            }
            String customUrl = state.getCustomFileUrl();
            if (!customUrl.isEmpty()) {
                if (httpPutText(customUrl, encrypted, state.getCustomFileAuth())) anyOk = true;
            }
        } catch (Exception ignored) { }
        return anyOk;
    }

    public boolean publishEncryptedStatus(JSONObject statusJson) {
        if (!state.isConfigured() || statusJson == null) return false;
        boolean anyOk = false;
        try {
            // ntfy.sh 4 KB mesaj sınırını aşmamak için çekirdek durumu ve uygulama listesini ayır
            org.json.JSONArray apps = statusJson.optJSONArray("installedApps");
            JSONObject coreStatus = new JSONObject(statusJson.toString());
            coreStatus.remove("installedApps");

            String encryptedCore = GuardianCrypto.encryptAesGcm(coreStatus.toString(), state.getAesKeyB64());
            if (state.isTunnelEnabled() && !getStatusTopic().isEmpty()) {
                String url = state.getTunnelBaseUrl() + "/" + getStatusTopic();
                if (httpPostText(url, encryptedCore, "")) anyOk = true;

                if (apps != null && apps.length() > 0) {
                    int chunkSize = 22;
                    int total = (apps.length() + chunkSize - 1) / chunkSize;
                    for (int cIdx = 0; cIdx < total; cIdx++) {
                        org.json.JSONArray slice = new org.json.JSONArray();
                        int end = Math.min(apps.length(), (cIdx + 1) * chunkSize);
                        for (int j = cIdx * chunkSize; j < end; j++) {
                            JSONObject a = apps.optJSONObject(j);
                            if (a == null) continue;
                            JSONObject compact = new JSONObject();
                            compact.put("p", a.optString("packageName", ""));
                            compact.put("n", a.optString("appName", ""));
                            compact.put("s", a.optBoolean("isSystem", false) ? 1 : 0);
                            slice.put(compact);
                        }
                        JSONObject chunkMsg = new JSONObject();
                        chunkMsg.put("type", "APPS_CHUNK");
                        chunkMsg.put("deviceId", statusJson.optString("deviceId", ""));
                        chunkMsg.put("familyId", statusJson.optString("familyId", ""));
                        chunkMsg.put("chunkIndex", cIdx);
                        chunkMsg.put("totalChunks", total);
                        chunkMsg.put("apps", slice);
                        String encChunk = GuardianCrypto.encryptAesGcm(chunkMsg.toString(), state.getAesKeyB64());
                        httpPostText(url, encChunk, "");
                    }
                }
            }
            String customStatusUrl = state.getCustomStatusUrl();
            if (!customStatusUrl.isEmpty()) {
                String encryptedFull = GuardianCrypto.encryptAesGcm(statusJson.toString(), state.getAesKeyB64());
                if (httpPutText(customStatusUrl, encryptedFull, state.getCustomFileAuth())) anyOk = true;
            }
        } catch (Exception ignored) { }
        return anyOk;
    }

    public void pollOnceNow() {
        ioPool.execute(() -> {
            if (!state.isConfigured() || !state.isTunnelEnabled()) return;
            String role = state.getRole();
            if (GuardianState.ROLE_TARGET.equals(role)) {
                pollNtfyTopic(getCommandTopic(), true);
                pollCustomUrl(state.getCustomFileUrl(), true);
            } else if (GuardianState.ROLE_MASTER.equals(role)) {
                pollNtfyTopic(getStatusTopic(), false);
                pollCustomUrl(state.getCustomStatusUrl(), false);
            }
        });
    }

    private void sseLoop() {
        while (running.get()) {
            try {
                if (!state.isConfigured() || !state.isTunnelEnabled() || getCommandTopic().isEmpty()) {
                    Thread.sleep(4000);
                    continue;
                }
                String role = state.getRole();
                boolean isTarget = GuardianState.ROLE_TARGET.equals(role);
                String topic = isTarget ? getCommandTopic() : getStatusTopic();
                if (topic.isEmpty()) {
                    Thread.sleep(4000);
                    continue;
                }

                // Bağlanırken kaçırılan son 10 dakikalık mesajları da al
                String since = state.getLastTunnelMsgId();
                String sseUrl = state.getTunnelBaseUrl() + "/" + topic + "/sse?since=" + (since.isEmpty() ? "10m" : since);

                URL u = new URL(sseUrl);
                HttpURLConnection c = (HttpURLConnection) u.openConnection();
                activeSseConn = c;
                c.setConnectTimeout(15000);
                c.setReadTimeout(75000);
                c.setRequestProperty("Accept", "text/event-stream");
                c.setRequestProperty("User-Agent", "AilemGuvende/1.0");

                int code = c.getResponseCode();
                if (code >= 200 && code < 300) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        StringBuilder dataBuf = new StringBuilder();
                        while (running.get() && (line = br.readLine()) != null) {
                            if (line.startsWith("data:")) {
                                dataBuf.append(line.substring(5).trim());
                            } else if (line.isEmpty() && dataBuf.length() > 0) {
                                handleNtfyEventJson(dataBuf.toString(), isTarget);
                                dataBuf.setLength(0);
                            }
                        }
                    }
                } else {
                    if (code >= 400 && !since.isEmpty()) {
                        state.setLastTunnelMsgId("");
                    }
                    Thread.sleep(6000);
                }
            } catch (Exception e) {
                try { Thread.sleep(5000); } catch (InterruptedException ignored) { }
            } finally {
                HttpURLConnection c = activeSseConn;
                activeSseConn = null;
                if (c != null) {
                    try { c.disconnect(); } catch (Exception ignored) { }
                }
            }
        }
    }

    private void pollNtfyTopic(String topic, boolean expectingCommand) {
        if (topic == null || topic.isEmpty()) return;
        HttpURLConnection c = null;
        try {
            String since = expectingCommand ? state.getLastTunnelMsgId() : "";
            String url = state.getTunnelBaseUrl() + "/" + topic + "/json?poll=1&since=" + (since.isEmpty() ? "30m" : since);
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "AilemGuvende/1.0");
            int code = c.getResponseCode();
            if (code == 200) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (!line.trim().isEmpty()) {
                            handleNtfyEventJson(line, expectingCommand);
                        }
                    }
                }
            } else if (code >= 400 && expectingCommand && !since.isEmpty()) {
                state.setLastTunnelMsgId("");
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void pollCustomUrl(String urlStr, boolean expectingCommand) {
        if (urlStr == null || urlStr.trim().isEmpty()) return;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr.trim()).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            String auth = state.getCustomFileAuth();
            if (!auth.isEmpty()) c.setRequestProperty("Authorization", auth);
            if (c.getResponseCode() == 200) {
                String body = readUtf8(c.getInputStream()).trim();
                if (body.isEmpty()) return;
                String h = GuardianCrypto.sha256Hex(body);
                if (expectingCommand) {
                    if (h.equals(lastCustomCmdHash)) return;
                    lastCustomCmdHash = h;
                } else {
                    if (h.equals(lastCustomStatusHash)) return;
                    lastCustomStatusHash = h;
                }
                processDecryptedOrRaw(body, expectingCommand, "Özel HTTP/WebDAV");
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void handleNtfyEventJson(String rawJson, boolean expectingCommand) {
        try {
            JSONObject ev = new JSONObject(rawJson);
            String eventType = ev.optString("event", "");
            if (!"message".equals(eventType)) return;
            String id = ev.optString("id", "");
            if (expectingCommand && !id.isEmpty()) {
                state.setLastTunnelMsgId(id);
            }
            String msg = ev.optString("message", "").trim();
            if (msg.isEmpty()) return;
            processDecryptedOrRaw(msg, expectingCommand, "Şifreli İnternet Tüneli");
        } catch (Exception ignored) { }
    }

    private void processDecryptedOrRaw(String payload, boolean expectingCommand, String channelName) {
        try {
            String plain = payload.startsWith("AG1.")
                    ? GuardianCrypto.decryptAesGcm(payload, state.getAesKeyB64())
                    : payload;
            if (expectingCommand) {
                if (callback != null) callback.onCommandEnvelopeReceived(plain, channelName);
            } else {
                JSONObject obj = new JSONObject(plain);
                if ("APPS_CHUNK".equals(obj.optString("type"))) {
                    if (callback != null) callback.onTargetAppsChunkReceived(obj, channelName);
                } else {
                    if (callback != null) callback.onTargetStatusReceived(obj, channelName);
                }
            }
        } catch (Exception ignored) { }
    }

    private boolean httpPostText(String urlStr, String body, String authHeader) {
        return sendBody("POST", urlStr, body, authHeader);
    }

    private boolean httpPutText(String urlStr, String body, String authHeader) {
        return sendBody("PUT", urlStr, body, authHeader);
    }

    private boolean sendBody(String method, String urlStr, String body, String authHeader) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod(method);
            c.setDoOutput(true);
            c.setConnectTimeout(10000);
            c.setReadTimeout(12000);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            c.setRequestProperty("User-Agent", "AilemGuvende/1.0");
            if (authHeader != null && !authHeader.isEmpty()) {
                c.setRequestProperty("Authorization", authHeader);
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = c.getOutputStream()) {
                out.write(b);
                out.flush();
            }
            int code = c.getResponseCode();
            return code >= 200 && code < 300;
        } catch (Exception e) {
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String readUtf8(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
