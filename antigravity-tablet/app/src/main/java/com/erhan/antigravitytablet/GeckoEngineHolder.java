package com.erhan.antigravitytablet;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import org.mozilla.geckoview.ContentBlocking;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.WebExtension;

/**
 * Süreç başına yalnızca bir kez oluşturulan güvenli GeckoRuntime ve yerleşik köprü eklentisi yöneticisi.
 * Oturum çerezleri, LocalStorage ve IndexedDB kalıcı profilde saklanır.
 */
public final class GeckoEngineHolder {
    public static final String BRIDGE_EXT_ID = "bridge@antigravity.erhan.local";
    public static final String BRIDGE_NATIVE_APP = "antigravity_bridge";
    private static final String BRIDGE_ASSET_URI = "resource://android/assets/antigravity_bridge/";

    private static volatile GeckoRuntime runtime;
    private static volatile WebExtension bridgeExtension;
    private static boolean bridgeRequested = false;
    private static final List<BridgeReadyListener> pendingListeners = new ArrayList<>();

    public interface BridgeReadyListener {
        void onBridgeReady(@NonNull WebExtension extension);
    }

    private GeckoEngineHolder() {}

    public static synchronized GeckoRuntime getRuntime(Context context, int fontScalePercent) {
        if (runtime == null) {
            Context appCtx = context.getApplicationContext();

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

    public static synchronized void ensureBridgeExtension(@NonNull GeckoRuntime rt, @NonNull BridgeReadyListener listener) {
        if (bridgeExtension != null) {
            listener.onBridgeReady(bridgeExtension);
            return;
        }
        pendingListeners.add(listener);
        if (bridgeRequested) return;
        bridgeRequested = true;

        try {
            rt.getWebExtensionController()
                .ensureBuiltIn(BRIDGE_ASSET_URI, BRIDGE_EXT_ID)
                .accept(
                    ext -> {
                        if (ext == null) return;
                        List<BridgeReadyListener> toNotify;
                        synchronized (GeckoEngineHolder.class) {
                            bridgeExtension = ext;
                            toNotify = new ArrayList<>(pendingListeners);
                            pendingListeners.clear();
                        }
                        for (BridgeReadyListener l : toNotify) {
                            try { l.onBridgeReady(ext); } catch (Throwable ignored) {}
                        }
                    },
                    err -> {
                        synchronized (GeckoEngineHolder.class) {
                            bridgeRequested = false;
                            pendingListeners.clear();
                        }
                    }
                );
        } catch (Throwable ignored) {
            bridgeRequested = false;
        }
    }

    @Nullable
    public static WebExtension getBridgeExtension() {
        return bridgeExtension;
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
