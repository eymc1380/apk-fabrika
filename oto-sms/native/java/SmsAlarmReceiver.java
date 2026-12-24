package com.erhan.otosms;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class SmsAlarmReceiver extends BroadcastReceiver {
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(final Context context, final Intent intent) {
        final Context appCtx = context.getApplicationContext();
        final String taskId = intent != null ? intent.getStringExtra(SmsScheduleEngine.EXTRA_TASK_ID) : null;
        final PendingResult pendingResult = goAsync();

        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    SmsDispatcher.dispatchDueTasks(appCtx, taskId);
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
