package com.erhan.adimsayar;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import org.json.JSONObject;

/** Cihaz açılışında veya uygulama güncellendiğinde 7/24 adım takip servisini otomatik başlatır. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        try {
            JSONObject settings = StepStorage.getSettings(context);
            boolean serviceEnabled = settings == null || settings.optBoolean("serviceEnabled", true);
            boolean autoStart = settings == null || settings.optBoolean("autoStartOnBoot", true);
            if (serviceEnabled && autoStart) {
                StepTrackerService.startTracker(context);
            }
        } catch (Throwable ignored) {}
    }
}
