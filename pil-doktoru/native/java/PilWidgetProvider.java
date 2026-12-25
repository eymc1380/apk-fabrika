package com.erhan.pildoktoru;

import android.app.ActivityManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import android.widget.Toast;
import java.util.Locale;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro — Ana Ekran Canlı Pil, Güç, Sıcaklık ve Tek-Tık RAM Temizliği Widget'ı.
 */
public class PilWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_WIDGET_REFRESH = "com.erhan.pildoktoru.WIDGET_REFRESH";
    public static final String ACTION_WIDGET_RAM_OPT = "com.erhan.pildoktoru.WIDGET_RAM_OPT";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateAllWidgets(context, null);
    }

    @Override
    public void onReceive(final Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (ACTION_WIDGET_REFRESH.equals(act)) {
            updateAllWidgets(context, null);
        } else if (ACTION_WIDGET_RAM_OPT.equals(act)) {
            final Context appCtx = context.getApplicationContext();
            Executors.newSingleThreadExecutor().execute(new Runnable() {
                @Override
                public void run() {
                    final JSONObject res = CommandCenterEngine.runSmartRamCleanup(appCtx, false, null);
                    updateAllWidgets(appCtx, null);
                    try {
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                            @Override
                            public void run() {
                                long mb = res.optLong("freedMb", 0);
                                int cnt = res.optInt("killedPackages", 0);
                                Toast.makeText(appCtx,
                                    "Pil Doktoru RAM: +" + mb + " MB boşaltıldı (" + cnt + " paket)",
                                    Toast.LENGTH_SHORT).show();
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            });
        }
    }

    public static void updateAllWidgets(Context ctx, JSONObject snap) {
        try {
            Context appCtx = ctx.getApplicationContext();
            AppWidgetManager awm = AppWidgetManager.getInstance(appCtx);
            ComponentName cn = new ComponentName(appCtx, PilWidgetProvider.class);
            int[] ids = awm.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;

            JSONObject s = snap;
            if (s == null) {
                JSONObject st = PilStorage.getSettings(appCtx);
                s = BatteryReader.readBatterySnapshot(
                    appCtx,
                    st != null ? st.optString("polarityMode", "auto") : "auto",
                    st != null && st.optBoolean("dualCell", false),
                    st != null ? st.optDouble("customDesignMah", 0.0) : 0.0
                );
            }

            double pct = s.optDouble("level", 0);
            boolean chg = s.optBoolean("isCharging", false);
            boolean full = s.optBoolean("isFull", false);
            double w = s.isNull("powerW") ? Double.NaN : s.optDouble("powerW", Double.NaN);
            double ma = s.isNull("currentMa") ? Double.NaN : s.optDouble("currentMa", Double.NaN);
            double temp = s.optDouble("tempC", 0);
            int mv = s.optInt("voltageMv", 0);

            int ramPct = 0;
            ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                if (mi.totalMem > 0) {
                    ramPct = (int) Math.round(((mi.totalMem - mi.availMem) * 100.0) / mi.totalMem);
                }
            }

            String icon = full ? "✓" : (chg ? "⚡" : "🔋");
            String pctLine = String.format(Locale.US, "%s %%%.0f", icon, pct);
            String wLine = Double.isNaN(w) ? "-- W" : String.format(Locale.US, "%+.1f W", w);
            String subLine = String.format(Locale.US, "%s • %.1f°C • %.2fV • RAM %%%d",
                Double.isNaN(ma) ? "--mA" : String.format(Locale.US, "%+.0fmA", ma),
                temp, mv / 1000.0, ramPct);

            int pkgResId = appCtx.getResources().getIdentifier("widget_pil_doktoru", "layout", appCtx.getPackageName());
            if (pkgResId == 0) return;

            RemoteViews views = new RemoteViews(appCtx.getPackageName(), pkgResId);
            int idPct = appCtx.getResources().getIdentifier("widget_pct", "id", appCtx.getPackageName());
            int idWatt = appCtx.getResources().getIdentifier("widget_watt", "id", appCtx.getPackageName());
            int idSub = appCtx.getResources().getIdentifier("widget_sub", "id", appCtx.getPackageName());
            int idRoot = appCtx.getResources().getIdentifier("widget_root", "id", appCtx.getPackageName());
            int idBtnRam = appCtx.getResources().getIdentifier("widget_btn_ram", "id", appCtx.getPackageName());
            int idBtnRef = appCtx.getResources().getIdentifier("widget_btn_refresh", "id", appCtx.getPackageName());

            if (idPct != 0) views.setTextViewText(idPct, pctLine);
            if (idWatt != 0) views.setTextViewText(idWatt, wLine);
            if (idSub != 0) views.setTextViewText(idSub, subLine);

            Intent openIntent = new Intent(appCtx, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(appCtx, 8001, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idRoot != 0) views.setOnClickPendingIntent(idRoot, openPi);

            Intent ramIntent = new Intent(appCtx, PilWidgetProvider.class);
            ramIntent.setAction(ACTION_WIDGET_RAM_OPT);
            PendingIntent ramPi = PendingIntent.getBroadcast(appCtx, 8002, ramIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnRam != 0) views.setOnClickPendingIntent(idBtnRam, ramPi);

            Intent refIntent = new Intent(appCtx, PilWidgetProvider.class);
            refIntent.setAction(ACTION_WIDGET_REFRESH);
            PendingIntent refPi = PendingIntent.getBroadcast(appCtx, 8003, refIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnRef != 0) views.setOnClickPendingIntent(idBtnRef, refPi);

            for (int id : ids) {
                awm.updateAppWidget(id, views);
            }
        } catch (Throwable ignored) {}
    }
}
