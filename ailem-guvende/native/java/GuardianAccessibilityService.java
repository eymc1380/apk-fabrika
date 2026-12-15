package com.erhan.ailemguvende;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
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
 * 4) Kendi imzalı OTA güncellemesi sırasında sistem yükleyici onayını 3 saniye sonra otomatik onaylar.
 */
public class GuardianAccessibilityService extends AccessibilityService {
    private static volatile boolean serviceConnected = false;
    private static volatile String currentForegroundPkg = "";
    private static volatile long lastForegroundUpdateMs = 0L;

    public static boolean isServiceConnected() {
        return serviceConnected;
    }

    public static String getCurrentForegroundPkg() {
        return currentForegroundPkg;
    }

    public static long getLastForegroundUpdateMs() {
        return lastForegroundUpdateMs;
    }

    private long lastEnforceMs = 0L;
    private String lastPkg = "";
    private Set<String> cachedLaunchers;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private long otaConfirmScheduledAtMs = 0L;
    private String otaConfirmScheduledPkg = "";
    private long lastOtaClickDoneMs = 0L;
    private final Runnable otaConfirmRunnable = this::executeOtaAutoConfirm;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        serviceConnected = true;
        GuardianState.get(this).addTamperLog("ERISILEBILIRLIK", "Erişilebilirlik koruma servisi bağlandı");
        GuardianForegroundService.ensureRunning(this);
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
        Intent ui = new Intent("com.erhan.ailemguvende.ACTION_UI_REFRESH");
        ui.setPackage(getPackageName());
        sendBroadcast(ui);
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

        // İmzalı OTA güncellemesi açıksa: yükleyici/izin penceresini yakalayıp 3 saniye sonra otomatik onayla
        if (ApkUpdateManager.isOwnInstallerWindowAllowed() && isOtaConsentCandidatePackage(pkg)) {
            maybeScheduleOtaAutoConfirm(st, pkg);
        }

        if (!GuardianState.ROLE_TARGET.equals(st.getRole())) return;

        // Eğer kullanıcı ana ekrana (launcher) döndüyse tek seferlik uygulama kilidi açma oturumunu sıfırla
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

        // 1) Ayarlar / Cihaz Yöneticisi / Silme (Uninstall) Koruması
        if (!st.isMaintenanceWindowActive() && (st.isBlockSettingsTamper() || st.isBlockUninstall())) {
            if (isSettingsOrInstallerPackage(pkg)) {
                String cls = event.getClassName() == null ? "" : event.getClassName().toString();
                String windowText = collectVisibleText(getRootInActiveWindow(), 45).toLowerCase(Locale.ROOT);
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
        serviceConnected = false;
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(getPackageName());
        sendBroadcast(upd);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        serviceConnected = false;
        mainHandler.removeCallbacks(otaConfirmRunnable);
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
                    && !t.contains("sil")) {
                return false;
            }
            if (mentionsUs || t.contains("kaldır") || t.contains("kaldir") || t.contains("uninstall")) {
                return true;
            }
        }

        // Kendi OTA akışımızda "Bilinmeyen kaynaklara izin ver" ayar ekranına dokunma
        if (ApkUpdateManager.isOwnInstallerWindowAllowed()
                && "com.android.settings".equals(pkg)
                && isUnknownSourcesText(t)
                && !t.contains("kaldır")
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
            if (t.contains("kaldır") || t.contains("uninstall")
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
    // 3 Saniye Gecikmeli Otomatik APK Güncelleme Onayı (Yalnızca İmzalı Kendi OTA)
    // =========================================================================

    private static final Locale TR_LOCALE = new Locale("tr", "TR");

    private static String normalizeTr(CharSequence cs) {
        if (cs == null) return "";
        return cs.toString()
                .toLowerCase(TR_LOCALE)
                .replace("\u0307", "")
                .trim();
    }

    private static boolean isApkInstallerPackage(String pkg) {
        if (pkg == null || "com.android.vending".equals(pkg)) return false;
        return pkg.contains("packageinstaller")
                || pkg.contains("oplus.appdetail")
                || pkg.contains("coloros.appdetail")
                || "com.miui.global.packageinstaller".equals(pkg);
    }

    private static boolean isOtaConsentCandidatePackage(String pkg) {
        return isApkInstallerPackage(pkg) || "com.android.settings".equals(pkg);
    }

    private static boolean isUnknownSourcesText(String normText) {
        if (normText == null || normText.isEmpty()) return false;
        boolean mentionsUs = normText.contains("ailem güvende")
                || normText.contains("ailem guvende")
                || normText.contains("com.erhan.ailemguvende");
        boolean unknownCue = normText.contains("bilinmeyen")
                || normText.contains("bu kaynaktan")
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
        if (otaConfirmScheduledAtMs > 0L && (now - otaConfirmScheduledAtMs) < 4500L
                && pkg.equals(otaConfirmScheduledPkg)) {
            return;
        }

        OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
        if (cand == null) return;

        otaConfirmScheduledAtMs = now;
        otaConfirmScheduledPkg = pkg;
        mainHandler.removeCallbacks(otaConfirmRunnable);
        mainHandler.postDelayed(otaConfirmRunnable, 3000L);

        st.setLastUpdateStatus(cand.isUnknownSourcesSwitch
                ? "Bilinmeyen kaynak izni tespit edildi — 3 sn sonra otomatik açılacak"
                : "Kurulum onayı tespit edildi — 3 sn sonra otomatik onaylanacak");
        mainHandler.post(() -> Toast.makeText(
                getApplicationContext(),
                "Ailem Güvende güncellemesi 3 saniye sonra otomatik onaylanacak…",
                Toast.LENGTH_SHORT
        ).show());
    }

    private void executeOtaAutoConfirm() {
        otaConfirmScheduledAtMs = 0L;
        otaConfirmScheduledPkg = "";
        try {
            if (!ApkUpdateManager.isOwnInstallerWindowAllowed()) return;
            OtaNodeCandidate cand = findBestOtaCandidate(getCandidateOtaRoots());
            if (cand == null) return;
            if (!ApkUpdateManager.consumeAutoConfirmAttempt()) return;

            boolean clicked = clickNodeOrGesture(cand.node);
            if (!clicked) return;

            lastOtaClickDoneMs = System.currentTimeMillis();
            GuardianState st = GuardianState.get(this);
            if (cand.isUnknownSourcesSwitch) {
                st.setLastUpdateStatus("Yükleme izni otomatik verildi — kurulum devam ediyor…");
                st.addTamperLog("OTA_OTO_IZIN", "Bilinmeyen kaynak izni 3 sn sonunda otomatik açıldı");
                mainHandler.postDelayed(() -> new Thread(() ->
                        ApkUpdateManager.resumePendingUpdateIfPermitted(getApplicationContext())
                ).start(), 1300L);
            } else {
                st.setLastUpdateStatus("Güncelleme onayı 3 sn sonra otomatik verildi — kuruluyor…");
                st.addTamperLog("OTA_OTO_ONAY", "APK güncelleme onayı 3 sn sonra otomatik onaylandı");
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

            String visible = normalizeTr(collectVisibleText(root, 70));
            if (containsDestructiveInstallKeyword(visible)) continue;

            boolean isSettings = "com.android.settings".equals(rPkg);
            if (isSettings && !isUnknownSourcesText(visible)) continue;

            java.util.ArrayDeque<AccessibilityNodeInfo> q = new java.util.ArrayDeque<>();
            q.add(root);
            int visited = 0;
            while (!q.isEmpty() && visited < 120) {
                AccessibilityNodeInfo node = q.poll();
                if (node == null) continue;
                visited++;
                if (node.isEnabled() && node.isVisibleToUser()) {
                    if (isSettings) {
                        if (node.isCheckable() && !node.isChecked()) {
                            OtaNodeCandidate c = new OtaNodeCandidate(node, true, 90);
                            if (best == null || c.score > best.score) best = c;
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
        }
        return best;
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
                    || lbl.contains("done") || "aç".equals(lbl) || "open".equals(lbl)) {
                return 0;
            }
        }
        if (lbl.length() <= 32) {
            if ("güncelle".equals(lbl) || "guncelle".equals(lbl) || "update".equals(lbl)
                    || "yükle".equals(lbl) || "yukle".equals(lbl) || "install".equals(lbl)
                    || "yine de yükle".equals(lbl) || "install anyway".equals(lbl)
                    || "yine de güncelle".equals(lbl)) {
                return 100;
            }
            if ("onayla".equals(lbl) || "confirm".equals(lbl)
                    || "devam".equals(lbl) || "devam et".equals(lbl) || "continue".equals(lbl)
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
        for (int depth = 0; depth < 5 && cur != null; depth++) {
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

    private static boolean isSettingsOrInstallerPackage(String pkg) {
        return pkg.equals("com.android.settings")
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
