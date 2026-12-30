package com.erhan.uygulamakilidi;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import androidx.core.app.NotificationCompat;

/**
 * Ekran Kapanınca Yeniden Kilitleme ve Uyumlu Motor (Kullanım Erişimi) Servisi.
 * Pil Dostu Kuralı: Ekran kapalıyken polling %100 durur (Derin Uyku bozulmaz).
 * Erişilebilirlik Servisi aktifken polling otomatik uykuda kalır.
 */
public class AppLockMonitorService extends Service {
    public static final String CHANNEL_ID = "uygulama_kilidi_guard";
    private static final int NOTIF_ID = 4401;
    private static final long POLL_INTERVAL_MS = 450L;

    private static volatile AppLockMonitorService instance;

    private HandlerThread workerThread;
    private Handler workerHandler;
    private volatile boolean screenOn = true;
    private volatile boolean running = false;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                screenOn = false;
                // Ekran kapandığında tüm kilit açma oturumlarını anında temizle
                LockStorage.relockAllSessions();
                stopPolling();
            } else if (Intent.ACTION_SCREEN_ON.equals(act) || Intent.ACTION_USER_PRESENT.equals(act)) {
                screenOn = true;
                scheduleNextPollIfNeeded();
            }
        }
    };

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!running || !screenOn) return;
            // Turbo Erişilebilirlik Servisi açıksa polling'e hiç gerek yok (sıfır CPU)
            if (AppLockAccessibilityService.isRunning()) {
                workerHandler.postDelayed(this, 3000L);
                return;
            }
            if (!LockStorage.isProtectionEnabled(AppLockMonitorService.this)
                || LockStorage.getLockedApps(AppLockMonitorService.this).isEmpty()
                || !hasUsageStatsPermission(AppLockMonitorService.this)) {
                workerHandler.postDelayed(this, 2500L);
                return;
            }
            try {
                String topPkg = queryForegroundPackage();
                if (topPkg != null && !topPkg.isEmpty()) {
                    LockEngine.onForegroundPackageChanged(AppLockMonitorService.this, topPkg);
                }
            } catch (Throwable ignored) {}
            if (running && screenOn) {
                workerHandler.postDelayed(this, POLL_INTERVAL_MS);
            }
        }
    };

    public static void startService(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), AppLockMonitorService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.getApplicationContext().startForegroundService(i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static void refreshNotification(Context ctx) {
        AppLockMonitorService svc = instance;
        if (svc != null) {
            svc.updateForegroundNotification();
        }
    }

    public static boolean hasUsageStatsPermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode = Build.VERSION.SDK_INT >= 29
                ? appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName())
                : appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        running = true;

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        screenOn = pm == null || pm.isInteractive();

        workerThread = new HandlerThread("AppLockMonitor");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());

        createChannel();
        startForeground(NOTIF_ID, buildNotification());

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, f);
            }
        } catch (Throwable ignored) {}

        scheduleNextPollIfNeeded();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        updateForegroundNotification();
        scheduleNextPollIfNeeded();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        stopPolling();
        try { unregisterReceiver(screenReceiver); } catch (Throwable ignored) {}
        if (workerThread != null) try { workerThread.quitSafely(); } catch (Throwable ignored) {}
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void scheduleNextPollIfNeeded() {
        if (!running || !screenOn || workerHandler == null) return;
        workerHandler.removeCallbacks(pollTask);
        workerHandler.postDelayed(pollTask, POLL_INTERVAL_MS);
    }

    private void stopPolling() {
        if (workerHandler != null) {
            workerHandler.removeCallbacks(pollTask);
        }
    }

    private String queryForegroundPackage() {
        UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        if (usm == null) return null;
        long now = System.currentTimeMillis();
        UsageEvents events = usm.queryEvents(now - 6000L, now);
        if (events == null) return null;
        UsageEvents.Event ev = new UsageEvents.Event();
        String lastResumed = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(ev);
            int type = ev.getEventType();
            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND || type == 1 /* ACTIVITY_RESUMED */) {
                if (ev.getPackageName() != null) {
                    lastResumed = ev.getPackageName();
                }
            }
        }
        return lastResumed;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                "Uygulama Kilidi Koruması",
                NotificationManager.IMPORTANCE_LOW
            );
            ch.setDescription("Kilitli uygulamalarınızı arka planda korur.");
            ch.setShowBadge(false);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification() {
        boolean active = LockStorage.isProtectionEnabled(this);
        int count = LockStorage.getLockedApps(this).size();
        String engineText = AppLockAccessibilityService.isRunning()
            ? "Turbo 0ms Motor"
            : (hasUsageStatsPermission(this) ? "Uyumlu Motor" : "İzin Bekleniyor");

        String title = active ? ("Kalkan Aktif • " + count + " Uygulama Kilitli") : "Uygulama Kilidi Duraklatıldı";
        String text = active ? (engineText + " • Parmak izi koruması hazır") : "Korumayı açmak için dokunun";

        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(
            this, 0, open,
            Build.VERSION.SDK_INT >= 23
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT
        );

        return new NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_lock)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build();
    }

    public void updateForegroundNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable ignored) {}
    }
}
