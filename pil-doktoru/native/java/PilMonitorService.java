package com.erhan.pildoktoru;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro — Ultra Tasarruflu (Eco-Telemetry) 7/24 Arka Plan İzleme Servisi.
 * - Ekran kapalı ve prizde değilken zamanlayıcıyı TAMAMEN durdurur (sıfır uyandırma, %100 Derin Uyku).
 * - Broadcast olaylarını akıllı kısıtlama (throttle) ile işler.
 * - 0→%100 şarj eğrisi (her %5 adımda Watt & °C), Gece Bekleme (Overnight Drain) dedektörü,
 *   ekran açılışında opsiyonel Akıllı RAM Koruma (%85+) ve Ana Ekran Widget senkronizasyonu içerir.
 */
public class PilMonitorService extends Service {
    public static final String ACTION_START = "com.erhan.pildoktoru.START";
    public static final String ACTION_STOP = "com.erhan.pildoktoru.STOP";
    public static final String ACTION_REFRESH = "com.erhan.pildoktoru.REFRESH";
    public static final String ACTION_TEST_ALARM = "com.erhan.pildoktoru.TEST_ALARM";

    private static final String CH_MONITOR = "pil_monitor_hud";
    private static final String CH_ALARM = "pil_protect_alarms";
    private static final int NOTIF_MONITOR_ID = 7001;
    private static final int NOTIF_ALARM_BASE = 7100;

    private static volatile boolean running = false;
    private static volatile boolean uiVisible = false;
    private static volatile PilMonitorService instance = null;

    private static final int MAX_HISTORY_SAMPLES = 150;
    private final Deque<JSONObject> liveHistory = new ArrayDeque<JSONObject>();
    private volatile JSONObject lastSnapshot = null;

    // Önceki örnek (coulomb entegrasyonu & iç direnç ΔV/ΔI için)
    private long prevSampleTs = 0L;
    private double prevCurrentMa = Double.NaN;
    private int prevVoltageMv = 0;
    private double prevLevel = -1;
    private boolean prevPlugged = false;
    private boolean hasPrevPlugged = false;

    // Aktif şarj veya deşarj oturumu
    private boolean sessionCharging = false;
    private boolean sessionActive = false;
    private long sessionStartTs = 0L;
    private double sessionStartLevel = -1;
    private double sessionStartChargeCounter = Double.NaN;
    private double sessionEndChargeCounter = Double.NaN;
    private double sessionCoulombMah = 0.0;
    private double sessionEnergyWh = 0.0;
    private double sessionWearCycles = 0.0;
    private double sessionPeakW = 0.0;
    private double sessionPeakMa = 0.0;
    private double sessionScreenOffPeakW = 0.0;
    private double sessionScreenOffPeakMa = 0.0;
    private double prevScreenOffW = 0.0;
    private double sessionPeakTempC = 0.0;
    private double sessionTempSum = 0.0;
    private int sessionTempCount = 0;
    private int sessionMinMv = Integer.MAX_VALUE;
    private int sessionMaxMv = 0;
    private long sessionScreenOnMs = 0L;
    private long sessionScreenOffMs = 0L;
    private int sessionPluggedType = 0;

    // 0->100% Şarj Eğrisi (her %5 basamak: [wSum, maSum, tempSum, mvSum, count])
    private final TreeMap<Integer, double[]> sessionCurveBuckets = new TreeMap<Integer, double[]>();

    // Gece Bekleme / Uzun Ekran-Kapalı Bekleme (Overnight Drain) takibi
    private boolean standbyTracking = false;
    private long standbyStartTs = 0L;
    private double standbyStartLevel = -1;
    private long standbyStartDeepSleepMs = 0L;
    private double standbyTempSum = 0.0;
    private int standbyTempCount = 0;

    // Otomatik RAM Koruma (30 dk) ve Seçmeli Önbellek Eşik Bildirimi (24 sa) bekleme zamanları
    private long lastAutoRamTs = 0L;
    private long lastCacheAlertTs = 0L;

    // Alarm tek-sefer / bekleme (cooldown) durumları
    private boolean chargeLimitFired = false;
    private boolean fullAlarmFired = false;
    private boolean lowAlarmFired = false;
    private long lastHighTempAlarmTs = 0L;
    private long lastLowTempAlarmTs = 0L;
    private long lastHighVoltAlarmTs = 0L;
    private long lastUnplugAlarmTs = 0L;

    // Bildirim & disk yazma kısıtlayıcıları
    private String lastNotifKey = "";
    private long lastNotifUpdateTs = 0L;
    private long lastStatePersistTs = 0L;
    private boolean pendingDiskFlush = false;
    private boolean screenInteractive = true;

    private HandlerThread workerThread;
    private Handler workerHandler;
    private FloatingHudManager hudManager;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            sampleOnce(false, false);
            scheduleNextTick();
        }
    };

    private final BroadcastReceiver sysReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || workerHandler == null) return;
            final String act = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(act)) {
                screenInteractive = true;
                workerHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sampleOnce(false, false);
                        maybeFinishStandbyWindow();
                        maybeRunAutoRamGuard();
                        maybeCheckAutoCacheAlert();
                        scheduleNextTick();
                    }
                });
            } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                screenInteractive = false;
                workerHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sampleOnce(false, false);
                        maybeStartStandbyWindow();
                        scheduleNextTick();
                    }
                });
            } else if (Intent.ACTION_POWER_CONNECTED.equals(act) || Intent.ACTION_POWER_DISCONNECTED.equals(act)) {
                workerHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (Intent.ACTION_POWER_CONNECTED.equals(act)) {
                            maybeFinishStandbyWindow();
                        }
                        sampleOnce(true, true);
                        if (Intent.ACTION_POWER_DISCONNECTED.equals(act) && !screenInteractive) {
                            maybeStartStandbyWindow();
                        }
                        scheduleNextTick();
                    }
                });
            } else if (Intent.ACTION_BATTERY_CHANGED.equals(act)) {
                // OEM'ler voltaj/ısı oynamasında saniyede 5-10 kez yayın yapabilir;
                // yalnızca seviye/priz değiştiyse veya minimum aralık dolduysa örnekle!
                final int lvl = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                final int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                final double pct = scale > 0 && lvl >= 0 ? Math.round((lvl * 1000.0 / scale)) / 10.0 : -1;
                final boolean pluggedNow = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                final long now = System.currentTimeMillis();
                final boolean importantChange = (hasPrevPlugged && pluggedNow != prevPlugged)
                    || (prevLevel >= 0 && pct >= 0 && Math.abs(pct - prevLevel) >= 0.9);

                long minGap = uiVisible ? 1500L : (screenInteractive ? 8000L : (pluggedNow ? 20000L : 45000L));
                if (!importantChange && (now - prevSampleTs) < minGap) {
                    return;
                }
                workerHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        sampleOnce(importantChange, importantChange);
                    }
                });
            }
        }
    };

    public static boolean isRunning() {
        return running;
    }

    public static PilMonitorService getInstance() {
        return instance;
    }

    public static void setUiVisible(boolean visible) {
        uiVisible = visible;
        PilMonitorService svc = instance;
        if (svc != null && svc.workerHandler != null) {
            svc.workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (visible) svc.sampleOnce(false, false);
                    svc.scheduleNextTick();
                }
            });
        }
    }

    public static void startMonitor(Context ctx) {
        try {
            Intent i = new Intent(ctx.getApplicationContext(), PilMonitorService.class);
            i.setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                ContextCompat.startForegroundService(ctx.getApplicationContext(), i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static void stopMonitor(Context ctx) {
        try {
            Intent i = new Intent(ctx.getApplicationContext(), PilMonitorService.class);
            i.setAction(ACTION_STOP);
            ctx.getApplicationContext().startService(i);
        } catch (Throwable ignored) {}
    }

    public static void syncOverlay(Context ctx) {
        PilMonitorService svc = instance;
        if (svc != null) {
            svc.applyOverlayPreference();
            if (svc.workerHandler != null) {
                svc.workerHandler.post(new Runnable() {
                    @Override
                    public void run() { svc.scheduleNextTick(); }
                });
            }
        } else {
            JSONObject s = PilStorage.getSettings(ctx);
            if (s != null && s.optBoolean("overlayEnabled", false) && FloatingHudManager.canDraw(ctx)) {
                startMonitor(ctx);
            }
        }
    }

    public static void rescheduleNow() {
        PilMonitorService svc = instance;
        if (svc != null && svc.workerHandler != null) {
            svc.workerHandler.post(new Runnable() {
                @Override
                public void run() { svc.scheduleNextTick(); }
            });
        }
    }

    public static void resetCalibrationPeaks() {
        final PilMonitorService svc = instance;
        if (svc != null && svc.workerHandler != null) {
            svc.workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    svc.sessionPeakW = 0.0;
                    svc.sessionPeakMa = 0.0;
                    svc.sessionScreenOffPeakW = 0.0;
                    svc.sessionScreenOffPeakMa = 0.0;
                    svc.prevScreenOffW = 0.0;
                    svc.sampleOnce(true, false);
                }
            });
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        workerThread = new HandlerThread("PilEcoSampler", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());
        hudManager = new FloatingHudManager(this);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) screenInteractive = pm.isInteractive();
        ensureChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            if (workerHandler != null) workerHandler.removeCallbacks(tickRunnable);
            finalizeActiveSessionSync();
            if (hudManager != null) hudManager.hide();
            running = false;
            try { unregisterReceiver(sysReceiver); } catch (Throwable ignored) {}
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_TEST_ALARM.equals(action)) {
            triggerAlarm("test", "🔔 Test Alarmı", "Pil Doktoru Pro ses, titreşim ve bildirim alarm sistemi sorunsuz çalışıyor!", false);
            return START_STICKY;
        }

        if (!running) {
            running = true;
            startForegroundCompat(buildMonitorNotification(null));
            registerSystemReceivers();
            workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    sampleOnce(true, false);
                    scheduleNextTick();
                }
            });
        } else if (ACTION_REFRESH.equals(action)) {
            workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    sampleOnce(true, false);
                    scheduleNextTick();
                }
            });
        }

        applyOverlayPreference();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        if (workerHandler != null) workerHandler.removeCallbacks(tickRunnable);
        finalizeActiveSessionSync();
        instance = null;
        if (hudManager != null) hudManager.hide();
        try { unregisterReceiver(sysReceiver); } catch (Throwable ignored) {}
        if (workerThread != null) {
            try { workerThread.quitSafely(); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerSystemReceivers() {
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_POWER_CONNECTED);
            f.addAction(Intent.ACTION_POWER_DISCONNECTED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(sysReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(sysReceiver, f);
            }
        } catch (Throwable ignored) {}
    }

    private void startForegroundCompat(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_MONITOR_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_MONITOR_ID, n);
            }
        } catch (Throwable ignored) {
            try { startForeground(NOTIF_MONITOR_ID, n); } catch (Throwable ignored2) {}
        }
    }

    public void applyOverlayPreference() {
        try {
            JSONObject s = PilStorage.getSettings(this);
            boolean want = s != null && s.optBoolean("overlayEnabled", false);
            if (want && FloatingHudManager.canDraw(this)) {
                hudManager.show();
                if (lastSnapshot != null) hudManager.update(lastSnapshot);
            } else {
                hudManager.hide();
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Ultra-Düşük Güç zamanlayıcısı:
     * - Ekran kapalı ve pildeyken timer KURMAZ (<=0 döner) -> sıfır CPU uyanması, %100 saf Derin Uyku!
     * - Ekran kapalı & şarjdayken 15-30 sn aralıkla hafif izler.
     * - Ekran açık & arka planda HUD kapalıysa 10-15 sn, HUD açıksa 3 sn.
     * - Uygulama ekranda açıkken seçilen hızda (1.0s / 1.5s / 2.0s / 3.0s) akıcı izler.
     */
    private long computeNextIntervalMs() {
        JSONObject s = PilStorage.getSettings(this);
        String mode = s != null ? s.optString("powerMode", "eco") : "eco";
        long uiInterval = s != null ? s.optLong("sampleIntervalMs", 2000L) : 2000L;
        if (uiInterval < 1000L) uiInterval = 1000L;
        if (uiInterval > 10000L) uiInterval = 10000L;

        boolean plugged = lastSnapshot != null && lastSnapshot.optBoolean("isPlugged", false);
        boolean hudOn = hudManager != null && hudManager.isAttached();

        // Uygulama ön planda ve ekran açık: akıcı canlı izleme
        if (uiVisible && screenInteractive) {
            return uiInterval;
        }
        // Ekran kapalı ve şarjda değil: SIFIR periyodik uyandırma (sadece pasif OS yayını)
        if (!screenInteractive && !plugged) {
            return -1L;
        }
        // Ekran kapalı ama şarjda: akıllı aralık
        if (!screenInteractive && plugged) {
            if ("lab".equals(mode)) return 10000L;
            if ("balanced".equals(mode)) return 20000L;
            return 30000L;
        }
        // Ekran açık ama uygulama arka planda:
        if (hudOn) {
            return "lab".equals(mode) ? 1500L : 3000L;
        }
        if ("lab".equals(mode)) return 4000L;
        if ("balanced".equals(mode)) return 10000L;
        return 15000L;
    }

    private void scheduleNextTick() {
        if (workerHandler == null) return;
        workerHandler.removeCallbacks(tickRunnable);
        if (!running) return;
        long delay = computeNextIntervalMs();
        if (delay > 0) {
            workerHandler.postDelayed(tickRunnable, delay);
        }
    }

    private synchronized void sampleOnce(boolean forceNotif, boolean forceFlush) {
        try {
            JSONObject state = PilStorage.loadStateObject(this);
            JSONObject settings = state.optJSONObject("settings");
            if (settings == null) settings = PilStorage.defaultSettings();

            String polarityMode = settings.optString("polarityMode", "auto");
            boolean dualCell = settings.optBoolean("dualCell", false);
            double customDesign = settings.optDouble("customDesignMah", 0.0);

            JSONObject snap = BatteryReader.readBatterySnapshot(this, polarityMode, dualCell, customDesign);
            long now = snap.optLong("ts", System.currentTimeMillis());
            double level = snap.optDouble("level", 0);
            boolean isPlugged = snap.optBoolean("isPlugged", false);
            boolean isCharging = snap.optBoolean("isCharging", false);
            boolean isFull = snap.optBoolean("isFull", false);
            int pluggedType = snap.optInt("plugged", 0);
            double curMa = snap.isNull("currentMa") ? Double.NaN : snap.optDouble("currentMa", Double.NaN);
            double powerW = snap.isNull("powerW") ? Double.NaN : snap.optDouble("powerW", Double.NaN);
            double tempC = snap.optDouble("tempC", 0);
            int voltMv = snap.optInt("voltageMv", 0);
            double ccMah = snap.isNull("chargeCounterMah") ? Double.NaN : snap.optDouble("chargeCounterMah", Double.NaN);
            screenInteractive = snap.optBoolean("screenOn", screenInteractive);

            boolean sessionEnded = false;

            // 1. İç direnç (Internal Resistance mΩ = |ΔV_mV| / |ΔI_mA| * 1000) temiz yük adımında ölç
            if (prevSampleTs > 0 && (now - prevSampleTs) <= 6000L
                    && !Double.isNaN(prevCurrentMa) && !Double.isNaN(curMa)
                    && prevVoltageMv > 2500 && voltMv > 2500) {
                double dI = Math.abs(curMa - prevCurrentMa);
                double dV = Math.abs(voltMv - prevVoltageMv);
                if (dI >= 350.0 && dV >= 10.0) {
                    double rMohm = (dV / dI) * 1000.0;
                    if (rMohm >= 15.0 && rMohm <= 600.0) {
                        JSONObject rSample = new JSONObject();
                        rSample.put("ts", now);
                        rSample.put("mohm", Math.round(rMohm * 10.0) / 10.0);
                        rSample.put("dV", Math.round(dV));
                        rSample.put("dI", Math.round(dI));
                        JSONArray rArr = state.optJSONArray("resistanceSamples");
                        if (rArr == null) { rArr = new JSONArray(); state.put("resistanceSamples", rArr); }
                        PilStorage.prependCapped(rArr, rSample, 25);
                        pendingDiskFlush = true;
                    }
                }
            }

            // 2. Kablo takıldı/çıkarıldı geçişi
            if (hasPrevPlugged && prevPlugged && !isPlugged) {
                if (finalizeActiveSession(state)) sessionEnded = true;
                pendingDiskFlush = true;
                chargeLimitFired = false;
                fullAlarmFired = false;
                if (settings.optBoolean("unplugAlarmEnabled", false) && (now - lastUnplugAlarmTs) > 15000L) {
                    lastUnplugAlarmTs = now;
                    triggerAlarm("unplug", "🔌 Şarj Kablosu Ayrıldı", String.format(Locale.US, "Şarj kesildi (Seviye: %%%.0f). Gece şarj kontrolü uyarısı.", level), false);
                }
            } else if (hasPrevPlugged && !prevPlugged && isPlugged) {
                if (finalizeActiveSession(state)) sessionEnded = true;
                pendingDiskFlush = true;
                lowAlarmFired = false;
            }

            if (!sessionActive) {
                startSession(isPlugged, now, level, ccMah, pluggedType);
            }

            // 3. Aktif oturum Coulomb & aşınma & tüketim entegrasyonu
            if (prevSampleTs > 0 && now > prevSampleTs) {
                long dtMs = Math.min(now - prevSampleTs, 120000L);
                double dtHours = dtMs / 3600000.0;
                if (screenInteractive) sessionScreenOnMs += dtMs;
                else sessionScreenOffMs += dtMs;

                if (!Double.isNaN(curMa)) {
                    double avgI = Double.isNaN(prevCurrentMa) ? curMa : ((curMa + prevCurrentMa) / 2.0);
                    double absI = Math.abs(avgI);
                    if (sessionCharging && isPlugged && avgI > 0) {
                        sessionCoulombMah += avgI * dtHours;
                        if (!Double.isNaN(powerW) && powerW > 0) {
                            sessionEnergyWh += powerW * dtHours;
                        }
                    } else if (!sessionCharging && !isPlugged && avgI < 0) {
                        sessionCoulombMah += absI * dtHours;
                        if (!Double.isNaN(powerW)) {
                            sessionEnergyWh += Math.abs(powerW) * dtHours;
                        }
                        if (absI > 10 && absI < 6000) {
                            if (screenInteractive) {
                                double old = state.optDouble("screenOnDrainMa", 0.0);
                                int n = state.optInt("screenOnDrainSamples", 0);
                                double next = (n == 0 || old <= 0) ? absI : (old * 0.92 + absI * 0.08);
                                state.put("screenOnDrainMa", Math.round(next * 10.0) / 10.0);
                                state.put("screenOnDrainSamples", Math.min(100000, n + 1));
                            } else {
                                double old = state.optDouble("screenOffDrainMa", 0.0);
                                int n = state.optInt("screenOffDrainSamples", 0);
                                double next = (n == 0 || old <= 0) ? absI : (old * 0.92 + absI * 0.08);
                                state.put("screenOffDrainMa", Math.round(next * 10.0) / 10.0);
                                state.put("screenOffDrainSamples", Math.min(100000, n + 1));
                            }
                            pendingDiskFlush = true;
                        }
                    }
                }

                // Li-Ion voltaj-stres aşınma hesabı
                if (isPlugged && prevLevel >= 0 && level > prevLevel) {
                    double dPct = level - prevLevel;
                    double deltaWear = (dPct / 100.0) * computeLiIonWearFactor(level);
                    sessionWearCycles += deltaWear;
                    double totalWear = state.optDouble("totalWearCycles", 0.0) + deltaWear;
                    state.put("totalWearCycles", Math.round(totalWear * 10000.0) / 10000.0);
                    pendingDiskFlush = true;
                }
            }

            // Kalibrasyonsuz polarite koruma: henüz prizsiz gözlemlenmemişken şarjda %2+ düşüş olursa
            // ve pozitif akım okuyorsak, geçici polarite tahminini ters çevir (net deşarjı gizleme!)
            if (isPlugged && !snap.optBoolean("polarityCalibrated", true)
                    && sessionStartLevel > 0 && (sessionStartLevel - level) >= 2.0
                    && !Double.isNaN(curMa) && curMa > 200.0) {
                BatteryReader.flipUncalibratedPolarity();
                sessionPeakW = 0.0;
                sessionScreenOffPeakW = 0.0;
                prevScreenOffW = 0.0;
            }

            if (!Double.isNaN(ccMah)) sessionEndChargeCounter = ccMah;
            if (!Double.isNaN(powerW) && Math.abs(powerW) > sessionPeakW) sessionPeakW = Math.abs(powerW);
            if (!Double.isNaN(curMa) && Math.abs(curMa) > sessionPeakMa) sessionPeakMa = Math.abs(curMa);
            if (sessionCharging && isPlugged && !screenInteractive && !Double.isNaN(powerW) && powerW > 0.5) {
                // Tek anlık sensör sıçramasını engelle: art arda 2 ekran-kapalı örneğin ortalamasını baz al
                if (prevScreenOffW > 0.5) {
                    double sustainedOffW = (prevScreenOffW + powerW) / 2.0;
                    if (sustainedOffW > sessionScreenOffPeakW) sessionScreenOffPeakW = sustainedOffW;
                }
                prevScreenOffW = powerW;
                if (!Double.isNaN(curMa) && curMa > sessionScreenOffPeakMa) sessionScreenOffPeakMa = curMa;
            } else if (screenInteractive || !isPlugged) {
                prevScreenOffW = 0.0;
            }
            if (tempC > sessionPeakTempC) sessionPeakTempC = tempC;
            if (tempC > 0) { sessionTempSum += tempC; sessionTempCount++; }
            if (voltMv > 0) {
                if (voltMv < sessionMinMv) sessionMinMv = voltMv;
                if (voltMv > sessionMaxMv) sessionMaxMv = voltMv;
            }

            // 0->100% Şarj Eğrisi: Her %5 diliminde ortalama W, mA, °C, mV biriktir
            if (sessionCharging && isPlugged && !Double.isNaN(powerW) && powerW > 0.2) {
                int bucket = Math.max(0, Math.min(100, (int) (Math.round(level / 5.0) * 5)));
                double[] acc = sessionCurveBuckets.get(bucket);
                if (acc == null) {
                    acc = new double[5];
                    sessionCurveBuckets.put(bucket, acc);
                }
                acc[0] += powerW;
                acc[1] += Double.isNaN(curMa) ? 0.0 : Math.max(0.0, curMa);
                acc[2] += tempC;
                acc[3] += voltMv;
                acc[4] += 1.0;
            }

            // Gece Bekleme sıcaklık izleme
            if (standbyTracking && !screenInteractive && !isPlugged && tempC > 0) {
                standbyTempSum += tempC;
                standbyTempCount++;
            }

            // 4. Koruma Alarmlarını Değerlendir
            evaluateAlarms(settings, state, now, level, isPlugged, isCharging, isFull, tempC, voltMv);

            // 5. Rolling grafik noktası
            JSONObject point = new JSONObject();
            point.put("ts", now);
            point.put("level", level);
            point.put("ma", Double.isNaN(curMa) ? JSONObject.NULL : Math.round(curMa));
            point.put("w", Double.isNaN(powerW) ? JSONObject.NULL : Math.round(powerW * 10.0) / 10.0);
            point.put("mv", voltMv);
            point.put("tempC", tempC);
            synchronized (liveHistory) {
                liveHistory.addLast(point);
                while (liveHistory.size() > MAX_HISTORY_SAMPLES) liveHistory.removeFirst();
            }

            lastSnapshot = snap;
            prevSampleTs = now;
            prevCurrentMa = curMa;
            prevVoltageMv = voltMv;
            prevLevel = level;
            prevPlugged = isPlugged;
            hasPrevPlugged = true;

            // Diske sadece önemli değişikliklerde veya en fazla 3 dakikada bir asenkron yaz
            if (sessionEnded || forceFlush || (pendingDiskFlush && (now - lastStatePersistTs) > 180000L)) {
                PilStorage.saveStateObject(this, state);
                lastStatePersistTs = now;
                pendingDiskFlush = false;
            }

            // Bildirim & Widget güncellemesi: yalnızca içerik değiştiyse ve yeterli süre geçtiyse
            long minNotifGap = isPlugged ? 5000L : (screenInteractive ? 12000L : 45000L);
            if (forceNotif || (now - lastNotifUpdateTs) >= minNotifGap) {
                String nKey = String.format(Locale.US, "%d|%b|%d|%.0f",
                    Math.round(level), isPlugged, Double.isNaN(powerW) ? 0 : Math.round(powerW), tempC);
                if (forceNotif || !nKey.equals(lastNotifKey)) {
                    updateMonitorNotification(snap);
                    if (screenInteractive) {
                        PilWidgetProvider.updateAllWidgets(this, snap);
                    }
                    lastNotifKey = nKey;
                    lastNotifUpdateTs = now;
                }
            }

            // Yüzen HUD yalnızca ekran açık ve bağlıysa güncellenir
            if (screenInteractive && hudManager != null && hudManager.isAttached()) {
                hudManager.update(snap);
            }

            // WebView'e YALNIZCA uygulama ekranda açıkken hafif tick (<1 KB) gönder!
            if (uiVisible) {
                MainActivity.pushLiveTick(buildLightTickJson(point, sessionEnded));
            }
        } catch (Throwable ignored) {}
    }

    public static double computeLiIonWearFactor(double levelPct) {
        if (levelPct <= 60.0) return 0.25;
        if (levelPct <= 75.0) return 0.50;
        if (levelPct <= 85.0) return 1.35;
        if (levelPct <= 92.0) return 2.80;
        return 5.55;
    }

    private void startSession(boolean charging, long now, double level, double ccMah, int pluggedType) {
        sessionActive = true;
        sessionCharging = charging;
        sessionStartTs = now;
        sessionStartLevel = level;
        sessionStartChargeCounter = ccMah;
        sessionEndChargeCounter = ccMah;
        sessionCoulombMah = 0.0;
        sessionEnergyWh = 0.0;
        sessionWearCycles = 0.0;
        sessionPeakW = 0.0;
        sessionPeakMa = 0.0;
        sessionScreenOffPeakW = 0.0;
        sessionScreenOffPeakMa = 0.0;
        prevScreenOffW = 0.0;
        sessionPeakTempC = 0.0;
        sessionTempSum = 0.0;
        sessionTempCount = 0;
        sessionMinMv = Integer.MAX_VALUE;
        sessionMaxMv = 0;
        sessionScreenOnMs = 0L;
        sessionScreenOffMs = 0L;
        sessionPluggedType = pluggedType;
        sessionCurveBuckets.clear();
    }

    private JSONArray buildCurveJson() {
        JSONArray arr = new JSONArray();
        try {
            for (Map.Entry<Integer, double[]> e : sessionCurveBuckets.entrySet()) {
                double[] v = e.getValue();
                if (v == null || v[4] <= 0) continue;
                JSONObject pt = new JSONObject();
                pt.put("pct", e.getKey());
                pt.put("avgW", Math.round((v[0] / v[4]) * 10.0) / 10.0);
                pt.put("avgMa", Math.round(v[1] / v[4]));
                pt.put("tempC", Math.round((v[2] / v[4]) * 10.0) / 10.0);
                pt.put("mv", Math.round(v[3] / v[4]));
                arr.put(pt);
            }
        } catch (Throwable ignored) {}
        return arr;
    }

    private void maybeStartStandbyWindow() {
        try {
            if (lastSnapshot == null || lastSnapshot.optBoolean("isPlugged", false)) {
                standbyTracking = false;
                return;
            }
            standbyTracking = true;
            standbyStartTs = System.currentTimeMillis();
            standbyStartLevel = lastSnapshot.optDouble("level", -1);
            standbyStartDeepSleepMs = lastSnapshot.optLong("deepSleepMs", 0L);
            standbyTempSum = 0.0;
            standbyTempCount = 0;
        } catch (Throwable ignored) {}
    }

    private void maybeFinishStandbyWindow() {
        if (!standbyTracking || lastSnapshot == null) {
            standbyTracking = false;
            return;
        }
        try {
            long endTs = System.currentTimeMillis();
            long durMs = endTs - standbyStartTs;
            double endLevel = lastSnapshot.optDouble("level", standbyStartLevel);
            standbyTracking = false;

            // En az 90 dakikalık (1.5 saat) kesintisiz ekran-kapalı bekleme penceresini raporla
            if (durMs < 5400000L || standbyStartLevel < 0 || endLevel > standbyStartLevel + 1.0) {
                return;
            }
            double dropPct = Math.max(0.0, Math.round((standbyStartLevel - endLevel) * 10.0) / 10.0);
            double hours = durMs / 3600000.0;
            double pctPerHour = Math.round((dropPct / hours) * 100.0) / 100.0;
            long deepDelta = Math.max(0L, lastSnapshot.optLong("deepSleepMs", standbyStartDeepSleepMs) - standbyStartDeepSleepMs);
            double deepPct = Math.min(100.0, Math.round((deepDelta * 1000.0) / durMs) / 10.0);
            double avgTemp = standbyTempCount > 0 ? Math.round((standbyTempSum / standbyTempCount) * 10.0) / 10.0 : lastSnapshot.optDouble("tempC", 0);

            JSONArray wakeApps = CommandCenterEngine.findTopWakeAppsInRange(this, standbyStartTs, endTs, 5);

            JSONObject rep = new JSONObject();
            rep.put("id", endTs);
            rep.put("startTs", standbyStartTs);
            rep.put("endTs", endTs);
            rep.put("durationMs", durMs);
            rep.put("startLevel", standbyStartLevel);
            rep.put("endLevel", endLevel);
            rep.put("dropPct", dropPct);
            rep.put("pctPerHour", pctPerHour);
            rep.put("deepSleepPct", deepPct);
            rep.put("avgTempC", avgTemp);
            rep.put("topWakeApps", wakeApps);

            JSONObject state = PilStorage.loadStateObject(this);
            JSONArray reports = state.optJSONArray("standbyReports");
            if (reports == null) { reports = new JSONArray(); state.put("standbyReports", reports); }
            PilStorage.prependCapped(reports, rep, 20);
            PilStorage.saveStateObject(this, state);
        } catch (Throwable ignored) {}
    }

    private void maybeRunAutoRamGuard() {
        try {
            long now = System.currentTimeMillis();
            // En az 30 dakika bekleme (sık temizlik pili artırır, bu yüzden kısıtlı)
            if ((now - lastAutoRamTs) < 1800000L) return;
            JSONObject s = PilStorage.getSettings(this);
            if (s == null || !s.optBoolean("autoRamGuardEnabled", false)) return;
            int threshold = s.optInt("autoRamThresholdPct", 85);

            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            if (mi.totalMem <= 0) return;
            int usedPct = (int) Math.round(((mi.totalMem - mi.availMem) * 100.0) / mi.totalMem);
            if (usedPct >= threshold) {
                lastAutoRamTs = now;
                CommandCenterEngine.runSmartRamCleanup(this, true, null);
                PilWidgetProvider.updateAllWidgets(this, lastSnapshot);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Seçmeli (varsayılan kapalı) günlük önbellek eşik hatırlatıcısı:
     * Arka planda ekranınızı habersiz ele geçirmez; toplam önbellek eşiği aştığında
     * günde en fazla 1 kez bildirim gönderir ve tek dokunuşla Önbellek ekranını açar.
     */
    private void maybeCheckAutoCacheAlert() {
        try {
            long now = System.currentTimeMillis();
            if ((now - lastCacheAlertTs) < 86400000L) return; // En fazla 24 saatte 1
            JSONObject s = PilStorage.getSettings(this);
            if (s == null || !s.optBoolean("autoCacheAlertEnabled", false)) return;
            long thresholdMb = Math.max(200L, s.optLong("autoCacheThresholdMb", 500L));
            long totalBytes = CommandCenterEngine.readTotalAppCacheBytes(this);
            long totalMb = totalBytes / (1024L * 1024L);
            if (totalMb >= thresholdMb) {
                lastCacheAlertTs = now;
                Intent open = new Intent(this, MainActivity.class);
                open.putExtra("open_tab", "cache");
                open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
                PendingIntent pi = PendingIntent.getActivity(this, 7301, open, pFlags);
                Notification n = new NotificationCompat.Builder(this, CH_ALARM)
                    .setSmallIcon(android.R.drawable.ic_menu_delete)
                    .setContentTitle("🧹 " + totalMb + " MB Uygulama Önbelleği Birikti")
                    .setContentText("Tek dokunuşla güvenle temizlemek için Pil Doktoru Önbellek ekranını açın.")
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .build();
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(7301, n);
            }
        } catch (Throwable ignored) {}
    }

    private void finalizeActiveSessionSync() {
        try {
            JSONObject state = PilStorage.loadStateObject(this);
            boolean changed = finalizeActiveSession(state);
            if (changed || pendingDiskFlush) {
                PilStorage.saveStateObjectSync(this, state);
                pendingDiskFlush = false;
            }
        } catch (Throwable ignored) {}
    }

    private boolean finalizeActiveSession(JSONObject state) {
        if (!sessionActive || lastSnapshot == null) {
            sessionActive = false;
            return false;
        }
        long now = System.currentTimeMillis();
        long durMs = now - sessionStartTs;
        double endLevel = lastSnapshot.optDouble("level", sessionStartLevel);
        double deltaLevel = sessionCharging ? (endLevel - sessionStartLevel) : (sessionStartLevel - endLevel);

        if (durMs < 60000L || deltaLevel < 2.0) {
            sessionActive = false;
            return false;
        }

        try {
            double deltaCcMah = (!Double.isNaN(sessionStartChargeCounter) && !Double.isNaN(sessionEndChargeCounter))
                ? Math.abs(sessionEndChargeCounter - sessionStartChargeCounter)
                : Double.NaN;

            double measuredMah = sessionCoulombMah;
            if (!Double.isNaN(deltaCcMah) && deltaCcMah > 30.0) {
                measuredMah = (sessionCoulombMah > 30.0)
                    ? (deltaCcMah * 0.65 + sessionCoulombMah * 0.35)
                    : deltaCcMah;
            }

            double estCapacityMah = -1;
            if (sessionCharging && deltaLevel >= 12.0 && measuredMah > 100.0) {
                double est = measuredMah / (deltaLevel / 100.0);
                if (est >= 1000.0 && est <= 15000.0) {
                    estCapacityMah = Math.round(est);
                    JSONObject capItem = new JSONObject();
                    capItem.put("ts", now);
                    capItem.put("estMah", estCapacityMah);
                    capItem.put("deltaPct", Math.round(deltaLevel * 10.0) / 10.0);
                    capItem.put("weight", Math.min(1.0, deltaLevel / 60.0));
                    JSONArray caps = state.optJSONArray("capacityEstimates");
                    if (caps == null) { caps = new JSONArray(); state.put("capacityEstimates", caps); }
                    PilStorage.prependCapped(caps, capItem, 30);
                }
            }

            double avgW = durMs > 0 ? (sessionEnergyWh / (durMs / 3600000.0)) : 0.0;
            double avgTemp = sessionTempCount > 0 ? (sessionTempSum / sessionTempCount) : 0.0;
            double pctPerHour = durMs > 0 ? (deltaLevel / (durMs / 3600000.0)) : 0.0;

            JSONObject item = new JSONObject();
            item.put("id", now);
            item.put("type", sessionCharging ? "charge" : "discharge");
            item.put("startTs", sessionStartTs);
            item.put("endTs", now);
            item.put("durationMs", durMs);
            item.put("startLevel", sessionStartLevel);
            item.put("endLevel", endLevel);
            item.put("deltaLevel", Math.round(deltaLevel * 10.0) / 10.0);
            item.put("mah", Math.round(measuredMah));
            item.put("wh", Math.round(sessionEnergyWh * 100.0) / 100.0);
            item.put("avgW", Math.round(avgW * 10.0) / 10.0);
            item.put("peakW", Math.round(sessionPeakW * 10.0) / 10.0);
            item.put("peakMa", Math.round(sessionPeakMa));
            item.put("avgTempC", Math.round(avgTemp * 10.0) / 10.0);
            item.put("peakTempC", Math.round(sessionPeakTempC * 10.0) / 10.0);
            item.put("minMv", sessionMinMv == Integer.MAX_VALUE ? 0 : sessionMinMv);
            item.put("maxMv", sessionMaxMv);
            item.put("pctPerHour", Math.round(pctPerHour * 10.0) / 10.0);
            item.put("wearCycles", Math.round(sessionWearCycles * 1000.0) / 1000.0);
            item.put("pluggedType", sessionPluggedType);
            item.put("screenOnMs", sessionScreenOnMs);
            item.put("screenOffMs", sessionScreenOffMs);
            if (sessionCharging) {
                JSONArray curveArr = buildCurveJson();
                if (curveArr.length() > 0) item.put("curve", curveArr);
            }
            if (estCapacityMah > 0) item.put("estCapacityMah", estCapacityMah);

            String key = sessionCharging ? "chargeSessions" : "dischargeSessions";
            JSONArray arr = state.optJSONArray(key);
            if (arr == null) { arr = new JSONArray(); state.put(key, arr); }
            PilStorage.prependCapped(arr, item, sessionCharging ? 80 : 50);
            sessionActive = false;
            return true;
        } catch (Throwable ignored) {
            sessionActive = false;
            return false;
        }
    }

    private void evaluateAlarms(JSONObject s, JSONObject state, long now, double level,
                                boolean isPlugged, boolean isCharging, boolean isFull,
                                double tempC, int voltMv) {
        try {
            int limitPct = s.optInt("chargeLimitPct", 80);
            if (s.optBoolean("chargeLimitEnabled", true) && isPlugged && level >= limitPct && limitPct < 100) {
                if (!chargeLimitFired) {
                    chargeLimitFired = true;
                    triggerAlarm("charge_limit",
                        "🛡️ Şarj Limiti Ulaşıldı (%" + limitPct + ")",
                        String.format(Locale.US, "Pil %%%.0f seviyesine ulaştı. Li-Ion ömrünü korumak için şarjı çıkarabilirsiniz.", level),
                        true);
                    logAlarm(state, now, "Şarj Limiti", String.format(Locale.US, "%%%.0f hedefine ulaşıldı", level));
                }
            } else if (level < limitPct - 3) {
                chargeLimitFired = false;
            }

            if (s.optBoolean("fullAlarmEnabled", true) && isPlugged && (isFull || level >= 100.0)) {
                if (!fullAlarmFired) {
                    fullAlarmFired = true;
                    triggerAlarm("full",
                        "🔋 Pil Tamamen Doldu (%100)",
                        "Batarya %100 doluluğa ulaştı. Aşırı voltaj stresini önlemek için adaptörü çıkarın.",
                        true);
                    logAlarm(state, now, "Tam Şarj", "%100 doluluğa ulaşıldı");
                }
            } else if (level < 97) {
                fullAlarmFired = false;
            }

            int lowPct = s.optInt("lowAlarmPct", 20);
            if (s.optBoolean("lowAlarmEnabled", true) && !isPlugged && level <= lowPct && level > 0) {
                if (!lowAlarmFired) {
                    lowAlarmFired = true;
                    triggerAlarm("low",
                        "🪫 Düşük Pil Uyarısı (%" + Math.round(level) + ")",
                        String.format(Locale.US, "Pil seviyesi %%%d sınırının altına düştü. Derin deşarj pil ömrünü kısaltır.", lowPct),
                        false);
                    logAlarm(state, now, "Düşük Pil", String.format(Locale.US, "%%%.0f seviyesine düştü", level));
                }
            } else if (level >= lowPct + 4) {
                lowAlarmFired = false;
            }

            double highTemp = s.optDouble("highTempC", 42.0);
            if (s.optBoolean("highTempEnabled", true) && tempC >= highTemp && (now - lastHighTempAlarmTs) > 300000L) {
                lastHighTempAlarmTs = now;
                triggerAlarm("high_temp",
                    "🔥 Yüksek Batarya Sıcaklığı (" + String.format(Locale.US, "%.1f°C", tempC) + ")",
                    String.format(Locale.US, "Batarya sıcaklığı %.1f°C sınırını aştı! Şarjı veya ağır yükü durdurmanız önerilir.", highTemp),
                    true);
                logAlarm(state, now, "Yüksek Sıcaklık", String.format(Locale.US, "%.1f°C ölçüldü", tempC));
            }

            double lowTemp = s.optDouble("lowTempC", 5.0);
            if (s.optBoolean("lowTempEnabled", false) && tempC > -30 && tempC <= lowTemp && (now - lastLowTempAlarmTs) > 300000L) {
                lastLowTempAlarmTs = now;
                triggerAlarm("low_temp",
                    "❄️ Düşük Batarya Sıcaklığı (" + String.format(Locale.US, "%.1f°C", tempC) + ")",
                    "Soğuk ortamda şarj etmek lityum kaplama (plating) riski oluşturur.",
                    false);
                logAlarm(state, now, "Düşük Sıcaklık", String.format(Locale.US, "%.1f°C ölçüldü", tempC));
            }

            int highVolt = s.optInt("highVoltMv", 4480);
            if (s.optBoolean("highVoltEnabled", true) && voltMv >= highVolt && (now - lastHighVoltAlarmTs) > 300000L) {
                lastHighVoltAlarmTs = now;
                triggerAlarm("high_volt",
                    "⚡ Yüksek Voltaj Uyarısı (" + String.format(Locale.US, "%.2fV", voltMv / 1000.0) + ")",
                    String.format(Locale.US, "Batarya voltajı %d mV sınırını aştı. Adaptör ve kabloyu kontrol edin.", highVolt),
                    true);
                logAlarm(state, now, "Yüksek Voltaj", voltMv + " mV ölçüldü");
            }
        } catch (Throwable ignored) {}
    }

    private void logAlarm(JSONObject state, long ts, String type, String detail) {
        try {
            JSONObject item = new JSONObject();
            item.put("ts", ts);
            item.put("type", type);
            item.put("detail", detail);
            JSONArray logs = state.optJSONArray("alarmLogs");
            if (logs == null) { logs = new JSONArray(); state.put("alarmLogs", logs); }
            PilStorage.prependCapped(logs, item, 40);
            pendingDiskFlush = true;
        } catch (Throwable ignored) {}
    }

    private void triggerAlarm(String tag, String title, String message, boolean urgent) {
        try {
            JSONObject s = PilStorage.getSettings(this);
            boolean sound = s == null || s.optBoolean("alarmSound", true);
            boolean vib = s == null || s.optBoolean("alarmVibrate", true);

            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pi = PendingIntent.getActivity(
                this, 100 + Math.abs(tag.hashCode() % 50), open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );

            NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH_ALARM)
                .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
                .setContentTitle(title)
                .setContentText(message)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(message))
                .setPriority(urgent ? NotificationCompat.PRIORITY_MAX : NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pi);

            if (sound) {
                Uri uri = RingtoneManager.getDefaultUri(urgent ? RingtoneManager.TYPE_ALARM : RingtoneManager.TYPE_NOTIFICATION);
                if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                b.setSound(uri);
            }
            if (vib) {
                b.setVibrate(new long[]{0, 280, 140, 280, 140, 420});
                try {
                    Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                    if (v != null) {
                        if (Build.VERSION.SDK_INT >= 26) {
                            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 250, 120, 250}, -1));
                        } else {
                            v.vibrate(350);
                        }
                    }
                } catch (Throwable ignored) {}
            }

            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ALARM_BASE + Math.abs(tag.hashCode() % 40), b.build());
            }
        } catch (Throwable ignored) {}
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            NotificationChannel chMon = new NotificationChannel(
                CH_MONITOR,
                "Canlı Pil & Şarj Monitörü",
                NotificationManager.IMPORTANCE_LOW
            );
            chMon.setDescription("Anlık pil yüzdesi, Watt, mA ve sıcaklık bildirim çubuğu göstergesi");
            chMon.setShowBadge(false);
            chMon.enableVibration(false);
            chMon.setSound(null, null);
            nm.createNotificationChannel(chMon);

            NotificationChannel chAlarm = new NotificationChannel(
                CH_ALARM,
                "Pil Koruma Alarmları",
                NotificationManager.IMPORTANCE_HIGH
            );
            chAlarm.setDescription("Şarj limiti, tam şarj, düşük pil, aşırı sıcaklık ve voltaj koruma alarmları");
            chAlarm.enableVibration(true);
            AudioAttributes aa = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
            Uri tone = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            if (tone != null) chAlarm.setSound(tone, aa);
            nm.createNotificationChannel(chAlarm);
        } catch (Throwable ignored) {}
    }

    private Notification buildMonitorNotification(JSONObject snap) {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(
            this, 7001, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String title = "Pil Doktoru Pro — Eco İzleme Aktif";
        String body = "Ultra tasarruflu arka plan pil koruması";

        if (snap != null) {
            double pct = snap.optDouble("level", 0);
            boolean chg = snap.optBoolean("isCharging", false);
            boolean full = snap.optBoolean("isFull", false);
            double w = snap.isNull("powerW") ? Double.NaN : snap.optDouble("powerW", Double.NaN);
            double ma = snap.isNull("currentMa") ? Double.NaN : snap.optDouble("currentMa", Double.NaN);
            double temp = snap.optDouble("tempC", 0);
            int mv = snap.optInt("voltageMv", 0);

            String stateTxt = full ? "Dolu" : (chg ? "Şarj" : "Pil");
            String wTxt = Double.isNaN(w) ? "" : String.format(Locale.US, " • %+.1fW", w);
            title = String.format(Locale.US, "%s %%%.0f%s • %.1f°C",
                chg ? "⚡" : (full ? "✅" : "🔋"), pct, wTxt, temp);

            String maTxt = Double.isNaN(ma) ? "-- mA" : String.format(Locale.US, "%+.0f mA", ma);
            String vTxt = mv > 0 ? String.format(Locale.US, "%.2f V", mv / 1000.0) : "-- V";
            body = String.format(Locale.US, "%s • %s • %s • Uyku %%%.0f",
                stateTxt, maTxt, vTxt, snap.optDouble("deepSleepPct", 0));
        }

        return new NotificationCompat.Builder(this, CH_MONITOR)
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build();
    }

    private void updateMonitorNotification(JSONObject snap) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_MONITOR_ID, buildMonitorNotification(snap));
            }
        } catch (Throwable ignored) {}
    }

    private JSONObject buildActiveSessionJson() {
        JSONObject curSess = new JSONObject();
        try {
            curSess.put("active", sessionActive);
            curSess.put("charging", sessionCharging);
            curSess.put("startTs", sessionStartTs);
            curSess.put("durationMs", sessionActive ? Math.max(0L, System.currentTimeMillis() - sessionStartTs) : 0L);
            curSess.put("startLevel", sessionStartLevel);
            curSess.put("coulombMah", Math.round(sessionCoulombMah * 10.0) / 10.0);
            curSess.put("energyWh", Math.round(sessionEnergyWh * 100.0) / 100.0);
            curSess.put("peakW", Math.round(sessionPeakW * 10.0) / 10.0);
            curSess.put("peakMa", Math.round(sessionPeakMa));
            curSess.put("screenOffPeakW", Math.round(sessionScreenOffPeakW * 10.0) / 10.0);
            curSess.put("screenOffPeakMa", Math.round(sessionScreenOffPeakMa));
            curSess.put("peakTempC", Math.round(sessionPeakTempC * 10.0) / 10.0);
            curSess.put("minMv", sessionMinMv == Integer.MAX_VALUE ? 0 : sessionMinMv);
            curSess.put("maxMv", sessionMaxMv);
            curSess.put("wearCycles", Math.round(sessionWearCycles * 1000.0) / 1000.0);
            curSess.put("screenOnMs", sessionScreenOnMs);
            curSess.put("screenOffMs", sessionScreenOffMs);
            if (sessionCharging) {
                curSess.put("curve", buildCurveJson());
            }
        } catch (Throwable ignored) {}
        return curSess;
    }

    /** Her canlı tikte WebView'e giden ultra hafif (<1 KB) paket. */
    private String buildLightTickJson(JSONObject lastPoint, boolean includeFullState) {
        JSONObject out = new JSONObject();
        try {
            out.put("light", !includeFullState);
            out.put("snapshot", lastSnapshot);
            out.put("serviceRunning", running);
            out.put("overlayActive", hudManager != null && hudManager.isAttached());
            out.put("activeSession", buildActiveSessionJson());
            if (lastPoint != null) out.put("point", lastPoint);
            if (includeFullState) {
                out.put("state", PilStorage.loadStateObject(this));
            }
        } catch (Throwable ignored) {}
        return out.toString();
    }

    /** Uygulama ilk açıldığında veya tam yenilemede çağrılan tam paket. */
    public synchronized String buildTelemetryPayloadJson() {
        JSONObject out = new JSONObject();
        try {
            JSONObject state = PilStorage.loadStateObject(this);
            JSONObject settings = state.optJSONObject("settings");
            if (settings == null) settings = PilStorage.defaultSettings();

            JSONObject snap = lastSnapshot != null
                ? lastSnapshot
                : BatteryReader.readBatterySnapshot(this,
                    settings.optString("polarityMode", "auto"),
                    settings.optBoolean("dualCell", false),
                    settings.optDouble("customDesignMah", 0.0));

            out.put("light", false);
            out.put("snapshot", snap);
            out.put("serviceRunning", running);
            out.put("overlayActive", hudManager != null && hudManager.isAttached());
            out.put("activeSession", buildActiveSessionJson());

            JSONArray hist = new JSONArray();
            synchronized (liveHistory) {
                for (JSONObject p : liveHistory) hist.put(p);
            }
            out.put("history", hist);
            out.put("state", state);
        } catch (Throwable ignored) {}
        return out.toString();
    }
}
