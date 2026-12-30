package com.erhan.uygulamakilidi;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

/**
 * Turbo Anında Kilit Motoru (Erişilebilirlik Servisi).
 * Tamamen olay güdümlüdür (0 ms tepki, sıfır polling, sıfır pil tüketimi).
 * canRetrieveWindowContent="false" olduğu için ekran içeriğini asla okumaz.
 */
public class AppLockAccessibilityService extends AccessibilityService {
    private static volatile boolean connected = false;

    public static boolean isRunning() {
        return connected;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
        AppLockMonitorService.refreshNotification(this);
        LockWidgetProvider.refreshAllWidgets(this);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        int type = event.getEventType();
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            && type != AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (pkg.isEmpty()) return;

        LockEngine.onForegroundPackageChanged(this, pkg);
    }

    @Override
    public void onInterrupt() {
        // Olay güdümlü modda kesinti gerekmez
    }

    @Override
    public void onDestroy() {
        connected = false;
        super.onDestroy();
    }
}
