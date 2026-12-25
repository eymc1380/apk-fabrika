package com.erhan.pildoktoru;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.Locale;
import org.json.JSONObject;

/**
 * Diğer uygulamaların üzerinde sürüklenebilir canlı pil/şarj mini HUD göstergesi
 * (SYSTEM_ALERT_WINDOW izniyle çalışır).
 */
public final class FloatingHudManager {
    private static final String PREFS = "pil_hud_prefs";
    private final Context ctx;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View hudView;
    private TextView primaryText;
    private TextView secondaryText;
    private GradientDrawable bgDrawable;
    private WindowManager.LayoutParams params;
    private boolean attached = false;

    public FloatingHudManager(Context context) {
        this.ctx = context.getApplicationContext();
    }

    public static boolean canDraw(Context ctx) {
        if (Build.VERSION.SDK_INT >= 23) {
            return Settings.canDrawOverlays(ctx);
        }
        return true;
    }

    public boolean isAttached() {
        return attached;
    }

    public void show() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (attached || !canDraw(ctx)) return;
                try {
                    wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    if (wm == null) return;

                    float d = ctx.getResources().getDisplayMetrics().density;
                    LinearLayout box = new LinearLayout(ctx);
                    box.setOrientation(LinearLayout.VERTICAL);
                    int padH = Math.round(11 * d);
                    int padV = Math.round(6 * d);
                    box.setPadding(padH, padV, padH, padV);

                    bgDrawable = new GradientDrawable();
                    bgDrawable.setColor(0xE60B1528);
                    bgDrawable.setCornerRadius(14 * d);
                    bgDrawable.setStroke(Math.max(1, Math.round(1.2f * d)), 0xCC10B981);
                    box.setBackground(bgDrawable);

                    primaryText = new TextView(ctx);
                    primaryText.setTextColor(Color.parseColor("#F8FAFC"));
                    primaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                    primaryText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    primaryText.setText("⚡ --%  --W");

                    secondaryText = new TextView(ctx);
                    secondaryText.setTextColor(Color.parseColor("#94A3B8"));
                    secondaryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
                    secondaryText.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
                    secondaryText.setText("--mA • --°C • --V");

                    box.addView(primaryText);
                    box.addView(secondaryText);

                    int type = Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;

                    params = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        type,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                        PixelFormat.TRANSLUCENT
                    );
                    params.gravity = Gravity.TOP | Gravity.START;
                    SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                    params.x = sp.getInt("x", Math.round(14 * d));
                    params.y = sp.getInt("y", Math.round(90 * d));

                    box.setOnTouchListener(new View.OnTouchListener() {
                        private int initX, initY;
                        private float touchX, touchY;
                        private long downTs;
                        private boolean moved;

                        @Override
                        public boolean onTouch(View v, MotionEvent ev) {
                            if (params == null || wm == null) return false;
                            switch (ev.getAction()) {
                                case MotionEvent.ACTION_DOWN:
                                    initX = params.x;
                                    initY = params.y;
                                    touchX = ev.getRawX();
                                    touchY = ev.getRawY();
                                    downTs = System.currentTimeMillis();
                                    moved = false;
                                    return true;
                                case MotionEvent.ACTION_MOVE:
                                    int dx = Math.round(ev.getRawX() - touchX);
                                    int dy = Math.round(ev.getRawY() - touchY);
                                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                                    params.x = Math.max(0, initX + dx);
                                    params.y = Math.max(0, initY + dy);
                                    try { wm.updateViewLayout(hudView, params); } catch (Throwable ignored) {}
                                    return true;
                                case MotionEvent.ACTION_UP:
                                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                                        .edit().putInt("x", params.x).putInt("y", params.y).apply();
                                    if (!moved && (System.currentTimeMillis() - downTs) < 350) {
                                        try {
                                            Intent launch = new Intent(ctx, MainActivity.class);
                                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                                            ctx.startActivity(launch);
                                        } catch (Throwable ignored) {}
                                    }
                                    return true;
                            }
                            return false;
                        }
                    });

                    hudView = box;
                    wm.addView(hudView, params);
                    attached = true;
                } catch (Throwable ignored) {
                    attached = false;
                }
            }
        });
    }

    public void hide() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!attached || hudView == null || wm == null) return;
                try {
                    wm.removeView(hudView);
                } catch (Throwable ignored) {}
                hudView = null;
                primaryText = null;
                secondaryText = null;
                attached = false;
            }
        });
    }

    public void update(final JSONObject snap) {
        if (!attached || snap == null) return;
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!attached || primaryText == null || secondaryText == null) return;
                try {
                    double pct = snap.optDouble("level", 0);
                    boolean chg = snap.optBoolean("isCharging", false);
                    boolean full = snap.optBoolean("isFull", false);
                    double powerW = snap.isNull("powerW") ? Double.NaN : snap.optDouble("powerW", Double.NaN);
                    double curMa = snap.isNull("currentMa") ? Double.NaN : snap.optDouble("currentMa", Double.NaN);
                    double tempC = snap.optDouble("tempC", 0);
                    int voltMv = snap.optInt("voltageMv", 0);

                    String icon = full ? "✓" : (chg ? "⚡" : "🔋");
                    String wStr = Double.isNaN(powerW) ? "--W" : String.format(Locale.US, "%+.1fW", powerW);
                    String maStr = Double.isNaN(curMa) ? "--mA" : String.format(Locale.US, "%+.0fmA", curMa);
                    String vStr = voltMv > 0 ? String.format(Locale.US, "%.2fV", voltMv / 1000.0) : "--V";

                    primaryText.setText(String.format(Locale.US, "%s %.0f%%  %s", icon, pct, wStr));
                    secondaryText.setText(String.format(Locale.US, "%s • %.1f°C • %s", maStr, tempC, vStr));

                    if (bgDrawable != null) {
                        int strokeColor;
                        if (tempC >= 42.0) strokeColor = 0xEEEF4444; // Kırmızı: sıcak
                        else if (chg) strokeColor = 0xEE10B981;      // Yeşil: şarj
                        else if (pct <= 20) strokeColor = 0xEEF59E0B;// Amber: düşük pil
                        else strokeColor = 0xCC38BDF8;               // Mavi: normal
                        float d = ctx.getResources().getDisplayMetrics().density;
                        bgDrawable.setStroke(Math.max(1, Math.round(1.2f * d)), strokeColor);
                    }
                } catch (Throwable ignored) {}
            }
        });
    }
}
