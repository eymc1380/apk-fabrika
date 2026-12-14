package com.erhan.ailemguvende;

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
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Sürekli arka plan koruma ve çoklu bağlantı koordinatör servisi:
 * - Yerel talimat dosya yolunu (talimat.json) izler ve okur
 * - Şifreli İnternet Tüneli (ntfy / WebDAV) ve Wi-Fi LAN sunucusunu çalıştırır
 * - Saat manipülasyonuna dayanıklı kilit sayacını ilerletir
 * - Uyku saatleri, günlük uygulama kotası ve saatli otomatik APK güncellemesini yönetir
 * - Erişilebilirlik kapalıysa UsageStats yedek denetimiyle kilitleri zorlar
 */
public class GuardianForegroundService extends Service {
    public static final String CHANNEL_ID = "ailem_guvende_koruma";
    public static final int NOTIF_ID = 4107;

    private static volatile GuardianForegroundService activeInstance;

    private GuardianState state;
    private FileCommandChannel fileChannel;
    private CommandProcessor processor;
    private EncryptedTunnelClient tunnel;
    private LanLinkManager lan;
    private ScheduledExecutorService ticker;

    private volatile boolean sleepLockWasActive = false;
    private volatile long lastStatusSyncMs = 0L;
    private volatile long lastTunnelPollMs = 0L;
    private volatile String lastUsagePkg = "";
    private volatile long lastUsageTickMs = 0L;
    private volatile boolean warnedPreSleep = false;

    private final BroadcastReceiver localReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (CommandProcessor.ACTION_LOCK_STATE_CHANGED.equals(act)) {
                updateOngoingNotification();
                pushStatusEverywhereAsync(false);
            } else if (CommandProcessor.ACTION_STATUS_UPDATED.equals(act)) {
                updateOngoingNotification();
                pushStatusEverywhereAsync(false);
            } else if (CommandProcessor.ACTION_TRIGGER_OTA_NOW.equals(act)) {
                String url = intent.getStringExtra("apkUrl");
                runOtaUpdateAsync(url);
            } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                state.clearSessionAppUnlock();
            } else if (Intent.ACTION_SCREEN_ON.equals(act) || Intent.ACTION_USER_PRESENT.equals(act)) {
                if (GuardianState.ROLE_TARGET.equals(state.getRole())
                        && (state.isScreenLocked() || state.isInSleepWindowNow())) {
                    processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
                }
            }
        }
    };

    public static void ensureRunning(Context ctx) {
        try {
            Intent i = new Intent(ctx, GuardianForegroundService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Exception ignored) { }
    }

    public static GuardianForegroundService getActiveInstance() {
        return activeInstance;
    }

    public LanLinkManager getLanManager() {
        return lan;
    }

    public EncryptedTunnelClient getTunnelClient() {
        return tunnel;
    }

    public FileCommandChannel getFileChannel() {
        return fileChannel;
    }

    public CommandProcessor getCommandProcessor() {
        return processor;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        state = GuardianState.get(this);
        fileChannel = new FileCommandChannel(this);
        processor = new CommandProcessor(this, fileChannel);

        createNotificationChannel();
        startForegroundCompat();

        fileChannel.setListener((rawJson, sourcePath) -> {
            JSONObject res = processor.applySignedCommand(rawJson, "Dosya Yolu", false);
            if (res.optBoolean("ok", false)) {
                pushStatusEverywhereAsync(false);
            }
        });
        fileChannel.startWatching();

        tunnel = new EncryptedTunnelClient(this, new EncryptedTunnelClient.Callback() {
            @Override
            public void onCommandEnvelopeReceived(String rawEnvelopeJson, String channelName) {
                JSONObject res = processor.applySignedCommand(rawEnvelopeJson, channelName, true);
                if (res.optBoolean("ok", false)) {
                    pushStatusEverywhereAsync(false);
                }
            }

            @Override
            public void onTargetStatusReceived(JSONObject statusJson, String channelName) {
                state.upsertPairedTarget(statusJson, channelName);
                notifyWebUiRefresh();
            }
        });
        tunnel.start();

        lan = new LanLinkManager(this, new LanLinkManager.Callback() {
            @Override
            public JSONObject onCommandFromLan(String rawEnvelopeJson, String peerIp) {
                JSONObject res = processor.applySignedCommand(rawEnvelopeJson, "Wi-Fi LAN (" + peerIp + ")", true);
                if (res.optBoolean("ok", false)) {
                    pushStatusEverywhereAsync(false);
                }
                return res;
            }

            @Override
            public JSONObject onLocalStatusRequested(boolean includeApps) {
                return processor.buildDeviceStatusSnapshot(includeApps);
            }

            @Override
            public void onRemoteStatusReceived(JSONObject statusJson, String channel) {
                state.upsertPairedTarget(statusJson, channel);
                notifyWebUiRefresh();
            }

            @Override
            public void onPeersChanged(String peersJson) {
                notifyWebUiPeers(peersJson);
            }

            @Override
            public void onPairRequestsChanged() {
                if (GuardianState.ROLE_MASTER.equals(state.getRole()) && lan != null) {
                    int cnt = lan.getInboundPairRequestsJson().length();
                    if (cnt > 0) {
                        showWarningNotification("Yeni Eşleşme İsteği",
                                "Ağdaki bir cihaz Hedef Cihaz olarak bağlanmak için onayınızı bekliyor.");
                    }
                }
                notifyWebUiRefresh();
            }

            @Override
            public void onPairingCompleted(boolean ok, String message) {
                if (ok) {
                    GuardianAdminReceiver.applyDeviceOwnerPolicies(GuardianForegroundService.this);
                    fileChannel.startWatching();
                    tunnel.pollOnceNow();
                    pushStatusEverywhereAsync(true);
                    updateOngoingNotification();
                }
                Intent i = new Intent("com.erhan.ailemguvende.ACTION_PAIRING_RESULT");
                i.setPackage(getPackageName());
                i.putExtra("ok", ok);
                i.putExtra("message", message == null ? "" : message);
                sendBroadcast(i);
                notifyWebUiRefresh();
            }
        });
        lan.start();

        registerLocalReceivers();

        ticker = Executors.newSingleThreadScheduledExecutor();
        ticker.scheduleWithFixedDelay(this::tickOneSecond, 1, 1, TimeUnit.SECONDS);

        // Açılışta bekleyen talimat dosyası varsa hemen oku
        fileChannel.pollNow();
        if (GuardianState.ROLE_TARGET.equals(state.getRole()) && state.isScreenLocked()) {
            processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        updateOngoingNotification();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        activeInstance = null;
        try { unregisterReceiver(localReceiver); } catch (Exception ignored) { }
        if (ticker != null) ticker.shutdownNow();
        if (fileChannel != null) fileChannel.stopWatching();
        if (tunnel != null) tunnel.stop();
        if (lan != null) lan.stop();
        super.onDestroy();
    }

    public void pushStatusEverywhereAsync(boolean includeApps) {
        if (!state.isConfigured()) return;
        if (!GuardianState.ROLE_TARGET.equals(state.getRole())) return;
        new Thread(() -> {
            try {
                JSONObject st = processor.buildDeviceStatusSnapshot(includeApps);
                fileChannel.writeStatusFile(st);
                if (lan != null) lan.pushStatusToLanMasters(st);
                if (tunnel != null) tunnel.publishEncryptedStatus(st);
            } catch (Exception ignored) { }
        }).start();
    }

    public void runOtaUpdateAsync(String apkUrl) {
        new Thread(() -> {
            ApkUpdateManager.downloadAndInstall(this, apkUrl, (pct, msg) -> {
                Intent i = new Intent("com.erhan.ailemguvende.ACTION_OTA_PROGRESS");
                i.setPackage(getPackageName());
                i.putExtra("pct", pct);
                i.putExtra("message", msg);
                sendBroadcast(i);
            });
            pushStatusEverywhereAsync(false);
        }).start();
    }

    private void tickOneSecond() {
        try {
            if (!state.isConfigured()) return;
            long now = System.currentTimeMillis();

            // 1) Monotonic ekran kilidi sayacı
            boolean unlockedByExpiry = state.tickLockTimer();
            if (unlockedByExpiry) {
                Intent i = new Intent(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
                i.setPackage(getPackageName());
                sendBroadcast(i);
                updateOngoingNotification();
                pushStatusEverywhereAsync(false);
            }

            // 2) Uyku saati kontrolü (Hedef cihaz)
            if (GuardianState.ROLE_TARGET.equals(state.getRole())) {
                checkSleepSchedule();
                checkScheduledOtaUpdate();
                checkUsageStatsFallback();
            }

            // 3) Dosya yolundaki talimat.json kontrolü (her 3 saniyede bir yedek tarama)
            if ((now / 1000L) % 3 == 0 && fileChannel != null) {
                fileChannel.pollNow();
            }

            // 4) Tünel yedek poll (her 15 saniyede)
            if (now - lastTunnelPollMs > 15_000L && tunnel != null) {
                lastTunnelPollMs = now;
                tunnel.pollOnceNow();
                if (GuardianState.ROLE_MASTER.equals(state.getRole()) && lan != null) {
                    lan.pollTargetsStatusNow();
                }
            }

            // 5) Hedef durum yayını (her 35 saniyede bir; cihaz uygulama listesi dahil)
            if (GuardianState.ROLE_TARGET.equals(state.getRole()) && now - lastStatusSyncMs > 35_000L) {
                lastStatusSyncMs = now;
                pushStatusEverywhereAsync(true);
            }
        } catch (Exception ignored) { }
    }

    private void checkSleepSchedule() {
        boolean inSleep = state.isInSleepWindowNow();
        if (inSleep && !sleepLockWasActive) {
            sleepLockWasActive = true;
            warnedPreSleep = false;
            processor.lockDeviceScreenNow();
            processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
            updateOngoingNotification();
        } else if (!inSleep && sleepLockWasActive) {
            sleepLockWasActive = false;
            if (!state.isScreenLocked()) {
                Intent i = new Intent(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
                i.setPackage(getPackageName());
                sendBroadcast(i);
                updateOngoingNotification();
            }
        }

        // Uyku kilidine 2 dk kala nazik uyarı
        JSONObject sched = state.getSleepSchedule();
        if (sched.optBoolean("enabled", false) && !inSleep && !warnedPreSleep) {
            String start = sched.optString("startHHMM", "22:00");
            String[] p = start.split(":");
            if (p.length == 2) {
                try {
                    int startMin = Integer.parseInt(p[0]) * 60 + Integer.parseInt(p[1]);
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    int nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
                    int diff = startMin - nowMin;
                    if (diff > 0 && diff <= 2) {
                        warnedPreSleep = true;
                        showWarningNotification("Uyku Kilidine " + diff + " Dakika Kaldı",
                                "Cihaz saat " + start + " itibarıyla dinlenme kilidine geçecek.");
                    }
                } catch (Exception ignored) { }
            }
        }
    }

    private void checkScheduledOtaUpdate() {
        String hhmm = state.getScheduledUpdateHHMM();
        String url = state.getPendingUpdateUrl();
        if (hhmm == null || hhmm.isEmpty() || url == null || url.isEmpty()) return;
        String today = GuardianState.todayKey();
        if (today.equals(state.getLastUpdateAppliedDay())) return;

        String nowHhmm = new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
        if (hhmm.equals(nowHhmm)) {
            state.markScheduledUpdateRunToday();
            state.addTamperLog("OTA_ZAMANLI", "Planlı saat (" + hhmm + ") geldi, güncelleme başlatılıyor");
            runOtaUpdateAsync(url);
        }
    }

    private void checkUsageStatsFallback() {
        if (!CommandProcessor.hasUsageStatsPermission(this)) return;
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            long now = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(now - 5000L, now);
            String fgPkg = lastUsagePkg;
            UsageEvents.Event ev = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(ev);
                if (ev.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED
                        || ev.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    fgPkg = ev.getPackageName();
                }
            }
            if (fgPkg == null || fgPkg.isEmpty()) return;

            if (lastUsageTickMs > 0 && now - lastUsageTickMs < 5000L) {
                state.addAppUsageMs(fgPkg, now - lastUsageTickMs);
            }
            lastUsagePkg = fgPkg;
            lastUsageTickMs = now;

            if (getPackageName().equals(fgPkg) || "com.android.systemui".equals(fgPkg)) return;

            if ((state.isScreenLocked() || state.isInSleepWindowNow()) && !state.isWhitelisted(fgPkg)) {
                processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
                return;
            }
            if (!CommandProcessor.isAccessibilityEnabled(this) && state.shouldPromptAppLock(fgPkg)) {
                processor.launchLockScreenIfTarget(LockScreenActivity.MODE_APP_LOCK, fgPkg);
            }
        } catch (Exception ignored) { }
    }

    private void registerLocalReceivers() {
        IntentFilter f = new IntentFilter();
        f.addAction(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
        f.addAction(CommandProcessor.ACTION_STATUS_UPDATED);
        f.addAction(CommandProcessor.ACTION_TRIGGER_OTA_NOW);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_PRESENT);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(localReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(localReceiver, f);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Ailem Güvende Koruma", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Süreli kilit, dosya yolu izleme ve çoklu bağlantı koruma servisi");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private void startForegroundCompat() {
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void updateOngoingNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) { }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = Build.VERSION.SDK_INT >= 23
                ? (PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);

        String title = "Ailem Güvende";
        String body;
        if (!state.isConfigured()) {
            body = "Kurulum Hazır • Ağdaki Ana Cihaz aranıyor";
        } else if (GuardianState.ROLE_MASTER.equals(state.getRole())) {
            body = "Ana Cihaz • Wi-Fi & Şifreli Tünel Aktif";
        } else if (state.isScreenLocked() || state.isInSleepWindowNow()) {
            long rem = state.getLockRemainingMs();
            body = rem < 0 ? "Cihaz Kilitli (Süresiz)" : ("Cihaz Kilitli • " + Math.max(1, rem / 60000L) + " dk kaldı");
        } else {
            body = "Hedef Koruma Aktif • Dosya Yolu & Bağlantılar Hazır";
        }

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setContentTitle(title)
                .setContentText(body)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    private void showWarningNotification(String title, String body) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            nm.notify(NOTIF_ID + 1, b.setContentTitle(title)
                    .setContentText(body)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setAutoCancel(true)
                    .build());
        } catch (Exception ignored) { }
    }

    private void notifyWebUiRefresh() {
        Intent i = new Intent("com.erhan.ailemguvende.ACTION_UI_REFRESH");
        i.setPackage(getPackageName());
        sendBroadcast(i);
    }

    private void notifyWebUiPeers(String peersJson) {
        Intent i = new Intent("com.erhan.ailemguvende.ACTION_PEERS_UPDATED");
        i.setPackage(getPackageName());
        i.putExtra("peersJson", peersJson);
        sendBroadcast(i);
    }
}
