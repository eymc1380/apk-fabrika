package com.erhan.kupurkasa;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.widget.RemoteViews;
import org.json.JSONObject;

public class KupurWidgetProvider extends AppWidgetProvider {
    public static final String ACTION_REFRESH_WIDGET = "com.erhan.kupurkasa.ACTION_REFRESH_WIDGET";

    private static final int[] ROW_IDS = new int[]{
        R.id.row_200, R.id.row_100, R.id.row_50, R.id.row_20, R.id.row_10, R.id.row_5
    };
    private static final int[] LABEL_IDS = new int[]{
        R.id.label_200, R.id.label_100, R.id.label_50, R.id.label_20, R.id.label_10, R.id.label_5
    };
    private static final int[] COUNT_IDS = new int[]{
        R.id.count_200, R.id.count_100, R.id.count_50, R.id.count_20, R.id.count_10, R.id.count_5
    };
    private static final int[] TOTAL_IDS = new int[]{
        R.id.total_200, R.id.total_100, R.id.total_50, R.id.total_20, R.id.total_10, R.id.total_5
    };

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (appWidgetIds == null) return;
        for (int appWidgetId : appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_REFRESH_WIDGET.equals(intent.getAction())) {
            updateAllWidgets(context);
        }
    }

    public static void updateAllWidgets(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            ComponentName component = new ComponentName(context, KupurWidgetProvider.class);
            int[] ids = manager.getAppWidgetIds(component);
            if (ids != null && ids.length > 0) {
                for (int id : ids) {
                    updateAppWidget(context, manager, id);
                }
            }
        } catch (Exception e) {
            // Widget henüz eklenmemiş olabilir
        }
    }

    public static void updateAppWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        try {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_kupur);

            String rawJson = KasaStorage.loadData(context);
            JSONObject root = new JSONObject(rawJson);
            JSONObject counts = root.optJSONObject("counts");
            if (counts == null) counts = new JSONObject();

            String theme = root.optString("widgetTheme", "note");
            String updatedAt = root.optString("updatedAt", "");

            applyTheme(views, theme);

            // Saat bilgisini kısalt (varsa HH:mm göster)
            String shortTime = "--:--";
            if (updatedAt != null && !updatedAt.trim().isEmpty()) {
                String trimmed = updatedAt.trim();
                int spaceIdx = trimmed.lastIndexOf(' ');
                shortTime = (spaceIdx >= 0 && spaceIdx + 1 < trimmed.length())
                    ? trimmed.substring(spaceIdx + 1)
                    : trimmed;
            }
            views.setTextViewText(R.id.widget_updated, shortTime);

            long grandTotal = 0L;
            long totalPieces = 0L;

            for (int i = 0; i < KasaStorage.DENOMS.length; i++) {
                int denom = KasaStorage.DENOMS[i];
                long count = Math.max(0L, counts.optLong(String.valueOf(denom), 0L));
                long subtotal = count * (long) denom;
                grandTotal += subtotal;
                totalPieces += count;

                views.setTextViewText(LABEL_IDS[i], denom + " ₺");
                views.setTextViewText(COUNT_IDS[i], "× " + KasaStorage.formatTr(count));
                views.setTextViewText(TOTAL_IDS[i], KasaStorage.formatTr(subtotal) + " ₺");

                // Her satıra tıklayınca ilgili küpür seçili açılsın
                views.setOnClickPendingIntent(ROW_IDS[i], createOpenAppIntent(context, denom));
            }

            String totalLabel = totalPieces > 0
                ? "TOPLAM (" + KasaStorage.formatTr(totalPieces) + " ad.)"
                : "GENEL TOPLAM";
            views.setTextViewText(R.id.widget_total_label, totalLabel);
            views.setTextViewText(R.id.widget_grand_total, KasaStorage.formatTr(grandTotal) + " ₺");

            // Widget başlığı veya alt kısma tıklayınca uygulamayı aç
            PendingIntent openMain = createOpenAppIntent(context, 0);
            views.setOnClickPendingIntent(R.id.widget_root, openMain);
            views.setOnClickPendingIntent(R.id.widget_header, openMain);
            views.setOnClickPendingIntent(R.id.widget_footer, openMain);

            manager.updateAppWidget(appWidgetId, views);
        } catch (Exception e) {
            // RemoteViews hatasını yut
        }
    }

    private static PendingIntent createOpenAppIntent(Context context, int denom) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setAction(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("kupurkasa://open/" + denom));
        if (denom > 0) {
            intent.putExtra("selected_denom", denom);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);

        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(context, 1000 + denom, intent, flags);
    }

    private static void applyTheme(RemoteViews views, String theme) {
        int bgRes;
        int pillRes;
        int titleColor;
        int mutedColor;
        int countColor;
        int totalColor;
        int grandTotalColor;
        int dividerTopColor;
        int dividerBottomColor;
        int[] denomColors;

        if ("dark".equals(theme)) {
            bgRes = R.drawable.widget_bg_dark;
            pillRes = R.drawable.widget_pill_dark;
            titleColor = Color.parseColor("#F8FAFC");
            mutedColor = Color.parseColor("#94A3B8");
            countColor = Color.parseColor("#CBD5E1");
            totalColor = Color.parseColor("#F8FAFC");
            grandTotalColor = Color.parseColor("#34D399");
            dividerTopColor = Color.parseColor("#334155");
            dividerBottomColor = Color.parseColor("#475569");
            denomColors = new int[]{
                Color.parseColor("#C084FC"), // 200
                Color.parseColor("#60A5FA"), // 100
                Color.parseColor("#FB923C"), // 50
                Color.parseColor("#4ADE80"), // 20
                Color.parseColor("#FB7185"), // 10
                Color.parseColor("#FBBF24")  // 5
            };
            views.setTextColor(R.id.widget_action_pill, Color.parseColor("#34D399"));
        } else if ("light".equals(theme)) {
            bgRes = R.drawable.widget_bg_light;
            pillRes = R.drawable.widget_pill_light;
            titleColor = Color.parseColor("#0F172A");
            mutedColor = Color.parseColor("#64748B");
            countColor = Color.parseColor("#475569");
            totalColor = Color.parseColor("#0F172A");
            grandTotalColor = Color.parseColor("#059669");
            dividerTopColor = Color.parseColor("#E2E8F0");
            dividerBottomColor = Color.parseColor("#CBD5E1");
            denomColors = new int[]{
                Color.parseColor("#7E22CE"), // 200
                Color.parseColor("#1D4ED8"), // 100
                Color.parseColor("#C2410C"), // 50
                Color.parseColor("#15803D"), // 20
                Color.parseColor("#BE123C"), // 10
                Color.parseColor("#B45309")  // 5
            };
            views.setTextColor(R.id.widget_action_pill, Color.parseColor("#059669"));
        } else {
            // Varsayılan: Not Sarısı (Samsung One UI not görünümü)
            bgRes = R.drawable.widget_bg_note;
            pillRes = R.drawable.widget_pill_note;
            titleColor = Color.parseColor("#1C1917");
            mutedColor = Color.parseColor("#78350F");
            countColor = Color.parseColor("#44403C");
            totalColor = Color.parseColor("#1C1917");
            grandTotalColor = Color.parseColor("#1C1917");
            dividerTopColor = Color.parseColor("#3378350F");
            dividerBottomColor = Color.parseColor("#5978350F");
            denomColors = new int[]{
                Color.parseColor("#581C87"), // 200
                Color.parseColor("#1E3A8A"), // 100
                Color.parseColor("#9A3412"), // 50
                Color.parseColor("#14532D"), // 20
                Color.parseColor("#9F1239"), // 10
                Color.parseColor("#78350F")  // 5
            };
            views.setTextColor(R.id.widget_action_pill, Color.parseColor("#78350F"));
        }

        views.setInt(R.id.widget_root, "setBackgroundResource", bgRes);
        views.setInt(R.id.widget_action_pill, "setBackgroundResource", pillRes);
        views.setInt(R.id.widget_divider_top, "setBackgroundColor", dividerTopColor);
        views.setInt(R.id.widget_divider_bottom, "setBackgroundColor", dividerBottomColor);

        views.setTextColor(R.id.widget_title, titleColor);
        views.setTextColor(R.id.widget_updated, mutedColor);
        views.setTextColor(R.id.widget_total_label, mutedColor);
        views.setTextColor(R.id.widget_grand_total, grandTotalColor);

        for (int i = 0; i < LABEL_IDS.length; i++) {
            views.setTextColor(LABEL_IDS[i], denomColors[i]);
            views.setTextColor(COUNT_IDS[i], countColor);
            views.setTextColor(TOTAL_IDS[i], totalColor);
        }
    }
}
