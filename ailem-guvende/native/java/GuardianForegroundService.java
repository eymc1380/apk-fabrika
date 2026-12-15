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
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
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
 * - Erişilebilirlik kapalıysa UsageStats + Üstte Gösterme (Overlay) kalkanı ile kilitleri zorlar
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
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private WindowManager windowManager;
    private View overlayShieldView;
    private TextView overlayTimerText;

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
                if (!state.isScreenLocked() && !state.isInSleepWindowNow()) {
                    LockScreenActivity.clearWhitelistedGrace();
                    hideOverlayShieldFromUi();
                }
                enforceAudioPolicyAsync();
                pushStatusEverywhereAsync(false);
            } else if (CommandProcessor.ACTION_AUDIO_POLICY_CHANGED.equals(act)) {
                enforceAudioPolicyNow();
            } else if ("android.media.VOLUME_CHANGED_ACTION".equals(act)) {
                enforceAudioPolicyNow();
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
                enforceAudioPolicyAsync();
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
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        fileChannel = new FileCommandChannel(this);
        processor = new CommandProcessor(this, fileChannel);

        createNotificationChannel();
        startForegroundCompat();

        fileChannel.setListener((rawJson, sourcePath) -> {
            JSONObject res = processor.applySignedCommand(rawJson, "Dosya Yolu", false);
            if (res.optBoolean("ok", false)) {
                boolean wantApps = "REQUEST_STATUS".equals(res.optString("cmd"));
                pushStatusEverywhereAsync(wantApps);
            }
        });
        fileChannel.startWatching();

        tunnel = new EncryptedTunnelClient(this, new EncryptedTunnelClient.Callback() {
            @Override
            public void onCommandEnvelopeReceived(String rawEnvelopeJson, String channelName) {
                JSONObject res = processor.applySignedCommand(rawEnvelopeJson, channelName, true);
                if (res.optBoolean("ok", false)) {
                    boolean wantApps = "REQUEST_STATUS".equals(res.optString("cmd"));
                    pushStatusEverywhereAsync(wantApps);
                }
            }

            @Override
            public void onTargetStatusReceived(JSONObject statusJson, String channelName) {
                state.upsertPairedTarget(statusJson, channelName);
                notifyWebUiRefresh();
            }

            @Override
            public void onTargetAppsChunkReceived(JSONObject chunkJson, String channelName) {
                state.upsertTargetAppsChunk(chunkJson, channelName);
                notifyWebUiRefresh();
            }
        });
        tunnel.start();

        lan = new LanLinkManager(this, new LanLinkManager.Callback() {
            @Override
            public JSONObject onCommandFromLan(String rawEnvelopeJson, String peerIp) {
                JSONObject res = processor.applySignedCommand(rawEnvelopeJson, "Wi-Fi LAN (" + peerIp + ")", true);
                if (res.optBoolean("ok", false)) {
                    state.setLastMasterEndpoint(peerIp, LanLinkManager.HTTP_PORT);
                    boolean wantApps = "REQUEST_STATUS".equals(res.optString("cmd"));
                    pushStatusEverywhereAsync(wantApps);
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
                    tunnel.restartStream();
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

        ticker = Executors.newScheduledThreadPool(2);
        ticker.scheduleWithFixedDelay(this::tickOneSecond, 1, 1, TimeUnit.SECONDS);
        ticker.scheduleWithFixedDelay(this::watchLockFast, 600, 450, TimeUnit.MILLISECONDS);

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
        hideOverlayShieldFromUi();
        hideOtaOverlayBannerFallback();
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
            GuardianAccessibilityService.showOtaBannerFromAnyThread(
                    this, "⬇️ Ailem Güvende Güncellemesi", "Güncelleme paketi hazırlanıyor…", 0xFF38BDF8, 12_000L);
            JSONObject res = ApkUpdateManager.downloadAndInstall(this, apkUrl, (pct, msg) -> {
                if (pct < 100) {
                    GuardianAccessibilityService.showOtaBannerFromAnyThread(
                            this, "⬇️ Ailem Güvende Güncellemesi", msg, 0xFF38BDF8, 12_000L);
                }
                Intent i = new Intent("com.erhan.ailemguvende.ACTION_OTA_PROGRESS");
                i.setPackage(getPackageName());
                i.putExtra("pct", pct);
                i.putExtra("message", msg);
                sendBroadcast(i);
            });
            if (res != null && !res.optBoolean("ok", false)) {
                GuardianAccessibilityService.showOtaBannerFromAnyThread(
                        this, "⚠️ Güncelleme Hatası", res.optString("error", "İndirilemedi"), 0xFFEF4444, 5000L);
            }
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
                    String cand = ev.getPackageName();
                    if (cand != null && !cand.isEmpty()
                            && !"com.android.systemui".equals(cand)
                            && !"android".equals(cand)
                            && !cand.contains("systemui")) {
                        fgPkg = cand;
                    }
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

    private volatile long lastForceLaunchMs = 0L;
    private final Object audioLock = new Object();
    private volatile int savedPreLimitMusicVol = -1;
    private volatile boolean enforcedMuteByApp = false;

    public void enforceAudioPolicyAsync() {
        mainHandler.post(this::enforceAudioPolicyNow);
    }

    private void enforceAudioPolicyNow() {
        synchronized (audioLock) {
            try {
                if (!state.isConfigured() || !GuardianState.ROLE_TARGET.equals(state.getRole())) {
                    return;
                }
                String fgPkg = "";
                if (GuardianAccessibilityService.isServiceConnected()
                        && (System.currentTimeMillis() - GuardianAccessibilityService.getLastForegroundUpdateMs() < 60_000L)) {
                    fgPkg = GuardianAccessibilityService.getCurrentForegroundPkg();
                }
                if (fgPkg == null || fgPkg.isEmpty()) {
                    fgPkg = lastUsagePkg;
                }

                boolean screenOrSleep = (state.isScreenLocked() || state.isInSleepWindowNow())
                        && !LockScreenActivity.isInWhitelistedGrace()
                        && (fgPkg == null || fgPkg.isEmpty() || !state.isWhitelisted(fgPkg));
                boolean lockActive = LockScreenActivity.isCurrentlyVisible()
                        || overlayShieldView != null
                        || screenOrSleep;

                int targetCapPct = state.getEffectiveMaxVolumePct(fgPkg, lockActive);
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am == null || am.isVolumeFixed()) return;
                int maxIdx = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                if (maxIdx <= 0) return;
                boolean currentlyMuted = Build.VERSION.SDK_INT >= 23 && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC);
                int curIdx = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);

                if (targetCapPct < 0) {
                    if (enforcedMuteByApp) {
                        if (Build.VERSION.SDK_INT >= 23 && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
                        }
                        try {
                            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                            if (Build.VERSION.SDK_INT >= 23 && nm != null && nm.isNotificationPolicyAccessGranted()
                                    && am.isStreamMute(android.media.AudioManager.STREAM_NOTIFICATION)) {
                                am.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_UNMUTE, 0);
                            }
                        } catch (Exception ignored) { }
                        enforcedMuteByApp = false;
                    }
                    if (savedPreLimitMusicVol >= 0) {
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.min(maxIdx, savedPreLimitMusicVol), 0);
                        savedPreLimitMusicVol = -1;
                    }
                    return;
                }

                if (targetCapPct == 0) {
                    if (savedPreLimitMusicVol < 0 && !currentlyMuted && curIdx > 0) {
                        savedPreLimitMusicVol = curIdx;
                    }
                    if (curIdx > 0) {
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0);
                    }
                    if (Build.VERSION.SDK_INT >= 23 && !am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_MUTE, 0);
                    }
                    try {
                        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                        if (Build.VERSION.SDK_INT >= 23 && nm != null && nm.isNotificationPolicyAccessGranted()
                                && !am.isStreamMute(android.media.AudioManager.STREAM_NOTIFICATION)) {
                            am.adjustStreamVolume(android.media.AudioManager.STREAM_NOTIFICATION, android.media.AudioManager.ADJUST_MUTE, 0);
                        }
                    } catch (Exception ignored) { }
                    enforcedMuteByApp = true;
                    return;
                }

                // targetCapPct 1..100
                int allowedIdx = GuardianAccessibilityService.calcAllowedIndex(maxIdx, targetCapPct);
                if (enforcedMuteByApp) {
                    if (Build.VERSION.SDK_INT >= 23 && am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) {
                        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
                    }
                    enforcedMuteByApp = false;
                    if (savedPreLimitMusicVol > 0) {
                        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.min(savedPreLimitMusicVol, allowedIdx), 0);
                    }
                    curIdx = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
                }
                if (curIdx > allowedIdx) {
                    if (savedPreLimitMusicVol < 0) savedPreLimitMusicVol = curIdx;
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, allowedIdx, 0);
                }
            } catch (Exception ignored) { }
        }
    }

    private void watchLockFast() {
        try {
            if (!state.isConfigured() || !GuardianState.ROLE_TARGET.equals(state.getRole())) {
                hideOverlayShieldFromUi();
                return;
            }
            enforceAudioPolicyNow();
            boolean locked = state.isScreenLocked() || state.isInSleepWindowNow();
            if (!locked) {
                hideOverlayShieldFromUi();
                return;
            }
            if (LockScreenActivity.isCurrentlyVisible()) {
                hideOverlayShieldFromUi();
                return;
            }
            // Kendi imzalı OTA güncellememiz veya muaf (beyaz liste) uygulama bilerek açıldıysa izin ver
            if (ApkUpdateManager.isOwnInstallerWindowAllowed()
                    || LockScreenActivity.isInWhitelistedGrace()
                    || (!lastUsagePkg.isEmpty() && state.isWhitelisted(lastUsagePkg))) {
                hideOverlayShieldFromUi();
                return;
            }

            if (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)) {
                showOrUpdateOverlayShield();
            }
            long now = System.currentTimeMillis();
            if (now - lastForceLaunchMs > 1500L) {
                lastForceLaunchMs = now;
                processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, "");
            }
        } catch (Exception ignored) { }
    }

    private void showOrUpdateOverlayShield() {
        mainHandler.post(() -> {
            try {
                if (windowManager == null) return;
                if (LockScreenActivity.isCurrentlyVisible()
                        || (!state.isScreenLocked() && !state.isInSleepWindowNow())) {
                    return;
                }
                long remMs = state.getLockRemainingMs();
                String remStr;
                if (state.isInSleepWindowNow() && !state.isScreenLocked()) {
                    remStr = "UYKU SAATİ KİLİDİ";
                } else if (remMs < 0) {
                    remStr = "SÜRESİZ KİLİT";
                } else {
                    long sec = (remMs + 999L) / 1000L;
                    long m = sec / 60L;
                    long s = sec % 60L;
                    remStr = String.format(Locale.US, "KALAN SÜRE: %02d:%02d", m, s);
                }
                if (overlayShieldView != null) {
                    if (overlayTimerText != null) overlayTimerText.setText(remStr);
                    return;
                }

                LinearLayout root = new LinearLayout(this);
                root.setOrientation(LinearLayout.VERTICAL);
                root.setGravity(Gravity.CENTER);
                root.setBackgroundColor(Color.parseColor("#F207101E"));
                int pad = Math.round(28 * getResources().getDisplayMetrics().density);
                root.setPadding(pad, pad, pad, pad);

                TextView title = new TextView(this);
                title.setText("AİLEM GÜVENDE • CİHAZ KİLİTLİ");
                title.setTextColor(Color.WHITE);
                title.setTextSize(22f);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setGravity(Gravity.CENTER);
                root.addView(title);

                overlayTimerText = new TextView(this);
                overlayTimerText.setText(remStr);
                overlayTimerText.setTextColor(Color.parseColor("#10b981"));
                overlayTimerText.setTextSize(28f);
                overlayTimerText.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                overlayTimerText.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                tLp.topMargin = pad / 2;
                root.addView(overlayTimerText, tLp);

                TextView msg = new TextView(this);
                msg.setText(state.getLockMessage());
                msg.setTextColor(Color.parseColor("#94a3b8"));
                msg.setTextSize(15f);
                msg.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                mLp.topMargin = pad / 3;
                root.addView(msg, mLp);

                Button btn = new Button(this);
                btn.setText("Şifre / Kod ile Aç");
                btn.setAllCaps(false);
                btn.setTextColor(Color.parseColor("#052e16"));
                btn.setTextSize(16f);
                btn.setTypeface(Typeface.DEFAULT_BOLD);
                GradientDrawable gd = new GradientDrawable();
                gd.setColor(Color.parseColor("#10b981"));
                gd.setCornerRadius(16f);
                btn.setBackground(gd);
                btn.setPadding(pad, pad / 2, pad, pad / 2);
                btn.setFocusable(true);
                btn.setOnClickListener(v -> processor.launchLockScreenIfTarget(LockScreenActivity.MODE_SCREEN_LOCK, ""));
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                bLp.topMargin = pad;
                root.addView(btn, bLp);

                int type = Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE;
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT,
                        type,
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        PixelFormat.TRANSLUCENT);
                windowManager.addView(root, lp);
                overlayShieldView = root;
            } catch (Exception ignored) { }
        });
    }

    public void hideOverlayShieldFromUi() {
        mainHandler.post(() -> {
            try {
                if (overlayShieldView != null && windowManager != null) {
                    windowManager.removeViewImmediate(overlayShieldView);
                }
            } catch (Exception ignored) {
            } finally {
                overlayShieldView = null;
                overlayTimerText = null;
            }
        });
    }

    private LinearLayout otaFallbackBannerView;
    private TextView otaFallbackBannerTitle;
    private TextView otaFallbackBannerSub;
    private GradientDrawable otaFallbackBannerBg;
    private final Runnable otaFallbackHideRunnable = this::hideOtaOverlayBannerFallback;

    public void showOtaOverlayBannerFallback(String title, String subtitle, int accentHex, long autoHideMs) {
        mainHandler.post(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) return;
                if (windowManager == null) return;
                float d = getResources().getDisplayMetrics().density;
                int padH = Math.round(18 * d);
                int padV = Math.round(11 * d);
                int strokePx = Math.max(2, Math.round(2 * d));

                if (otaFallbackBannerView == null) {
                    otaFallbackBannerView = new LinearLayout(this);
                    otaFallbackBannerView.setOrientation(LinearLayout.VERTICAL);
                    otaFallbackBannerView.setGravity(Gravity.CENTER_HORIZONTAL);
                    otaFallbackBannerView.setPadding(padH, padV, padH, padV);

                    otaFallbackBannerBg = new GradientDrawable();
                    otaFallbackBannerBg.setColor(Color.parseColor("#EB0B1220"));
                    otaFallbackBannerBg.setCornerRadius(14 * d);
                    otaFallbackBannerBg.setStroke(strokePx, accentHex);
                    otaFallbackBannerView.setBackground(otaFallbackBannerBg);

                    otaFallbackBannerTitle = new TextView(this);
                    otaFallbackBannerTitle.setTextColor(Color.WHITE);
                    otaFallbackBannerTitle.setTextSize(16f);
                    otaFallbackBannerTitle.setTypeface(Typeface.DEFAULT_BOLD);
                    otaFallbackBannerTitle.setGravity(Gravity.CENTER);
                    otaFallbackBannerView.addView(otaFallbackBannerTitle);

                    otaFallbackBannerSub = new TextView(this);
                    otaFallbackBannerSub.setTextColor(Color.parseColor("#CBD5E1"));
                    otaFallbackBannerSub.setTextSize(13f);
                    otaFallbackBannerSub.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    sLp.topMargin = Math.round(3 * d);
                    otaFallbackBannerView.addView(otaFallbackBannerSub, sLp);

                    int type = Build.VERSION.SDK_INT >= 26
                            ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            : WindowManager.LayoutParams.TYPE_PHONE;
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            type,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                    lp.y = Math.round(24 * d);
                    windowManager.addView(otaFallbackBannerView, lp);
                }
                if (otaFallbackBannerBg != null) {
                    otaFallbackBannerBg.setStroke(strokePx, accentHex);
                }
                if (otaFallbackBannerTitle != null) otaFallbackBannerTitle.setText(title == null ? "" : title);
                if (otaFallbackBannerSub != null) {
                    otaFallbackBannerSub.setText(subtitle == null ? "" : subtitle);
                    otaFallbackBannerSub.setVisibility(subtitle == null || subtitle.isEmpty() ? View.GONE : View.VISIBLE);
                }
                mainHandler.removeCallbacks(otaFallbackHideRunnable);
                if (autoHideMs > 0) {
                    mainHandler.postDelayed(otaFallbackHideRunnable, autoHideMs);
                }
            } catch (Exception ignored) { }
        });
    }

    public void hideOtaOverlayBannerFallback() {
        mainHandler.post(() -> {
            try {
                mainHandler.removeCallbacks(otaFallbackHideRunnable);
                if (otaFallbackBannerView != null && windowManager != null) {
                    windowManager.removeViewImmediate(otaFallbackBannerView);
                }
            } catch (Exception ignored) {
            } finally {
                otaFallbackBannerView = null;
                otaFallbackBannerTitle = null;
                otaFallbackBannerSub = null;
                otaFallbackBannerBg = null;
            }
        });
    }

    private void registerLocalReceivers() {
        IntentFilter appFilter = new IntentFilter();
        appFilter.addAction(CommandProcessor.ACTION_LOCK_STATE_CHANGED);
        appFilter.addAction(CommandProcessor.ACTION_STATUS_UPDATED);
        appFilter.addAction(CommandProcessor.ACTION_AUDIO_POLICY_CHANGED);
        appFilter.addAction(CommandProcessor.ACTION_TRIGGER_OTA_NOW);

        IntentFilter sysFilter = new IntentFilter();
        sysFilter.addAction(Intent.ACTION_SCREEN_ON);
        sysFilter.addAction(Intent.ACTION_SCREEN_OFF);
        sysFilter.addAction(Intent.ACTION_USER_PRESENT);
        sysFilter.addAction("android.media.VOLUME_CHANGED_ACTION");

        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(localReceiver, appFilter, Context.RECEIVER_NOT_EXPORTED);
            registerReceiver(localReceiver, sysFilter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(localReceiver, appFilter);
            registerReceiver(localReceiver, sysFilter);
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
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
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
