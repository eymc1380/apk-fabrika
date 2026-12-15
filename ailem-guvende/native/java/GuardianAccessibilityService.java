package com.erhan.ailemguvende;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Gerçek zamanlı Erişilebilirlik Servisi:
 * 1) Tam ekran kilidi veya uyku saati aktifken muaf (beyaz liste) dışı uygulamalara geçişi anında engeller.
 * 2) Şifreli uygulamalara girildiğinde uygulama şifre ekranını açar.
 * 3) Cihaz Yöneticisi, Erişilebilirlik veya Ailem Güvende kaldırma / zorla durdurma ekranları açıldığında
 *    geri atıp Yönetici Koruma Perdesi (MODE_TAMPER_GATE) çıkarır.
 * 4) Kendi imzalı OTA güncellemesi sırasında sistem yükleyici onayını ekranda 3-2-1 sayacı göstererek otomatik onaylar.
 * 5) Donanım Ses+ tuşunu sınırın üzerindeyken sistem sesini yükseltmeden yakalayıp sabitler.
 */
public class GuardianAccessibilityService extends AccessibilityService {
    private static volatile GuardianAccessibilityService activeInstance = null;
    private static volatile boolean serviceConnected = false;
    private static volatile String currentForegroundPkg = "";
    private static volatile long lastForegroundUpdateMs = 0L;

    public static GuardianAccessibilityService getActiveInstance() {
        return activeInstance;
    }

    public static int calcAllowedIndex(int maxIdx, int targetCapPct) {
        if (targetCapPct <= 0 || maxIdx <= 0) return 0;
        if (targetCapPct >= 100) return maxIdx;
        return Math.max(1, Math.min(maxIdx, Math.round((maxIdx * targetCapPct) / 100.0f)));
    }

    public static boolean isServiceConnected() {
        return serviceConnected;
    }

    public static String getCurrentForegroundPkg() {
        return currentForegroundPkg;
    }

    public static long getLastForegroundUpdateMs() {
        return lastForegroundUpdateMs;
    }

    private static volatile String lastOtaDiagnostic = "";

    public static String getLastOtaDiagnostic() {
        return lastOtaDiagnostic;
    }

    private static void setOtaDiagnostic(String msg) {
        lastOtaDiagnostic = msg == null ? "" : msg;
    }

    public static void showOtaBannerFromAnyThread(Context ctx, String title, String subtitle, int accentHex, long autoHideMs) {
        GuardianAccessibilityService acc = activeInstance;
        if (acc != null) {
            acc.mainHandler.post(() -> acc.showOtaBannerInternal(title, subtitle, accentHex, autoHideMs));
            return;
        }
        GuardianForegroundService fg = GuardianForegroundService.getActiveInstance();
        if (fg != null) {
            fg.showOtaOverlayBannerFallback(title, subtitle, accentHex, autoHideMs);
        }
    }

    public static void hideOtaBannerFromAnyThread() {
        GuardianAccessibilityService acc = activeInstance;
        if (acc != null) {
            acc.mainHandler.post(acc::hideOtaBannerInternal);
        }
        GuardianForegroundService fg = GuardianForegroundService.getActiveInstance();
        if (fg != null) {
            fg.hideOtaOverlayBannerFallback();
        }
    }

    public static void startOtaWatcherFromAnyThread() {
        GuardianAccessibilityService acc = activeInstance;
        if (acc != null) {
            acc.mainHandler.post(() -> {
                acc.otaConsecutiveAutoFailCount = 0;
                acc.otaLastAttemptScreenSig = "";
                acc.otaSameScreenAttemptCount = 0;
                acc.otaBlockedScreenSig = "";
                acc.startOtaWatchLoop();
            });
        }
    }

    private long lastEnforceMs = 0L;
    private String lastPkg = "";
    private Set<String> cachedLaunchers;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long otaConfirmScheduledAtMs = 0L;
    private String otaConfirmScheduledPkg = "";
    private long lastOtaClickDoneMs = 0L;
    private long lastOtaProbeMs = 0L;
    private int otaCountdownSecondsLeft = 0;
    private int otaConsecutiveAutoFailCount = 0;
    private String otaLastAttemptScreenSig = "";
    private int otaSameScreenAttemptCount = 0;
    private String otaBlockedScreenSig = "";

    private WindowManager windowManager;
    private LinearLayout otaBannerView;
    private TextView otaBannerTitle;
    private TextView otaBannerSub;
    private GradientDrawable otaBannerBg;
    private TextView otaBtnBadgeView;
    private Rect otaLastBtnRect;

    private final Runnable otaConfirmRunnable = this::executeOtaAutoConfirm;
    private final Runnable otaBannerHideRunnable = this::hideOtaBannerInternal;
    private final Runnable otaWatchRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                if (!ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                    return;
                }
                if (otaConfirmScheduledAtMs <= 0L) {
                    maybeScheduleOtaAutoConfirm(GuardianState.get(GuardianAccessibilityService.this), "ota_watch");
                }
                mainHandler.postDelayed(this, 450L);
            } catch (Exception ignored) { }
        }
    };
    private final Runnable otaCountdownTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (otaConfirmScheduledAtMs <= 0L || !ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                otaConfirmScheduledAtMs = 0L;
                hideOtaBtnBadgeInternal();
                hideOtaBannerInternal();
                return;
            }
            OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
            if (cand == null || (!cand.screenSig.isEmpty() && cand.screenSig.equals(otaBlockedScreenSig))) {
                mainHandler.removeCallbacks(otaConfirmRunnable);
                otaConfirmScheduledAtMs = 0L;
                otaConfirmScheduledPkg = "";
                hideOtaBtnBadgeInternal();
                hideOtaBannerInternal();
                if (cand == null) {
                    setOtaDiagnostic("Sayaç durdu: onay butonu kapandı/ilerledi");
                    startOtaWatchLoop();
                }
                return;
            }
            otaCountdownSecondsLeft--;
            if (otaCountdownSecondsLeft >= 1) {
                showOtaBannerInternal(
                        "⏳ Ailem Güvende Güncellemesi (" + otaCountdownSecondsLeft + " sn)",
                        "Otomatik onaylanacak • İptal için İptal'e basın",
                        0xFFF59E0B,
                        5000L
                );
                updateButtonBadgeForCandidate(cand, otaCountdownSecondsLeft);
                if (otaCountdownSecondsLeft > 1) {
                    mainHandler.postDelayed(this, 1000L);
                }
            }
        }
    };

    private void startOtaWatchLoop() {
        mainHandler.removeCallbacks(otaWatchRunnable);
        long now = System.currentTimeMillis();
        if (otaConfirmScheduledAtMs > 0L && (now - otaConfirmScheduledAtMs) > 5500L) {
            otaConfirmScheduledAtMs = 0L;
            otaConfirmScheduledPkg = "";
        }
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            android.util.Log.i("AilemGuvendeOTA", "startOtaWatchLoop armed");
            mainHandler.postDelayed(otaWatchRunnable, 200L);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
        serviceConnected = true;
        setOtaDiagnostic("Erişilebilirlik servisi aktif ve bağlı");
        android.util.Log.i("AilemGuvendeOTA", "onServiceConnected");
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        GuardianState.get(this).addTamperLog("ERISILEBILIRLIK", "Erişilebilirlik koruma servisi bağlandı");
        GuardianForegroundService.ensureRunning(this);
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            startOtaWatchLoop();
        }
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
        Intent ui = new Intent("com.erhan.ailemguvende.ACTION_UI_REFRESH");
        ui.setPackage(getPackageName());
        sendBroadcast(ui);
    }

    private static boolean isTransientSystemUiPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        return "com.android.systemui".equals(pkg)
                || "android".equals(pkg)
                || pkg.contains("systemui")
                || pkg.contains("volumeui");
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event == null) return super.onKeyEvent(event);
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP
                && code != KeyEvent.KEYCODE_VOLUME_DOWN
                && code != KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.onKeyEvent(event);
        }
        GuardianState st = GuardianState.get(this);
        if (!st.isConfigured() || !GuardianState.ROLE_TARGET.equals(st.getRole())) {
            return super.onKeyEvent(event);
        }

        String fgPkg = currentForegroundPkg;
        boolean screenOrSleep = (st.isScreenLocked() || st.isInSleepWindowNow())
                && !LockScreenActivity.isInWhitelistedGrace()
                && (fgPkg == null || fgPkg.isEmpty() || !st.isWhitelisted(fgPkg));
        boolean lockActive = LockScreenActivity.isCurrentlyVisible() || screenOrSleep;
        int capPct = st.getEffectiveMaxVolumePct(fgPkg, lockActive);
        if (capPct < 0 || capPct >= 100) {
            return super.onKeyEvent(event);
        }

        AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        if (am == null || am.isVolumeFixed()) {
            return super.onKeyEvent(event);
        }
        int maxIdx = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        if (maxIdx <= 0) return super.onKeyEvent(event);

        int allowedIdx = calcAllowedIndex(maxIdx, capPct);
        int curIdx = am.getStreamVolume(AudioManager.STREAM_MUSIC);

        if (capPct == 0) {
            if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
                if (curIdx > 0) {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0);
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && otaConfirmScheduledAtMs <= 0L) {
                    showOtaBannerInternal("🔇 Ses Kilitli (Sessiz)", "Yönetici tarafından sessize alındı", 0xFFEF4444, 1500L);
                }
                return true;
            }
            return super.onKeyEvent(event);
        }

        if (code == KeyEvent.KEYCODE_VOLUME_UP && curIdx >= allowedIdx) {
            if (curIdx > allowedIdx) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, allowedIdx, 0);
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && otaConfirmScheduledAtMs <= 0L) {
                showOtaBannerInternal("🔒 Maksimum Ses Sınırı: %" + capPct,
                        "Belirlenen sınırın üzerine çıkılamaz", 0xFF38BDF8, 1500L);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_VOLUME_MUTE && curIdx > allowedIdx) {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, allowedIdx, 0);
            return true;
        }
        return super.onKeyEvent(event);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (pkg.isEmpty() || getPackageName().equals(pkg)) return;

        if (isInputMethodPackage(pkg)) return;

        GuardianState st = GuardianState.get(this);

        // İmzalı OTA güncellemesi açıksa: yükleyici/izin penceresini yakalayıp 3 sn sayaç göster ve otomatik onayla
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            boolean directCandidate = isOtaConsentCandidatePackage(pkg);
            boolean genericAllowed = !isTransientSystemUiPackage(pkg) && !isLauncherPackage(pkg);
            if (directCandidate || genericAllowed || "android".equals(pkg) || "com.android.systemui".equals(pkg)) {
                long now = System.currentTimeMillis();
                if (directCandidate || now - lastOtaProbeMs > 300L) {
                    lastOtaProbeMs = now;
                    maybeScheduleOtaAutoConfirm(st, pkg);
                }
            }
        }

        if (!st.isConfigured()) return;

        if (!GuardianState.ROLE_TARGET.equals(st.getRole())) return;

        // Geçici sistem ses çubuğu / SystemUI pencereleri ön plandaki uygulamanın ses sınırını sıfırlamasın!
        if (!isTransientSystemUiPackage(pkg)) {
            if (!pkg.equals(lastPkg)) {
                if (isLauncherPackage(pkg) && !st.getActiveSessionUnlockedPkg().isEmpty()) {
                    st.clearSessionAppUnlock();
                }
                lastPkg = pkg;
                currentForegroundPkg = pkg;
                lastForegroundUpdateMs = System.currentTimeMillis();
                GuardianForegroundService fg = GuardianForegroundService.getActiveInstance();
                if (fg != null) fg.enforceAudioPolicyAsync();
            } else {
                lastForegroundUpdateMs = System.currentTimeMillis();
            }
        }

        // 1) Ayarlar / Cihaz Yöneticisi / Silme (Uninstall) Koruması
        if (!st.isMaintenanceWindowActive() && (st.isBlockSettingsTamper() || st.isBlockUninstall())) {
            if (isSettingsOrInstallerPackage(pkg)) {
                String cls = event.getClassName() == null ? "" : event.getClassName().toString();
                String windowText = collectVisibleText(getRootInActiveWindow(), 60);
                if (isTamperTargetScreen(pkg, cls, windowText)) {
                    if (throttleAction(350)) {
                        st.addTamperLog("SILME_ENGEL", "Yönetici ayarları veya kaldırma ekranı engellendi (" + pkg + ")");
                        performGlobalAction(GLOBAL_ACTION_BACK);
                        performGlobalAction(GLOBAL_ACTION_HOME);
                        launchLockActivity(LockScreenActivity.MODE_TAMPER_GATE, "");
                    }
                    return;
                }
            }
        }

        // 2) Tam Ekran Kilidi veya Uyku Saati Koruması
        if (st.isScreenLocked() || st.isInSleepWindowNow()) {
            if (st.isWhitelisted(pkg)
                    || "com.android.systemui".equals(pkg)
                    || (ApkUpdateManager.isOwnInstallerWindowAllowed()
                        && (isOtaConsentCandidatePackage(pkg) || pkg.contains("installer") || "android".equals(pkg)))) {
                return;
            }
            if (throttleAction(250)) {
                launchLockActivity(LockScreenActivity.MODE_SCREEN_LOCK, "");
            }
            return;
        }

        // 3) Uygulama Bazlı Şifre / Kilit Koruması
        if (!"com.android.systemui".equals(pkg) && !isLauncherPackage(pkg) && st.shouldPromptAppLock(pkg)) {
            if (throttleAction(300)) {
                launchLockActivity(LockScreenActivity.MODE_APP_LOCK, pkg);
            }
        }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        activeInstance = null;
        serviceConnected = false;
        setOtaDiagnostic("Erişilebilirlik servisi Android tarafından kesildi — Ayarlarda kapat-aç yapın");
        mainHandler.removeCallbacks(otaWatchRunnable);
        mainHandler.removeCallbacks(otaConfirmRunnable);
        mainHandler.removeCallbacks(otaCountdownTickRunnable);
        hideOtaBannerInternal();
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        activeInstance = null;
        serviceConnected = false;
        setOtaDiagnostic("Erişilebilirlik servisi kapatıldı/sonlandırıldı");
        mainHandler.removeCallbacks(otaWatchRunnable);
        mainHandler.removeCallbacks(otaConfirmRunnable);
        mainHandler.removeCallbacks(otaCountdownTickRunnable);
        hideOtaBannerInternal();
        super.onDestroy();
    }

    private boolean throttleAction(long minMs) {
        long now = System.currentTimeMillis();
        if (now - lastEnforceMs < minMs) return false;
        lastEnforceMs = now;
        return true;
    }

    private void launchLockActivity(String mode, String pkg) {
        try {
            Intent i = new Intent(this, LockScreenActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            i.putExtra(LockScreenActivity.EXTRA_MODE, mode);
            if (pkg != null && !pkg.isEmpty()) {
                i.putExtra(LockScreenActivity.EXTRA_PACKAGE, pkg);
            }
            startActivity(i);
        } catch (Exception ignored) { }
    }

    private boolean isTamperTargetScreen(String pkg, String cls, String text) {
        String c = cls == null ? "" : cls.toLowerCase(Locale.ROOT);
        String t = normalizeTr(text);
        boolean mentionsUs = t.contains("ailem güvende")
                || t.contains("ailem guvende")
                || t.contains("com.erhan.ailemguvende");

        // Paket Yükleyici / Kaldırma Onayı
        if (isApkInstallerPackage(pkg) || pkg.contains("uninstall")) {
            if (ApkUpdateManager.isOwnInstallerWindowAllowed()
                    && !t.contains("kaldır")
                    && !t.contains("kaldir")
                    && !t.contains("uninstall")
                    && !t.contains("uygulamayı sil")) {
                return false;
            }
            if (mentionsUs || t.contains("kaldır") || t.contains("kaldir") || t.contains("uninstall")) {
                return true;
            }
        }

        // Kendi OTA akışımızda "Bilinmeyen kaynaklara izin ver" ayar ekranına dokunma
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()
                && isSettingsPackage(pkg)
                && isUnknownSourcesText(t)
                && !t.contains("kaldır")
                && !t.contains("kaldir")
                && !t.contains("uninstall")
                && !t.contains("zorla durdur")
                && !t.contains("force stop")
                && !t.contains("erişilebilirlik")
                && !t.contains("accessibility")) {
            return false;
        }

        // Cihaz Yöneticisi ekranları (henüz aktif değilse etkinleştirmeye izin ver; aktifse kapatmayı engelle)
        if ((c.contains("deviceadmin")
                || t.contains("cihaz yönetici")
                || t.contains("cihaz yönetim")
                || t.contains("device admin"))
                && GuardianAdminReceiver.isAdminActive(this)) {
            return true;
        }

        // Bizim uygulamanın Uygulama Bilgileri veya Erişilebilirlik sayfası
        if (mentionsUs) {
            if (t.contains("kaldır") || t.contains("kaldir") || t.contains("uninstall")
                    || t.contains("zorla durdur") || t.contains("force stop")
                    || t.contains("devre dışı") || t.contains("disable")
                    || t.contains("erişilebilirlik") || t.contains("accessibility")
                    || t.contains("depolama") || t.contains("verileri temizle")
                    || t.contains("clear storage") || t.contains("clear data")) {
                return true;
            }
        }
        return false;
    }

    // =========================================================================
    // 3 Saniye Gecikmeli Otomatik APK Güncelleme Onayı + Canlı Ekran Sayacı
    // =========================================================================

    private static String normalizeTr(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString()
                .replace('I', 'i')
                .replace('İ', 'i')
                .toLowerCase(Locale.ROOT)
                .replace("\u0307", "")
                .trim();
    }

    private static boolean isSettingsPackage(String pkg) {
        if (pkg == null) return false;
        return "com.android.settings".equals(pkg)
                || "com.android.tv.settings".equals(pkg)
                || pkg.endsWith(".tv.settings");
    }

    private static boolean isApkInstallerPackage(String pkg) {
        if (pkg == null || "com.android.vending".equals(pkg)) return false;
        if (pkg.contains("uninstall")) return false;
        return "com.miui.packageinstaller".equals(pkg)
                || "com.google.android.packageinstaller".equals(pkg)
                || "com.android.packageinstaller".equals(pkg)
                || "com.samsung.android.packageinstaller".equals(pkg)
                || "com.huawei.appmarket".equals(pkg)
                || "com.sec.android.app.samsungapps".equals(pkg)
                || pkg.contains("packageinstaller")
                || pkg.contains("apkinstaller")
                || pkg.contains("appinstall")
                || pkg.contains("oplus.appdetail")
                || pkg.contains("coloros.appdetail")
                || pkg.endsWith(".installer")
                || pkg.contains("installer");
    }

    private static boolean isOtaConsentCandidatePackage(String pkg) {
        return isApkInstallerPackage(pkg) || isSettingsPackage(pkg);
    }

    private static boolean isUnknownSourcesText(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        boolean mentionsUs = normText.contains("ailem güvende")
                || normText.contains("ailem guvende")
                || normText.contains("com.erhan.ailemguvende");
        boolean unknownCue = normText.contains("bilinmeyen")
                || normText.contains("bu kaynaktan")
                || normText.contains("kaynaklar")
                || normText.contains("unknown")
                || normText.contains("this source");
        return mentionsUs && unknownCue;
    }

    private static boolean containsUninstallOrTamperKeyword(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        return normText.contains("kaldır")
                || normText.contains("kaldir")
                || normText.contains("uninstall")
                || normText.contains("uygulamayı sil")
                || normText.contains("uygulamayi sil")
                || normText.contains("verileri temizle")
                || normText.contains("clear data")
                || normText.contains("zorla durdur")
                || normText.contains("force stop");
    }

    private static boolean containsInstallErrorKeyword(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        return normText.contains("yüklenemedi")
                || normText.contains("yuklenemedi")
                || normText.contains("kurulamadı")
                || normText.contains("kurulamadi")
                || normText.contains("not installed")
                || normText.contains("parsing")
                || normText.contains("paket ayrıştırılam");
    }

    private static class OtaNodeCandidate {
        final AccessibilityNodeInfo node;
        final boolean isUnknownSourcesSwitch;
        final int score;
        final String pkg;
        final String label;
        final Rect gestureBounds;
        final int dpadAction;
        final int reverseDpadAction;
        final String screenSig;
        final String xraySummary;

        OtaNodeCandidate(AccessibilityNodeInfo node, boolean isUnknownSourcesSwitch, int score, String pkg, String label) {
            this(node, isUnknownSourcesSwitch, score, pkg, label, null, 0, 0, "", "");
        }

        OtaNodeCandidate(AccessibilityNodeInfo node, boolean isUnknownSourcesSwitch, int score, String pkg, String label,
                         Rect gestureBounds, int dpadAction, int reverseDpadAction) {
            this(node, isUnknownSourcesSwitch, score, pkg, label, gestureBounds, dpadAction, reverseDpadAction, "", "");
        }

        OtaNodeCandidate(AccessibilityNodeInfo node, boolean isUnknownSourcesSwitch, int score, String pkg, String label,
                         Rect gestureBounds, int dpadAction, int reverseDpadAction,
                         String screenSig, String xraySummary) {
            this.node = node;
            this.isUnknownSourcesSwitch = isUnknownSourcesSwitch;
            this.score = score;
            this.pkg = pkg == null ? "" : pkg;
            this.label = label == null ? "" : label;
            this.gestureBounds = gestureBounds;
            this.dpadAction = dpadAction;
            this.reverseDpadAction = reverseDpadAction;
            this.screenSig = screenSig == null ? "" : screenSig;
            this.xraySummary = xraySummary == null ? "" : xraySummary;
        }
    }

    private List<AccessibilityNodeInfo> getCandidateOtaRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        String selfPkg = getPackageName();
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                List<AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    for (AccessibilityWindowInfo w : windows) {
                        if (w == null) continue;
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r == null) continue;
                        CharSequence p = r.getPackageName();
                        String rp = p == null ? "" : p.toString();
                        if (rp.isEmpty() || selfPkg.equals(rp) || "com.android.vending".equals(rp)) continue;
                        if (isInputMethodPackage(rp) || isLauncherPackage(rp)) continue;
                        if (!roots.contains(r)) {
                            roots.add(r);
                        }
                    }
                }
            } catch (Exception ignored) { }
        }
        AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active != null && !roots.contains(active)) {
            CharSequence p = active.getPackageName();
            String rp = p == null ? "" : p.toString();
            if (!rp.isEmpty() && !selfPkg.equals(rp) && !"com.android.vending".equals(rp)) {
                roots.add(active);
            }
        }
        return roots;
    }

    private void maybeScheduleOtaAutoConfirm(GuardianState st, String pkg) {
        long now = System.currentTimeMillis();
        if (now - lastOtaClickDoneMs < 1500L) return;
        if (otaConfirmScheduledAtMs > 0L && (now - otaConfirmScheduledAtMs) < 4200L) {
            return;
        }

        StringBuilder diag = new StringBuilder();
        OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots(), diag);
        if (cand == null) {
            if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                String msg = "Pencere tarandı [" + diag + "] -> eşleşen buton yok (" + pkg + ")";
                setOtaDiagnostic(msg);
                android.util.Log.i("AilemGuvendeOTA", msg);
            }
            return;
        }

        if (!cand.screenSig.isEmpty() && cand.screenSig.equals(otaBlockedScreenSig)) {
            return;
        }
        if (otaConsecutiveAutoFailCount >= 2) {
            return;
        }
        if (!cand.screenSig.isEmpty() && !cand.screenSig.equals(otaLastAttemptScreenSig)) {
            // Farklı bir adım/pencere açıldı — önceki adımın tekrar sayacını sıfırla
            otaConsecutiveAutoFailCount = 0;
            otaSameScreenAttemptCount = 0;
        } else if (!cand.screenSig.isEmpty() && cand.screenSig.equals(otaLastAttemptScreenSig) && otaSameScreenAttemptCount >= 2) {
            otaBlockedScreenSig = cand.screenSig;
            handleOtaFrozenScreenBlocked("Aynı kurulum ekranı 2 denemede kapanmadı [" + cand.pkg + "]");
            return;
        }

        String foundMsg = "Aday buton bulundu [" + cand.pkg + ": \"" + cand.label + "\" skor=" + cand.score
                + (cand.gestureBounds != null ? " rect=" + cand.gestureBounds.toShortString() : "")
                + (cand.xraySummary.isEmpty() ? "" : " {" + cand.xraySummary + "}")
                + (otaSameScreenAttemptCount > 0 ? " tekrar=" + (otaSameScreenAttemptCount + 1) : "")
                + "] — 3 sn sayaç";
        setOtaDiagnostic(foundMsg);
        android.util.Log.i("AilemGuvendeOTA", foundMsg);
        otaConfirmScheduledAtMs = now;
        otaConfirmScheduledPkg = pkg;
        otaCountdownSecondsLeft = 3;
        mainHandler.removeCallbacks(otaWatchRunnable);
        mainHandler.removeCallbacks(otaConfirmRunnable);
        mainHandler.removeCallbacks(otaCountdownTickRunnable);
        mainHandler.postDelayed(otaConfirmRunnable, 3000L);
        mainHandler.postDelayed(otaCountdownTickRunnable, 1000L);

        st.setLastUpdateStatus(cand.isUnknownSourcesSwitch
                ? "Bilinmeyen kaynak izni tespit edildi — 3 sn sonra otomatik açılacak"
                : "Kurulum onayı tespit edildi — 3 sn sonra otomatik onaylanacak");
        mainHandler.post(() -> {
            showOtaBannerInternal(
                    "⏳ Ailem Güvende Güncellemesi (3 sn)",
                    cand.isUnknownSourcesSwitch
                            ? "Yükleme izni 3 sn sonra otomatik verilecek…"
                            : "Otomatik onaylanacak • İptal için İptal'e basın",
                    0xFFF59E0B,
                    5000L
            );
            updateButtonBadgeForCandidate(cand, 3);
        });
    }

    private void executeOtaAutoConfirm() {
        mainHandler.removeCallbacks(otaCountdownTickRunnable);
        otaConfirmScheduledAtMs = 0L;
        otaConfirmScheduledPkg = "";
        hideOtaBtnBadgeInternal();
        hideOtaBannerInternal();
        try {
            if (!ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                return;
            }
            StringBuilder diag = new StringBuilder();
            OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots(), diag);
            if (cand == null) {
                String msg = "3 sn doldu ama buton bulunamadı [" + diag + "]";
                setOtaDiagnostic(msg);
                android.util.Log.w("AilemGuvendeOTA", msg);
                startOtaWatchLoop();
                return;
            }
            if (!cand.screenSig.isEmpty() && cand.screenSig.equals(otaBlockedScreenSig)) {
                return;
            }
            boolean isRetrySameScreen = !cand.screenSig.isEmpty()
                    && cand.screenSig.equals(otaLastAttemptScreenSig);
            if (isRetrySameScreen) {
                otaSameScreenAttemptCount++;
            } else {
                otaLastAttemptScreenSig = cand.screenSig;
                otaSameScreenAttemptCount = 1;
            }
            if (otaSameScreenAttemptCount > 2) {
                otaBlockedScreenSig = cand.screenSig;
                handleOtaFrozenScreenBlocked("Aynı kurulum ekranı 2 denemede kapanmadı [" + cand.pkg + "]");
                return;
            }
            if (!ApkUpdateManager.consumeAutoConfirmAttempt()) {
                setOtaDiagnostic("Oto-onay deneme hakkı doldu");
                android.util.Log.w("AilemGuvendeOTA", "consumeAutoConfirmAttempt=false");
                return;
            }

            lastOtaClickDoneMs = System.currentTimeMillis();
            if (cand.gestureBounds != null) {
                executeInferredOtaConfirm(cand, isRetrySameScreen);
                return;
            }
            executeVisibleNodeConfirm(cand, isRetrySameScreen);
        } catch (Exception ignored) { }
    }

    private OtaNodeCandidate findBestOtaCandidate(List<AccessibilityNodeInfo> roots) {
        return findBestOtaCandidate(roots, null);
    }

    private OtaNodeCandidate findBestOtaCandidate(List<AccessibilityNodeInfo> roots, StringBuilder diagOut) {
        OtaNodeCandidate best = null;
        String bestScreenSig = "";
        String bestXrayMeta = "";
        String selfPkg = getPackageName();
        Set<String> seenPkgs = new java.util.LinkedHashSet<>();
        StringBuilder xrayBuf = diagOut != null ? new StringBuilder() : null;
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            try { root.refresh(); } catch (Exception ignored) { }
            CharSequence pCs = root.getPackageName();
            String rPkg = pCs == null ? "" : pCs.toString();
            if (diagOut != null && !rPkg.isEmpty() && seenPkgs.add(rPkg)) {
                if (diagOut.length() > 0) diagOut.append(", ");
                diagOut.append(rPkg);
            }
            if (selfPkg.equals(rPkg) || "com.android.vending".equals(rPkg)) continue;

            String visible = normalizeTr(collectVisibleText(root, 200, true));
            if (visible.isEmpty()) {
                visible = normalizeTr(collectVisibleText(root, 200, false));
            }
            if (containsUninstallOrTamperKeyword(visible)) {
                if (diagOut != null) diagOut.append("(kaldir-engel)");
                continue;
            }
            boolean hasInstallErrorVisible = containsInstallErrorKeyword(visible);

            boolean isSettings = isSettingsPackage(rPkg);
            boolean knownInstaller = isApkInstallerPackage(rPkg);
            boolean mentionsUs = visible.contains("ailem güvende")
                    || visible.contains("ailem guvende")
                    || visible.contains("com.erhan.ailemguvende");
            if (isSettings) {
                if (!isUnknownSourcesText(visible)) continue;
            } else if (!knownInstaller && !mentionsUs) {
                continue;
            }

            List<AccessibilityNodeInfo> uncheckedSwitches = new ArrayList<>();
            AccessibilityNodeInfo cancelBtnNode = null;
            boolean hasProgressBar = false;
            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            int visited = 0;
            int xraySamples = 0;
            StringBuilder rootNodesInfo = new StringBuilder();
            OtaNodeCandidate rootBest = null;
            while (!q.isEmpty() && visited < 500) {
                AccessibilityNodeInfo node = q.poll();
                if (node == null) continue;
                visited++;
                String ncls = node.getClassName() == null ? "" : node.getClassName().toString();
                if (node.isVisibleToUser() && ncls.endsWith("ProgressBar")) {
                    hasProgressBar = true;
                }
                if (xraySamples < 10) {
                    CharSequence nt = node.getText();
                    CharSequence nd = node.getContentDescription();
                    String nvid = node.getViewIdResourceName();
                    boolean interesting = (nt != null && nt.length() > 0)
                            || (nd != null && nd.length() > 0)
                            || node.isClickable()
                            || ncls.endsWith("Button")
                            || ncls.endsWith("ProgressBar");
                    if (interesting) {
                        xraySamples++;
                        int dot = ncls.lastIndexOf('.');
                        String cShort = dot >= 0 ? ncls.substring(dot + 1) : ncls;
                        int slash = nvid == null ? -1 : nvid.lastIndexOf('/');
                        String idShort = slash >= 0 ? nvid.substring(slash + 1) : (nvid == null ? "" : nvid);
                        if (rootNodesInfo.length() > 0) rootNodesInfo.append(" | ");
                        rootNodesInfo.append(cShort);
                        if (!idShort.isEmpty()) rootNodesInfo.append('#').append(idShort);
                        rootNodesInfo.append(":\"").append(nt != null ? nt : (nd != null ? nd : "")).append('"');
                        rootNodesInfo.append("[e=").append(node.isEnabled() ? 1 : 0)
                                .append(",c=").append(node.isClickable() ? 1 : 0)
                                .append(",v=").append(node.isVisibleToUser() ? 1 : 0).append(']');
                    }
                }
                if (node.isEnabled()) {
                    if (isSettings) {
                        if (node.isCheckable() && !node.isChecked()) {
                            uncheckedSwitches.add(node);
                            if (rowMentionsOurApp(node, 5)) {
                                int sc = node.isVisibleToUser() ? 96 : 95;
                                OtaNodeCandidate c = new OtaNodeCandidate(node, true, sc, rPkg, "Bilinmeyen kaynak anahtarı");
                                if (rootBest == null || c.score > rootBest.score) rootBest = c;
                            }
                        }
                    } else {
                        String lbl = extractInstallerNodeLabel(node);
                        String nvid = node.getViewIdResourceName();
                        if (cancelBtnNode == null && node.isClickable()
                                && ((nvid != null && nvid.endsWith(":id/button2"))
                                || "iptal".equals(lbl) || "cancel".equals(lbl))) {
                            cancelBtnNode = node;
                        }
                        if (isActionableButtonNode(node)) {
                            int baseScore = scoreInstallerButton(node, lbl);
                            if (baseScore > 0 && (!hasInstallErrorVisible || baseScore >= 90)) {
                                int sc = baseScore + (node.isVisibleToUser() ? 1 : 0);
                                if (rootBest == null || sc > rootBest.score) {
                                    rootBest = new OtaNodeCandidate(node, false, sc, rPkg, lbl);
                                }
                            }
                        }
                    }
                }
                int ch = node.getChildCount();
                for (int i = 0; i < ch; i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) q.add(child);
                }
            }

            boolean isInstallProgress = hasProgressBar || isInstallingProgressText(visible);
            StringBuilder geoMeta = new StringBuilder();
            if (!isSettings && rootBest == null && cancelBtnNode != null && knownInstaller
                    && !hasInstallErrorVisible && !isInstallProgress) {
                boolean hasInstallPromptCue = mentionsUs
                        || visible.contains("güncelle") || visible.contains("guncelle")
                        || visible.contains("yükle") || visible.contains("yukle")
                        || visible.contains("update") || visible.contains("install");
                if (hasInstallPromptCue) {
                    InferredButtonInfo inferred = inferPositiveButtonFromCancel(cancelBtnNode, geoMeta);
                    if (inferred != null) {
                        rootBest = new OtaNodeCandidate(null, false, 90, rPkg, "güncelle (konum)",
                                inferred.rect, inferred.dpadAction, inferred.reverseDpadAction);
                    }
                }
            }
            if (isSettings && rootBest == null && uncheckedSwitches.size() == 1) {
                rootBest = new OtaNodeCandidate(uncheckedSwitches.get(0), true, 85, rPkg, "Tek anahtar");
            }
            if (rootBest != null && (best == null || rootBest.score > best.score)) {
                Rect nr = new Rect();
                if (rootBest.gestureBounds != null) {
                    nr.set(rootBest.gestureBounds);
                } else if (rootBest.node != null) {
                    try { rootBest.node.getBoundsInScreen(nr); } catch (Exception ignored) { }
                }
                bestScreenSig = rPkg + "|" + rootBest.label + "|" + nr.toShortString() + "|" + visible.hashCode();
                bestXrayMeta = geoMeta.length() > 0 ? geoMeta.toString() : ("nodes=[" + rootNodesInfo + "]");
                best = new OtaNodeCandidate(
                        rootBest.node, rootBest.isUnknownSourcesSwitch, rootBest.score,
                        rootBest.pkg, rootBest.label, rootBest.gestureBounds,
                        rootBest.dpadAction, rootBest.reverseDpadAction,
                        bestScreenSig, bestXrayMeta
                );
            } else if (xrayBuf != null && best == null) {
                String shortVis = visible.length() > 90 ? visible.substring(0, 90) : visible;
                xrayBuf.append(' ').append(rPkg)
                        .append("(n=").append(visited)
                        .append(",rch=").append(root.getChildCount())
                        .append(",err=").append(hasInstallErrorVisible ? 1 : 0)
                        .append(",prog=").append(isInstallProgress ? 1 : 0)
                        .append(",vis=\"").append(shortVis).append('"')
                        .append(",nodes=[").append(rootNodesInfo).append("])");
            }
        }
        if (best == null && diagOut != null && xrayBuf != null && xrayBuf.length() > 0) {
            diagOut.append(xrayBuf);
        }
        return best;
    }

    private static boolean isInstallingProgressText(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        return normText.contains("yükleniyor")
                || normText.contains("yukleniyor")
                || normText.contains("güncelleniyor")
                || normText.contains("guncelleniyor")
                || normText.contains("installing")
                || normText.contains("updating")
                || normText.contains("taranıyor")
                || normText.contains("taraniyor")
                || normText.contains("scanning")
                || normText.contains("hazırlanıyor")
                || normText.contains("hazirlaniyor");
    }

    private static boolean isActionableButtonNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        if (node.isClickable()) return true;
        CharSequence cls = node.getClassName();
        if (cls != null && cls.toString().endsWith("Button")) return true;
        AccessibilityNodeInfo cur = node.getParent();
        for (int up = 0; up < 3 && cur != null; up++) {
            if (cur.isClickable() && cur.isEnabled()) return true;
            cur = cur.getParent();
        }
        return false;
    }

    private boolean isRtlLayout(AccessibilityNodeInfo node) {
        try {
            if (Build.VERSION.SDK_INT >= 17) {
                return getResources().getConfiguration().getLayoutDirection() == android.view.View.LAYOUT_DIRECTION_RTL;
            }
        } catch (Exception ignored) { }
        return false;
    }

    private static class InferredButtonInfo {
        final Rect rect;
        final int dpadAction;
        final int reverseDpadAction;

        InferredButtonInfo(Rect rect, int dpadAction, int reverseDpadAction) {
            this.rect = rect;
            this.dpadAction = dpadAction;
            this.reverseDpadAction = reverseDpadAction;
        }
    }

    private InferredButtonInfo inferPositiveButtonFromCancel(AccessibilityNodeInfo cancelBtn, StringBuilder geoLog) {
        if (cancelBtn == null || Build.VERSION.SDK_INT < 24) return null;
        try {
            Rect r2 = new Rect();
            cancelBtn.getBoundsInScreen(r2);
            if (r2.isEmpty() || r2.width() < 20 || r2.height() < 20) return null;

            int sw = getResources().getDisplayMetrics().widthPixels;
            Rect barR = null;
            AccessibilityNodeInfo cur = cancelBtn.getParent();
            for (int up = 0; up < 3 && cur != null; up++) {
                Rect pr = new Rect();
                cur.getBoundsInScreen(pr);
                if (!pr.isEmpty()
                        && pr.width() >= r2.width()
                        && (pr.width() > r2.width() || pr.height() > r2.height())
                        && pr.height() <= Math.round(r2.height() * 4.8f)) {
                    barR = pr;
                }
                cur = cur.getParent();
            }
            if (barR == null) {
                barR = new Rect(0, r2.top, sw, r2.bottom);
            }

            int w2 = r2.width();
            int h2 = r2.height();
            int leftSpace = r2.left - barR.left;
            int rightSpace = barR.right - r2.right;

            int dirUp = Build.VERSION.SDK_INT >= 33 ? GLOBAL_ACTION_DPAD_UP : 0;
            int dirDown = Build.VERSION.SDK_INT >= 33 ? GLOBAL_ACTION_DPAD_DOWN : 0;
            int dirLeft = Build.VERSION.SDK_INT >= 33 ? GLOBAL_ACTION_DPAD_LEFT : 0;
            int dirRight = Build.VERSION.SDK_INT >= 33 ? GLOBAL_ACTION_DPAD_RIGHT : 0;

            // Dikey dizilim (üstte pozitif buton, altta iptal — tam genişlik Material3 butonları dahil)
            if (w2 >= Math.round(barR.width() * 0.55f) && (r2.top - barR.top) >= Math.round(h2 * 0.85f)) {
                int gapV = Math.max(8, Math.round(h2 * 0.15f));
                int bottom = Math.max(barR.top + 24, r2.top - gapV);
                int top = Math.max(barR.top + 4, bottom - h2);
                Rect out = new Rect(r2.left, top, r2.right, bottom);
                if (geoLog != null) {
                    geoLog.append("dikey r2=").append(r2.toShortString()).append(" bar=").append(barR.toShortString())
                            .append(" -> ").append(out.toShortString());
                }
                return new InferredButtonInfo(out, dirUp, dirDown);
            }

            boolean canFitLeft = leftSpace >= Math.round(w2 * 0.80f);
            boolean canFitRight = rightSpace >= Math.round(w2 * 0.80f);
            if (!canFitLeft && !canFitRight) return null;

            boolean isTv = isTvOrNonTouchDevice();
            boolean isRtl = isRtlLayout(cancelBtn);

            // LTR Telefonlarda AlertDialog/PackageInstaller standartı: İptal solda (button2), Güncelle sağda (button1).
            // Yalnızca TV/RTL veya sağda yer yoksa sol seçilir.
            boolean chooseLeft;
            if (!canFitRight) {
                chooseLeft = true;
            } else if (!canFitLeft) {
                chooseLeft = false;
            } else if (isTv || isRtl) {
                chooseLeft = (leftSpace >= rightSpace || r2.centerX() >= barR.centerX() - w2 / 4);
            } else {
                chooseLeft = false;
            }

            int gap = Math.max(8, Math.round(w2 * 0.12f));
            Rect out;
            int dpad;
            int revDpad;
            if (chooseLeft) {
                int estW = Math.max(80, Math.min(leftSpace - gap, Math.round(w2 * 1.12f)));
                int right = Math.max(8, r2.left - gap);
                int left = Math.max(0, Math.max(barR.left + 8, right - estW));
                out = new Rect(left, r2.top, right, r2.bottom);
                dpad = dirLeft;
                revDpad = dirRight;
            } else {
                int estW = Math.max(80, Math.min(rightSpace - gap, Math.round(w2 * 1.25f)));
                int left = Math.min(Math.max(0, sw - 16), r2.right + gap);
                int right = Math.min(sw - 4, Math.min(barR.right - 8, left + estW));
                if (right <= left + 20) right = Math.min(sw - 4, left + Math.max(60, w2));
                out = new Rect(left, r2.top, right, r2.bottom);
                dpad = dirRight;
                revDpad = dirLeft;
            }
            if (geoLog != null) {
                geoLog.append("tv=").append(isTv ? 1 : 0)
                        .append(" rtl=").append(isRtl ? 1 : 0)
                        .append(" sol=").append(chooseLeft ? 1 : 0)
                        .append(" r2=").append(r2.toShortString())
                        .append(" bar=").append(barR.toShortString())
                        .append(" -> ").append(out.toShortString());
            }
            return new InferredButtonInfo(out, dpad, revDpad);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String extractInstallerNodeLabel(AccessibilityNodeInfo node) {
        if (node == null) return "";
        String lbl = normalizeTr(node.getText());
        if (!lbl.isEmpty()) return lbl;
        lbl = normalizeTr(node.getContentDescription());
        if (!lbl.isEmpty()) return lbl;
        if (node.isClickable() || node.isFocusable()) {
            int ch = node.getChildCount();
            if (ch > 0 && ch <= 5) {
                StringBuilder sb = new StringBuilder();
                collectShortChildLabels(node, sb, 0, 2);
                String joined = normalizeTr(sb.toString());
                if (joined.length() <= 36) return joined;
            }
        }
        return "";
    }

    private static void collectShortChildLabels(AccessibilityNodeInfo node, StringBuilder sb, int depth, int maxDepth) {
        if (node == null || depth > maxDepth) return;
        int ch = node.getChildCount();
        for (int i = 0; i < ch; i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            CharSequence t = c.getText();
            if (t == null || t.length() == 0) t = c.getContentDescription();
            if (t != null && t.length() > 0 && t.length() <= 36) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(t);
            }
            if (depth < maxDepth && c.getChildCount() > 0 && c.getChildCount() <= 4) {
                collectShortChildLabels(c, sb, depth + 1, maxDepth);
            }
        }
    }

    private boolean rowMentionsOurApp(AccessibilityNodeInfo node, int maxUp) {
        AccessibilityNodeInfo cur = node;
        for (int i = 0; i < maxUp && cur != null; i++) {
            String t = normalizeTr(collectVisibleText(cur, 20));
            if (t.contains("ailem güvende") || t.contains("ailem guvende") || t.contains("com.erhan.ailemguvende")) {
                return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    private static int scoreInstallerButton(AccessibilityNodeInfo node, String lbl) {
        if (lbl == null) lbl = "";
        if (isInstallingProgressText(lbl)) {
            return 0;
        }
        if (!lbl.isEmpty()) {
            if (lbl.contains("iptal") || lbl.contains("cancel")
                    || lbl.contains("kaldır") || lbl.contains("kaldir")
                    || lbl.contains("uninstall") || lbl.contains("hayır")
                    || lbl.contains("hayir") || lbl.contains("reddet")
                    || lbl.contains("deny") || lbl.contains("kapat")
                    || lbl.contains("close") || lbl.contains("geri")
                    || lbl.contains("back") || lbl.contains("bitti")
                    || lbl.contains("done") || "aç".equals(lbl) || "open".equals(lbl)
                    || lbl.contains("hatası") || lbl.contains("failed")) {
                return 0;
            }
        }
        if (lbl.length() <= 36) {
            if ("güncelle".equals(lbl) || "guncelle".equals(lbl)
                    || "şimdi güncelle".equals(lbl) || "simdi guncelle".equals(lbl)
                    || "uygulamayı güncelle".equals(lbl) || "update".equals(lbl)
                    || "update now".equals(lbl) || "install update".equals(lbl)
                    || "yükle".equals(lbl) || "yukle".equals(lbl)
                    || "şimdi yükle".equals(lbl) || "simdi yukle".equals(lbl)
                    || "install".equals(lbl) || "install now".equals(lbl)
                    || "kur".equals(lbl) || "şimdi kur".equals(lbl) || "simdi kur".equals(lbl)
                    || "yine de yükle".equals(lbl) || "yine de yukle".equals(lbl)
                    || "yinede yükle".equals(lbl) || "install anyway".equals(lbl)
                    || "yine de güncelle".equals(lbl) || "yine de guncelle".equals(lbl)) {
                return 100;
            }
            if (lbl.startsWith("güncelle ") || lbl.startsWith("guncelle ")
                    || lbl.startsWith("yükle ") || lbl.startsWith("yukle ")
                    || lbl.startsWith("update ") || lbl.startsWith("install ")
                    || lbl.startsWith("kur ") || lbl.startsWith("paketi yükle")
                    || lbl.startsWith("paketi kur")) {
                return 92;
            }
            if ("onayla".equals(lbl) || "confirm".equals(lbl)
                    || "devam".equals(lbl) || "devam et".equals(lbl) || "continue".equals(lbl)
                    || "yüklemeye devam et".equals(lbl) || "yuklemeye devam et".equals(lbl)
                    || "ileri".equals(lbl) || "next".equals(lbl)
                    || "izin ver".equals(lbl) || "allow".equals(lbl)
                    || "bu kaynaktan izin ver".equals(lbl)
                    || "evet".equals(lbl) || "yes".equals(lbl)
                    || "tamam".equals(lbl) || "ok".equals(lbl)
                    || "kabul et".equals(lbl) || "accept".equals(lbl)
                    || lbl.startsWith("onayla ") || lbl.startsWith("tamam ")) {
                return 75;
            }
        }
        String vid = node.getViewIdResourceName();
        if (vid != null && !lbl.isEmpty()) {
            String v = vid.toLowerCase(Locale.ROOT);
            if (v.endsWith(":id/button1") || v.endsWith("ok_button")
                    || v.endsWith("confirm_button") || v.endsWith("install_button")
                    || v.endsWith("btn_ok")) {
                return 55;
            }
        }
        return 0;
    }

    private boolean isTvOrNonTouchDevice() {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            boolean hasTouchscreen = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
            boolean hasLeanback = pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
                    || pm.hasSystemFeature("android.software.leanback_only");
            return hasLeanback || !hasTouchscreen;
        } catch (Exception ignored) {
            return false;
        }
    }

    private boolean performAccessibilityClickUpTree(AccessibilityNodeInfo node) {
        if (node == null) return false;
        AccessibilityNodeInfo cur = node;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            if (cur.isEnabled() && cur.isFocusable()) {
                cur.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            }
            if (cur.isClickable() && cur.isEnabled()) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true;
                }
            }
            cur = cur.getParent();
        }
        if (Build.VERSION.SDK_INT >= 33 && isTvOrNonTouchDevice() && node.isFocusable()) {
            try {
                node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                node.refresh();
                if (node.isFocused() && performGlobalAction(GLOBAL_ACTION_DPAD_CENTER)) {
                    return true;
                }
            } catch (Exception ignored) { }
        }
        return false;
    }

    private void executeVisibleNodeConfirm(final OtaNodeCandidate cand, final boolean isRetrySameScreen) {
        if (cand == null || cand.node == null) {
            startOtaWatchLoop();
            return;
        }
        mainHandler.postDelayed(() -> {
            try {
                try { cand.node.refresh(); } catch (Exception ignored) { }
                Rect nr = new Rect();
                try { cand.node.getBoundsInScreen(nr); } catch (Exception ignored) { }
                boolean hasValidBounds = !nr.isEmpty() && nr.centerX() > 0 && nr.centerY() > 0;
                OtaNodeCandidate boundsCand = hasValidBounds
                        ? new OtaNodeCandidate(cand.node, cand.isUnknownSourcesSwitch, cand.score, cand.pkg, cand.label,
                        nr, 0, 0, cand.screenSig, cand.xraySummary)
                        : null;

                // İlk denemede erişilebilirlik tıklaması; aynı ekran açık kaldıysa (tekrar) veya tık başarısızsa gerçek dokunuş dene
                if (!isRetrySameScreen) {
                    if (performAccessibilityClickUpTree(cand.node)) {
                        onOtaActionDispatched("ACTION_CLICK", cand.pkg, cand.label,
                                hasValidBounds ? nr.centerX() : 0, hasValidBounds ? nr.centerY() : 0,
                                cand.isUnknownSourcesSwitch);
                        return;
                    }
                }
                if (boundsCand != null) {
                    android.util.Log.i("AilemGuvendeOTA", "Düğüm dokunuşuna geçiliyor (" + nr.toShortString()
                            + ", tekrar=" + isRetrySameScreen + ")");
                    dispatchTapStroke(boundsCand, false);
                } else if (isRetrySameScreen && performAccessibilityClickUpTree(cand.node)) {
                    onOtaActionDispatched("ACTION_CLICK (tekrar)", cand.pkg, cand.label, 0, 0, cand.isUnknownSourcesSwitch);
                } else {
                    handleOtaAutoConfirmAttemptFailed("Butona tıklanamadı [" + cand.pkg + ": \"" + cand.label + "\"]", cand.screenSig);
                }
            } catch (Exception e) {
                handleOtaAutoConfirmAttemptFailed("Düğüm onay hatası: " + e.getMessage(), cand.screenSig);
            }
        }, 260L);
    }

    private AccessibilityNodeInfo findCancelButtonInOtaRoots(String targetPkg) {
        List<AccessibilityNodeInfo> roots = getCandidateOtaRoots();
        if (roots == null || roots.isEmpty()) return null;
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            CharSequence rp = root.getPackageName();
            String rPkg = rp == null ? "" : rp.toString();
            if (targetPkg != null && !targetPkg.isEmpty() && !targetPkg.equals(rPkg)) continue;
            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 180) {
                AccessibilityNodeInfo n = q.poll();
                if (n == null) continue;
                visited++;
                if (n.isEnabled() && n.isClickable()) {
                    String lbl = extractInstallerNodeLabel(n);
                    String nvid = n.getViewIdResourceName();
                    if ((nvid != null && nvid.endsWith(":id/button2"))
                            || "iptal".equals(lbl) || "cancel".equals(lbl)) {
                        return n;
                    }
                }
                int ch = n.getChildCount();
                for (int i = 0; i < ch; i++) {
                    AccessibilityNodeInfo child = n.getChild(i);
                    if (child != null) q.add(child);
                }
            }
        }
        return null;
    }

    private static String dpadActionName(int action) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (action == GLOBAL_ACTION_DPAD_LEFT) return "SOL";
            if (action == GLOBAL_ACTION_DPAD_RIGHT) return "SAĞ";
            if (action == GLOBAL_ACTION_DPAD_UP) return "YUKARI";
            if (action == GLOBAL_ACTION_DPAD_DOWN) return "AŞAĞI";
            if (action == GLOBAL_ACTION_DPAD_CENTER) return "ORTA";
        }
        return String.valueOf(action);
    }

    private void executeInferredOtaConfirm(final OtaNodeCandidate cand, final boolean isRetrySameScreen) {
        if (cand == null || cand.gestureBounds == null) {
            startOtaWatchLoop();
            return;
        }
        final boolean canDpad = Build.VERSION.SDK_INT >= 33 && cand.dpadAction != 0;
        final boolean isTv = isTvOrNonTouchDevice();
        // TV'de ilk tercih D-Pad; telefonda ilk tercih dokunuş, eğer aynı ekran kapanmadıysa 2. denemede D-Pad alternatifi
        final boolean useDpadNow = canDpad && (isTv || isRetrySameScreen);
        mainHandler.postDelayed(() -> {
            if (useDpadNow) {
                performDpadConfirmViaCancelFocusGuard(cand, !isRetrySameScreen || !isTv);
            } else {
                dispatchTapStroke(cand, canDpad);
            }
        }, 260L);
    }

    private void performDpadConfirmViaCancelFocusGuard(final OtaNodeCandidate cand, final boolean allowGestureFallback) {
        final String sig = cand != null ? cand.screenSig : "";
        if (Build.VERSION.SDK_INT < 33 || cand == null || cand.dpadAction == 0) {
            if (allowGestureFallback) {
                dispatchTapStroke(cand, false);
            } else {
                handleOtaAutoConfirmAttemptFailed("D-Pad desteklenmiyor", sig);
            }
            return;
        }
        AccessibilityNodeInfo cancel1 = findCancelButtonInOtaRoots(cand.pkg);
        if (cancel1 != null) {
            try { cancel1.refresh(); } catch (Exception ignored) { }
        }
        if (cancel1 != null && cancel1.isFocused()) {
            stepDpadFromFocusedCancel(cand, allowGestureFallback);
            return;
        }
        if (cancel1 != null) {
            try {
                cancel1.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            } catch (Exception ignored) { }
        }
        mainHandler.postDelayed(() -> {
            AccessibilityNodeInfo cAfterFocus = findCancelButtonInOtaRoots(cand.pkg);
            if (cAfterFocus != null) {
                try { cAfterFocus.refresh(); } catch (Exception ignored) { }
            }
            if (cAfterFocus != null && cAfterFocus.isFocused()) {
                stepDpadFromFocusedCancel(cand, allowGestureFallback);
                return;
            }
            if (cand.reverseDpadAction != 0) {
                boolean revOk = performGlobalAction(cand.reverseDpadAction);
                android.util.Log.i("AilemGuvendeOTA", "İptal odağını yakalamak için ters D-Pad (" + dpadActionName(cand.reverseDpadAction) + ") ok=" + revOk);
                mainHandler.postDelayed(() -> {
                    AccessibilityNodeInfo cAfterRev = findCancelButtonInOtaRoots(cand.pkg);
                    if (cAfterRev != null) {
                        try { cAfterRev.refresh(); } catch (Exception ignored) { }
                    }
                    if (cAfterRev != null && cAfterRev.isFocused()) {
                        stepDpadFromFocusedCancel(cand, allowGestureFallback);
                    } else {
                        String reason = "Oto-onay D-Pad atlandı: İptal odağı doğrulanamadı (bulundu=" + (cAfterRev != null) + ")";
                        android.util.Log.w("AilemGuvendeOTA", reason);
                        setOtaDiagnostic(reason);
                        if (allowGestureFallback) {
                            dispatchTapStroke(cand, false);
                        } else {
                            handleOtaAutoConfirmAttemptFailed(reason, sig);
                        }
                    }
                }, 170L);
            } else {
                String reason = "Oto-onay D-Pad atlandı: İptal odaklı değil";
                android.util.Log.w("AilemGuvendeOTA", reason);
                setOtaDiagnostic(reason);
                if (allowGestureFallback) {
                    dispatchTapStroke(cand, false);
                } else {
                    handleOtaAutoConfirmAttemptFailed(reason, sig);
                }
            }
        }, 130L);
    }

    private void stepDpadFromFocusedCancel(final OtaNodeCandidate cand, final boolean allowGestureFallback) {
        if (Build.VERSION.SDK_INT < 33) return;
        final String sig = cand != null ? cand.screenSig : "";
        final String dirLabel = dpadActionName(cand.dpadAction);
        boolean dirOk = performGlobalAction(cand.dpadAction);
        android.util.Log.i("AilemGuvendeOTA", "D-Pad yön gönderildi (" + dirLabel + ") ok=" + dirOk);
        if (!dirOk) {
            if (allowGestureFallback) {
                dispatchTapStroke(cand, false);
            } else {
                handleOtaAutoConfirmAttemptFailed("D-Pad yön reddedildi (" + dirLabel + ")", sig);
            }
            return;
        }
        mainHandler.postDelayed(() -> {
            try {
                AccessibilityNodeInfo cancel2 = findCancelButtonInOtaRoots(cand.pkg);
                if (cancel2 != null) {
                    try { cancel2.refresh(); } catch (Exception ignored) { }
                }
                boolean stillVisible = (cancel2 != null && cancel2.isVisibleToUser());
                boolean stillFocused = (cancel2 != null && cancel2.isFocused());
                boolean leftCancelFocus = stillVisible && !stillFocused;
                if (!leftCancelFocus) {
                    String reason = "D-Pad durduruldu: İptal odağından çıkılamadı (görünür=" + stillVisible + ", odaklı=" + stillFocused + ")";
                    android.util.Log.w("AilemGuvendeOTA", reason);
                    setOtaDiagnostic(reason);
                    if (allowGestureFallback) {
                        dispatchTapStroke(cand, false);
                    } else {
                        handleOtaAutoConfirmAttemptFailed(reason, sig);
                    }
                    return;
                }
                boolean centerOk = performGlobalAction(GLOBAL_ACTION_DPAD_CENTER);
                android.util.Log.i("AilemGuvendeOTA", "D-Pad DPAD_CENTER gönderildi (" + dirLabel + " sonrası) ok=" + centerOk);
                if (centerOk) {
                    onOtaActionDispatched("D-Pad (" + dirLabel + " + OK)", cand.pkg, cand.label,
                            cand.gestureBounds != null ? cand.gestureBounds.centerX() : 0,
                            cand.gestureBounds != null ? cand.gestureBounds.centerY() : 0,
                            cand.isUnknownSourcesSwitch);
                } else {
                    if (allowGestureFallback) {
                        dispatchTapStroke(cand, false);
                    } else {
                        handleOtaAutoConfirmAttemptFailed("D-Pad DPAD_CENTER reddedildi", sig);
                    }
                }
            } catch (Exception e) {
                android.util.Log.w("AilemGuvendeOTA", "stepDpadFromFocusedCancel err: " + e.getMessage());
                if (allowGestureFallback) {
                    dispatchTapStroke(cand, false);
                } else {
                    handleOtaAutoConfirmAttemptFailed("D-Pad hata: " + e.getMessage(), sig);
                }
            }
        }, 200L);
    }

    private void dispatchTapStroke(final OtaNodeCandidate cand, final boolean allowDpadFallback) {
        final Rect b = cand != null ? cand.gestureBounds : null;
        final String pkg = cand != null ? cand.pkg : "";
        final String label = cand != null ? cand.label : "";
        final String sig = cand != null ? cand.screenSig : "";
        final boolean isSwitch = cand != null && cand.isUnknownSourcesSwitch;
        int rawTx = b != null ? b.centerX() : 0;
        int rawTy = b != null ? b.centerY() : 0;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        final int tx = sw > 4 ? Math.max(2, Math.min(rawTx, sw - 3)) : rawTx;
        final int ty = sh > 4 ? Math.max(2, Math.min(rawTy, sh - 3)) : rawTy;

        if (Build.VERSION.SDK_INT < 24 || tx <= 0 || ty <= 0) {
            if (allowDpadFallback) {
                performDpadConfirmViaCancelFocusGuard(cand, false);
            } else {
                handleOtaAutoConfirmAttemptFailed("Konum dokunuşu desteklenmiyor (" + tx + "," + ty + ")", sig);
            }
            return;
        }
        try {
            Path p = new Path();
            p.moveTo(tx, ty);
            p.lineTo(tx + 1f, ty + 1f);
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, 80))
                    .build();
            boolean accepted = dispatchGesture(g, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gestureDescription) {
                    onOtaActionDispatched("konum dokunuşu", pkg, label, tx, ty, isSwitch);
                }

                @Override
                public void onCancelled(GestureDescription gestureDescription) {
                    String msg = "Oto-onay dokunuş iptal edildi (" + tx + "," + ty + ")";
                    setOtaDiagnostic(msg);
                    android.util.Log.w("AilemGuvendeOTA", msg);
                    if (allowDpadFallback) {
                        performDpadConfirmViaCancelFocusGuard(cand, false);
                    } else {
                        handleOtaAutoConfirmAttemptFailed(msg, sig);
                    }
                }
            }, mainHandler);
            if (!accepted) {
                String msg = "dispatchGesture reddedildi (" + tx + "," + ty + ")";
                setOtaDiagnostic(msg);
                android.util.Log.w("AilemGuvendeOTA", msg);
                if (allowDpadFallback) {
                    performDpadConfirmViaCancelFocusGuard(cand, false);
                } else {
                    handleOtaAutoConfirmAttemptFailed(msg, sig);
                }
            }
        } catch (Exception e) {
            android.util.Log.w("AilemGuvendeOTA", "dispatchTapStroke err: " + e.getMessage());
            if (allowDpadFallback) {
                performDpadConfirmViaCancelFocusGuard(cand, false);
            } else {
                handleOtaAutoConfirmAttemptFailed("Dokunuş hatası: " + e.getMessage(), sig);
            }
        }
    }

    private void onOtaActionDispatched(String method, String pkg, String label, int tx, int ty, boolean isUnknownSourcesSwitch) {
        lastOtaClickDoneMs = System.currentTimeMillis();
        String okMsg = "Oto-onay " + method + " tamamlandı [" + pkg + ": \"" + label + "\""
                + (tx > 0 ? " @ " + tx + "," + ty : "") + "]";
        setOtaDiagnostic(okMsg);
        android.util.Log.i("AilemGuvendeOTA", okMsg);
        GuardianState st = GuardianState.get(GuardianAccessibilityService.this);
        if (isUnknownSourcesSwitch) {
            st.setLastUpdateStatus("Yükleme izni otomatik verildi — kurulum devam ediyor…");
            st.addTamperLog("OTA_OTO_IZIN", "Bilinmeyen kaynak izni 3 sn sonunda otomatik açıldı (" + method + ")");
            showOtaBannerInternal(
                    "✅ Yükleme İzni Verildi",
                    "Güncelleme penceresi hazırlanıyor…",
                    0xFF10B981,
                    3500L
            );
            mainHandler.postDelayed(() -> new Thread(() ->
                    ApkUpdateManager.resumePendingUpdateIfPermitted(getApplicationContext())
            ).start(), 1300L);
        } else {
            st.setLastUpdateStatus("Güncelleme onayı 3 sn sonra otomatik verildi (" + method + ") — kuruluyor…");
            st.addTamperLog("OTA_OTO_ONAY", "APK güncelleme onayı 3 sn sonra " + method + " ile onaylandı");
            showOtaBannerInternal(
                    "✅ Güncelleme Otomatik Onaylandı",
                    "Yeni sürüm yükleniyor, lütfen bekleyin…",
                    0xFF10B981,
                    4000L
            );
            if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                mainHandler.postDelayed(GuardianAccessibilityService.this::startOtaWatchLoop, 2200L);
            }
        }
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
    }

    private void handleOtaAutoConfirmAttemptFailed(String reason, String screenSig) {
        otaConsecutiveAutoFailCount++;
        String msg = reason + " (deneme=" + otaConsecutiveAutoFailCount + ")";
        setOtaDiagnostic(msg);
        android.util.Log.w("AilemGuvendeOTA", msg);
        if (otaConsecutiveAutoFailCount >= 2 || otaSameScreenAttemptCount >= 2 || !ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            if (screenSig != null && !screenSig.isEmpty()) {
                otaBlockedScreenSig = screenSig;
            }
            handleOtaFrozenScreenBlocked(msg);
            return;
        }
        mainHandler.postDelayed(GuardianAccessibilityService.this::startOtaWatchLoop, 2000L);
    }

    private void handleOtaFrozenScreenBlocked(String reason) {
        setOtaDiagnostic(reason + " — döngü durduruldu");
        android.util.Log.w("AilemGuvendeOTA", reason + " — döngü durduruldu");
        GuardianState st = GuardianState.get(GuardianAccessibilityService.this);
        st.setLastUpdateStatus("Otomatik basılamadı — lütfen ekrandan veya kumandadan Güncelle'ye basın");
        showOtaBannerInternal(
                "⚠️ Otomatik Onaylanamadı",
                "Lütfen ekrandan veya kumandadan Güncelle butonuna basın",
                0xFFEF4444,
                6000L
        );
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
    }

    private void updateButtonBadgeForCandidate(OtaNodeCandidate cand, int secs) {
        if (cand == null || cand.isUnknownSourcesSwitch) return;
        if (cand.node == null && cand.gestureBounds == null) return;
        try {
            Rect r = new Rect();
            if (cand.gestureBounds != null) {
                r.set(cand.gestureBounds);
            } else {
                cand.node.getBoundsInScreen(r);
            }
            if (r.isEmpty() || r.width() < 10 || r.height() < 10) return;
            otaLastBtnRect = r;

            if (windowManager == null) {
                windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            }
            if (windowManager == null) return;
            float d = getResources().getDisplayMetrics().density;
            int w = Math.max(r.width(), Math.round(112 * d));
            int h = Math.max(r.height(), Math.round(36 * d));
            int x = Math.max(0, r.centerX() - w / 2);
            int y = Math.max(0, r.top);

            int winType = Build.VERSION.SDK_INT >= 22
                    ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                    : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    w, h, winType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = x;
            lp.y = y;

            if (otaBtnBadgeView == null) {
                otaBtnBadgeView = new TextView(this);
                otaBtnBadgeView.setGravity(Gravity.CENTER);
                otaBtnBadgeView.setTextColor(Color.parseColor("#07101E"));
                otaBtnBadgeView.setTextSize(14f);
                otaBtnBadgeView.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(Color.parseColor("#F59E0B"));
                bg.setCornerRadius(Math.round(10 * d));
                bg.setStroke(Math.max(2, Math.round(2 * d)), Color.WHITE);
                otaBtnBadgeView.setBackground(bg);
                windowManager.addView(otaBtnBadgeView, lp);
            } else {
                windowManager.updateViewLayout(otaBtnBadgeView, lp);
            }
            otaBtnBadgeView.setText("⏳ Güncelle (" + secs + ")");
        } catch (Exception ignored) { }
    }

    private void hideOtaBtnBadgeInternal() {
        try {
            if (otaBtnBadgeView != null && windowManager != null) {
                windowManager.removeViewImmediate(otaBtnBadgeView);
            }
        } catch (Exception ignored) {
        } finally {
            otaBtnBadgeView = null;
            otaLastBtnRect = null;
        }
    }

    private void showOtaBannerInternal(String title, String subtitle, int accentHex, long autoHideMs) {
        try {
            if (windowManager == null) {
                windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            }
            if (windowManager == null) return;
            float d = getResources().getDisplayMetrics().density;
            int padH = Math.round(18 * d);
            int padV = Math.round(11 * d);
            int strokePx = Math.max(2, Math.round(2 * d));

            if (otaBannerView == null) {
                otaBannerView = new LinearLayout(this);
                otaBannerView.setOrientation(LinearLayout.VERTICAL);
                otaBannerView.setGravity(Gravity.CENTER_HORIZONTAL);
                otaBannerView.setPadding(padH, padV, padH, padV);

                otaBannerBg = new GradientDrawable();
                otaBannerBg.setColor(Color.parseColor("#EB0B1220"));
                otaBannerBg.setCornerRadius(14 * d);
                otaBannerBg.setStroke(strokePx, accentHex);
                otaBannerView.setBackground(otaBannerBg);

                otaBannerTitle = new TextView(this);
                otaBannerTitle.setTextColor(Color.WHITE);
                otaBannerTitle.setTextSize(16f);
                otaBannerTitle.setTypeface(Typeface.DEFAULT_BOLD);
                otaBannerTitle.setGravity(Gravity.CENTER);
                otaBannerView.addView(otaBannerTitle);

                otaBannerSub = new TextView(this);
                otaBannerSub.setTextColor(Color.parseColor("#CBD5E1"));
                otaBannerSub.setTextSize(13f);
                otaBannerSub.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                sLp.topMargin = Math.round(3 * d);
                otaBannerView.addView(otaBannerSub, sLp);

                int winType = Build.VERSION.SDK_INT >= 22
                        ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                        : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        winType,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.y = Math.round(24 * d);
                windowManager.addView(otaBannerView, lp);
            }
            if (otaBannerBg != null) {
                otaBannerBg.setStroke(strokePx, accentHex);
            }
            if (otaBannerTitle != null) otaBannerTitle.setText(title == null ? "" : title);
            if (otaBannerSub != null) {
                otaBannerSub.setText(subtitle == null ? "" : subtitle);
                otaBannerSub.setVisibility(subtitle == null || subtitle.isEmpty() ? TextView.GONE : TextView.VISIBLE);
            }

            mainHandler.removeCallbacks(otaBannerHideRunnable);
            if (autoHideMs > 0) {
                mainHandler.postDelayed(otaBannerHideRunnable, autoHideMs);
            }
        } catch (Exception ignored) { }
    }

    private void hideOtaBannerInternal() {
        hideOtaBtnBadgeInternal();
        try {
            mainHandler.removeCallbacks(otaBannerHideRunnable);
            if (otaBannerView != null && windowManager != null) {
                windowManager.removeViewImmediate(otaBannerView);
            }
        } catch (Exception ignored) {
        } finally {
            otaBannerView = null;
            otaBannerTitle = null;
            otaBannerSub = null;
            otaBannerBg = null;
        }
    }

    private static boolean isSettingsOrInstallerPackage(String pkg) {
        return isSettingsPackage(pkg)
                || isApkInstallerPackage(pkg)
                || pkg.contains("miui.securitycenter")
                || pkg.contains("coloros.safecenter")
                || pkg.contains("oplus.safecenter")
                || pkg.contains("samsung.android.lool");
    }

    private static boolean isInputMethodPackage(String pkg) {
        return pkg.contains("inputmethod")
                || pkg.contains("gboard")
                || pkg.contains("swiftkey")
                || pkg.contains("honeyboard")
                || pkg.contains("keyboard");
    }

    private boolean isLauncherPackage(String pkg) {
        if (cachedLaunchers == null) {
            Set<String> set = new HashSet<>();
            try {
                Intent home = new Intent(Intent.ACTION_MAIN);
                home.addCategory(Intent.CATEGORY_HOME);
                for (ResolveInfo ri : getPackageManager().queryIntentActivities(home, 0)) {
                    if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                        set.add(ri.activityInfo.packageName);
                    }
                }
            } catch (Exception ignored) { }
            cachedLaunchers = set;
        }
        return cachedLaunchers.contains(pkg);
    }

    private String collectVisibleText(AccessibilityNodeInfo root, int maxNodes) {
        return collectVisibleText(root, maxNodes, false);
    }

    private String collectVisibleText(AccessibilityNodeInfo root, int maxNodes, boolean visibleOnly) {
        if (root == null) return "";
        StringBuilder sb = new StringBuilder();
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(root);
        int count = 0;
        while (!q.isEmpty() && count < maxNodes) {
            AccessibilityNodeInfo node = q.poll();
            if (node == null) continue;
            count++;
            if (!visibleOnly || node.isVisibleToUser()) {
                if (node.getText() != null) {
                    sb.append(' ').append(node.getText());
                }
                if (node.getContentDescription() != null) {
                    sb.append(' ').append(node.getContentDescription());
                }
            }
            int ch = node.getChildCount();
            for (int i = 0; i < ch; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child != null) q.add(child);
            }
        }
        return sb.toString();
    }
}
