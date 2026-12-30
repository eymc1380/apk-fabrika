package com.erhan.uygulamakilidi;

import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import androidx.annotation.RequiresApi;
import org.json.JSONObject;

/**
 * Android Hızlı Ayarlar Karesi (Quick Settings Tile).
 * Korumayı tek dokunuşla açar; kapatmak için parmak izi/PIN doğrulaması ister.
 */
@RequiresApi(api = Build.VERSION_CODES.N)
public class LockTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!LockStorage.isSetupComplete(this)) {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityAndCollapse(open);
            return;
        }
        boolean currentlyActive = LockStorage.isProtectionEnabled(this);
        if (currentlyActive) {
            // Korumayı kapatmadan önce mutlaka Parmak İzi / PIN sor
            Intent lockIntent = new Intent(this, LockScreenActivity.class);
            lockIntent.putExtra(LockScreenActivity.EXTRA_TARGET_PACKAGE, getPackageName());
            lockIntent.putExtra(LockScreenActivity.EXTRA_TARGET_NAME, "Uygulama Kilidi Pro");
            lockIntent.putExtra(LockScreenActivity.EXTRA_MODE, LockScreenActivity.MODE_DISABLE_PROTECTION);
            lockIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            startActivityAndCollapse(lockIntent);
        } else {
            try {
                JSONObject patch = new JSONObject();
                patch.put("protectionEnabled", true);
                LockStorage.updateSettings(this, patch);
            } catch (Throwable ignored) {}
            LockStorage.relockAllSessions();
            AppLockMonitorService.startService(this);
            AppLockMonitorService.refreshNotification(this);
            LockWidgetProvider.refreshAllWidgets(this);
            syncTileState();
        }
    }

    private void syncTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean active = LockStorage.isProtectionEnabled(this);
        int count = LockStorage.getLockedApps(this).size();
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(active ? ("Kilit (" + count + ")") : "Kilit Kapalı");
        if (Build.VERSION.SDK_INT >= 29) {
            tile.setSubtitle(active ? "Koruma aktif" : "Duraklatıldı");
        }
        tile.updateTile();
    }
}
