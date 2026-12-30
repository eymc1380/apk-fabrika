package com.erhan.uygulamakilidi;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Cihaz yeniden başlatıldığında veya uygulama güncellendiğinde koruma servisini yeniden başlatır.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String act = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(act)
            || "android.intent.action.QUICKBOOT_POWERON".equals(act)
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)) {
            if (LockStorage.isSetupComplete(context)) {
                AppLockMonitorService.startService(context);
                LockWidgetProvider.refreshAllWidgets(context);
            }
        }
    }
}
