package com.erhan.otosms;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class SmsSchedulerService extends Service {
    public static final String CHANNEL_SERVICE = "oto_sms_service";
    public static final int NOTIFICATION_ID = 7401;
    private static final long CHECK_INTERVAL_MS = 30_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean running = false;

    private final Runnable checkLoop = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            worker.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        SmsDispatcher.dispatchDueTasks(getApplicationContext(), null);
                        updateNotification();
                    } catch (Exception ignored) {
                    }
                }
            });
            handler.postDelayed(this, CHECK_INTERVAL_MS);
        }
    };

    public static void startOrRefresh(Context ctx) {
        try {
            Intent intent = new Intent(ctx, SmsSchedulerService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(ctx, intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Exception ignored) {
        }
    }

    public static void stopService(Context ctx) {
        try {
            Intent intent = new Intent(ctx, SmsSchedulerService.class);
            ctx.stopService(intent);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Notification notification = buildNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
        } catch (Exception e) {
            try {
                startForeground(NOTIFICATION_ID, notification);
            } catch (Exception ignored) {
            }
        }

        if (!running) {
            running = true;
            handler.removeCallbacks(checkLoop);
            handler.postDelayed(checkLoop, 5_000L);
        } else {
            updateNotification();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(checkLoop);
        worker.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_SERVICE,
                "Oto SMS Arka Plan Zamanlayıcı",
                NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Uygulama kapalıyken zamanlı SMS gönderimlerini garanti eder");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIFICATION_ID, buildNotification());
            }
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification() {
        JSONObject state = SmsStorage.loadStateObject(this);
        int activeCount = SmsScheduleEngine.countActiveTasks(state);
        JSONObject nextTask = SmsScheduleEngine.findNextUpcomingTask(state);

        String title = "Oto SMS Zamanlayıcı Aktif (" + activeCount + " görev)";
        String text = "Bekleyen zamanlı SMS bulunmuyor.";
        if (nextTask != null) {
            long ts = nextTask.optLong("nextTriggerAt", 0L);
            String taskTitle = nextTask.optString("title", "Zamanlı SMS");
            String formatted = new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(new Date(ts));
            text = "Sıradaki: " + taskTitle + " • " + formatted;
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(this, 9003, openIntent, flags);

        return new NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build();
    }
}
