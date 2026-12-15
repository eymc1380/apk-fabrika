package com.erhan.ailemguvende;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.UserManager;

/**
 * Cihaz Yöneticisi (Device Admin) ve Tam Yetkili Cihaz Sahibi (Device Owner) alıcısı.
 * Normal modda kaldırmayı zorlaştırır; Device Owner modunda kaldırmayı ve ayar manipülasyonunu
 * işletim sistemi seviyesinde tamamen kilitler.
 */
public class GuardianAdminReceiver extends DeviceAdminReceiver {

    @Override
    public void onEnabled(Context context, Intent intent) {
        super.onEnabled(context, intent);
        GuardianState st = GuardianState.get(context);
        st.addTamperLog("YONETICI_AKTIF", "Cihaz Yöneticisi yetkisi etkinleştirildi");
        applyDeviceOwnerPolicies(context);
        GuardianForegroundService.ensureRunning(context);
        Intent upd = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        upd.setPackage(context.getPackageName());
        context.sendBroadcast(upd);
        Intent ui = new Intent("com.erhan.ailemguvende.ACTION_UI_REFRESH");
        ui.setPackage(context.getPackageName());
        context.sendBroadcast(ui);
    }

    @Override
    public CharSequence onDisableRequested(Context context, Intent intent) {
        GuardianState st = GuardianState.get(context);
        st.addTamperLog("YONETICI_KAPATMA_DENEME", "Cihaz Yöneticisi kapatılmaya çalışıldı!");
        if (GuardianState.ROLE_TARGET.equals(st.getRole()) && !st.isMaintenanceWindowActive()) {
            try {
                Intent i = new Intent(context, LockScreenActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                i.putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_TAMPER_GATE);
                context.startActivity(i);
            } catch (Exception ignored) { }
            return "Ailem Güvende koruması aktif! Cihaz Yöneticisi kapatma denemesi Ana Cihaza bildirildi.";
        }
        return super.onDisableRequested(context, intent);
    }

    @Override
    public void onDisabled(Context context, Intent intent) {
        super.onDisabled(context, intent);
        GuardianState.get(context).addTamperLog("YONETICI_PASIF", "UYARI: Cihaz Yöneticisi devre dışı bırakıldı!");
        Intent i = new Intent(CommandProcessor.ACTION_STATUS_UPDATED);
        i.setPackage(context.getPackageName());
        context.sendBroadcast(i);
    }

    @Override
    public void onPasswordFailed(Context context, Intent intent, android.os.UserHandle user) {
        super.onPasswordFailed(context, intent, user);
        GuardianState.get(context).addTamperLog("CIHAZ_YANLIS_SIFRE", "Cihaz kilit ekranında yanlış şifre girildi");
    }

    public static boolean isAdminActive(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isAdminActive(new ComponentName(ctx, GuardianAdminReceiver.class));
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isDeviceOwner(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            return dpm != null && dpm.isDeviceOwnerApp(ctx.getPackageName());
        } catch (Exception e) {
            return false;
        }
    }

    public static void applyDeviceOwnerPolicies(Context ctx) {
        try {
            DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
            ComponentName admin = new ComponentName(ctx, GuardianAdminReceiver.class);
            if (dpm == null || !dpm.isDeviceOwnerApp(ctx.getPackageName())) return;

            GuardianState st = GuardianState.get(ctx);
            boolean blockUninstall = st.isBlockUninstall() && GuardianState.ROLE_TARGET.equals(st.getRole()) && !st.isMaintenanceWindowActive();

            // İşletim sistemi seviyesinde kaldırma kilidi
            dpm.setUninstallBlocked(admin, ctx.getPackageName(), blockUninstall);

            if (blockUninstall) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT);
                dpm.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME);
                if (st.isBlockFactoryResetIfOwner()) {
                    dpm.addUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
                } else {
                    dpm.clearUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
                }
            } else {
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT);
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME);
                dpm.clearUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET);
            }
        } catch (Exception ignored) { }
    }
}
