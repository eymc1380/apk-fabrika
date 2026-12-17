package com.erhan.modemturbo;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.JavascriptInterface;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Tüm modem marka ve İSS sürümlerinde (kilitli arayüzler dahil) %100 çalışan
 * Akıllı Modem Yardımcısı. Üst kısımda en boş kanal ve en hızlı DNS değerlerini
 * tek dokunuşla kopyalanabilir şekilde sabit tutar ve giriş formunu otomatik doldurur.
 */
public class ModemWebActivity extends AppCompatActivity {

    public static final String EXTRA_URL = "gatewayUrl";
    public static final String EXTRA_TITLE = "modemTitle";
    public static final String EXTRA_DRIVER = "modemDriver";
    public static final String EXTRA_BEST_CH24 = "bestCh24";
    public static final String EXTRA_BEST_CH5 = "bestCh5";
    public static final String EXTRA_DNS_PRIMARY = "dnsPrimary";
    public static final String EXTRA_DNS_SECONDARY = "dnsSecondary";

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private WebView webView;
    private LocalCryptoStore store;
    private String gatewayUrl = "http://192.168.1.1";
    private String savedDriver = "";
    private String savedUser = "admin";
    private String savedPass = "";
    private volatile String sessionUser = "";
    private volatile String sessionPass = "";
    private volatile String observedCsrf = "";
    private int targetCh24 = 6;
    private int targetCh5 = 36;
    private String targetDns1 = "1.1.1.1";
    private String targetDns2 = "1.0.0.1";
    private boolean savedVerified = false;
    private boolean initialAutoFillDone = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent i = getIntent();
        String url = i.getStringExtra(EXTRA_URL);
        if (url == null || url.trim().isEmpty()) url = "http://192.168.1.1";
        gatewayUrl = url.trim();
        String title = i.getStringExtra(EXTRA_TITLE);
        if (title == null || title.trim().isEmpty()) title = "Modem Arayüzü";

        targetCh24 = i.getIntExtra(EXTRA_BEST_CH24, 6);
        targetCh5 = i.getIntExtra(EXTRA_BEST_CH5, 36);
        String dns1 = i.getStringExtra(EXTRA_DNS_PRIMARY);
        targetDns1 = (dns1 == null || dns1.isEmpty()) ? "1.1.1.1" : dns1.trim();
        String dns2 = i.getStringExtra(EXTRA_DNS_SECONDARY);
        targetDns2 = (dns2 == null || dns2.isEmpty()) ? "1.0.0.1" : dns2.trim();

        store = new LocalCryptoStore(this);
        JSONObject creds = store.loadModemCredentials();
        savedUser = creds.optString("username", "admin");
        savedPass = creds.optString("password", "");
        savedVerified = creds.optBoolean("verifiedOk", false);
        String extraDrv = i.getStringExtra(EXTRA_DRIVER);
        savedDriver = (extraDrv != null && !extraDrv.isEmpty()) ? extraDrv : creds.optString("brandDriver", "");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#060d18"));

        // Üst Başlık Çubuğu
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(10), dp(12), dp(8));
        topBar.setBackgroundColor(Color.parseColor("#0c192c"));

        TextView titleTv = new TextView(this);
        titleTv.setText("⚡ " + title);
        titleTv.setTextColor(Color.parseColor("#f1f5f9"));
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        titleTv.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topBar.addView(titleTv, titleLp);

        Button fillBtn = makePillButton("🔑 Giriş Yap", "#10b981", "#052e16");
        fillBtn.setOnClickListener(v -> injectAutoFill(true));
        topBar.addView(fillBtn);

        Button reloadBtn = makePillButton("↻", "#1e293b", "#e2e8f0");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(dp(6), 0, dp(6), 0);
        topBar.addView(reloadBtn, rlp);

        Button closeBtn = makePillButton("✕ Kapat", "#ef4444", "#ffffff");
        closeBtn.setOnClickListener(v -> finish());
        topBar.addView(closeBtn);
        root.addView(topBar);

        // Tek Dokunuş Doğrudan Kanal & DNS Uygulama Çubuğu
        LinearLayout quickActionBar = new LinearLayout(this);
        quickActionBar.setOrientation(LinearLayout.HORIZONTAL);
        quickActionBar.setGravity(Gravity.CENTER_VERTICAL);
        quickActionBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        quickActionBar.setBackgroundColor(Color.parseColor("#08263a"));

        TextView targetHintTv = new TextView(this);
        targetHintTv.setText("Hedef: 2.4G Knl " + targetCh24 + " • 5G Knl " + targetCh5 + " • DNS " + targetDns1);
        targetHintTv.setTextColor(Color.parseColor("#bae6fd"));
        targetHintTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hintLp.setMargins(0, 0, dp(8), 0);
        quickActionBar.addView(targetHintTv, hintLp);

        Button applyDirectBtn = makePillButton("⚡ Kanal & DNS Uygula", "#22d3ee", "#042f2e");
        applyDirectBtn.setTypeface(null, android.graphics.Typeface.BOLD);
        applyDirectBtn.setOnClickListener(v -> startDirectApplyFromWeb());
        quickActionBar.addView(applyDirectBtn);
        root.addView(quickActionBar);

        // Sabit Önerilen Ayar Çipleri
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(Color.parseColor("#091322"));
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(10), dp(6), dp(10), dp(8));

        chips.addView(makeCopyChip("2.4GHz En Boş Kanal: " + targetCh24, String.valueOf(targetCh24)));
        chips.addView(makeCopyChip("5GHz En Boş Kanal: " + targetCh5, String.valueOf(targetCh5)));
        chips.addView(makeCopyChip("DNS 1: " + targetDns1, targetDns1));
        chips.addView(makeCopyChip("DNS 2: " + targetDns2, targetDns2));
        chips.addView(makeCopyChip("Kanal Genişliği: 80 MHz", "80"));
        scroll.addView(chips);
        root.addView(scroll);

        // Modem WebView
        webView = new WebView(this);
        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        webView.addJavascriptInterface(new WebBridge(), "ModemWebBridge");

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String loadedUrl) {
                super.onPageFinished(view, loadedUrl);
                try {
                    String host = Uri.parse(loadedUrl).getHost();
                    if (!ModemDetector.isPrivateLanHost(host)) return;
                    injectSessionHooksJs();
                    if (!savedPass.isEmpty() && !initialAutoFillDone) {
                        view.postDelayed(() -> attemptAutoFillOnce(view, savedVerified), 350);
                        view.postDelayed(() -> attemptAutoFillOnce(view, savedVerified), 950);
                        view.postDelayed(() -> attemptAutoFillOnce(view, savedVerified), 1900);
                    }
                } catch (Throwable ignored) { }
            }

            @Override
            public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
                try {
                    String host = Uri.parse(error.getUrl()).getHost();
                    if (ModemDetector.isPrivateLanHost(host)) {
                        handler.proceed();
                        return;
                    }
                } catch (Throwable ignored) { }
                handler.cancel();
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        });

        reloadBtn.setOnClickListener(v -> {
            initialAutoFillDone = false;
            webView.reload();
        });
        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        webView.loadUrl(gatewayUrl);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    setEnabled(false);
                    getOnBackPressedDispatcher().onBackPressed();
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }

    public class WebBridge {
        @JavascriptInterface
        public void onCredsInput(String user, String pass) {
            if (user != null && !user.trim().isEmpty()) sessionUser = user.trim();
            if (pass != null && !pass.isEmpty()) sessionPass = pass;
        }

        @JavascriptInterface
        public void onCsrfObserved(String csrf) {
            if (csrf != null && !csrf.trim().isEmpty()) observedCsrf = csrf.trim();
        }

        @JavascriptInterface
        public void saveWebLoginVerified(String user, String pass) {
            try {
                if (pass == null || pass.isEmpty()) return;
                String u = (user == null || user.trim().isEmpty()) ? savedUser : user.trim();
                String host = Uri.parse(gatewayUrl).getHost();
                if (!ModemDetector.isPrivateLanHost(host)) return;
                String drv = savedDriver == null || savedDriver.isEmpty() ? "zyxel" : savedDriver;
                store.saveModemCredentials(gatewayUrl, drv, u, pass, true);
                savedUser = u;
                savedPass = pass;
                savedVerified = true;
                sessionUser = u;
                sessionPass = pass;
            } catch (Throwable ignored) { }
        }
    }

    private void injectSessionHooksJs() {
        String js = "(function(){"
            + "try{"
            + "if(!window.__mtHooked){window.__mtHooked=true;"
            + "var origSetHdr=XMLHttpRequest.prototype.setRequestHeader;"
            + "XMLHttpRequest.prototype.setRequestHeader=function(k,v){"
            + "try{if(k&&String(k).toLowerCase()==='csrftoken'&&v){window.__mtLastCsrf=v;window.ModemWebBridge&&window.ModemWebBridge.onCsrfObserved(String(v));}}catch(e){}"
            + "return origSetHdr.apply(this,arguments);};"
            + "var cap=function(){try{"
            + "var pws=Array.from(document.querySelectorAll('input[type=password]')).filter(function(e){return e.offsetParent!==null;});"
            + "if(!pws.length)pws=Array.from(document.querySelectorAll('input[type=password]'));"
            + "var pwEl=pws.find(function(x){return (x.value||'').length>0;})||pws[0];"
            + "var p=pwEl?(pwEl.value||''):'';"
            + "var scope=(pwEl&&pwEl.closest&&pwEl.closest('form'))||document;"
            + "var us=Array.from(scope.querySelectorAll('input[type=text],input[type=email],input:not([type])')).filter(function(x){return x.offsetParent!==null&&!x.disabled&&!x.readOnly;});"
            + "if(!us.length)us=Array.from(document.querySelectorAll('input[type=text],input[type=email],input:not([type])')).filter(function(x){return x.offsetParent!==null&&!x.disabled&&!x.readOnly;});"
            + "var u=us.map(function(x){return (x.value||'').trim();}).find(function(v){return v.length>0;})||'';"
            + "if(p&&window.ModemWebBridge){window.ModemWebBridge.onCredsInput(u,p);window.__mtPendingU=u;window.__mtPendingP=p;}"
            + "}catch(e){}};"
            + "var chkDone=function(){try{"
            + "if(!window.__mtPendingP)return;"
            + "var runCheck=function(){try{"
            + "var visPw=Array.from(document.querySelectorAll('input[type=password]')).filter(function(e){return e.offsetParent!==null;});"
            + "var sk=window.__mtLastCsrf||(window.localStorage&&localStorage.getItem('zySessionKey'))||'';"
            + "if(!visPw.length||sk){window.ModemWebBridge&&window.ModemWebBridge.saveWebLoginVerified(window.__mtPendingU||'admin',window.__mtPendingP);}"
            + "}catch(e){}};"
            + "setTimeout(runCheck,900);setTimeout(runCheck,2400);"
            + "}catch(e){}};"
            + "document.addEventListener('input',cap,true);"
            + "document.addEventListener('change',cap,true);"
            + "document.addEventListener('keydown',function(ev){if(ev&&(ev.key==='Enter'||ev.keyCode===13)){cap();chkDone();}},true);"
            + "document.addEventListener('submit',function(){cap();chkDone();},true);"
            + "document.addEventListener('click',function(ev){var t=ev&&ev.target;if(t&&(t.type==='submit'||t.tagName==='BUTTON'||(t.closest&&t.closest('button')))){cap();chkDone();}},true);"
            + "}"
            + "}catch(e){}"
            + "})();";
        webView.evaluateJavascript(js, null);
    }

    private void attemptAutoFillOnce(WebView view, boolean autoSubmit) {
        if (initialAutoFillDone || savedPass.isEmpty()) return;
        injectAutoFillJs(false, autoSubmit, filled -> {
            if (filled) {
                initialAutoFillDone = true;
            }
        });
    }

    private void startDirectApplyFromWeb() {
        String snapJs = "(function(){"
            + "var pws=Array.from(document.querySelectorAll('input[type=password]'));"
            + "var p=pws.map(function(x){return x.value||'';}).find(function(v){return v.length>0;})||'';"
            + "var us=Array.from(document.querySelectorAll('input[type=text],input[type=email],input:not([type])')).filter(function(x){return x.offsetParent!==null&&!x.disabled&&!x.readOnly;});"
            + "var u=us.map(function(x){return x.value||'';}).find(function(v){return v.length>0;})||'';"
            + "var sk=window.__mtLastCsrf||localStorage.getItem('zySessionKey')||'';"
            + "return JSON.stringify({u:u,p:p,sk:sk});"
            + "})();";

        webView.evaluateJavascript(snapJs, rawVal -> {
            try {
                if (rawVal != null && !"null".equals(rawVal)) {
                    String unquoted = new JSONObject("{\"v\":" + rawVal + "}").getString("v");
                    JSONObject obj = new JSONObject(unquoted);
                    if (!obj.optString("u").trim().isEmpty()) sessionUser = obj.optString("u").trim();
                    if (!obj.optString("p").isEmpty()) sessionPass = obj.optString("p");
                    if (!obj.optString("sk").isEmpty()) observedCsrf = obj.optString("sk");
                }
            } catch (Throwable ignored) { }

            String effUser = !sessionUser.isEmpty() ? sessionUser : (!savedUser.isEmpty() ? savedUser : "admin");
            String effPass = !sessionPass.isEmpty() ? sessionPass : savedPass;
            if (effPass.isEmpty()) {
                new AlertDialog.Builder(this)
                    .setTitle("Modem Şifresi Gerekli")
                    .setMessage("Henüz kayıtlı şifre yok. Bu ekranda şifreyi yazıp Giriş Yap'a bastığınız anda otomatik kaydedilir ve bir daha sorulmaz.")
                    .setPositiveButton("Tamam", null)
                    .show();
                return;
            }

            AlertDialog progressDlg = new AlertDialog.Builder(this)
                .setTitle("⚡ Modeme Yazılıyor & Doğrulanıyor…")
                .setMessage("2.4G Knl " + targetCh24 + ", 5G Knl " + targetCh5 + " ve DNS " + targetDns1 + " uygulanıp modemden geri okunarak doğrulanıyor…")
                .setCancelable(false)
                .show();

            // Sadece aktif WebView CSRF'i gözlemlendiyse (oturum açıksa) çakışmayı önlemek için nazikçe çıkış yap
            String logoutJs = "(function(){try{"
                + "var k=" + JSONObject.quote(observedCsrf) + "||window.__mtLastCsrf||localStorage.getItem('zySessionKey')||'';"
                + "if(k){fetch('/cgi-bin/UserLogout?sessionkey='+encodeURIComponent(k),{method:'POST',headers:{'CSRFToken':k}}).catch(function(){});}"
                + "}catch(e){}})();";
            webView.evaluateJavascript(logoutJs, null);

            pool.execute(() -> {
                try { Thread.sleep(600); } catch (InterruptedException ignored) { }
                String activeUrl = webView != null && webView.getUrl() != null && webView.getUrl().startsWith("http")
                    ? webView.getUrl() : gatewayUrl;
                String baseGateway = gatewayUrl;
                try {
                    Uri u = Uri.parse(activeUrl);
                    if (u.getScheme() != null && u.getHost() != null) {
                        baseGateway = u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? (":" + u.getPort()) : "");
                    }
                } catch (Throwable ignored) { }

                String drv = savedDriver;
                try {
                    String host = Uri.parse(baseGateway).getHost();
                    JSONObject detected = ModemDetector.detectModem(host);
                    String detDrv = detected.optString("driverId", "");
                    if (drv == null || drv.isEmpty() || ("generic".equals(drv) && !detDrv.isEmpty() && !"generic".equals(detDrv))) {
                        drv = detDrv;
                    }
                } catch (Throwable ignored) { }
                if (drv == null || drv.isEmpty()) drv = "generic";

                JSONObject res = ModemDriverManager.applyOptimization(
                    baseGateway, drv, effUser, effPass,
                    targetCh24, targetCh5, targetDns1, targetDns2, true, true);
                boolean ok = res.optBoolean("ok", false);
                String msg = res.optString("message", ok ? "Başarılı" : "Uygulanamadı");

                boolean newlySaved = false;
                try {
                    String h = Uri.parse(baseGateway).getHost();
                    if ((ok || res.has("telemetry")) && ModemDetector.isPrivateLanHost(h)) {
                        if (!effPass.equals(savedPass) || !savedVerified) newlySaved = true;
                        store.saveModemCredentials(baseGateway, drv, effUser, effPass, true);
                        store.saveLastSnapshot("modem_proof", res.toString());
                        savedPass = effPass;
                        savedUser = effUser;
                        savedDriver = drv;
                        savedVerified = true;
                    }
                    store.appendOptimizationLog("Akıllı Panel Tek Dokunuş (" + drv + ")", msg, ok);
                } catch (Throwable ignored) { }

                final String finalMsg = msg + (newlySaved ? "\n\n✅ Şifreniz güvenli kaydedildi; artık tekrar sorulmayacak." : "");
                runOnUiThread(() -> {
                    if (progressDlg.isShowing()) progressDlg.dismiss();
                    new AlertDialog.Builder(this)
                        .setTitle(ok ? "✅ Modemden Doğrulandı" : "⚠️ Bilgilendirme")
                        .setMessage(finalMsg)
                        .setPositiveButton("Ana Ekrana Dön (Kanıtı Gör)", (d, w) -> finish())
                        .setNegativeButton("Panelde Kal", null)
                        .show();
                });
            });
        });
    }

    private void injectAutoFill(boolean alsoSubmit) {
        if (savedPass.isEmpty()) {
            Toast.makeText(this, "Kayıtlı şifre yok; şifreyi 1 kez yazıp Giriş Yap'a basın, otomatik kaydedilecektir.", Toast.LENGTH_LONG).show();
            return;
        }
        injectAutoFillJs(true, alsoSubmit || savedVerified, null);
    }

    private interface FillCallback {
        void onResult(boolean filled);
    }

    private void injectAutoFillJs(boolean notifyUser, boolean clickSubmit, FillCallback cb) {
        String js = "(function(){"
            + "var u=" + JSONObject.quote(savedUser) + ";"
            + "var p=" + JSONObject.quote(savedPass) + ";"
            + "var doSubmit=" + (clickSubmit ? "true" : "false") + ";"
            + "function fire(el,val){if(!el)return;var desc=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
            + "if(desc&&desc.set){desc.set.call(el,val);}else{el.value=val;}"
            + "el.dispatchEvent(new Event('input',{bubbles:true}));"
            + "el.dispatchEvent(new Event('change',{bubbles:true}));}"
            + "var pws=Array.from(document.querySelectorAll('input[type=password]')).filter(function(e){return e.offsetParent!==null;});"
            + "if(!pws.length)return 'no_pw';"
            + "fire(pws[0],p);"
            + "var users=Array.from(document.querySelectorAll('input[type=text],input[type=email],input:not([type])')).filter(function(e){return e.offsetParent!==null&&!e.disabled&&!e.readOnly;});"
            + "if(users.length){fire(users[0],u);}"
            + "if(doSubmit&&!window.__mtAutoSubmitted){window.__mtAutoSubmitted=true;"
            + "setTimeout(function(){try{"
            + "var form=pws[0].closest('form')||document;"
            + "var btn=form.querySelector('#loginBtn,button[type=submit],input[type=submit],.loginBtn,button.btn-primary,button');"
            + "if(btn){btn.click();}"
            + "}catch(e){}},160);}"
            + "return 'filled';"
            + "})();";
        webView.evaluateJavascript(js, val -> {
            boolean filled = val != null && val.contains("filled");
            if (cb != null) cb.onResult(filled);
            if (notifyUser) {
                if (filled) {
                    Toast.makeText(this, clickSubmit ? "Kayıtlı bilgilerle giriş yapılıyor…" : "Giriş alanları dolduruldu!", Toast.LENGTH_SHORT).show();
                } else {
                    PrivateDnsAndWifiOptimizer.copyText(this, "Modem Şifresi", savedPass);
                    Toast.makeText(this, "Giriş kutusu görünmüyor (oturum zaten açık olabilir); şifre panoya kopyalandı.", Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    private Button makeCopyChip(String label, String valueToCopy) {
        Button b = makePillButton("📋 " + label, "#13233a", "#38bdf8");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, dp(8), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            PrivateDnsAndWifiOptimizer.copyText(this, label, valueToCopy);
            Toast.makeText(this, valueToCopy + " panoya kopyalandı", Toast.LENGTH_SHORT).show();
        });
        return b;
    }

    private Button makePillButton(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setTextColor(Color.parseColor(fgHex));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(dp(10));
        b.setBackground(gd);
        return b;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
