package com.erhan.adimsayar;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Adım Sayar Pro — Ana Ekran Kompakt (4x1) Hızlı Sayaç & Kronometre Widget'ı.
 */
public class StepCompactWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateAllWidgets(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (context == null || intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (StepWidgetProvider.ACTION_WIDGET_REFRESH.equals(act)) {
            StepTrackerService.sendAction(context, StepTrackerService.ACTION_REFRESH);
            updateAllWidgets(context);
        } else if (StepWidgetProvider.ACTION_WIDGET_TOGGLE_SW.equals(act)) {
            StepTrackerService.sendAction(context, StepTrackerService.ACTION_SW_TOGGLE);
        }
    }

    public static void updateAllWidgets(Context ctx) {
        try {
            Context appCtx = ctx.getApplicationContext();
            AppWidgetManager awm = AppWidgetManager.getInstance(appCtx);
            ComponentName cn = new ComponentName(appCtx, StepCompactWidgetProvider.class);
            int[] ids = awm.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;

            int steps = 0;
            double km = 0.0;
            int goal = 10000;
            int bestSteps = 0;
            double bestKm = 0.0;
            int prevRec = 0;
            boolean swRunning = false;
            long swMs = 0L;

            synchronized (StepStorage.getLock()) {
                JSONObject st = StepStorage.loadStateObject(appCtx);
                StepStorage.rolloverDayIfNeededLocked(st);
                StepStorage.recomputeRecordsLocked(st);
                JSONObject settings = st.optJSONObject("settings");
                JSONObject today = st.optJSONObject("today");
                JSONObject records = st.optJSONObject("records");
                JSONObject sw = st.optJSONObject("stopwatch");
                double stride = StepStorage.computeStrideCm(settings);

                goal = Math.max(500, settings.optInt("dailyGoal", 10000));
                steps = today.optInt("steps", 0);
                km = StepStorage.stepsToKm(steps, stride);
                prevRec = today.optInt("dayStartRecordSteps", 0);
                bestSteps = records.optInt("bestDaySteps", 0);
                bestKm = records.optDouble("bestDayKm", 0.0);
                swRunning = sw != null && sw.optBoolean("running", false);
                swMs = StepTrackerService.computeStopwatchElapsedMsLocked(sw, System.currentTimeMillis());
            }

            String kmStr = String.format(new Locale("tr", "TR"), "%.2f km", km);
            String bestKmStr = String.format(new Locale("tr", "TR"), "%.1f km", bestKm);
            String subLine;
            if (prevRec > 0) {
                if (steps > prevRec) {
                    subLine = "🔥 YENİ REKOR! (+" + StepTrackerService.formatInt(steps - prevRec) + " adım)";
                } else {
                    subLine = "🏆 Rekora " + StepTrackerService.formatInt((prevRec + 1) - steps) + " adım • Rekor " + bestKmStr;
                }
            } else {
                int pct = Math.min(100, (int) Math.round((steps * 100.0) / goal));
                subLine = "🎯 Hedef %" + pct + " • Rekor " + StepTrackerService.formatInt(bestSteps) + " (" + bestKmStr + ")";
            }

            String swLabel = (swRunning ? "⏸ " : "▶ ") + StepTrackerService.formatDurationShort(swMs);

            int layoutId = appCtx.getResources().getIdentifier("widget_step_compact", "layout", appCtx.getPackageName());
            if (layoutId == 0) return;
            RemoteViews views = new RemoteViews(appCtx.getPackageName(), layoutId);

            int idRoot = appCtx.getResources().getIdentifier("wc_root", "id", appCtx.getPackageName());
            int idSteps = appCtx.getResources().getIdentifier("wc_steps", "id", appCtx.getPackageName());
            int idKm = appCtx.getResources().getIdentifier("wc_km", "id", appCtx.getPackageName());
            int idSub = appCtx.getResources().getIdentifier("wc_sub", "id", appCtx.getPackageName());
            int idBtnSw = appCtx.getResources().getIdentifier("wc_btn_sw", "id", appCtx.getPackageName());
            int idBtnRef = appCtx.getResources().getIdentifier("wc_btn_refresh", "id", appCtx.getPackageName());

            if (idSteps != 0) views.setTextViewText(idSteps, StepTrackerService.formatInt(steps));
            if (idKm != 0) views.setTextViewText(idKm, kmStr);
            if (idSub != 0) views.setTextViewText(idSub, subLine);
            if (idBtnSw != 0) views.setTextViewText(idBtnSw, swLabel);

            Intent openIntent = new Intent(appCtx, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(appCtx, 9201, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idRoot != 0) views.setOnClickPendingIntent(idRoot, openPi);

            Intent swIntent = new Intent(appCtx, StepCompactWidgetProvider.class);
            swIntent.setAction(StepWidgetProvider.ACTION_WIDGET_TOGGLE_SW);
            PendingIntent swPi = PendingIntent.getBroadcast(appCtx, 9202, swIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnSw != 0) views.setOnClickPendingIntent(idBtnSw, swPi);

            Intent refIntent = new Intent(appCtx, StepCompactWidgetProvider.class);
            refIntent.setAction(StepWidgetProvider.ACTION_WIDGET_REFRESH);
            PendingIntent refPi = PendingIntent.getBroadcast(appCtx, 9203, refIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnRef != 0) views.setOnClickPendingIntent(idBtnRef, refPi);

            for (int id : ids) {
                awm.updateAppWidget(id, views);
            }
        } catch (Throwable ignored) {}
    }
}
