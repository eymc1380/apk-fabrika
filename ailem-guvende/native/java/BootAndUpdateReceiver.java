package com.erhan.ailemguvende;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

/**
 * Cihaz açılışında (BOOT_COMPLETED) ve sessiz/normal APK güncellemesi sonrasında (MY_PACKAGE_REPLACED)
 * koruma servislerini ve kilit sayacını kesintisiz yeniden başlatır.
 */
public class BootAndUpdateReceiver extends BroadcastReceiver {
    public static final String ACTION_OTA_COMMIT_RESULT = "com.erhan.ailemguvende.ACTION_OTA_COMMIT_RESULT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        GuardianState st = GuardianState.get(context);

        if (ACTION_OTA_COMMIT_RESULT.equals(action)) {
            ApkUpdateManager.notifyCommitResultReceived();
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            android.util.Log.i("AilemGuvendeOTA", "ACTION_OTA_COMMIT_RESULT status=" + status + " msg=" + msg);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    ApkUpdateManager.markOwnInstallerAllowed(120_000L);
                    ApkUpdateManager.launchActivitySafely(context, confirm);
                }
                st.setLastUpdateStatus("Kurulum penceresi açıldı (erişilebilirlik açıksa 3 sn sonra otomatik onaylanır)");
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                ApkUpdateManager.markOwnInstallerAllowed(0L);
                GuardianAccessibilityService.showOtaBannerFromAnyThread(
                        context, "✅ Güncelleme Tamamlandı", "Ailem Güvende yeni sürüme geçirildi", 0xFF10B981, 2500L);
                st.setLastUpdateStatus("Güncelleme başarıyla tamamlandı");
                st.addTamperLog("OTA_TAMAM", "APK güncellemesi başarıyla uygulandı");
            } else {
                ApkUpdateManager.markOwnInstallerAllowed(0L);
                GuardianAccessibilityService.hideOtaBannerFromAnyThread();
                st.setLastUpdateStatus("Güncelleme hatası: " + (msg != null ? msg : ("kod " + status)));
                st.addTamperLog("OTA_HATA", "APK yükleme hatası: " + (msg != null ? msg : status));
            }
            Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
            upd.setPackage(context.getPackageName());
            context.sendBroadcast(upd);
            return;
        }

        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            st.setLastUpdateStatus("Yeni sürüme güncellendi ve servis yeniden başlatıldı");
            st.addTamperLog("OTA_TAMAM", "Uygulama güncellendi, koruma yeniden başlatılıyor");
        } else if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || "android.intent.action.QUICKBOOT_POWERON".equals(action)) {
            st.addTamperLog("ACILIS", "Cihaz açıldı, koruma servisi başlatılıyor");
        }

        if (st.isConfigured()) {
            GuardianAdminReceiver.applyDeviceOwnerPolicies(context);
            GuardianForegroundService.ensureRunning(context);
            if (GuardianState.ROLE_TARGET.equals(st.getRole()) && st.isScreenLocked()) {
                Intent lock = new Intent(context, LockScreenActivity.class);
                lock.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                lock.putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_SCREEN_LOCK);
                try { context.startActivity(lock); } catch (Exception ignored) { }
            }
        }
    }
}
