package com.erhan.uygulamakilidi;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;
import android.widget.Toast;

/**
 * Ana Ekran 4x1 Kalkan Widget'ı — Anlık koruma durumu ve tek tıkla "Şimdi Kilitle".
 */
public class LockWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH = "com.erhan.uygulamakilidi.WIDGET_REFRESH";
    public static final String ACTION_LOCK_NOW = "com.erhan.uygulamakilidi.WIDGET_LOCK_NOW";

    public static void refreshAllWidgets(Context ctx) {
        if (ctx == null) return;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(ctx, LockWidgetProvider.class));
            if (ids != null && ids.length > 0) {
                for (int id : ids) {
                    updateSingleWidget(ctx, mgr, id);
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            updateSingleWidget(context, appWidgetManager, id);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null || intent.getAction() == null) return;
        if (ACTION_LOCK_NOW.equals(intent.getAction())) {
            LockStorage.relockAllSessions();
            Toast.makeText(context, "Tüm açık uygulama oturumları hemen kilitlendi", Toast.LENGTH_SHORT).show();
            refreshAllWidgets(context);
        } else if (ACTION_REFRESH.equals(intent.getAction())) {
            refreshAllWidgets(context);
        }
    }

    private static void updateSingleWidget(Context ctx, AppWidgetManager mgr, int appWidgetId) {
        RemoteViews views = new RemoteViews(ctx.getPackageName(), R.layout.widget_lock_shield);
        boolean active = LockStorage.isProtectionEnabled(ctx);
        int count = LockStorage.getLockedApps(ctx).size();
        String engine = AppLockAccessibilityService.isRunning() ? "Turbo 0ms" : "Uyumlu";

        views.setTextViewText(R.id.widget_title, active ? "Kalkan Aktif" : "Koruma Duraklatıldı");
        views.setTextViewText(R.id.widget_subtitle, count + " uygulama kilitli • " + engine);

        int flags = Build.VERSION.SDK_INT >= 23
            ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            : PendingIntent.FLAG_UPDATE_CURRENT;

        Intent openIntent = new Intent(ctx, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(ctx, 10, openIntent, flags);
        views.setOnClickPendingIntent(R.id.widget_root, openPi);

        Intent lockNowIntent = new Intent(ctx, LockWidgetProvider.class);
        lockNowIntent.setAction(ACTION_LOCK_NOW);
        PendingIntent lockPi = PendingIntent.getBroadcast(ctx, 11, lockNowIntent, flags);
        views.setOnClickPendingIntent(R.id.widget_btn_lock_now, lockPi);

        mgr.updateAppWidget(appWidgetId, views);
    }
}
