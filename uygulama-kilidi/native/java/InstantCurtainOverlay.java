package com.erhan.uygulamakilidi;

import android.content.Context;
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
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Sıfır-Parlama Anında Kilit Perdesi (Zero-Flash Instant Shield Curtain).
 * Kilitli bir uygulama tespit edildiği an (~3-5 ms içinde, Activity açılmadan önce)
 * ekranı opak koyu kalkanla anında örter; LockScreenActivity çizildiği anda perdeyi
 * pürüzsüzce kaldırır. Böylece kilitli uygulama arada hiç görünmez ve Samsung ekran-içi
 * parmak izi sensörü engellenmez.
 */
public class InstantCurtainOverlay {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile View overlayView = null;
    private static volatile WindowManager windowManager = null;

    private static final Runnable AUTO_SAFETY_HIDE = new Runnable() {
        @Override
        public void run() {
            hideInternal();
        }
    };

    public static void show(final Context ctx, final String appName) {
        if (ctx == null) return;
        final Context appCtx = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(appCtx)) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showInternal(appCtx, appName);
        } else {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    showInternal(appCtx, appName);
                }
            });
        }
    }

    public static void hide() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            hideInternal();
        } else {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    hideInternal();
                }
            });
        }
    }

    public static void hideAfterDelay(long delayMs) {
        MAIN.removeCallbacks(AUTO_SAFETY_HIDE);
        MAIN.postDelayed(AUTO_SAFETY_HIDE, Math.max(0L, delayMs));
    }

    private static void showInternal(Context appCtx, String appName) {
        try {
            MAIN.removeCallbacks(AUTO_SAFETY_HIDE);
            if (overlayView != null) {
                // Zaten ekrandaysa sadece emniyet zaman aşımını yenile
                MAIN.postDelayed(AUTO_SAFETY_HIDE, 2200L);
                return;
            }

            WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

            int flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_SECURE
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                flags,
                PixelFormat.OPAQUE
            );
            lp.gravity = Gravity.CENTER;
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }

            View curtain = buildCurtainView(appCtx, appName);
            wm.addView(curtain, lp);
            overlayView = curtain;
            windowManager = wm;

            // Emniyet kilidi: LockScreenActivity herhangi bir sebeple açılmazsa 2.2 sn sonra perdeyi otomatik kaldır
            MAIN.postDelayed(AUTO_SAFETY_HIDE, 2200L);
        } catch (Throwable ignored) {
            hideInternal();
        }
    }

    private static void hideInternal() {
        MAIN.removeCallbacks(AUTO_SAFETY_HIDE);
        View v = overlayView;
        WindowManager wm = windowManager;
        overlayView = null;
        if (v != null && wm != null) {
            try {
                wm.removeViewImmediate(v);
            } catch (Throwable ignored) {
                try { wm.removeView(v); } catch (Throwable ignored2) {}
            }
        }
    }

    private static int dp(Context ctx, int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()
        ));
    }

    private static View buildCurtainView(Context ctx, String appName) {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#060B16"));
        root.setPadding(dp(ctx, 28), dp(ctx, 28), dp(ctx, 28), dp(ctx, 28));

        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(Color.parseColor("#111B30"));
        badgeBg.setCornerRadius(dp(ctx, 24));
        badgeBg.setStroke(dp(ctx, 2), Color.parseColor("#5522D3EE"));

        ImageView shield = new ImageView(ctx);
        shield.setImageResource(R.drawable.ic_launcher_foreground);
        shield.setBackground(badgeBg);
        shield.setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14));
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(ctx, 88), dp(ctx, 88));
        shield.setLayoutParams(sLp);
        root.addView(shield);

        TextView title = new TextView(ctx);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        tLp.topMargin = dp(ctx, 16);
        title.setLayoutParams(tLp);
        title.setText((appName != null && !appName.isEmpty()) ? appName : "Uygulama Kilitli");
        title.setTextColor(Color.parseColor("#F8FAFC"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView sub = new TextView(ctx);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        subLp.topMargin = dp(ctx, 6);
        sub.setLayoutParams(subLp);
        sub.setText("Parmak izi kilidi açılıyor...");
        sub.setTextColor(Color.parseColor("#22D3EE"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(sub);

        return root;
    }
}
