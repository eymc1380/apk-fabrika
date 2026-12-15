package com.erhan.ailemguvende;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Ailem Güvende ana aktivitesi ve Capacitor WebView köprüsü ("AilemNative").
 */
public class MainActivity extends BridgeActivity {
    private GuardianState state;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile String lastSyncedHealthSig = "";
    private ActivityResultLauncher<Intent> folderPickerLauncher;
    private ActivityResultLauncher<Intent> genericSettingsLauncher;
    private ActivityResultLauncher<String[]> permLauncher;

    private final BroadcastReceiver uiReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if ("com.erhan.ailemguvende.ACTION_OTA_PROGRESS".equals(act)) {
                int pct = intent.getIntExtra("pct", 0);
                String msg = intent.getStringExtra("message");
                evalJs("window.onAilemOtaProgress && window.onAilemOtaProgress(" + pct + ", " + JSONObject.quote(msg == null ? "" : msg) + ");");
            } else if ("com.erhan.ailemguvende.ACTION_PEERS_UPDATED".equals(act)) {
                String peers = intent.getStringExtra("peersJson");
                evalJs("window.onAilemPeersChanged && window.onAilemPeersChanged(" + JSONObject.quote(peers == null ? "[]" : peers) + ");");
            } else if ("com.erhan.ailemguvende.ACTION_PAIRING_RESULT".equals(act)) {
                boolean ok = intent.getBooleanExtra("ok", false);
                String msg = intent.getStringExtra("message");
                evalJs("window.onAilemPairingResult && window.onAilemPairingResult(" + ok + ", " + JSONObject.quote(msg == null ? "" : msg) + ");");
            } else {
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            }
        }
    };

    private void schedulePermissionRefreshSweep() {
        final Runnable pass = () -> {
            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            if (state != null && state.isConfigured() && GuardianState.ROLE_TARGET.equals(state.getRole())) {
                String sig = CommandProcessor.collectPermissionsHealth(MainActivity.this).toString();
                if (!sig.equals(lastSyncedHealthSig)) {
                    lastSyncedHealthSig = sig;
                    GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                    if (svc != null) svc.pushStatusEverywhereAsync(false);
                }
            }
        };
        mainHandler.post(pass);
        mainHandler.postDelayed(pass, 650L);
        mainHandler.postDelayed(pass, 1600L);
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = GuardianState.get(this);

        WebView webView = this.getBridge().getWebView();
        WebSettings ws = webView.getSettings();
        ws.setDomStorageEnabled(true);
        webView.addJavascriptInterface(new Bridge(), "AilemNative");

        folderPickerLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> {
                    if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                        Uri treeUri = result.getData().getData();
                        if (treeUri != null) {
                            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
                            try {
                                getContentResolver().takePersistableUriPermission(treeUri, flags);
                            } catch (Exception ignored) { }
                            state.setSafTreeUri(treeUri.toString());
                            GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                            if (svc != null && svc.getFileChannel() != null) {
                                svc.getFileChannel().pollNow();
                            }
                            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
                        }
                    }
                });

        genericSettingsLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(),
                result -> schedulePermissionRefreshSweep());

        permLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(),
                result -> schedulePermissionRefreshSweep());

        IntentFilter f = new IntentFilter();
        f.addAction(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
        f.addAction(CommandProcessor.ACTION_STATUS_UPDATED);
        f.addAction("com.erhan.ailemguvende.ACTION_UI_REFRESH");
        f.addAction("com.erhan.ailemguvende.ACTION_PEERS_UPDATED");
        f.addAction("com.erhan.ailemguvende.ACTION_OTA_PROGRESS");
        f.addAction("com.erhan.ailemguvende.ACTION_PAIRING_RESULT");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(uiReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(uiReceiver, f);
        }

        // Kurulum tamamlanmadan önce bile ağdaki Ana Cihazı bulmak için servisi başlat
        GuardianForegroundService.ensureRunning(this);
    }

    @Override
    public void onResume() {
        super.onResume();
        GuardianAdminReceiver.applyDeviceOwnerPolicies(this);
        GuardianForegroundService.ensureRunning(this);
        GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
        if (svc != null && svc.getLanManager() != null && !state.isConfigured()) {
            svc.getLanManager().discoverNow();
        }
        schedulePermissionRefreshSweep();
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(uiReceiver); } catch (Exception ignored) { }
        super.onDestroy();
    }

    private void evalJs(String js) {
        try {
            WebView wv = getBridge().getWebView();
            if (wv != null) wv.post(() -> wv.evaluateJavascript(js, null));
        } catch (Exception ignored) { }
    }

    private String buildPairingCodeString() {
        try {
            JSONObject cfg = new JSONObject();
            cfg.put("familyId", state.getFamilyId());
            cfg.put("tunnelBaseUrl", state.getTunnelBaseUrl());
            cfg.put("customFileUrl", state.getCustomFileUrl());
            cfg.put("customStatusUrl", state.getCustomStatusUrl());
            cfg.put("localFolderPath", state.getLocalFolderPath());
            String b64 = Base64.encodeToString(cfg.toString().getBytes(StandardCharsets.UTF_8),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            return "AG1CFG:" + b64;
        } catch (Exception e) {
            return state.getFamilyId();
        }
    }

    public class Bridge {

        @JavascriptInterface
        public String getDashboardState() {
            JSONObject o = new JSONObject();
            try {
                boolean configured = state.isConfigured();
                o.put("configured", configured);
                o.put("role", state.getRole());
                o.put("masterSessionActive", state.isMasterSessionActive());
                o.put("masterPassNumericOnly", state.isMasterPasswordNumericOnly());
                boolean accConn = GuardianAccessibilityService.isServiceConnected();
                String enabledAcc = android.provider.Settings.Secure.getString(
                        getContentResolver(),
                        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                boolean accMasterOn = android.provider.Settings.Secure.getInt(
                        getContentResolver(),
                        android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1;
                boolean accSetting = accMasterOn && enabledAcc != null && enabledAcc.contains(getPackageName());
                o.put("accessibilityConnected", accConn);
                o.put("accessibilityInSettings", accSetting);
                o.put("otaDiagnostic", GuardianAccessibilityService.getLastOtaDiagnostic());
                o.put("maintenanceActive", state.isMaintenanceWindowActive());
                o.put("maintenanceRemainingSec", state.getMaintenanceRemainingSec());
                o.put("pinCooldownSec", state.getPinCooldownRemainingSec());
                o.put("deviceId", state.getDeviceId());
                o.put("deviceName", state.getDeviceName());
                o.put("familyId", state.getFamilyId());
                String hmac = state.getHmacKeyB64();
                o.put("keyCheck", hmac.isEmpty() ? "" : GuardianCrypto.sha256Hex("KEYCHK|" + hmac).substring(0, 12));
                o.put("topicPrefix", state.getTopicPrefix());
                o.put("pairingCode", configured ? buildPairingCodeString() : "");

                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
                o.put("versionName", pi.versionName);
                o.put("versionCode", Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : (long) pi.versionCode);

                o.put("screenLocked", state.isScreenLocked());
                o.put("inSleepSchedule", state.isInSleepWindowNow());
                long remMs = state.getLockRemainingMs();
                o.put("lockRemainingSec", remMs < 0 ? -1L : (remMs + 999L) / 1000L);
                o.put("lockMessage", state.getLockMessage());

                o.put("health", CommandProcessor.collectPermissionsHealth(MainActivity.this));
                o.put("adbDeviceOwnerCommand",
                        "adb shell dpm set-device-owner " + getPackageName() + "/.GuardianAdminReceiver");

                JSONObject conn = new JSONObject();
                FileCommandChannel fcc = new FileCommandChannel(MainActivity.this);
                conn.put("localCommandPath", fcc.getActiveDisplayPath());
                conn.put("localFolderPath", state.getLocalFolderPath());
                conn.put("safTreeUri", state.getSafTreeUri());
                conn.put("lanEnabled", state.isLanEnabled());
                conn.put("tunnelEnabled", state.isTunnelEnabled());
                conn.put("tunnelBaseUrl", state.getTunnelBaseUrl());
                conn.put("customFileUrl", state.getCustomFileUrl());
                conn.put("customStatusUrl", state.getCustomStatusUrl());
                conn.put("customFileAuth", state.getCustomFileAuth());
                conn.put("localIp", LanLinkManager.getLocalIpv4());
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                conn.put("localApkUrl", svc != null && svc.getLanManager() != null
                        ? svc.getLanManager().getLocalApkServeUrl() : "");
                o.put("connectionConfig", conn);

                o.put("sleepSchedule", state.getSleepSchedule());
                o.put("audioPolicy", state.getAudioPolicy());
                o.put("currentMusicVolumePct", CommandProcessor.getCurrentMusicVolumePct(MainActivity.this));
                JSONObject prot = new JSONObject();
                prot.put("blockSettingsTamper", state.isBlockSettingsTamper());
                prot.put("blockUninstall", state.isBlockUninstall());
                prot.put("blockFactoryResetIfOwner", state.isBlockFactoryResetIfOwner());
                o.put("protectionFlags", prot);

                o.put("whitelistPackages", state.getWhitelistJsonArray());
                JSONArray appLocksArr = new JSONArray();
                for (GuardianState.AppLockRule r : state.getAppLocks().values()) {
                    appLocksArr.put(r.toJson());
                }
                o.put("appLocks", appLocksArr);
                o.put("tamperLogs", state.getTamperLogs());
                o.put("pairedTargets", state.getPairedTargetsList());
                JSONArray lanPeersArr = svc != null && svc.getLanManager() != null
                        ? new JSONArray(svc.getLanManager().getPeersJson()) : new JSONArray();
                o.put("lanPeers", lanPeersArr);

                JSONArray lanMastersArr = new JSONArray();
                for (int i = 0; i < lanPeersArr.length(); i++) {
                    JSONObject p = lanPeersArr.optJSONObject(i);
                    if (p != null && GuardianState.ROLE_MASTER.equals(p.optString("role"))) {
                        lanMastersArr.put(p);
                    }
                }
                o.put("lanMasters", lanMastersArr);
                o.put("inboundPairRequests", svc != null && svc.getLanManager() != null
                        ? svc.getLanManager().getInboundPairRequestsJson() : new JSONArray());
                o.put("outboundPairState", svc != null && svc.getLanManager() != null
                        ? svc.getLanManager().getOutboundPairStateJson() : new JSONObject());

                android.app.UiModeManager umm = (android.app.UiModeManager) getSystemService(Context.UI_MODE_SERVICE);
                boolean isTv = (umm != null && umm.getCurrentModeType() == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION)
                        || !getPackageManager().hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
                o.put("isTvDevice", isTv);

                o.put("lastUpdateStatus", state.getLastUpdateStatus());
                o.put("scheduledUpdateHHMM", state.getScheduledUpdateHHMM());
                o.put("pendingUpdateUrl", state.getPendingUpdateUrl());
                o.put("githubRepo", state.getGithubRepo());
                o.put("githubTag", state.getGithubTag());

                // Yerel cihazın yüklü uygulamaları yalnızca Hedef modda doldurulur (Ana cihaz kendi uygulamalarını hedef gibi göstermez)
                if (GuardianState.ROLE_TARGET.equals(state.getRole())) {
                    o.put("localApps", CommandProcessor.collectLaunchableAppsJson(MainActivity.this));
                } else {
                    o.put("localApps", new JSONArray());
                }
            } catch (Exception ignored) { }
            return o.toString();
        }

        @JavascriptInterface
        public void discoverLanMastersNow() {
            GuardianForegroundService.ensureRunning(MainActivity.this);
            GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
            if (svc != null && svc.getLanManager() != null) {
                svc.getLanManager().discoverNow();
            }
        }

        @JavascriptInterface
        public String requestPairingWithMaster(String masterIp, int masterPort, String deviceName) {
            GuardianForegroundService.ensureRunning(MainActivity.this);
            GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
            if (svc == null || svc.getLanManager() == null) {
                return "{\"ok\":false,\"error\":\"Ağ servisi henüz hazır değil, birkaç saniye sonra tekrar deneyin.\"}";
            }
            return svc.getLanManager().requestLanPairing(masterIp, masterPort, deviceName).toString();
        }

        @JavascriptInterface
        public String approvePairRequest(String requestId) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    res.put("error", "Onaylamak için önce Ana Şifreyi girmelisiniz.");
                    return res.toString();
                }
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                boolean ok = svc != null && svc.getLanManager() != null
                        && svc.getLanManager().approvePairRequest(requestId);
                res.put("ok", ok);
                if (!ok) res.put("error", "İstek bulunamadı veya süresi doldu.");
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public String rejectPairRequest(String requestId) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    return res.toString();
                }
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                boolean ok = svc != null && svc.getLanManager() != null
                        && svc.getLanManager().rejectPairRequest(requestId);
                res.put("ok", ok);
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public String demoteDuplicateMasterAndPair(String localPassword, String masterIp, int masterPort, String deviceName) {
            JSONObject res = new JSONObject();
            try {
                if (state.isConfigured() && !state.verifyMasterPassword(localPassword)) {
                    res.put("ok", false);
                    res.put("error", "Bu cihazdaki mevcut şifre hatalı.");
                    return res.toString();
                }
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                if (svc == null || svc.getLanManager() == null) {
                    res.put("ok", false);
                    res.put("error", "Ağ servisi hazır değil.");
                    return res.toString();
                }
                return svc.getLanManager().requestLanPairing(masterIp, masterPort, deviceName).toString();
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res.toString();
        }

        @JavascriptInterface
        public String setupDevice(String role, String familyIdOrPairingCode, String masterPassword, String deviceName) {
            JSONObject res = new JSONObject();
            try {
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                if (GuardianState.ROLE_MASTER.equals(role) && svc != null && svc.getLanManager() != null) {
                    java.util.List<LanLinkManager.PeerInfo> masters = svc.getLanManager().getLanMasterPeers();
                    if (!masters.isEmpty()) {
                        LanLinkManager.PeerInfo m = masters.get(0);
                        res.put("ok", false);
                        res.put("error", "Ağda zaten bir Ana Cihaz var (" + m.deviceName + " • " + m.ip + "). İkinci Ana Cihaz kurulamaz; lütfen Hedef Cihaz olarak bağlanın.");
                        return res.toString();
                    }
                }

                if (masterPassword == null || masterPassword.trim().length() < 4) {
                    res.put("ok", false);
                    res.put("error", "Ana şifre en az 4 karakter olmalıdır.");
                    return res.toString();
                }

                String famId = familyIdOrPairingCode == null ? "" : familyIdOrPairingCode.trim();
                if (famId.startsWith("AG1CFG:")) {
                    String b64 = famId.substring(7).trim();
                    String json = new String(Base64.decode(b64, Base64.URL_SAFE | Base64.NO_WRAP), StandardCharsets.UTF_8);
                    JSONObject cfg = new JSONObject(json);
                    famId = cfg.optString("familyId", "");
                    state.setConnectionConfig(
                            true,
                            true,
                            cfg.optString("tunnelBaseUrl", "https://ntfy.sh"),
                            cfg.optString("customFileUrl", ""),
                            cfg.optString("customStatusUrl", ""),
                            state.getCustomFileAuth()
                    );
                    String lfp = cfg.optString("localFolderPath", "");
                    if (!lfp.isEmpty()) state.setLocalFolderPath(lfp);
                }

                boolean ok = state.configureDevice(role, famId, masterPassword.trim(), deviceName);
                if (ok) {
                    GuardianAdminReceiver.applyDeviceOwnerPolicies(MainActivity.this);
                    GuardianForegroundService.ensureRunning(MainActivity.this);
                    svc = GuardianForegroundService.getActiveInstance();
                    if (svc != null) {
                        if (svc.getTunnelClient() != null) {
                            svc.getTunnelClient().restartStream();
                            svc.getTunnelClient().pollOnceNow();
                        }
                        svc.pushStatusEverywhereAsync(true);
                        if (svc.getLanManager() != null) svc.getLanManager().sendDiscoveryBurst(true);
                    }
                }
                res.put("ok", ok);
                res.put("familyId", state.getFamilyId());
                res.put("role", state.getRole());
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res.toString();
        }

        @JavascriptInterface
        public String unlockMasterSession(String password) {
            JSONObject res = new JSONObject();
            try {
                long cool = state.getPinCooldownRemainingSec();
                if (cool > 0) {
                    res.put("ok", false);
                    res.put("error", "Çok fazla yanlış deneme. " + cool + " sn bekleyin.");
                    return res.toString();
                }
                boolean ok = state.unlockMasterSession(password, 20);
                res.put("ok", ok);
                if (!ok) res.put("error", "Ana cihaz şifresi hatalı! Şifre girilmeden Ana Cihaz yetkisi açılmaz.");
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public void lockMasterSession() {
            state.lockMasterSessionNow();
            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
        }

        @JavascriptInterface
        public String switchRole(String targetRole, String password) {
            JSONObject res = new JSONObject();
            try {
                boolean ok = state.switchRoleWithPassword(targetRole, password);
                res.put("ok", ok);
                if (ok) {
                    GuardianAdminReceiver.applyDeviceOwnerPolicies(MainActivity.this);
                    GuardianForegroundService.ensureRunning(MainActivity.this);
                    GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                    if (svc != null) {
                        if (svc.getTunnelClient() != null) {
                            svc.getTunnelClient().restartStream();
                            svc.getTunnelClient().pollOnceNow();
                        }
                        svc.pushStatusEverywhereAsync(true);
                        if (svc.getLanManager() != null) svc.getLanManager().sendDiscoveryBurst(true);
                    }
                } else {
                    res.put("error", "Rol değiştirmek için Ana Şifre gereklidir.");
                }
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public String unlockMaintenance(String password, int minutes) {
            JSONObject res = new JSONObject();
            try {
                boolean ok = state.unlockMaintenanceWindow(password, minutes <= 0 ? 5 : minutes);
                if (ok) GuardianAdminReceiver.applyDeviceOwnerPolicies(MainActivity.this);
                res.put("ok", ok);
                if (!ok) res.put("error", "Yönetici şifresi hatalı!");
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public void lockMaintenanceNow() {
            state.lockMaintenanceWindow();
            GuardianAdminReceiver.applyDeviceOwnerPolicies(MainActivity.this);
            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
        }

        @JavascriptInterface
        public String changeMasterPassword(String oldPassword, String newPassword) {
            JSONObject res = new JSONObject();
            try {
                boolean ok = state.changeMasterPassword(oldPassword, newPassword);
                res.put("ok", ok);
                if (!ok) res.put("error", "Mevcut şifre hatalı veya yeni şifre 4 karakterden kısa.");
            } catch (Exception ignored) { }
            return res.toString();
        }

        private JSONObject dispatchSignedCommand(String targetDeviceId, String cmd, JSONObject params) {
            JSONObject res = new JSONObject();
            try {
                JSONObject env = GuardianCrypto.createSignedCommand(
                        state.getFamilyId(),
                        state.getHmacKeyB64(),
                        state.getDeviceId(),
                        state.getDeviceName(),
                        targetDeviceId,
                        cmd,
                        params == null ? new JSONObject() : params,
                        state.nextOutboundSeq()
                );

                FileCommandChannel fcc = new FileCommandChannel(MainActivity.this);
                boolean wroteFile = fcc.writeCommandFile(env);

                pool.execute(() -> {
                    GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                    boolean lanSent = false;
                    boolean tunnelSent = false;
                    String lanErr = "";
                    if (svc != null) {
                        if (svc.getLanManager() != null) {
                            lanSent = svc.getLanManager().sendCommandToLanTargets(env);
                            if (!lanSent) lanErr = svc.getLanManager().getLastCommandError();
                        }
                        if (svc.getTunnelClient() != null) {
                            tunnelSent = svc.getTunnelClient().publishEncryptedCommand(env);
                        }
                    } else {
                        EncryptedTunnelClient tc = new EncryptedTunnelClient(MainActivity.this, null);
                        tunnelSent = tc.publishEncryptedCommand(env);
                    }
                    final boolean fLan = lanSent;
                    final boolean fTun = tunnelSent;
                    final String fErr = lanErr == null ? "" : lanErr;
                    evalJs("window.onAilemCommandDispatched && window.onAilemCommandDispatched("
                            + JSONObject.quote(cmd) + ", " + wroteFile + ", " + fLan + ", " + fTun + ", " + JSONObject.quote(fErr) + ");");
                });

                state.addTamperLog("GONDERILDI", cmd + " talimatı gönderildi (Hedef: " + targetDeviceId + ")");
                res.put("ok", true);
                res.put("wroteFile", wroteFile);
                res.put("commandId", env.optString("commandId"));
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res;
        }

        @JavascriptInterface
        public String sendMasterCommand(String targetDeviceId, String cmd, String paramsJsonStr) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    res.put("requireAuth", true);
                    res.put("error", "Ana cihaz şifresi doğrulanmadan talimat gönderilemez.");
                    return res.toString();
                }

                JSONObject params = (paramsJsonStr == null || paramsJsonStr.trim().isEmpty())
                        ? new JSONObject() : new JSONObject(paramsJsonStr);
                return dispatchSignedCommand(targetDeviceId, cmd, params).toString();
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res.toString();
        }

        @JavascriptInterface
        public String removePairedTarget(String targetDeviceId) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    res.put("error", "Hedef silmek için Ana Şifre oturumu açık olmalıdır.");
                    return res.toString();
                }
                boolean ok = state.removePairedTarget(targetDeviceId);
                res.put("ok", ok);
                if (!ok) res.put("error", "Hedef cihaz kaydı bulunamadı.");
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res.toString();
        }

        @JavascriptInterface
        public String renamePairedTarget(String targetDeviceId, String newName) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    res.put("error", "Yeniden adlandırmak için Ana Şifre oturumu açık olmalıdır.");
                    return res.toString();
                }
                String clean = newName == null ? "" : newName.trim();
                if (clean.isEmpty()) {
                    res.put("ok", false);
                    res.put("error", "Yeni cihaz adı boş olamaz.");
                    return res.toString();
                }
                boolean ok = state.renamePairedTarget(targetDeviceId, clean);
                if (ok && targetDeviceId != null && !targetDeviceId.isEmpty() && !"ALL".equalsIgnoreCase(targetDeviceId)) {
                    JSONObject params = new JSONObject();
                    params.put("deviceName", clean);
                    dispatchSignedCommand(targetDeviceId, "RENAME_DEVICE", params);
                }
                res.put("ok", ok);
                if (!ok) res.put("error", "Hedef adı kaydedilemedi.");
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            } catch (Exception e) {
                try { res.put("ok", false); res.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return res.toString();
        }

        @JavascriptInterface
        public void repairPairedTarget(String targetDeviceId, String customIp) {
            if (!state.isMasterSessionActive()) {
                evalJs("window.onAilemRepairResult && window.onAilemRepairResult("
                        + JSONObject.quote("{\"ok\":false,\"error\":\"Onarım için Ana Şifre oturumu açık olmalıdır.\"}") + ");");
                return;
            }
            pool.execute(() -> {
                JSONObject out = new JSONObject();
                try {
                    String tid = targetDeviceId == null ? "" : targetDeviceId.trim();
                    JSONArray all = state.getPairedTargetsList();
                    JSONObject tgt = null;
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject item = all.optJSONObject(i);
                        if (item != null && tid.equals(item.optString("deviceId", ""))) {
                            tgt = item;
                            break;
                        }
                    }
                    String ip = customIp == null ? "" : customIp.trim();
                    int port = LanLinkManager.HTTP_PORT;
                    if (!ip.isEmpty()) {
                        int col = ip.lastIndexOf(':');
                        String cleanIp = ip;
                        if (col > 0 && col < ip.length() - 1) {
                            cleanIp = ip.substring(0, col).trim();
                            try { port = Integer.parseInt(ip.substring(col + 1).trim()); } catch (Exception ignored) { }
                        }
                        state.updatePairedTargetIp(tid, cleanIp, port);
                    } else if (tgt != null) {
                        ip = tgt.optString("localIp", "");
                        int p = tgt.optInt("httpPort", LanLinkManager.HTTP_PORT);
                        if (p > 0) port = p;
                        if (!ip.isEmpty() && port != LanLinkManager.HTTP_PORT) {
                            ip = ip + ":" + port;
                        }
                    }

                    GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                    JSONObject probeRes = null;
                    if (!ip.isEmpty() && svc != null && svc.getLanManager() != null) {
                        probeRes = svc.getLanManager().probeAndSyncManualIp(ip);
                    }
                    if (svc != null && svc.getTunnelClient() != null) {
                        svc.getTunnelClient().pollOnceNow();
                    }
                    if (!tid.isEmpty() && !"ALL".equalsIgnoreCase(tid)) {
                        dispatchSignedCommand(tid, "REQUEST_STATUS", new JSONObject());
                    }

                    if (probeRes != null) {
                        out = probeRes;
                    } else {
                        out.put("ok", true);
                        out.put("matched", true);
                        out.put("message", "İnternet tüneli ve dosya yolu üzerinden durum/yenileme talimatı gönderildi.");
                    }
                } catch (Exception e) {
                    try {
                        out.put("ok", false);
                        out.put("error", e.getMessage());
                    } catch (Exception ignored) { }
                }
                evalJs("window.onAilemRepairResult && window.onAilemRepairResult(" + JSONObject.quote(out.toString()) + ");");
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            });
        }

        @JavascriptInterface
        public String generateOfflineCode(int optionIdx) {
            JSONObject res = new JSONObject();
            try {
                if (!state.isMasterSessionActive()) {
                    res.put("ok", false);
                    res.put("error", "Kod üretmek için Ana Cihaz şifresi gereklidir.");
                    return res.toString();
                }
                String code = GuardianCrypto.generateOfflineCode(
                        state.getFamilyId(), state.getHmacKeyB64(), optionIdx, System.currentTimeMillis());
                res.put("ok", !code.isEmpty());
                res.put("code", code);
            } catch (Exception ignored) { }
            return res.toString();
        }

        @JavascriptInterface
        public void refreshTargetsNow() {
            pool.execute(() -> {
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                if (svc != null) {
                    if (svc.getLanManager() != null) {
                        svc.getLanManager().sendDiscoveryBurst(true);
                        svc.getLanManager().pollTargetsStatusNow();
                    }
                    if (svc.getTunnelClient() != null) {
                        svc.getTunnelClient().pollOnceNow();
                    }
                    if (GuardianState.ROLE_TARGET.equals(state.getRole())) {
                        svc.pushStatusEverywhereAsync(true);
                    }
                }
                // Ana cihaz klasöründeki durum.json (Syncthing ile geldiyse) okunur
                if (GuardianState.ROLE_MASTER.equals(state.getRole())) {
                    FileCommandChannel fcc = new FileCommandChannel(MainActivity.this);
                    String statusTxt = fcc.readStatusFileText();
                    if (statusTxt != null && !statusTxt.trim().isEmpty()) {
                        try {
                            JSONObject st = new JSONObject(statusTxt);
                            if (state.getFamilyId().equalsIgnoreCase(st.optString("familyId", ""))) {
                                state.upsertPairedTarget(st, "Yerel Dosya Yolu");
                            }
                        } catch (Exception ignored) { }
                    }
                }
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            });
        }

        @JavascriptInterface
        public void probeManualLanIp(String ip) {
            if (ip == null || ip.trim().isEmpty()) return;
            pool.execute(() -> {
                JSONObject res = new JSONObject();
                GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                if (svc != null && svc.getLanManager() != null) {
                    res = svc.getLanManager().probeAndSyncManualIp(ip);
                } else {
                    try {
                        res.put("ok", false);
                        res.put("error", "Ağ servisi henüz hazır değil.");
                    } catch (Exception ignored) { }
                }
                evalJs("window.onAilemProbeResult && window.onAilemProbeResult(" + JSONObject.quote(res.toString()) + ");");
                evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
            });
        }

        @JavascriptInterface
        public void setConnectionConfig(boolean lan, boolean tunnel, String tunnelBaseUrl,
                                        String customFileUrl, String customStatusUrl, String customAuth,
                                        String localFolderPath, String deviceName) {
            state.setConnectionConfig(lan, tunnel, tunnelBaseUrl, customFileUrl, customStatusUrl, customAuth);
            if (localFolderPath != null && !localFolderPath.trim().isEmpty()) {
                state.setLocalFolderPath(localFolderPath.trim());
            }
            if (deviceName != null && !deviceName.trim().isEmpty()) {
                state.setDeviceName(deviceName.trim());
            }
            GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
            if (svc != null) {
                if (svc.getFileChannel() != null) svc.getFileChannel().startWatching();
                if (svc.getTunnelClient() != null) {
                    svc.getTunnelClient().restartStream();
                    svc.getTunnelClient().pollOnceNow();
                }
            }
            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
        }

        @JavascriptInterface
        public void pickSafCommandFolder() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    folderPickerLauncher.launch(i);
                } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public void clearSafCommandFolder() {
            state.setSafTreeUri("");
            evalJs("window.onAilemStateChanged && window.onAilemStateChanged();");
        }

        @JavascriptInterface
        public void checkLatestGithubRelease() {
            pool.execute(() -> {
                JSONObject rel = ApkUpdateManager.checkLatestGithubRelease(MainActivity.this);
                evalJs("window.onAilemGithubRelease && window.onAilemGithubRelease(" + JSONObject.quote(rel.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void selfUpdateApk(String apkUrl) {
            pool.execute(() -> {
                JSONObject res = ApkUpdateManager.downloadAndInstall(MainActivity.this, apkUrl, (pct, msg) ->
                        evalJs("window.onAilemOtaProgress && window.onAilemOtaProgress(" + pct + ", " + JSONObject.quote(msg) + ");"));
                evalJs("window.onAilemSelfUpdateResult && window.onAilemSelfUpdateResult(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void provisionTargetViaAdb(String hostIp, int port) {
            if (!state.isMasterSessionActive()) {
                evalJs("window.onAilemAdbProvisionResult && window.onAilemAdbProvisionResult("
                        + JSONObject.quote("{\"ok\":false,\"error\":\"Ana cihaz şifresi doğrulanmadan kullanılamaz.\"}") + ");");
                return;
            }
            pool.execute(() -> {
                JSONObject res = AdbWifiClient.provisionTargetPermissions(
                        MainActivity.this, hostIp, port, getPackageName());
                if (res.optBoolean("ok", false)) {
                    try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
                    GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
                    if (svc != null && svc.getLanManager() != null) {
                        svc.getLanManager().pollTargetsStatusNow();
                    }
                }
                evalJs("window.onAilemAdbProvisionResult && window.onAilemAdbProvisionResult("
                        + JSONObject.quote(res.toString()) + ");");
            });
        }

        // ---------------- İzin İsteme Yardımcıları ----------------

        private boolean launchSettingsSafely(Intent primary, Intent fallback, String label) {
            try {
                if (primary != null && primary.resolveActivity(getPackageManager()) != null) {
                    genericSettingsLauncher.launch(primary);
                    return true;
                }
            } catch (Exception ignored) { }
            try {
                if (fallback != null && fallback.resolveActivity(getPackageManager()) != null) {
                    genericSettingsLauncher.launch(fallback);
                    return true;
                }
            } catch (Exception ignored) { }
            String msg = label + " ekranı bu cihazda (TV) gizli veya desteklenmiyor. Ana Cihazdan 'Wi-Fi ADB ile Uzaktan Yetkilendir' butonunu kullanın.";
            android.widget.Toast.makeText(MainActivity.this, msg, android.widget.Toast.LENGTH_LONG).show();
            evalJs("window.onAilemSettingsError && window.onAilemSettingsError(" + JSONObject.quote(msg) + ");");
            return false;
        }

        @JavascriptInterface
        public void openAppDetailsSettings() {
            runOnUiThread(() -> launchSettingsSafely(
                    new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())),
                    new Intent(Settings.ACTION_SETTINGS),
                    "Uygulama Bilgisi"));
        }

        @JavascriptInterface
        public void requestDeviceAdmin() {
            runOnUiThread(() -> {
                ComponentName admin = new ComponentName(MainActivity.this, GuardianAdminReceiver.class);
                Intent i = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
                i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin);
                i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                        "Süreli ekran kilitleme ve silme koruması için Cihaz Yöneticisi yetkisi gereklidir.");
                launchSettingsSafely(i, new Intent(Settings.ACTION_SECURITY_SETTINGS), "Cihaz Yöneticisi");
            });
        }

        @JavascriptInterface
        public void openAccessibilitySettings() {
            runOnUiThread(() -> launchSettingsSafely(
                    new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())),
                    "Erişilebilirlik"));
        }

        @JavascriptInterface
        public void requestOverlayPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 23) {
                    Intent primary = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    Intent fallback = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
                    launchSettingsSafely(primary, fallback, "Üstte Gösterme");
                }
            });
        }

        @JavascriptInterface
        public void requestUsageStatsPermission() {
            runOnUiThread(() -> launchSettingsSafely(
                    new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:" + getPackageName())),
                    new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                    "Kullanım İstatistikleri"));
        }

        @JavascriptInterface
        public void requestBatteryExemption() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 23) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                        int tries = getPreferences(MODE_PRIVATE).getInt("bat_tries", 0);
                        getPreferences(MODE_PRIVATE).edit().putInt("bat_tries", tries + 1).apply();
                        Intent req = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + getPackageName()));
                        Intent list = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName()));
                        if (tries % 2 == 1) {
                            launchSettingsSafely(list, details, "Pil Optimizasyonu");
                        } else {
                            launchSettingsSafely(req, list, "Pil Optimizasyonu");
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void requestAllFilesPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                    Intent primary = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + getPackageName()));
                    Intent fallback = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                    launchSettingsSafely(primary, fallback, "Tüm Dosyalara Erişim");
                } else if (Build.VERSION.SDK_INT < 30) {
                    boolean asked = getPreferences(MODE_PRIVATE).getBoolean("asked_storage", false);
                    if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                        openAppDetailsSettings();
                    } else {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("asked_storage", true).apply();
                        permLauncher.launch(new String[]{
                                Manifest.permission.READ_EXTERNAL_STORAGE,
                                Manifest.permission.WRITE_EXTERNAL_STORAGE
                        });
                    }
                }
            });
        }

        @JavascriptInterface
        public void requestInstallPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 26) {
                    Intent primary = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName()));
                    Intent fallback = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    launchSettingsSafely(primary, fallback, "APK Yükleme İzni");
                }
            });
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33) {
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                        boolean asked = getPreferences(MODE_PRIVATE).getBoolean("asked_notif", false);
                        if (asked && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                            String msg = "Bildirimleri açmak için Uygulama Bilgileri → Bildirimler sayfasına gidin.";
                            android.widget.Toast.makeText(MainActivity.this, msg, android.widget.Toast.LENGTH_LONG).show();
                            evalJs("window.onAilemSettingsError && window.onAilemSettingsError(" + JSONObject.quote(msg) + ");");
                            openAppDetailsSettings();
                        } else {
                            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_notif", true).apply();
                            permLauncher.launch(new String[]{Manifest.permission.POST_NOTIFICATIONS});
                        }
                    }
                }
            });
        }

        @JavascriptInterface
        public void copyText(String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Ailem Güvende", text == null ? "" : text));
                    }
                } catch (Exception ignored) { }
            });
        }
    }
}
