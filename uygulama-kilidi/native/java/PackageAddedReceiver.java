package com.erhan.uygulamakilidi;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import org.json.JSONObject;

/**
 * Telefona yeni bir uygulama yüklendiğinde kullanıcıyı bilgilendirir veya isteğe bağlı olarak otomatik kilitler.
 */
public class PackageAddedReceiver extends BroadcastReceiver {
    private static final String CH_NEW_APP = "uygulama_kilidi_new_app";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (!Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) return;
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;

        Uri data = intent.getData();
        if (data == null) return;
        String pkg = data.getSchemeSpecificPart();
        if (pkg == null || pkg.isEmpty() || pkg.equals(context.getPackageName())) return;
        if (!LockStorage.isSetupComplete(context)) return;

        JSONObject settings = LockStorage.getSettings(context);
        boolean autoLockNew = settings.optBoolean("autoLockNewApp", false);
        boolean alertNew = settings.optBoolean("alertNewApp", true);
        String label = LockEngine.resolveAppLabel(context, pkg);

        if (autoLockNew) {
            LockStorage.toggleLockedApp(context, pkg, true);
            LockWidgetProvider.refreshAllWidgets(context);
            AppLockMonitorService.refreshNotification(context);
        }

        if (!alertNew && !autoLockNew) return;

        try {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                    CH_NEW_APP,
                    "Yeni Uygulama Uyarıları",
                    NotificationManager.IMPORTANCE_DEFAULT
                );
                nm.createNotificationChannel(ch);
            }

            Intent open = new Intent(context, MainActivity.class);
            open.putExtra("highlight_pkg", pkg);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(context, pkg.hashCode(), open, flags);

            String title = autoLockNew ? ("Yeni uygulama otomatik kilitlendi: " + label) : ("Yeni uygulama kuruldu: " + label);
            String body = autoLockNew
                ? "Uygulama Kilidi Pro yeni uygulamayı korumaya aldı."
                : "Kilitlemek için dokunun ve Uygulama Kilidi Pro'yu açın.";

            NotificationCompat.Builder b = new NotificationCompat.Builder(context, CH_NEW_APP)
                .setSmallIcon(R.drawable.ic_stat_lock)
                .setContentTitle(title)
                .setContentText(body)
                .setAutoCancel(true)
                .setContentIntent(pi);

            nm.notify((int) (System.currentTimeMillis() & 0x7FFF) + 6000, b.build());
        } catch (Throwable ignored) {}
    }
}
