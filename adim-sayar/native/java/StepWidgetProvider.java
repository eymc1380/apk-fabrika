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
 * Adım Sayar Pro — Ana Ekran Büyük (4x2) Canlı Sayaç, KM, Rekor ve Kronometre Widget'ı.
 */
public class StepWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_WIDGET_REFRESH = "com.erhan.adimsayar.WIDGET_REFRESH";
    public static final String ACTION_WIDGET_TOGGLE_SW = "com.erhan.adimsayar.WIDGET_TOGGLE_SW";
    public static final String ACTION_WIDGET_RESET_SW = "com.erhan.adimsayar.WIDGET_RESET_SW";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateAllWidgets(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (context == null || intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (ACTION_WIDGET_REFRESH.equals(act)) {
            StepTrackerService.sendAction(context, StepTrackerService.ACTION_REFRESH);
            updateAllWidgets(context);
        } else if (ACTION_WIDGET_TOGGLE_SW.equals(act)) {
            StepTrackerService.sendAction(context, StepTrackerService.ACTION_SW_TOGGLE);
        } else if (ACTION_WIDGET_RESET_SW.equals(act)) {
            StepTrackerService.sendAction(context, StepTrackerService.ACTION_SW_SAVE_RESET);
        }
    }

    public static void updateAllWidgets(Context ctx) {
        try {
            Context appCtx = ctx.getApplicationContext();
            AppWidgetManager awm = AppWidgetManager.getInstance(appCtx);
            ComponentName cn = new ComponentName(appCtx, StepWidgetProvider.class);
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

            int pct = Math.min(100, (int) Math.round((steps * 100.0) / goal));
            String kmStr = String.format(new Locale("tr", "TR"), "%.2f km", km);
            String bestKmStr = String.format(new Locale("tr", "TR"), "%.2f km", bestKm);

            String recordLine;
            String remainingLine;
            if (prevRec > 0) {
                if (steps > prevRec) {
                    recordLine = "🔥 YENİ REKOR: " + StepTrackerService.formatInt(steps) + " (" + kmStr + ")";
                    remainingLine = "+" + StepTrackerService.formatInt(steps - prevRec) + " üstünde";
                } else {
                    recordLine = "🏆 Rekor: " + StepTrackerService.formatInt(bestSteps) + " (" + bestKmStr + ")";
                    remainingLine = "Kalan: " + StepTrackerService.formatInt((prevRec + 1) - steps);
                }
            } else {
                recordLine = "🏆 Rekor: " + StepTrackerService.formatInt(bestSteps) + " (" + bestKmStr + ")";
                remainingLine = "Hedefe: " + StepTrackerService.formatInt(Math.max(0, goal - steps));
            }

            String swLabel = (swRunning ? "⏸ " : "▶ ") + StepTrackerService.formatDurationShort(swMs);

            int layoutId = appCtx.getResources().getIdentifier("widget_step_pro", "layout", appCtx.getPackageName());
            if (layoutId == 0) return;
            RemoteViews views = new RemoteViews(appCtx.getPackageName(), layoutId);

            int idRoot = appCtx.getResources().getIdentifier("widget_root", "id", appCtx.getPackageName());
            int idSteps = appCtx.getResources().getIdentifier("w_steps", "id", appCtx.getPackageName());
            int idKmGoal = appCtx.getResources().getIdentifier("w_km_goal", "id", appCtx.getPackageName());
            int idProg = appCtx.getResources().getIdentifier("w_progress", "id", appCtx.getPackageName());
            int idRec = appCtx.getResources().getIdentifier("w_record_line", "id", appCtx.getPackageName());
            int idRem = appCtx.getResources().getIdentifier("w_remaining_line", "id", appCtx.getPackageName());
            int idBtnSw = appCtx.getResources().getIdentifier("w_btn_sw", "id", appCtx.getPackageName());
            int idBtnRef = appCtx.getResources().getIdentifier("w_btn_refresh", "id", appCtx.getPackageName());

            if (idSteps != 0) views.setTextViewText(idSteps, StepTrackerService.formatInt(steps));
            if (idKmGoal != 0) views.setTextViewText(idKmGoal, kmStr + " • Hedef %" + pct);
            if (idProg != 0) views.setProgressBar(idProg, 100, pct, false);
            if (idRec != 0) views.setTextViewText(idRec, recordLine);
            if (idRem != 0) views.setTextViewText(idRem, remainingLine);
            if (idBtnSw != 0) views.setTextViewText(idBtnSw, swLabel);

            Intent openIntent = new Intent(appCtx, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(appCtx, 9101, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idRoot != 0) views.setOnClickPendingIntent(idRoot, openPi);

            Intent swIntent = new Intent(appCtx, StepWidgetProvider.class);
            swIntent.setAction(ACTION_WIDGET_TOGGLE_SW);
            PendingIntent swPi = PendingIntent.getBroadcast(appCtx, 9102, swIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnSw != 0) views.setOnClickPendingIntent(idBtnSw, swPi);

            Intent refIntent = new Intent(appCtx, StepWidgetProvider.class);
            refIntent.setAction(ACTION_WIDGET_REFRESH);
            PendingIntent refPi = PendingIntent.getBroadcast(appCtx, 9103, refIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            if (idBtnRef != 0) views.setOnClickPendingIntent(idBtnRef, refPi);

            for (int id : ids) {
                awm.updateAppWidget(id, views);
            }
        } catch (Throwable ignored) {}
    }
}
