package com.erhan.ailemguvende;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Gerçek zamanlı Erişilebilirlik Servisi:
 * 1) Tam ekran kilidi veya uyku saati aktifken muaf (beyaz liste) dışı uygulamalara geçişi anında engeller.
 * 2) Şifreli uygulamalara girildiğinde uygulama şifre ekranını açar.
 * 3) Cihaz Yöneticisi, Erişilebilirlik veya Ailem Güvende kaldırma / zorla durdurma ekranları açıldığında
 *    geri atıp Yönetici Koruma Perdesi (MODE_TAMPER_GATE) çıkarır.
 */
public class GuardianAccessibilityService extends AccessibilityService {
    private static volatile boolean serviceConnected = false;

    public static boolean isServiceConnected() {
        return serviceConnected;
    }

    private long lastEnforceMs = 0L;
    private String lastPkg = "";
    private Set<String> cachedLaunchers;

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
        if (!st.isConfigured() || !GuardianState.ROLE_TARGET.equals(st.getRole())) return;

        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (pkg.isEmpty() || getPackageName().equals(pkg)) return;

        if (isInputMethodPackage(pkg)) return;

        // Eğer kullanıcı ana ekrana (launcher) döndüyse tek seferlik uygulama kilidi açma oturumunu sıfırla
        if (!pkg.equals(lastPkg)) {
            if (isLauncherPackage(pkg) && !st.getActiveSessionUnlockedPkg().isEmpty()) {
                st.clearSessionAppUnlock();
            }
            lastPkg = pkg;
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
            if (st.isWhitelisted(pkg) || "com.android.systemui".equals(pkg)) {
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
        boolean mentionsUs = text.contains("ailem güvende")
                || text.contains("ailem guvende")
                || text.contains("com.erhan.ailemguvende");

        // Paket Yükleyici / Kaldırma Onayı
        if (pkg.contains("packageinstaller") || pkg.contains("uninstall")) {
            if (ApkUpdateManager.isOwnInstallerWindowAllowed()
                    && !text.contains("kaldır")
                    && !text.contains("uninstall")
                    && !text.contains("sil")) {
                return false;
            }
            if (mentionsUs || text.contains("kaldır") || text.contains("uninstall")) {
                return true;
            }
        }

        // Cihaz Yöneticisi ekranları (henüz aktif değilse etkinleştirmeye izin ver; aktifse kapatmayı engelle)
        if ((c.contains("deviceadmin")
                || text.contains("cihaz yönetici")
                || text.contains("cihaz yönetim")
                || text.contains("device admin"))
                && GuardianAdminReceiver.isAdminActive(this)) {
            return true;
        }

        // Bizim uygulamanın Uygulama Bilgileri veya Erişilebilirlik sayfası
        if (mentionsUs) {
            if (text.contains("kaldır") || text.contains("uninstall")
                    || text.contains("zorla durdur") || text.contains("force stop")
                    || text.contains("devre dışı") || text.contains("disable")
                    || text.contains("erişilebilirlik") || text.contains("accessibility")
                    || text.contains("depolama") || text.contains("verileri temizle")
                    || text.contains("clear storage") || text.contains("clear data")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSettingsOrInstallerPackage(String pkg) {
        return pkg.equals("com.android.settings")
                || pkg.contains("packageinstaller")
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
