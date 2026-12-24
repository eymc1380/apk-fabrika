package com.erhan.otosms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class BootAndTimeReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, Intent intent) {
        final Context appCtx = context.getApplicationContext();
        final PendingResult pendingResult = goAsync();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SmsScheduleEngine.scheduleAllAlarms(appCtx);
                    SmsDispatcher.dispatchDueTasks(appCtx, null);
                } catch (Exception ignored) {
                } finally {
                    try {
                        pendingResult.finish();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }
}
