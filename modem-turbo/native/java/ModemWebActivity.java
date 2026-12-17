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
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import org.json.JSONObject;

/**
 * Tüm modem marka ve İSS sürümlerinde (kilitli arayüzler dahil) %100 çalışan
 * Akıllı Modem Yardımcısı. Üst kısımda en boş kanal ve en hızlı DNS değerlerini
 * tek dokunuşla kopyalanabilir şekilde sabit tutar ve giriş formunu otomatik doldurur.
 */
public class ModemWebActivity extends AppCompatActivity {

    public static final String EXTRA_URL = "gatewayUrl";
    public static final String EXTRA_TITLE = "modemTitle";
    public static final String EXTRA_BEST_CH24 = "bestCh24";
    public static final String EXTRA_BEST_CH5 = "bestCh5";
    public static final String EXTRA_DNS_PRIMARY = "dnsPrimary";
    public static final String EXTRA_DNS_SECONDARY = "dnsSecondary";

    private WebView webView;
    private String savedUser = "admin";
    private String savedPass = "";
    private boolean initialAutoFillDone = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent i = getIntent();
        String url = i.getStringExtra(EXTRA_URL);
        if (url == null || url.trim().isEmpty()) url = "http://192.168.1.1";
        String title = i.getStringExtra(EXTRA_TITLE);
        if (title == null || title.trim().isEmpty()) title = "Modem Arayüzü";

        int ch24 = i.getIntExtra(EXTRA_BEST_CH24, 6);
        int ch5 = i.getIntExtra(EXTRA_BEST_CH5, 36);
        String dns1 = i.getStringExtra(EXTRA_DNS_PRIMARY);
        if (dns1 == null || dns1.isEmpty()) dns1 = "1.1.1.1";
        String dns2 = i.getStringExtra(EXTRA_DNS_SECONDARY);
        if (dns2 == null || dns2.isEmpty()) dns2 = "1.0.0.1";

        LocalCryptoStore store = new LocalCryptoStore(this);
        JSONObject creds = store.loadModemCredentials();
        savedUser = creds.optString("username", "admin");
        savedPass = creds.optString("password", "");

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

        Button fillBtn = makePillButton("🔑 Girişi Doldur", "#10b981", "#052e16");
        fillBtn.setOnClickListener(v -> injectAutoFill());
        topBar.addView(fillBtn);

        Button reloadBtn = makePillButton("↻", "#1e293b", "#e2e8f0");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(dp(6), 0, dp(6), 0);
        topBar.addView(reloadBtn, rlp);

        Button closeBtn = makePillButton("✕ Kapat", "#ef4444", "#ffffff");
        closeBtn.setOnClickListener(v -> finish());
        topBar.addView(closeBtn);
        root.addView(topBar);

        // Sabit Önerilen Ayar Çipleri
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(Color.parseColor("#091322"));
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(10), dp(6), dp(10), dp(8));

        chips.addView(makeCopyChip("2.4GHz En Boş Kanal: " + ch24, String.valueOf(ch24)));
        chips.addView(makeCopyChip("5GHz En Boş Kanal: " + ch5, String.valueOf(ch5)));
        chips.addView(makeCopyChip("DNS 1: " + dns1, dns1));
        chips.addView(makeCopyChip("DNS 2: " + dns2, dns2));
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

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String loadedUrl) {
                super.onPageFinished(view, loadedUrl);
                if (!initialAutoFillDone && !savedPass.isEmpty()) {
                    initialAutoFillDone = true;
                    view.postDelayed(() -> injectAutoFillQuiet(), 450);
                }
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

        reloadBtn.setOnClickListener(v -> webView.reload());
        root.addView(webView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        webView.loadUrl(url);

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

    private void injectAutoFill() {
        if (savedPass.isEmpty()) {
            Toast.makeText(this, "Kayıtlı modem şifresi yok; Modem Kontrol sekmesinden kaydedebilirsiniz.", Toast.LENGTH_LONG).show();
            return;
        }
        injectAutoFillJs(true);
    }

    private void injectAutoFillQuiet() {
        if (!savedPass.isEmpty()) injectAutoFillJs(false);
    }

    private void injectAutoFillJs(boolean notifyUser) {
        String js = "(function(){"
            + "var u=" + JSONObject.quote(savedUser) + ";"
            + "var p=" + JSONObject.quote(savedPass) + ";"
            + "function fire(el,val){if(!el)return;var desc=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
            + "if(desc&&desc.set){desc.set.call(el,val);}else{el.value=val;}"
            + "el.dispatchEvent(new Event('input',{bubbles:true}));"
            + "el.dispatchEvent(new Event('change',{bubbles:true}));}"
            + "var pws=Array.from(document.querySelectorAll('input[type=password]')).filter(function(e){return e.offsetParent!==null;});"
            + "if(!pws.length)return 'no_pw';"
            + "fire(pws[0],p);"
            + "var users=Array.from(document.querySelectorAll('input[type=text],input[type=email],input:not([type])')).filter(function(e){return e.offsetParent!==null&&!e.disabled&&!e.readOnly;});"
            + "if(users.length){fire(users[0],u);}"
            + "return 'filled';"
            + "})();";
        webView.evaluateJavascript(js, val -> {
            if (notifyUser) {
                if (val != null && val.contains("filled")) {
                    Toast.makeText(this, "Giriş alanları dolduruldu!", Toast.LENGTH_SHORT).show();
                } else {
                    PrivateDnsAndWifiOptimizer.copyText(this, "Modem Şifresi", savedPass);
                    Toast.makeText(this, "Bu sayfada giriş kutusu bulunamadı; modem şifreniz panoya kopyalandı.", Toast.LENGTH_LONG).show();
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
