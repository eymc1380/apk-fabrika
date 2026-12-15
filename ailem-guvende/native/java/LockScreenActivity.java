package com.erhan.ailemguvende;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import java.util.Locale;

/**
 * Yerel, gecikmesiz kilit ekranı, uygulama şifre ekranı ve ayar/silme koruma perdesi.
 * - MODE_SCREEN_LOCK: Süre sayacı, ebeveyn mesajı, Acil Arama + Beyaz Liste muaf uygulama kısayolları,
 *   Ana Şifre veya 8 haneli Çevrimdışı Kod ile erken açma.
 * - MODE_APP_LOCK: Seçilen uygulama şifresi / Ana Şifre ile açma; Ana Cihaz tek tuşla çözdüğünde anında kapanır.
 * - MODE_TAMPER_GATE: Cihaz Yöneticisi / Erişilebilirlik / Kaldırma ekranı engellendiğinde açılır.
 */
public class LockScreenActivity extends AppCompatActivity {
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_PACKAGE = "package";

    public static final String MODE_SCREEN_LOCK = "screen_lock";
    public static final String MODE_APP_LOCK = "app_lock";
    public static final String MODE_TAMPER_GATE = "tamper_gate";

    private static volatile boolean activityVisible = false;
    private static volatile long whitelistedGraceUntilMs = 0L;

    public static boolean isCurrentlyVisible() {
        return activityVisible;
    }

    public static boolean isInWhitelistedGrace() {
        return System.currentTimeMillis() < whitelistedGraceUntilMs;
    }

    public static void clearWhitelistedGrace() {
        whitelistedGraceUntilMs = 0L;
    }

    private GuardianState state;
    private String mode = MODE_SCREEN_LOCK;
    private String lockedPkg = "";

    private TextView badgeView;
    private TextView titleView;
    private TextView countdownView;
    private TextView subtitleView;
    private TextView feedbackView;
    private EditText pinInput;
    private Button keyboardModeToggleBtn;
    private boolean numericInputMode = false;
    private boolean manualKeyboardToggle = false;
    private LinearLayout whitelistContainer;
    private Button homeBtn;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable timerTask = new Runnable() {
        @Override
        public void run() {
            refreshUiTick();
            handler.postDelayed(this, 1000L);
        }
    };

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (CommandProcessor.ACTION_LOCK_STATE_CHANGED.equals(act)) {
                if (MODE_SCREEN_LOCK.equals(mode) && !state.isScreenLocked() && !state.isInSleepWindowNow()) {
                    finishSafely();
                } else {
                    refreshUiTick();
                }
            } else if (CommandProcessor.ACTION_DISMISS_APP_LOCK.equals(act)) {
                String targetPkg = intent.getStringExtra("packageName");
                if (MODE_APP_LOCK.equals(mode) && ("*".equals(targetPkg) || lockedPkg.equals(targetPkg))) {
                    state.setActiveSessionUnlockedPkg(lockedPkg);
                    finishSafely();
                }
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = GuardianState.get(this);
        readIntentExtras(getIntent());

        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);

        buildUi();
        manualKeyboardToggle = false;
        applyPinKeyboardMode(state.isPinScreenNumericPreferred(mode, lockedPkg), false);
        registerDynamicReceiver();
        refreshUiTick();
        handler.post(timerTask);
    }

    @Override
    protected void onResume() {
        super.onResume();
        activityVisible = true;
        clearWhitelistedGrace();
        GuardianForegroundService svc = GuardianForegroundService.getActiveInstance();
        if (svc != null) svc.hideOverlayShieldFromUi();
        if (!manualKeyboardToggle) {
            applyPinKeyboardMode(state.isPinScreenNumericPreferred(mode, lockedPkg), false);
        }
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readIntentExtras(intent);
        if (pinInput != null) pinInput.setText("");
        if (feedbackView != null) feedbackView.setText("");
        manualKeyboardToggle = false;
        applyPinKeyboardMode(state.isPinScreenNumericPreferred(mode, lockedPkg), false);
        refreshUiTick();
    }

    private void applyPinKeyboardMode(boolean numeric, boolean refocusIme) {
        numericInputMode = numeric;
        if (pinInput != null) {
            int selStart = pinInput.getSelectionStart();
            int selEnd = pinInput.getSelectionEnd();
            if (numeric) {
                pinInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
                pinInput.setHint("Rakam şifre veya kodu girin…");
                pinInput.setTextSize(21f);
            } else {
                pinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                pinInput.setHint("Şifre veya kodu girin…");
                pinInput.setTextSize(17f);
            }
            pinInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            if (selStart >= 0 && selEnd >= selStart && selEnd <= pinInput.length()) {
                pinInput.setSelection(selStart, selEnd);
            }
            if (refocusIme) {
                try {
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) {
                        imm.restartInput(pinInput);
                        pinInput.requestFocus();
                        imm.showSoftInput(pinInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    }
                } catch (Exception ignored) { }
            }
        }
        if (keyboardModeToggleBtn != null) {
            keyboardModeToggleBtn.setText(numeric ? "🔢 Rakam (Harfe Geç)" : "⌨️ Harf/Rakam (Rakama Geç)");
        }
    }

    private void readIntentExtras(Intent intent) {
        if (intent == null) return;
        String m = intent.getStringExtra(EXTRA_MODE);
        if (m != null && !m.isEmpty()) mode = m;
        String p = intent.getStringExtra(EXTRA_PACKAGE);
        lockedPkg = p == null ? "" : p;
    }

    private void registerDynamicReceiver() {
        IntentFilter f = new IntentFilter();
        f.addAction(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
        f.addAction(CommandProcessor.ACTION_DISMISS_APP_LOCK);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, f);
        }
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#07101e"));
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        int pad = dp(22);
        root.setPadding(pad, dp(38), pad, dp(28));
        scroll.addView(root);

        badgeView = new TextView(this);
        badgeView.setTextSize(12f);
        badgeView.setTypeface(Typeface.DEFAULT_BOLD);
        badgeView.setTextColor(Color.parseColor("#38bdf8"));
        badgeView.setPadding(dp(14), dp(6), dp(14), dp(6));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#112240"));
        badgeBg.setCornerRadius(dp(20));
        badgeBg.setStroke(dp(1), Color.parseColor("#1e3a5f"));
        badgeView.setBackground(badgeBg);
        root.addView(badgeView);

        titleView = new TextView(this);
        titleView.setTextSize(24f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(Color.WHITE);
        titleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(18);
        root.addView(titleView, tLp);

        countdownView = new TextView(this);
        countdownView.setTextSize(38f);
        countdownView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        countdownView.setTextColor(Color.parseColor("#10b981"));
        countdownView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(10);
        root.addView(countdownView, cLp);

        subtitleView = new TextView(this);
        subtitleView.setTextSize(14f);
        subtitleView.setTextColor(Color.parseColor("#94a3b8"));
        subtitleView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(8);
        root.addView(subtitleView, sLp);

        // Şifre / Kurtarma Kodu kartı
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(18), dp(18), dp(18));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(Color.parseColor("#0f1b2e"));
        cardBg.setCornerRadius(dp(16));
        cardBg.setStroke(dp(1), Color.parseColor("#1e293b"));
        card.setBackground(cardBg);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = dp(22);
        root.addView(card, cardLp);

        LinearLayout pinHeader = new LinearLayout(this);
        pinHeader.setOrientation(LinearLayout.HORIZONTAL);
        pinHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView pinLbl = new TextView(this);
        pinLbl.setText("Şifre veya 8 Haneli Kod");
        pinLbl.setTextColor(Color.parseColor("#cbd5e1"));
        pinLbl.setTextSize(13f);
        LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pinHeader.addView(pinLbl, lblLp);

        keyboardModeToggleBtn = new Button(this);
        keyboardModeToggleBtn.setAllCaps(false);
        keyboardModeToggleBtn.setTextSize(11f);
        keyboardModeToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        keyboardModeToggleBtn.setTextColor(Color.parseColor("#7dd3fc"));
        GradientDrawable kbBg = new GradientDrawable();
        kbBg.setColor(Color.parseColor("#112240"));
        kbBg.setCornerRadius(dp(10));
        kbBg.setStroke(dp(1), Color.parseColor("#1e3a5f"));
        keyboardModeToggleBtn.setBackground(kbBg);
        keyboardModeToggleBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        keyboardModeToggleBtn.setMinHeight(0);
        keyboardModeToggleBtn.setMinimumHeight(0);
        keyboardModeToggleBtn.setOnClickListener(v -> {
            manualKeyboardToggle = true;
            applyPinKeyboardMode(!numericInputMode, true);
        });
        pinHeader.addView(keyboardModeToggleBtn);
        card.addView(pinHeader);

        pinInput = new EditText(this);
        pinInput.setHint("Şifre veya kodu girin…");
        pinInput.setHintTextColor(Color.parseColor("#64748b"));
        pinInput.setTextColor(Color.WHITE);
        pinInput.setTextSize(17f);
        pinInput.setGravity(Gravity.CENTER);
        pinInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pinInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        pinInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getAction() == KeyEvent.ACTION_DOWN
                    && (event.getKeyCode() == KeyEvent.KEYCODE_ENTER || event.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER))) {
                onUnlockAttempt();
                return true;
            }
            return false;
        });
        pinInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        GradientDrawable inpBg = new GradientDrawable();
        inpBg.setColor(Color.parseColor("#07101e"));
        inpBg.setCornerRadius(dp(10));
        inpBg.setStroke(dp(1), Color.parseColor("#334155"));
        pinInput.setBackground(inpBg);
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = dp(10);
        card.addView(pinInput, inLp);

        feedbackView = new TextView(this);
        feedbackView.setTextColor(Color.parseColor("#fb7185"));
        feedbackView.setTextSize(13f);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fbLp.topMargin = dp(8);
        card.addView(feedbackView, fbLp);

        Button unlockBtn = makeButton("Doğrula ve Kilidi Aç", "#10b981", Color.parseColor("#052e16"));
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uLp.topMargin = dp(12);
        unlockBtn.setOnClickListener(v -> onUnlockAttempt());
        card.addView(unlockBtn, uLp);

        homeBtn = makeButton("Ana Ekrana Dön", "#1e293b", Color.WHITE);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(10);
        homeBtn.setOnClickListener(v -> goHome());
        card.addView(homeBtn, hLp);

        // Acil Arama & Muaf Uygulamalar (Beyaz Liste)
        LinearLayout emCard = new LinearLayout(this);
        emCard.setOrientation(LinearLayout.VERTICAL);
        emCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        emCard.setBackground(cardBg);
        LinearLayout.LayoutParams emLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        emLp.topMargin = dp(16);
        root.addView(emCard, emLp);

        TextView emTitle = new TextView(this);
        emTitle.setText("Acil Durum & Muaf (Beyaz Liste) Uygulamalar");
        emTitle.setTextColor(Color.parseColor("#94a3b8"));
        emTitle.setTextSize(12f);
        emTitle.setTypeface(Typeface.DEFAULT_BOLD);
        emCard.addView(emTitle);

        Button call112 = makeButton("Acil Arama / Telefon", "#ef4444", Color.WHITE);
        LinearLayout.LayoutParams c112Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        c112Lp.topMargin = dp(10);
        call112.setOnClickListener(v -> openDialer());
        Intent dialProbe = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"));
        if (dialProbe.resolveActivity(getPackageManager()) != null) {
            emCard.addView(call112, c112Lp);
        }

        whitelistContainer = new LinearLayout(this);
        whitelistContainer.setOrientation(LinearLayout.VERTICAL);
        emCard.addView(whitelistContainer);

        setContentView(scroll);
        populateWhitelistButtons();
    }

    private void populateWhitelistButtons() {
        if (whitelistContainer == null) return;
        whitelistContainer.removeAllViews();
        PackageManager pm = getPackageManager();
        for (String pkg : state.getWhitelistPackages()) {
            if (pkg.contains("dialer")) continue; // Acil Arama butonu zaten üstte
            try {
                Intent launch = pm.getLaunchIntentForPackage(pkg);
                if (launch == null) launch = pm.getLeanbackLaunchIntentForPackage(pkg);
                if (launch == null) continue;
                final Intent finalLaunch = launch;
                CharSequence lbl = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                Button b = makeButton("Muaf Aç: " + lbl, "#0c4a6e", Color.WHITE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(8);
                b.setOnClickListener(v -> {
                    whitelistedGraceUntilMs = System.currentTimeMillis() + 90_000L;
                    finalLaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try { startActivity(finalLaunch); } catch (Exception ignored) { }
                });
                whitelistContainer.addView(b, lp);
            } catch (Exception ignored) { }
        }
    }

    private void refreshUiTick() {
        if (MODE_SCREEN_LOCK.equals(mode)) {
            if (!state.isScreenLocked() && !state.isInSleepWindowNow()) {
                finishSafely();
                return;
            }
            badgeView.setText("AİLEM GÜVENDE • EKRAN KİLİTLİ");
            titleView.setText("Cihaz Kullanıma Kapatıldı");
            long remMs = state.getLockRemainingMs();
            if (state.isInSleepWindowNow() && !state.isScreenLocked()) {
                countdownView.setText("UYKU SAATİ");
                subtitleView.setText("Belirlenen uyku/dinlenme saatleri aktif.");
            } else if (remMs < 0) {
                countdownView.setText("SÜRESİZ");
                subtitleView.setText(state.getLockMessage());
            } else {
                long sec = (remMs + 999L) / 1000L;
                long h = sec / 3600L;
                long m = (sec % 3600L) / 60L;
                long s = sec % 60L;
                countdownView.setText(h > 0
                        ? String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                        : String.format(Locale.US, "%02d:%02d", m, s));
                subtitleView.setText(state.getLockMessage());
            }
            homeBtn.setVisibility(View.GONE);
        } else if (MODE_APP_LOCK.equals(mode)) {
            if (!state.shouldPromptAppLock(lockedPkg)) {
                finishSafely();
                return;
            }
            String appTitle = resolveAppLabel(lockedPkg);
            badgeView.setText("UYGULAMA ŞİFRE KORUMASI");
            titleView.setText(appTitle);
            countdownView.setText("KİLİTLİ");
            subtitleView.setText("Bu uygulamayı açmak için uygulama şifresini veya Ana Yönetici şifresini girin (Ana cihazdan tek tuşla da çözülebilir).");
            homeBtn.setVisibility(View.VISIBLE);
        } else {
            badgeView.setText("SİLME & YÖNETİCİ KORUMASI");
            titleView.setText("Yönetici İzni Gerekli");
            countdownView.setText("KORUMALI");
            subtitleView.setText("Cihaz Yöneticisi, Erişilebilirlik veya Uygulama Kaldırma ayarları Ana Şifre olmadan değiştirilemez.");
            homeBtn.setVisibility(View.VISIBLE);
        }

        long cool = state.getPinCooldownRemainingSec();
        if (cool > 0) {
            feedbackView.setText("Çok fazla yanlış deneme! " + cool + " sn bekleyin.");
        }
    }

    private void onUnlockAttempt() {
        long cool = state.getPinCooldownRemainingSec();
        if (cool > 0) {
            feedbackView.setText("Lütfen " + cool + " saniye bekleyin.");
            return;
        }
        String entered = pinInput.getText() == null ? "" : pinInput.getText().toString().trim();
        if (entered.isEmpty()) {
            feedbackView.setText("Şifre veya 8 haneli kodu yazın.");
            return;
        }

        if (MODE_APP_LOCK.equals(mode)) {
            if (state.verifyAppUnlockPin(lockedPkg, entered)) {
                feedbackView.setText("");
                finishSafely();
                return;
            }
            int opt = GuardianCrypto.verifyOfflineCode(state.getFamilyId(), state.getHmacKeyB64(), entered);
            if (opt == 5 || opt == 0) {
                String clean = entered.replaceAll("[^0-9]", "");
                if (state.markOfflineCodeUsedIfNew(clean)) {
                    state.unlockAppOneTap("*", opt == 5 ? 30 : 0);
                    finishSafely();
                    return;
                }
            }
            feedbackView.setText("Hatalı şifre! Deneme kaydedildi.");
            return;
        }

        if (MODE_TAMPER_GATE.equals(mode)) {
            if (state.unlockMaintenanceWindow(entered, 3)) {
                GuardianAdminReceiver.applyDeviceOwnerPolicies(this);
                finishSafely();
            } else {
                feedbackView.setText("Hatalı yönetici şifresi!");
            }
            return;
        }

        // MODE_SCREEN_LOCK: Ana şifre veya 8 haneli çevrimdışı kod
        if (state.verifyMasterPassword(entered)) {
            state.unlockScreen("Hedef cihazda yönetici şifresi ile erken açıldı");
            notifyStatusChanged();
            finishSafely();
            return;
        }

        int opt = GuardianCrypto.verifyOfflineCode(state.getFamilyId(), state.getHmacKeyB64(), entered);
        if (opt >= 0) {
            String clean = entered.replaceAll("[^0-9]", "");
            if (!state.markOfflineCodeUsedIfNew(clean)) {
                feedbackView.setText("Bu tek kullanımlık kod zaten kullanıldı.");
                return;
            }
            if (opt == 0) {
                state.unlockScreen("Çevrimdışı kalıcı açma kodu ile açıldı");
            } else if (opt == 5) {
                state.unlockAppOneTap("*", 30);
                state.unlockScreen("Çevrimdışı kod ile 30 dk açıldı");
            } else {
                int mins = opt == 1 ? 15 : (opt == 2 ? 30 : (opt == 3 ? 60 : 120));
                state.unlockScreen("Çevrimdışı kod ile açıldı (" + mins + " dk)");
            }
            notifyStatusChanged();
            finishSafely();
            return;
        }

        feedbackView.setText("Hatalı şifre veya geçersiz kod!");
    }

    private void notifyStatusChanged() {
        Intent i = new Intent(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
        i.setPackage(getPackageName());
        sendBroadcast(i);
        Intent st = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        st.setPackage(getPackageName());
        sendBroadcast(st);
    }

    private void openDialer() {
        try {
            Intent i = new Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception ignored) { }
    }

    private void goHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Exception ignored) { }
        finishSafely();
    }

    private String resolveAppLabel(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "Uygulama";
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    private Button makeButton(String text, String bgHex, int textColor) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(textColor);
        b.setTextSize(15f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(dp(12));
        b.setBackground(gd);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (MODE_APP_LOCK.equals(mode) || MODE_TAMPER_GATE.equals(mode)) {
                goHome();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void finishSafely() {
        try {
            finish();
        } catch (Exception ignored) { }
    }

    @Override
    protected void onDestroy() {
        activityVisible = false;
        handler.removeCallbacks(timerTask);
        try { unregisterReceiver(stateReceiver); } catch (Exception ignored) { }
        super.onDestroy();
    }
}
