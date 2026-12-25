package com.erhan.pildoktoru;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import org.json.JSONObject;

/** Cihaz açılışında, güncellemede veya şarj takıldığında arka plan izleme servisini başlatır. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        try {
            JSONObject settings = PilStorage.getSettings(context);
            if (settings == null) return;
            boolean monitorEnabled = settings.optBoolean("monitorEnabled", true);
            boolean autoStart = settings.optBoolean("autoStartOnBoot", true);
            String act = intent.getAction();
            if (monitorEnabled && (autoStart || Intent.ACTION_POWER_CONNECTED.equals(act) || Intent.ACTION_POWER_DISCONNECTED.equals(act))) {
                PilMonitorService.startMonitor(context);
            }
        } catch (Throwable ignored) {}
    }
}
