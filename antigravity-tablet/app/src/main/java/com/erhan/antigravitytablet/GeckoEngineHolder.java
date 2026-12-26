package com.erhan.antigravitytablet;

import android.content.Context;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;

/**
 * Süreç başına yalnızca bir kez oluşturulan güvenli GeckoRuntime yöneticisi.
 * Oturum çerezleri, LocalStorage ve IndexedDB kalıcı profilde saklanır.
 */
public final class GeckoEngineHolder {
    private static volatile GeckoRuntime runtime;

    private GeckoEngineHolder() {}

    public static synchronized GeckoRuntime getRuntime(Context context, int fontScalePercent) {
        if (runtime == null) {
            Context appCtx = context.getApplicationContext();

            // Google OAuth ve Antigravity Remote üçüncü taraf çerez/WebSocket akışlarının engellenmemesi için
            // içerik engelleme çerez kısıtlaması devre dışı bırakılır.
            ContentBlocking.Settings contentBlocking = new ContentBlocking.Settings.Builder()
                .antiTracking(ContentBlocking.AntiTracking.NONE)
                .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_ALL)
                .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
                .build();

            GeckoRuntimeSettings.Builder settingsBuilder = new GeckoRuntimeSettings.Builder()
                .javaScriptEnabled(true)
                .automaticFontSizeAdjustment(false)
                .fontSizeFactor(fontScalePercent / 100.0f)
                .preferredColorScheme(GeckoRuntimeSettings.COLOR_SCHEME_SYSTEM)
                .contentBlocking(contentBlocking)
                .consoleOutput(false)
                .remoteDebuggingEnabled(false);

            runtime = GeckoRuntime.create(appCtx, settingsBuilder.build());
        }
        return runtime;
    }

    public static void applyFontScale(int fontScalePercent) {
        GeckoRuntime rt = runtime;
        if (rt != null) {
            try {
                rt.getSettings().setFontSizeFactor(fontScalePercent / 100.0f);
            } catch (Throwable ignored) {}
        }
    }
}
