package com.erhan.uygulamakilidi;

import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import org.json.JSONObject;

/**
 * Ultra Hızlı Native Kilit Ekranı — BiometricPrompt Parmak İzi + PIN (Karıştırılabilir) + 3x3 Desen + Gizli Hata Modu.
 */
public class LockScreenActivity extends AppCompatActivity {
    public static final String EXTRA_TARGET_PACKAGE = "target_package";
    public static final String EXTRA_TARGET_NAME = "target_name";
    public static final String EXTRA_MODE = "lock_mode";

    public static final String MODE_UNLOCK_APP = "unlock_app";
    public static final String MODE_UNLOCK_SELF = "unlock_self";
    public static final String MODE_DISABLE_PROTECTION = "disable_protection";

    private static volatile boolean showing = false;
    private static volatile String activeTargetPkg = "";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private String targetPkg = "";
    private String targetName = "Uygulama";
    private String mode = MODE_UNLOCK_APP;
    private JSONObject settings;

    private StringBuilder pinBuffer = new StringBuilder();
    private boolean usingPattern = false;
    private boolean fakeCrashVisible = false;
    private boolean authCompleted = false;
    private boolean biometricPromptOpen = false;
    private boolean autoBioTriggeredForSession = false;

    private FrameLayout rootFrame;
    private LinearLayout realLockContainer;
    private LinearLayout fakeCrashContainer;
    private ImageView appIconView;
    private TextView appTitleView;
    private TextView subtitleView;
    private TextView statusMsgView;
    private LinearLayout pinDotsRow;
    private LinearLayout pinPadContainer;
    private PatternLockView patternView;
    private LinearLayout fpButton;
    private TextView switchModeBtn;
    private TextView forgotBtn;

    private final Runnable cooldownTicker = new Runnable() {
        @Override
        public void run() {
            updateCooldownUi();
        }
    };

    public static boolean isShowingFor(String pkg) {
        return showing && pkg != null && pkg.equals(activeTargetPkg);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Ekran görüntüsü ve Son Uygulamalar önizlemesinde PIN/Desen görünmesini engelle
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        overridePendingTransition(0, 0);

        readIntentExtras(getIntent());
        settings = LockStorage.getSettings(this);

        // Kullanıcı mod tercihini belirle
        String preferred = settings.optString("authMode", "pin");
        if ("pattern".equals(preferred) && LockStorage.hasPattern(this)) {
            usingPattern = true;
        } else if (!LockStorage.hasPin(this) && LockStorage.hasPattern(this)) {
            usingPattern = true;
        } else {
            usingPattern = false;
        }

        fakeCrashVisible = MODE_UNLOCK_APP.equals(mode) && settings.optBoolean("fakeCrashEnabled", false);

        buildUi();
        applyStateToUi();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                goHomeAndFinish();
            }
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readIntentExtras(intent);
        settings = LockStorage.getSettings(this);
        pinBuffer.setLength(0);
        authCompleted = false;
        autoBioTriggeredForSession = false;
        fakeCrashVisible = MODE_UNLOCK_APP.equals(mode) && settings.optBoolean("fakeCrashEnabled", false);
        rebuildPinKeypad();
        applyStateToUi();
    }

    private void readIntentExtras(Intent intent) {
        if (intent == null) return;
        String pkg = intent.getStringExtra(EXTRA_TARGET_PACKAGE);
        String name = intent.getStringExtra(EXTRA_TARGET_NAME);
        String m = intent.getStringExtra(EXTRA_MODE);
        targetPkg = pkg != null ? pkg : "";
        targetName = (name != null && !name.isEmpty()) ? name : LockEngine.resolveAppLabel(this, targetPkg);
        mode = (m != null && !m.isEmpty()) ? m : MODE_UNLOCK_APP;
        activeTargetPkg = targetPkg;
    }

    @Override
    protected void onResume() {
        super.onResume();
        showing = true;
        activeTargetPkg = targetPkg;
        updateCooldownUi();
        // Kilit ekranı ilk karesini çizdiği anda perdeyi kaldır (parmak izi sensörü engellenmesin, kilitli uygulama da parlamasın)
        if (rootFrame != null) {
            rootFrame.post(new Runnable() {
                @Override
                public void run() {
                    InstantCurtainOverlay.hide();
                }
            });
        } else {
            InstantCurtainOverlay.hide();
        }
        scheduleAutoBiometricIfNeeded();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            InstantCurtainOverlay.hide();
        }
    }

    @Override
    protected void onPause() {
        mainHandler.removeCallbacks(cooldownTicker);
        showing = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        showing = false;
        activeTargetPkg = "";
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
        ));
    }

    private GradientDrawable roundBg(int fillColor, int strokeColor, int strokeDp, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setColor(fillColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            gd.setStroke(dp(strokeDp), strokeColor);
        }
        return gd;
    }

    private void buildUi() {
        rootFrame = new FrameLayout(this);
        rootFrame.setBackgroundColor(Color.parseColor("#060B16"));

        // ---------- 1. GERÇEK KİLİT EKRANI ----------
        realLockContainer = new LinearLayout(this);
        realLockContainer.setOrientation(LinearLayout.VERTICAL);
        realLockContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        realLockContainer.setPadding(dp(24), dp(42), dp(24), dp(26));

        // Üst kalkan rozeti
        TextView shieldPill = new TextView(this);
        shieldPill.setText("UYGULAMA KİLİDİ PRO");
        shieldPill.setTextColor(Color.parseColor("#22D3EE"));
        shieldPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        shieldPill.setTypeface(null, Typeface.BOLD);
        shieldPill.setLetterSpacing(0.12f);
        shieldPill.setPadding(dp(14), dp(5), dp(14), dp(5));
        shieldPill.setBackground(roundBg(Color.parseColor("#1822D3EE"), Color.parseColor("#4422D3EE"), 1, 20));
        realLockContainer.addView(shieldPill);

        // Kilitli uygulama ikonu
        FrameLayout iconWrap = new FrameLayout(this);
        LinearLayout.LayoutParams iconWrapLp = new LinearLayout.LayoutParams(dp(74), dp(74));
        iconWrapLp.topMargin = dp(18);
        iconWrap.setLayoutParams(iconWrapLp);
        iconWrap.setBackground(roundBg(Color.parseColor("#111B30"), Color.parseColor("#446366F1"), 2, 22));
        iconWrap.setPadding(dp(12), dp(12), dp(12), dp(12));

        appIconView = new ImageView(this);
        appIconView.setLayoutParams(new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));
        appIconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconWrap.addView(appIconView);
        realLockContainer.addView(iconWrap);

        // Başlık
        appTitleView = new TextView(this);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        titleLp.topMargin = dp(14);
        appTitleView.setLayoutParams(titleLp);
        appTitleView.setTextColor(Color.parseColor("#F8FAFC"));
        appTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        appTitleView.setTypeface(null, Typeface.BOLD);
        appTitleView.setGravity(Gravity.CENTER);
        realLockContainer.addView(appTitleView);

        // Alt başlık
        subtitleView = new TextView(this);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        subLp.topMargin = dp(4);
        subtitleView.setLayoutParams(subLp);
        subtitleView.setTextColor(Color.parseColor("#94A3B8"));
        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        subtitleView.setGravity(Gravity.CENTER);
        realLockContainer.addView(subtitleView);

        // Hata / Soğuma mesajı
        statusMsgView = new TextView(this);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        stLp.topMargin = dp(8);
        statusMsgView.setLayoutParams(stLp);
        statusMsgView.setTextColor(Color.parseColor("#FB7185"));
        statusMsgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusMsgView.setTypeface(null, Typeface.BOLD);
        statusMsgView.setGravity(Gravity.CENTER);
        statusMsgView.setMinHeight(dp(18));
        realLockContainer.addView(statusMsgView);

        // PIN Noktaları
        pinDotsRow = new LinearLayout(this);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)
        );
        dotsLp.topMargin = dp(12);
        dotsLp.bottomMargin = dp(12);
        pinDotsRow.setLayoutParams(dotsLp);
        pinDotsRow.setOrientation(LinearLayout.HORIZONTAL);
        pinDotsRow.setGravity(Gravity.CENTER);
        realLockContainer.addView(pinDotsRow);

        // PIN Tuş Takımı
        pinPadContainer = new LinearLayout(this);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        pinPadContainer.setLayoutParams(padLp);
        pinPadContainer.setOrientation(LinearLayout.VERTICAL);
        pinPadContainer.setGravity(Gravity.CENTER_HORIZONTAL);
        rebuildPinKeypad();
        realLockContainer.addView(pinPadContainer);

        // 3x3 Desen Görünümü
        patternView = new PatternLockView(this);
        LinearLayout.LayoutParams patLp = new LinearLayout.LayoutParams(dp(276), dp(276));
        patLp.topMargin = dp(8);
        patternView.setLayoutParams(patLp);
        patternView.setOnPatternListener(new PatternLockView.OnPatternListener() {
            @Override
            public void onPatternComplete(String patternCsv) {
                handlePatternAttempt(patternCsv);
            }
        });
        realLockContainer.addView(patternView);

        // Esnek boşluk
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 0, 1f));
        realLockContainer.addView(spacer);

        // Parmak İzi Tetikleme Butonu
        fpButton = new LinearLayout(this);
        LinearLayout.LayoutParams fpLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        fpLp.topMargin = dp(10);
        fpButton.setLayoutParams(fpLp);
        fpButton.setOrientation(LinearLayout.HORIZONTAL);
        fpButton.setGravity(Gravity.CENTER_VERTICAL);
        fpButton.setPadding(dp(20), dp(11), dp(22), dp(11));
        fpButton.setBackground(roundBg(Color.parseColor("#246366F1"), Color.parseColor("#8822D3EE"), 1, 28));

        ImageView fpIcon = new ImageView(this);
        fpIcon.setImageResource(R.drawable.ic_fingerprint_vector);
        LinearLayout.LayoutParams fpIconLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        fpIconLp.rightMargin = dp(10);
        fpIcon.setLayoutParams(fpIconLp);
        fpButton.addView(fpIcon);

        TextView fpLabel = new TextView(this);
        fpLabel.setText("Parmak İzi ile Aç");
        fpLabel.setTextColor(Color.parseColor("#E0F2FE"));
        fpLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        fpLabel.setTypeface(null, Typeface.BOLD);
        fpButton.addView(fpLabel);

        fpButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                triggerBiometricPrompt();
            }
        });
        realLockContainer.addView(fpButton);

        // Alt yardımcı bağlantılar (PIN <-> Desen geçişi & Şifremi Unuttum)
        LinearLayout footerRow = new LinearLayout(this);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        fLp.topMargin = dp(14);
        footerRow.setLayoutParams(fLp);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setGravity(Gravity.CENTER);

        switchModeBtn = new TextView(this);
        switchModeBtn.setTextColor(Color.parseColor("#818CF8"));
        switchModeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        switchModeBtn.setTypeface(null, Typeface.BOLD);
        switchModeBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        switchModeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                usingPattern = !usingPattern;
                pinBuffer.setLength(0);
                patternView.clearPattern();
                statusMsgView.setText("");
                applyAuthModeVisibility();
            }
        });
        footerRow.addView(switchModeBtn);

        forgotBtn = new TextView(this);
        forgotBtn.setText("Şifremi Unuttum");
        forgotBtn.setTextColor(Color.parseColor("#94A3B8"));
        forgotBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        forgotBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        forgotBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openRecoveryDialog();
            }
        });
        footerRow.addView(forgotBtn);

        realLockContainer.addView(footerRow);
        rootFrame.addView(realLockContainer, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        // ---------- 2. SAHTE HATA (GİZLİ KİLİT) EKRANI ----------
        fakeCrashContainer = new LinearLayout(this);
        fakeCrashContainer.setOrientation(LinearLayout.VERTICAL);
        fakeCrashContainer.setGravity(Gravity.CENTER);
        fakeCrashContainer.setBackgroundColor(Color.parseColor("#E6000000"));
        fakeCrashContainer.setPadding(dp(28), dp(28), dp(28), dp(28));

        LinearLayout crashCard = new LinearLayout(this);
        crashCard.setOrientation(LinearLayout.VERTICAL);
        crashCard.setPadding(dp(22), dp(22), dp(22), dp(16));
        crashCard.setBackground(roundBg(Color.parseColor("#1E2430"), Color.parseColor("#334155"), 1, 18));

        TextView crashTitle = new TextView(this);
        crashTitle.setId(View.generateViewId());
        crashTitle.setTag("crash_title");
        crashTitle.setText("Uygulama sürekli olarak duruyor");
        crashTitle.setTextColor(Color.parseColor("#F1F5F9"));
        crashTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        crashTitle.setTypeface(null, Typeface.BOLD);
        crashCard.addView(crashTitle);

        TextView crashSub = new TextView(this);
        LinearLayout.LayoutParams csLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        csLp.topMargin = dp(8);
        csLp.bottomMargin = dp(18);
        crashSub.setLayoutParams(csLp);
        crashSub.setText("Beklenmeyen bir sistem hatası oluştu. Lütfen daha sonra tekrar deneyin.");
        crashSub.setTextColor(Color.parseColor("#94A3B8"));
        crashSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        crashCard.addView(crashSub);

        TextView crashCloseBtn = new TextView(this);
        crashCloseBtn.setText("Uygulamayı kapat");
        crashCloseBtn.setTextColor(Color.parseColor("#E2E8F0"));
        crashCloseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        crashCloseBtn.setTypeface(null, Typeface.BOLD);
        crashCloseBtn.setGravity(Gravity.CENTER);
        crashCloseBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        crashCloseBtn.setBackground(roundBg(Color.parseColor("#2B3445"), Color.parseColor("#475569"), 1, 12));
        crashCloseBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goHomeAndFinish();
            }
        });
        View.OnLongClickListener revealListener = new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                vibrateShort(35);
                fakeCrashVisible = false;
                applyStateToUi();
                scheduleAutoBiometricIfNeeded();
                return true;
            }
        };
        crashCloseBtn.setOnLongClickListener(revealListener);
        crashTitle.setOnLongClickListener(revealListener);
        crashCard.addView(crashCloseBtn);

        fakeCrashContainer.addView(crashCard, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        rootFrame.addView(fakeCrashContainer, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ));

        setContentView(rootFrame);
    }

    private void rebuildPinKeypad() {
        pinPadContainer.removeAllViews();
        List<Integer> digits = new ArrayList<>();
        for (int i = 0; i <= 9; i++) digits.add(i);
        if (settings != null && settings.optBoolean("scrambleKeypad", false)) {
            Collections.shuffle(digits);
        } else {
            // Standart 1..9, 0 düzeni
            digits.clear();
            for (int i = 1; i <= 9; i++) digits.add(i);
            digits.add(0);
        }

        int idx = 0;
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            rowLp.topMargin = dp(10);
            row.setLayoutParams(rowLp);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);

            for (int c = 0; c < 3; c++) {
                final String label;
                final int actionType; // 0=digit, 1=delete, 2=confirm
                if (r < 3) {
                    label = String.valueOf(digits.get(idx++));
                    actionType = 0;
                } else if (c == 0) {
                    label = "⌫";
                    actionType = 1;
                } else if (c == 1) {
                    label = String.valueOf(digits.get(idx++));
                    actionType = 0;
                } else {
                    label = "✓";
                    actionType = 2;
                }

                TextView btn = new TextView(this);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(74), dp(58));
                bLp.leftMargin = dp(8);
                bLp.rightMargin = dp(8);
                btn.setLayoutParams(bLp);
                btn.setGravity(Gravity.CENTER);
                btn.setText(label);
                btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, actionType == 0 ? 22 : 19);
                btn.setTypeface(null, Typeface.BOLD);

                if (actionType == 2) {
                    btn.setTextColor(Color.parseColor("#FFFFFF"));
                    btn.setBackground(roundBg(Color.parseColor("#6366F1"), Color.parseColor("#818CF8"), 1, 18));
                } else if (actionType == 1) {
                    btn.setTextColor(Color.parseColor("#CBD5E1"));
                    btn.setBackground(roundBg(Color.parseColor("#141E33"), Color.parseColor("#29354D"), 1, 18));
                } else {
                    btn.setTextColor(Color.parseColor("#F8FAFC"));
                    btn.setBackground(roundBg(Color.parseColor("#0F172A"), Color.parseColor("#273552"), 1, 18));
                }

                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (LockStorage.getCooldownRemainingMs(LockScreenActivity.this) > 0) {
                            updateCooldownUi();
                            return;
                        }
                        if (settings.optBoolean("vibrateFeedback", true)) {
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        }
                        if (actionType == 0) {
                            if (pinBuffer.length() < 8) {
                                pinBuffer.append(label);
                                renderPinDots();
                                statusMsgView.setText("");
                                // 4+ hanede doğru PIN girilir girilmez anında aç!
                                if (pinBuffer.length() >= 4 && LockStorage.verifyPin(LockScreenActivity.this, pinBuffer.toString())) {
                                    onAuthenticationSuccess("pin");
                                }
                            }
                        } else if (actionType == 1) {
                            if (pinBuffer.length() > 0) {
                                pinBuffer.deleteCharAt(pinBuffer.length() - 1);
                                renderPinDots();
                            }
                        } else if (actionType == 2) {
                            if (pinBuffer.length() < 4) {
                                statusMsgView.setText("En az 4 haneli PIN girin");
                            } else if (LockStorage.verifyPin(LockScreenActivity.this, pinBuffer.toString())) {
                                onAuthenticationSuccess("pin");
                            } else {
                                onAuthenticationFailure("pin");
                            }
                        }
                    }
                });

                row.addView(btn);
            }
            pinPadContainer.addView(row);
        }
    }

    private void renderPinDots() {
        pinDotsRow.removeAllViews();
        int count = Math.max(4, pinBuffer.length());
        for (int i = 0; i < count; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(13), dp(13));
            lp.leftMargin = dp(6);
            lp.rightMargin = dp(6);
            dot.setLayoutParams(lp);
            boolean filled = i < pinBuffer.length();
            dot.setBackground(roundBg(
                filled ? Color.parseColor("#22D3EE") : Color.parseColor("#1E293B"),
                filled ? Color.parseColor("#6366F1") : Color.parseColor("#475569"),
                1, 8
            ));
            pinDotsRow.addView(dot);
        }
    }

    private void applyStateToUi() {
        if (MODE_UNLOCK_SELF.equals(mode)) {
            appTitleView.setText("Uygulama Kilidi Pro");
            subtitleView.setText("Yönetim paneli kilitli");
            appIconView.setImageResource(R.drawable.ic_launcher_foreground);
        } else if (MODE_DISABLE_PROTECTION.equals(mode)) {
            appTitleView.setText("Korumayı Duraklat");
            subtitleView.setText("Kapatmak için kimliğinizi doğrulayın");
            appIconView.setImageResource(R.drawable.ic_launcher_foreground);
        } else {
            appTitleView.setText(targetName);
            subtitleView.setText("Parmak izi veya şifre ile kilidi açın");
            try {
                Drawable d = getPackageManager().getApplicationIcon(targetPkg);
                appIconView.setImageDrawable(d);
            } catch (PackageManager.NameNotFoundException e) {
                appIconView.setImageResource(R.drawable.ic_launcher_foreground);
            }
        }

        // Sahte hata başlığını hedef uygulamaya göre güncelle
        TextView crashTitle = fakeCrashContainer.findViewWithTag("crash_title");
        if (crashTitle != null) {
            crashTitle.setText(targetName + " sürekli olarak duruyor");
        }

        fakeCrashContainer.setVisibility(fakeCrashVisible ? View.VISIBLE : View.GONE);
        realLockContainer.setVisibility(fakeCrashVisible ? View.GONE : View.VISIBLE);

        boolean bioAvailable = isBiometricAvailable() && settings.optBoolean("biometricEnabled", true);
        fpButton.setVisibility(bioAvailable ? View.VISIBLE : View.GONE);

        patternView.setHidePath(settings.optBoolean("hidePatternPath", false));
        patternView.setVibrateEnabled(settings.optBoolean("vibrateFeedback", true));

        boolean bothConfigured = LockStorage.hasPin(this) && LockStorage.hasPattern(this);
        switchModeBtn.setVisibility(bothConfigured ? View.VISIBLE : View.GONE);
        forgotBtn.setVisibility(LockStorage.hasRecoveryQuestion(this) ? View.VISIBLE : View.GONE);

        applyAuthModeVisibility();
        renderPinDots();
    }

    private void applyAuthModeVisibility() {
        pinDotsRow.setVisibility(usingPattern ? View.GONE : View.VISIBLE);
        pinPadContainer.setVisibility(usingPattern ? View.GONE : View.VISIBLE);
        patternView.setVisibility(usingPattern ? View.VISIBLE : View.GONE);
        switchModeBtn.setText(usingPattern ? "PIN ile Aç" : "Desen ile Aç");
    }

    private void handlePatternAttempt(String patternCsv) {
        if (LockStorage.getCooldownRemainingMs(this) > 0) {
            patternView.clearPattern();
            updateCooldownUi();
            return;
        }
        if (patternCsv.split("-").length < 4) {
            statusMsgView.setText("En az 4 noktayı birleştirin");
            patternView.showErrorAndClear();
            return;
        }
        if (LockStorage.verifyPattern(this, patternCsv)) {
            onAuthenticationSuccess("pattern");
        } else {
            patternView.showErrorAndClear();
            onAuthenticationFailure("pattern");
        }
    }

    private boolean isBiometricAvailable() {
        try {
            BiometricManager bm = BiometricManager.from(this);
            int res = bm.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_STRONG
                | BiometricManager.Authenticators.BIOMETRIC_WEAK
            );
            return res == BiometricManager.BIOMETRIC_SUCCESS;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void scheduleAutoBiometricIfNeeded() {
        if (fakeCrashVisible || authCompleted || biometricPromptOpen || autoBioTriggeredForSession) return;
        if (LockStorage.getCooldownRemainingMs(this) > 0) return;
        if (!settings.optBoolean("biometricEnabled", true)) return;
        if (!settings.optBoolean("autoBiometric", true)) return;
        if (!isBiometricAvailable()) return;

        autoBioTriggeredForSession = true;
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isFinishing() && !isDestroyed() && !fakeCrashVisible && !authCompleted && !biometricPromptOpen) {
                    triggerBiometricPrompt();
                }
            }
        }, 80L);
    }

    private void triggerBiometricPrompt() {
        if (biometricPromptOpen || authCompleted) return;
        if (LockStorage.getCooldownRemainingMs(this) > 0) {
            updateCooldownUi();
            return;
        }
        if (!isBiometricAvailable()) {
            Toast.makeText(this, "Cihazda kayıtlı parmak izi bulunamadı.", Toast.LENGTH_SHORT).show();
            return;
        }

        try {
            Executor executor = ContextCompat.getMainExecutor(this);
            BiometricPrompt prompt = new BiometricPrompt(this, executor, new BiometricPrompt.AuthenticationCallback() {
                @Override
                public void onAuthenticationSucceeded(@NonNull BiometricPrompt.AuthenticationResult result) {
                    super.onAuthenticationSucceeded(result);
                    biometricPromptOpen = false;
                    onAuthenticationSuccess("biometric");
                }

                @Override
                public void onAuthenticationError(int errorCode, @NonNull CharSequence errString) {
                    super.onAuthenticationError(errorCode, errString);
                    biometricPromptOpen = false;
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON
                        && errorCode != BiometricPrompt.ERROR_USER_CANCELED
                        && errorCode != BiometricPrompt.ERROR_CANCELED) {
                        statusMsgView.setText(errString != null ? errString.toString() : "Parmak izi okunamadı");
                    }
                }

                @Override
                public void onAuthenticationFailed() {
                    super.onAuthenticationFailed();
                    statusMsgView.setText("Parmak izi eşleşmedi, tekrar deneyin");
                    vibrateShort(70);
                }
            });

            BiometricPrompt.PromptInfo promptInfo = new BiometricPrompt.PromptInfo.Builder()
                .setTitle(MODE_UNLOCK_SELF.equals(mode) ? "Uygulama Kilidi Pro" : (targetName + " Kilitli"))
                .setSubtitle("Devam etmek için parmak izinizi okutun")
                .setNegativeButtonText(usingPattern ? "Desen ile Aç" : "PIN ile Aç")
                .setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG
                    | BiometricManager.Authenticators.BIOMETRIC_WEAK
                )
                .build();

            biometricPromptOpen = true;
            prompt.authenticate(promptInfo);
        } catch (Throwable t) {
            biometricPromptOpen = false;
            statusMsgView.setText("Parmak izi başlatılamadı, şifre kullanın");
        }
    }

    private void onAuthenticationSuccess(String method) {
        if (authCompleted) return;
        authCompleted = true;
        LockStorage.resetFailedAttempts(this);
        vibrateShort(25);

        if (MODE_UNLOCK_SELF.equals(mode)) {
            LockStorage.markSelfUnlocked();
            LockStorage.appendAuditLog(this, getPackageName(), "Uygulama Kilidi Pro", method, true, null);
        } else if (MODE_DISABLE_PROTECTION.equals(mode)) {
            try {
                JSONObject patch = new JSONObject();
                patch.put("protectionEnabled", false);
                LockStorage.updateSettings(this, patch);
            } catch (Throwable ignored) {}
            LockStorage.appendAuditLog(this, getPackageName(), "Koruma Duraklatıldı", method, true, null);
            LockWidgetProvider.refreshAllWidgets(this);
            AppLockMonitorService.refreshNotification(this);
            Toast.makeText(this, "Uygulama Kilidi geçici olarak duraklatıldı", Toast.LENGTH_SHORT).show();
        } else {
            LockStorage.markAppUnlocked(this, targetPkg);
            LockStorage.appendAuditLog(this, targetPkg, targetName, method, true, null);
        }

        finish();
        overridePendingTransition(0, 0);
    }

    private void onAuthenticationFailure(String method) {
        pinBuffer.setLength(0);
        renderPinDots();
        vibrateShort(90);

        int fails = LockStorage.incrementFailedAttempts(this);
        int threshold = settings.optInt("intruderThreshold", 3);
        boolean takeSelfie = settings.optBoolean("intruderSelfieEnabled", false) && fails >= threshold && (fails % threshold == 0);

        if (takeSelfie) {
            final String logPkg = MODE_UNLOCK_APP.equals(mode) ? targetPkg : getPackageName();
            final String logName = MODE_UNLOCK_APP.equals(mode) ? targetName : "Uygulama Kilidi Pro";
            IntruderCameraHelper.captureSilentSelfie(this, new IntruderCameraHelper.Callback() {
                @Override
                public void onCaptured(String fileName) {
                    LockStorage.appendAuditLog(LockScreenActivity.this, logPkg, logName, method, false, fileName);
                }
            });
        } else {
            LockStorage.appendAuditLog(
                this,
                MODE_UNLOCK_APP.equals(mode) ? targetPkg : getPackageName(),
                MODE_UNLOCK_APP.equals(mode) ? targetName : "Uygulama Kilidi Pro",
                method,
                false,
                null
            );
        }

        long rem = LockStorage.getCooldownRemainingMs(this);
        if (rem > 0) {
            updateCooldownUi();
        } else {
            statusMsgView.setText("Hatalı doğrulama (" + fails + ". deneme)");
        }
    }

    private void updateCooldownUi() {
        mainHandler.removeCallbacks(cooldownTicker);
        long rem = LockStorage.getCooldownRemainingMs(this);
        if (rem > 0) {
            long sec = (rem + 999L) / 1000L;
            statusMsgView.setText("Çok fazla hatalı deneme! " + sec + " sn bekleyin");
            patternView.setEnabled(false);
            mainHandler.postDelayed(cooldownTicker, 500L);
        } else {
            patternView.setEnabled(true);
            if (statusMsgView.getText() != null && statusMsgView.getText().toString().contains("bekleyin")) {
                statusMsgView.setText("");
            }
        }
    }

    private void openRecoveryDialog() {
        String question = LockStorage.getRecoveryQuestion(this);
        if (question == null || question.isEmpty()) return;

        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("Güvenlik yanıtınız");
        input.setTextColor(Color.parseColor("#F8FAFC"));
        input.setHintTextColor(Color.parseColor("#64748B"));
        input.setPadding(dp(18), dp(14), dp(18), dp(14));

        new AlertDialog.Builder(this, androidx.appcompat.R.style.Theme_AppCompat_Dialog_Alert)
            .setTitle("Kurtarma Sorusu")
            .setMessage(question)
            .setView(input)
            .setPositiveButton("Doğrula", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    String ans = input.getText() != null ? input.getText().toString() : "";
                    if (LockStorage.verifyRecoveryAnswer(LockScreenActivity.this, ans)) {
                        LockStorage.resetFailedAttempts(LockScreenActivity.this);
                        LockStorage.markSelfUnlocked();
                        onAuthenticationSuccess("recovery");
                        Intent i = new Intent(LockScreenActivity.this, MainActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(i);
                    } else {
                        statusMsgView.setText("Kurtarma yanıtı yanlış");
                        vibrateShort(90);
                    }
                }
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void goHomeAndFinish() {
        try {
            if (!MODE_UNLOCK_SELF.equals(mode)) {
                InstantCurtainOverlay.show(this, targetName);
                InstantCurtainOverlay.hideAfterDelay(260L);
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                home.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(home);
            }
        } catch (Throwable ignored) {
            InstantCurtainOverlay.hide();
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void vibrateShort(long ms) {
        try {
            if (settings != null && !settings.optBoolean("vibrateFeedback", true)) return;
            Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vib.vibrate(ms);
            }
        } catch (Throwable ignored) {}
    }
}
