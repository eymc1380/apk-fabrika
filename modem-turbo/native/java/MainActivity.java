package com.erhan.modemturbo;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import com.getcapacitor.BridgeActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Modem Turbo ana aktivitesi ve Capacitor WebView köprüsü ("ModemTurboNative").
 */
public class MainActivity extends BridgeActivity {

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private LocalCryptoStore store;
    private ActivityResultLauncher<String[]> permLauncher;
    private ActivityResultLauncher<Intent> settingsLauncher;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new LocalCryptoStore(this);

        WebView wv = this.getBridge().getWebView();
        WebSettings ws = wv.getSettings();
        ws.setDomStorageEnabled(true);
        wv.addJavascriptInterface(new Bridge(), "ModemTurboNative");

        permLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            result -> {
                evalJs("window.onModemTurboPermResult && window.onModemTurboPermResult();");
            }
        );

        settingsLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> evalJs("window.onModemTurboStateRefresh && window.onModemTurboStateRefresh();")
        );
    }

    @Override
    public void onResume() {
        super.onResume();
        evalJs("window.onModemTurboStateRefresh && window.onModemTurboStateRefresh();");
    }

    private void evalJs(String js) {
        try {
            WebView wv = getBridge() != null ? getBridge().getWebView() : null;
            if (wv != null) {
                wv.post(() -> wv.evaluateJavascript(js, null));
            }
        } catch (Throwable ignored) { }
    }

    public class Bridge {

        @JavascriptInterface
        public String getQuickSnapshot() {
            JSONObject out = new JSONObject();
            try {
                out.put("network", NetworkInspector.getNetworkSnapshot(MainActivity.this));
                out.put("privateDns", PrivateDnsAndWifiOptimizer.getPrivateDnsStatus(MainActivity.this));
                JSONObject creds = store.loadModemCredentials();
                JSONObject safeCreds = new JSONObject();
                safeCreds.put("hasCredentials", !creds.optString("password", "").isEmpty());
                safeCreds.put("gatewayUrl", creds.optString("gatewayUrl", ""));
                safeCreds.put("brandDriver", creds.optString("brandDriver", ""));
                safeCreds.put("username", creds.optString("username", "admin"));
                out.put("modemCreds", safeCreds);
                out.put("logs", store.getOptimizationLogs());
                out.put("sdkInt", Build.VERSION.SDK_INT);
            } catch (Throwable e) {
                try { out.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return out.toString();
        }

        @JavascriptInterface
        public void requestWifiPermissions() {
            runOnUiThread(() -> {
                List<String> perms = new ArrayList<>();
                perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
                perms.add(Manifest.permission.ACCESS_COARSE_LOCATION);
                if (Build.VERSION.SDK_INT >= 33) {
                    perms.add(Manifest.permission.NEARBY_WIFI_DEVICES);
                }
                permLauncher.launch(perms.toArray(new String[0]));
            });
        }

        @JavascriptInterface
        public void scanChannelsAsync(boolean triggerActiveScan) {
            pool.execute(() -> {
                JSONObject res = NetworkInspector.scanWifiChannels(MainActivity.this, triggerActiveScan);
                evalJs("window.onModemTurboChannels && window.onModemTurboChannels(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void benchmarkDnsAsync() {
            pool.execute(() -> {
                JSONObject snap = NetworkInspector.getNetworkSnapshot(MainActivity.this);
                JSONArray dnsArr = snap.optJSONArray("dnsServers");
                String firstDns = dnsArr != null && dnsArr.length() > 0
                    ? dnsArr.optString(0, snap.optString("gatewayIp", ""))
                    : snap.optString("gatewayIp", "");
                JSONObject res = SpeedAndLatencyTester.benchmarkDnsServers(firstDns);
                evalJs("window.onModemTurboDnsResult && window.onModemTurboDnsResult(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void measureLatencyAsync() {
            pool.execute(() -> {
                JSONObject snap = NetworkInspector.getNetworkSnapshot(MainActivity.this);
                String gw = snap.optString("gatewayIp", "");
                JSONObject res = SpeedAndLatencyTester.measureLatencyProfile(gw);
                evalJs("window.onModemTurboLatency && window.onModemTurboLatency(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void runSpeedTestAsync() {
            pool.execute(() -> {
                JSONObject res = SpeedAndLatencyTester.runSpeedAndBufferbloatTest((phase, pct, detail) -> {
                    evalJs("window.onModemTurboSpeedProgress && window.onModemTurboSpeedProgress("
                        + JSONObject.quote(phase) + ", " + pct + ", " + JSONObject.quote(detail) + ");");
                });
                evalJs("window.onModemTurboSpeedResult && window.onModemTurboSpeedResult(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void scanLanDevicesAsync() {
            pool.execute(() -> {
                JSONObject snap = NetworkInspector.getNetworkSnapshot(MainActivity.this);
                JSONObject res = LanDeviceScanner.scanSubnet(
                    snap.optString("localIp", ""),
                    snap.optString("gatewayIp", "")
                );
                evalJs("window.onModemTurboLanDevices && window.onModemTurboLanDevices(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void detectModemAsync() {
            pool.execute(() -> {
                JSONObject snap = NetworkInspector.getNetworkSnapshot(MainActivity.this);
                String gw = snap.optString("gatewayIp", "");
                JSONObject res = ModemDetector.detectModem(gw);
                evalJs("window.onModemTurboDetected && window.onModemTurboDetected(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public String saveModemCredentials(String gatewayUrl, String brandDriver, String username, String password) {
            JSONObject out = new JSONObject();
            try {
                store.saveModemCredentials(gatewayUrl, brandDriver, username, password);
                out.put("ok", true);
            } catch (Throwable e) {
                try { out.put("ok", false); out.put("error", e.getMessage()); } catch (Exception ignored) { }
            }
            return out.toString();
        }

        @JavascriptInterface
        public void clearModemCredentials() {
            store.clearModemCredentials();
            evalJs("window.onModemTurboStateRefresh && window.onModemTurboStateRefresh();");
        }

        @JavascriptInterface
        public void testModemLoginAsync(String gatewayUrl, String brandDriver, String username, String password) {
            pool.execute(() -> {
                String u = username == null ? "admin" : username.trim();
                String p = password == null ? "" : password;
                if (p.isEmpty()) {
                    JSONObject saved = store.loadModemCredentials();
                    p = saved.optString("password", "");
                }
                JSONObject res = ModemDriverManager.testConnection(gatewayUrl, brandDriver, u, p);
                if (res.optBoolean("ok") && !p.isEmpty()) {
                    store.saveModemCredentials(gatewayUrl, brandDriver, u, p);
                }
                evalJs("window.onModemTurboLoginTest && window.onModemTurboLoginTest(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void applyModemSettingsAsync(
                String gatewayUrl, String brandDriver,
                int ch24, int ch5, String dns1, String dns2,
                boolean applyChannel, boolean applyDns) {
            pool.execute(() -> {
                JSONObject saved = store.loadModemCredentials();
                String u = saved.optString("username", "admin");
                String p = saved.optString("password", "");
                JSONObject res = ModemDriverManager.applyOptimization(
                    gatewayUrl, brandDriver, u, p, ch24, ch5, dns1, dns2, applyChannel, applyDns);
                store.appendOptimizationLog(
                    "Modem Ayar Uygulama (" + brandDriver + ")",
                    res.optString("message", ""),
                    res.optBoolean("ok", false)
                );
                evalJs("window.onModemTurboApplyResult && window.onModemTurboApplyResult(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        @JavascriptInterface
        public void rebootModemAsync(String gatewayUrl, String brandDriver) {
            pool.execute(() -> {
                JSONObject saved = store.loadModemCredentials();
                String u = saved.optString("username", "admin");
                String p = saved.optString("password", "");
                JSONObject res = ModemDriverManager.rebootModem(gatewayUrl, brandDriver, u, p);
                store.appendOptimizationLog("Modem Yeniden Başlatma", res.optString("message", ""), res.optBoolean("ok", false));
                evalJs("window.onModemTurboRebootResult && window.onModemTurboRebootResult(" + JSONObject.quote(res.toString()) + ");");
            });
        }

        /**
         * Tek Dokunuşla Hibrit Hızlandırma Orkestratörü:
         * 1. Önce mevcut LAN/WAN gecikme ve ağ fotoğrafını alır
         * 2. Komşu Wi-Fi kanal yoğunluğunu ölçüp en boş kanalı hesaplar
         * 3. Canlı DNS yarışı ile en hızlı DNS'i seçer
         * 4. Modem parmak izini doğrular; kayıtlı modem sürücüsü varsa doğrudan modeme kanal/DNS uygular
         * 5. Telefon tarafında DNS önbellek ısıtma + Wi-Fi bağlantı tazeleme + DoT adresini panoya hazırlar
         * 6. Sonrası gecikme ölçümüyle gerçek öncesi/sonrası raporunu üretir
         */
        @JavascriptInterface
        public void runOneTapTurboAsync(boolean refreshWifiLink, boolean tryModemApi) {
            pool.execute(() -> {
                JSONObject report = new JSONObject();
                try {
                    emitTurboStep(10, "Ağ durumu ve başlangıç gecikmesi ölçülüyor…");
                    JSONObject netBefore = NetworkInspector.getNetworkSnapshot(MainActivity.this);
                    String gw = netBefore.optString("gatewayIp", "");
                    JSONObject latBefore = SpeedAndLatencyTester.measureLatencyProfile(gw);

                    emitTurboStep(30, "Çevredeki Wi-Fi kanalları analiz ediliyor…");
                    JSONObject chScan = NetworkInspector.scanWifiChannels(MainActivity.this, true);
                    int best24 = chScan.optInt("bestChannel24", 6);
                    int best5 = chScan.optInt("bestChannel5", 36);

                    emitTurboStep(52, "En hızlı DNS sunucusu test ediliyor…");
                    JSONArray dnsArr = netBefore.optJSONArray("dnsServers");
                    String curDns = dnsArr != null && dnsArr.length() > 0 ? dnsArr.optString(0, gw) : gw;
                    JSONObject dnsBench = SpeedAndLatencyTester.benchmarkDnsServers(curDns);
                    JSONObject winner = dnsBench.optJSONObject("recommended");
                    String dns1 = winner != null ? winner.optString("primary", "1.1.1.1") : "1.1.1.1";
                    String dns2 = winner != null ? winner.optString("secondary", "1.0.0.1") : "1.0.0.1";
                    String dnsName = winner != null ? winner.optString("name", "Cloudflare Turbo") : "Cloudflare Turbo";
                    String dotHost = PrivateDnsAndWifiOptimizer.mapIpToDotHost(dns1);

                    emitTurboStep(72, "Modem algılanıyor ve uygun optimizasyon uygulanıyor…");
                    JSONObject modemInfo = ModemDetector.detectModem(gw);
                    JSONObject modemApply = new JSONObject();
                    JSONObject creds = store.loadModemCredentials();
                    if (tryModemApi && modemInfo.optBoolean("reachable", false) && !creds.optString("password", "").isEmpty()) {
                        String drv = creds.optString("brandDriver", modemInfo.optString("driverId", "generic"));
                        String url = creds.optString("gatewayUrl", modemInfo.optString("gatewayUrl", "http://" + gw));
                        modemApply = ModemDriverManager.applyOptimization(
                            url, drv,
                            creds.optString("username", "admin"),
                            creds.optString("password", ""),
                            best24, best5, dns1, dns2, true, true);
                    } else {
                        modemApply.put("ok", false);
                        modemApply.put("apiAutomated", false);
                        modemApply.put("needsWebAssist", modemInfo.optBoolean("reachable", false));
                        modemApply.put("message", creds.optString("password", "").isEmpty()
                            ? "Modem şifresi kaydedilmediği için modem içi değişiklik atlandı; cihaz içi hızlandırma ve tek dokunuşlu modem rehberi hazırlandı."
                            : "Modem sürücüsü üzerinden Akıllı WebView hazır.");
                    }

                    emitTurboStep(86, "Telefon Wi-Fi ve DNS önbelleği tazeleniyor…");
                    JSONObject phoneOpt = PrivateDnsAndWifiOptimizer.runPhoneSideQuickOptimize(MainActivity.this, refreshWifiLink);
                    if (refreshWifiLink) {
                        try { Thread.sleep(900); } catch (InterruptedException ignored) { }
                    }

                    emitTurboStep(95, "İyileştirme sonrası gecikme doğrulanıyor…");
                    JSONObject latAfter = SpeedAndLatencyTester.measureLatencyProfile(gw);
                    JSONObject pdns = PrivateDnsAndWifiOptimizer.getPrivateDnsStatus(MainActivity.this);

                    report.put("ok", true);
                    report.put("network", netBefore);
                    report.put("latencyBefore", latBefore);
                    report.put("latencyAfter", latAfter);
                    report.put("channels", chScan);
                    report.put("dnsBenchmark", dnsBench);
                    report.put("recommendedDns", winner != null ? winner : new JSONObject());
                    report.put("recommendedDotHost", dotHost);
                    report.put("privateDns", pdns);
                    report.put("modemInfo", modemInfo);
                    report.put("modemApply", modemApply);
                    report.put("phoneOptimize", phoneOpt);

                    String logSummary = "Önerilen DNS: " + dnsName + " (" + dns1 + ") • En temiz kanal: 2.4GHz=" + best24 + " / 5GHz=" + best5;
                    store.appendOptimizationLog("Tek Dokunuşla Turbo", logSummary, true);
                    emitTurboStep(100, "Optimizasyon tamamlandı!");
                } catch (Throwable e) {
                    try {
                        report.put("ok", false);
                        report.put("error", e.getMessage());
                    } catch (Exception ignored) { }
                }
                evalJs("window.onModemTurboBoostComplete && window.onModemTurboBoostComplete(" + JSONObject.quote(report.toString()) + ");");
            });
        }

        private void emitTurboStep(int pct, String msg) {
            evalJs("window.onModemTurboBoostStep && window.onModemTurboBoostStep(" + pct + ", " + JSONObject.quote(msg) + ");");
        }

        @JavascriptInterface
        public void openModemWebAssistant(String url, String title, int ch24, int ch5, String dns1, String dns2) {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(MainActivity.this, ModemWebActivity.class);
                    i.putExtra(ModemWebActivity.EXTRA_URL, url);
                    i.putExtra(ModemWebActivity.EXTRA_TITLE, title);
                    i.putExtra(ModemWebActivity.EXTRA_BEST_CH24, ch24);
                    i.putExtra(ModemWebActivity.EXTRA_BEST_CH5, ch5);
                    i.putExtra(ModemWebActivity.EXTRA_DNS_PRIMARY, dns1);
                    i.putExtra(ModemWebActivity.EXTRA_DNS_SECONDARY, dns2);
                    startActivity(i);
                } catch (Throwable ignored) { }
            });
        }

        @JavascriptInterface
        public boolean prepareAndOpenPrivateDns(String dnsIdOrIp) {
            String host = PrivateDnsAndWifiOptimizer.mapIpToDotHost(dnsIdOrIp);
            PrivateDnsAndWifiOptimizer.copyText(MainActivity.this, "Özel DNS Adresi", host);
            runOnUiThread(() -> {
                try {
                    settingsLauncher.launch(PrivateDnsAndWifiOptimizer.buildOpenNetworkSettingsIntent());
                } catch (Throwable e) {
                    try {
                        settingsLauncher.launch(PrivateDnsAndWifiOptimizer.buildOpenPrivateDnsFallbackIntent());
                    } catch (Throwable ignored) { }
                }
            });
            return true;
        }

        @JavascriptInterface
        public boolean copyText(String text) {
            return PrivateDnsAndWifiOptimizer.copyText(MainActivity.this, "Modem Turbo", text == null ? "" : text);
        }
    }
}
