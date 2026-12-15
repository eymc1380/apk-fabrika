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
            acc.mainHandler.post(acc::startOtaWatchLoop);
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
                hideOtaBannerInternal();
                return;
            }
            OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
            if (cand == null) {
                mainHandler.removeCallbacks(otaConfirmRunnable);
                otaConfirmScheduledAtMs = 0L;
                otaConfirmScheduledPkg = "";
                hideOtaBannerInternal();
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
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            mainHandler.postDelayed(otaWatchRunnable, 250L);
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeInstance = this;
        serviceConnected = true;
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        GuardianState.get(this).addTamperLog("ERISILEBILIRLIK", "Erişilebilirlik koruma servisi bağlandı");
        GuardianForegroundService.ensureRunning(this);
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
        GuardianState st = GuardianState.get(this);
        if (!st.isConfigured()) return;

        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (pkg.isEmpty() || getPackageName().equals(pkg)) return;

        if (isInputMethodPackage(pkg)) return;

        // İmzalı OTA güncellemesi açıksa: yükleyici/izin penceresini yakalayıp 3 sn sayaç göster ve otomatik onayla
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
            boolean directCandidate = isOtaConsentCandidatePackage(pkg);
            boolean wrapperCandidate = "android".equals(pkg) || "com.android.systemui".equals(pkg);
            if (directCandidate || wrapperCandidate) {
                long now = System.currentTimeMillis();
                if (directCandidate || now - lastOtaProbeMs > 450L) {
                    lastOtaProbeMs = now;
                    maybeScheduleOtaAutoConfirm(st, pkg);
                }
            }
        }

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
                    || (ApkUpdateManager.isOwnInstallerWindowAllowed() && isOtaConsentCandidatePackage(pkg))) {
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
        return pkg.contains("packageinstaller")
                || pkg.contains("apkinstaller")
                || pkg.contains("appinstall")
                || pkg.contains("oplus.appdetail")
                || pkg.contains("coloros.appdetail")
                || pkg.endsWith(".installer");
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

    private static boolean containsDestructiveInstallKeyword(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        return normText.contains("kaldır")
                || normText.contains("kaldir")
                || normText.contains("uninstall")
                || normText.contains("uygulamayı sil")
                || normText.contains("verileri temizle")
                || normText.contains("clear data")
                || normText.contains("zorla durdur")
                || normText.contains("force stop")
                || normText.contains("yüklenemedi")
                || normText.contains("kurulamadı")
                || normText.contains("not installed")
                || normText.contains("parsing");
    }

    private static class OtaNodeCandidate {
        final AccessibilityNodeInfo node;
        final boolean isUnknownSourcesSwitch;
        final int score;

        OtaNodeCandidate(AccessibilityNodeInfo node, boolean isUnknownSourcesSwitch, int score) {
            this.node = node;
            this.isUnknownSourcesSwitch = isUnknownSourcesSwitch;
            this.score = score;
        }
    }

    private List<AccessibilityNodeInfo> getCandidateOtaRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                List<AccessibilityWindowInfo> windows = getWindows();
                if (windows != null) {
                    for (AccessibilityWindowInfo w : windows) {
                        if (w == null) continue;
                        AccessibilityNodeInfo r = w.getRoot();
                        if (r != null) {
                            CharSequence p = r.getPackageName();
                            if (p != null && isOtaConsentCandidatePackage(p.toString())) {
                                roots.add(r);
                            }
                        }
                    }
                }
            } catch (Exception ignored) { }
        }
        AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active != null && !roots.contains(active)) {
            roots.add(active);
        }
        return roots;
    }

    private void maybeScheduleOtaAutoConfirm(GuardianState st, String pkg) {
        long now = System.currentTimeMillis();
        if (now - lastOtaClickDoneMs < 1500L) return;
        if (otaConfirmScheduledAtMs > 0L && (now - otaConfirmScheduledAtMs) < 4200L) {
            return;
        }

        OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
        if (cand == null) return;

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
            try {
                Toast.makeText(
                        getApplicationContext(),
                        "Ailem Güvende güncellemesi 3 saniye sonra otomatik onaylanacak…",
                        Toast.LENGTH_SHORT
                ).show();
            } catch (Exception ignored) { }
        });
    }

    private void executeOtaAutoConfirm() {
        mainHandler.removeCallbacks(otaCountdownTickRunnable);
        otaConfirmScheduledAtMs = 0L;
        otaConfirmScheduledPkg = "";
        hideOtaBtnBadgeInternal();
        try {
            if (!ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                hideOtaBannerInternal();
                return;
            }
            OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
            if (cand == null) {
                hideOtaBannerInternal();
                startOtaWatchLoop();
                return;
            }
            if (!ApkUpdateManager.consumeAutoConfirmAttempt()) {
                hideOtaBannerInternal();
                return;
            }

            boolean clicked = clickNodeOrGesture(cand.node);
            if (!clicked) {
                hideOtaBannerInternal();
                startOtaWatchLoop();
                return;
            }

            lastOtaClickDoneMs = System.currentTimeMillis();
            GuardianState st = GuardianState.get(this);
            if (cand.isUnknownSourcesSwitch) {
                st.setLastUpdateStatus("Yükleme izni otomatik verildi — kurulum devam ediyor…");
                st.addTamperLog("OTA_OTO_IZIN", "Bilinmeyen kaynak izni 3 sn sonunda otomatik açıldı");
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
                st.setLastUpdateStatus("Güncelleme onayı 3 sn sonra otomatik verildi — kuruluyor…");
                st.addTamperLog("OTA_OTO_ONAY", "APK güncelleme onayı 3 sn sonra otomatik onaylandı");
                showOtaBannerInternal(
                        "✅ Güncelleme Otomatik Onaylandı",
                        "Yeni sürüm yükleniyor, lütfen bekleyin…",
                        0xFF10B981,
                        4000L
                );
                if (ApkUpdateManager.isOwnInstallerWindowAllowed()) {
                    mainHandler.postDelayed(this::startOtaWatchLoop, 1800L);
                }
            }
            Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
            upd.setPackage(getPackageName());
            sendBroadcast(upd);
        } catch (Exception ignored) { }
    }

    private OtaNodeCandidate findBestOtaCandidate(List<AccessibilityNodeInfo> roots) {
        OtaNodeCandidate best = null;
        for (AccessibilityNodeInfo root : roots) {
            if (root == null) continue;
            CharSequence pCs = root.getPackageName();
            String rPkg = pCs == null ? "" : pCs.toString();
            if (!isOtaConsentCandidatePackage(rPkg)) continue;

            String visible = normalizeTr(collectVisibleText(root, 150));
            if (containsDestructiveInstallKeyword(visible)) continue;

            boolean isSettings = isSettingsPackage(rPkg);
            if (isSettings && !isUnknownSourcesText(visible)) continue;

            List<AccessibilityNodeInfo> uncheckedSwitches = new ArrayList<>();
            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 400) {
                AccessibilityNodeInfo node = q.poll();
                if (node == null) continue;
                visited++;
                if (node.isEnabled() && node.isVisibleToUser()) {
                    if (isSettings) {
                        if (node.isCheckable() && !node.isChecked()) {
                            uncheckedSwitches.add(node);
                            if (rowMentionsOurApp(node, 4)) {
                                OtaNodeCandidate c = new OtaNodeCandidate(node, true, 95);
                                if (best == null || c.score > best.score) best = c;
                            }
                        }
                    } else {
                        String lbl = normalizeTr(node.getText());
                        if (lbl.isEmpty()) lbl = normalizeTr(node.getContentDescription());
                        int score = scoreInstallerButton(node, lbl);
                        if (score > 0 && (best == null || score > best.score)) {
                            best = new OtaNodeCandidate(node, false, score);
                        }
                    }
                }
                int ch = node.getChildCount();
                for (int i = 0; i < ch; i++) {
                    AccessibilityNodeInfo child = node.getChild(i);
                    if (child != null) q.add(child);
                }
            }
            if (isSettings && best == null && uncheckedSwitches.size() == 1) {
                best = new OtaNodeCandidate(uncheckedSwitches.get(0), true, 85);
            }
        }
        return best;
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
                    || "update".equals(lbl) || "update now".equals(lbl)
                    || "yükle".equals(lbl) || "yukle".equals(lbl)
                    || "şimdi yükle".equals(lbl) || "simdi yukle".equals(lbl)
                    || "install".equals(lbl) || "install now".equals(lbl)
                    || "kur".equals(lbl) || "şimdi kur".equals(lbl) || "simdi kur".equals(lbl)
                    || "yine de yükle".equals(lbl) || "yinede yükle".equals(lbl)
                    || "install anyway".equals(lbl) || "yine de güncelle".equals(lbl)) {
                return 100;
            }
            if (lbl.startsWith("güncelle") || lbl.startsWith("guncelle")
                    || lbl.startsWith("yükle") || lbl.startsWith("yukle")
                    || lbl.startsWith("update") || lbl.startsWith("install")) {
                return 92;
            }
            if ("onayla".equals(lbl) || "confirm".equals(lbl)
                    || "devam".equals(lbl) || "devam et".equals(lbl) || "continue".equals(lbl)
                    || "ileri".equals(lbl) || "next".equals(lbl)
                    || "izin ver".equals(lbl) || "allow".equals(lbl)
                    || "evet".equals(lbl) || "yes".equals(lbl)
                    || "tamam".equals(lbl) || "ok".equals(lbl)
                    || "kabul et".equals(lbl) || "accept".equals(lbl)) {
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

    private boolean clickNodeOrGesture(AccessibilityNodeInfo node) {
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
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                if (!r.isEmpty() && r.centerX() > 0 && r.centerY() > 0) {
                    Path p = new Path();
                    p.moveTo(r.centerX(), r.centerY());
                    GestureDescription g = new GestureDescription.Builder()
                            .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                            .build();
                    return dispatchGesture(g, null, null);
                }
            } catch (Exception ignored) { }
        }
        return false;
    }

    private void updateButtonBadgeForCandidate(OtaNodeCandidate cand, int secs) {
        if (cand == null || cand.node == null || cand.isUnknownSourcesSwitch) return;
        try {
            Rect r = new Rect();
            cand.node.getBoundsInScreen(r);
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
        if (root == null) return "";
        StringBuilder sb = new StringBuilder();
        java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
        q.add(root);
        int count = 0;
        while (!q.isEmpty() && count < maxNodes) {
            AccessibilityNodeInfo node = q.poll();
            if (node == null) continue;
            count++;
            if (node.getText() != null) {
                sb.append(' ').append(node.getText());
            }
            if (node.getContentDescription() != null) {
                sb.append(' ').append(node.getContentDescription());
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
