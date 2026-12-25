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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil Doktoru Pro 7/24 Arka Plan Canlı İzleme, Coulomb Kapasite Tahmini,
 * İç Direnç (mΩ) Ölçümü, Şarj/Deşarj Oturum Kaydı, Yüzen HUD ve Akıllı Alarm Servisi.
 */
public class PilMonitorService extends Service {
    public static final String ACTION_START = "com.erhan.pildoktoru.START";
    public static final String ACTION_STOP = "com.erhan.pildoktoru.STOP";
    public static final String ACTION_REFRESH = "com.erhan.pildoktoru.REFRESH";
    public static final String ACTION_OVERLAY_SYNC = "com.erhan.pildoktoru.OVERLAY_SYNC";
    public static final String ACTION_TEST_ALARM = "com.erhan.pildoktoru.TEST_ALARM";

    private static final String CH_MONITOR = "pil_monitor_hud";
    private static final String CH_ALARM = "pil_protect_alarms";
    private static final int NOTIF_MONITOR_ID = 7001;
    private static final int NOTIF_ALARM_BASE = 7100;

    private static volatile boolean running = false;
    private static volatile PilMonitorService instance = null;

    // Bellek içi son 180 örnek (grafik / osiloskop için)
    private static final int MAX_HISTORY_SAMPLES = 180;
    private final Deque<JSONObject> liveHistory = new ArrayDeque<JSONObject>();
    private JSONObject lastSnapshot = null;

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
    private double sessionPeakTempC = 0.0;
    private double sessionTempSum = 0.0;
    private int sessionTempCount = 0;
    private int sessionMinMv = Integer.MAX_VALUE;
    private int sessionMaxMv = 0;
    private long sessionScreenOnMs = 0L;
    private long sessionScreenOffMs = 0L;
    private long sessionDeepSleepStart = 0L;
    private int sessionPluggedType = 0;

    // Alarm tek-sefer / bekleme (cooldown) durumları
    private boolean chargeLimitFired = false;
    private boolean fullAlarmFired = false;
    private boolean lowAlarmFired = false;
    private long lastHighTempAlarmTs = 0L;
    private long lastLowTempAlarmTs = 0L;
    private long lastHighVoltAlarmTs = 0L;
    private long lastUnplugAlarmTs = 0L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FloatingHudManager hudManager;
    private boolean screenInteractive = true;
    private long lastNotifUpdateTs = 0L;
    private long lastStatePersistTs = 0L;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            sampleOnce(false);
            long delay = computeNextIntervalMs();
            handler.postDelayed(this, delay);
        }
    };

    private final BroadcastReceiver sysReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_SCREEN_ON.equals(act)) {
                screenInteractive = true;
                sampleOnce(true);
            } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                screenInteractive = false;
                sampleOnce(false);
            } else if (Intent.ACTION_POWER_CONNECTED.equals(act)
                    || Intent.ACTION_POWER_DISCONNECTED.equals(act)
                    || Intent.ACTION_BATTERY_CHANGED.equals(act)) {
                sampleOnce(true);
            }
        }
    };

    public static boolean isRunning() {
        return running;
    }

    public static PilMonitorService getInstance() {
        return instance;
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
        } else {
            JSONObject s = PilStorage.getSettings(ctx);
            if (s != null && s.optBoolean("overlayEnabled", false) && FloatingHudManager.canDraw(ctx)) {
                startMonitor(ctx);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        hudManager = new FloatingHudManager(this);
        ensureChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            finalizeActiveSessionIfMeaningful();
            if (hudManager != null) hudManager.hide();
            running = false;
            handler.removeCallbacks(tickRunnable);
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
            sampleOnce(true);
            handler.removeCallbacks(tickRunnable);
            handler.postDelayed(tickRunnable, computeNextIntervalMs());
        } else if (ACTION_REFRESH.equals(action)) {
            sampleOnce(true);
        }

        applyOverlayPreference();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        finalizeActiveSessionIfMeaningful();
        running = false;
        instance = null;
        handler.removeCallbacks(tickRunnable);
        if (hudManager != null) hudManager.hide();
        try { unregisterReceiver(sysReceiver); } catch (Throwable ignored) {}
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

    private long computeNextIntervalMs() {
        JSONObject s = PilStorage.getSettings(this);
        long base = s != null ? s.optLong("sampleIntervalMs", 1500L) : 1500L;
        if (base < 1000L) base = 1000L;
        if (base > 10000L) base = 10000L;
        // Ekran kapalı ve şarjda değilse pil dostu 15sn aralık kullan
        boolean plugged = lastSnapshot != null && lastSnapshot.optBoolean("isPlugged", false);
        if (!screenInteractive && !plugged) return 15000L;
        if (!screenInteractive && plugged) return Math.max(base, 4000L);
        return base;
    }

    private synchronized void sampleOnce(boolean forceUi) {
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

            boolean stateDirty = false;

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
                        stateDirty = true;
                    }
                }
            }

            // 2. Kablo takıldı/çıkarıldı geçişi
            if (hasPrevPlugged && prevPlugged && !isPlugged) {
                // Kablo koptu/çıkarıldı
                finalizeActiveSession(state);
                stateDirty = true;
                chargeLimitFired = false;
                fullAlarmFired = false;
                if (settings.optBoolean("unplugAlarmEnabled", false) && (now - lastUnplugAlarmTs) > 15000L) {
                    lastUnplugAlarmTs = now;
                    triggerAlarm("unplug", "🔌 Şarj Kablosu Ayrıldı", String.format(Locale.US, "Şarj kesildi (Seviye: %%%.0f). Gece şarj kontrolü uyarısı.", level), false);
                }
            } else if (hasPrevPlugged && !prevPlugged && isPlugged) {
                // Kablo takıldı -> önceki deşarj oturumunu kapat, şarj oturumu başlat
                finalizeActiveSession(state);
                stateDirty = true;
                lowAlarmFired = false;
            }

            // Oturum başlat
            if (!sessionActive) {
                startSession(isPlugged, now, level, ccMah, pluggedType, snap.optLong("deepSleepMs", 0L));
            }

            // 3. Aktif oturum Coulomb & aşınma & tüketim entegrasyonu
            if (prevSampleTs > 0 && now > prevSampleTs) {
                long dtMs = Math.min(now - prevSampleTs, 60000L);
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
                        // Ekran açık / kapalı ortalama deşarj akımını güncelle (EMA)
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
                        }
                    }
                }

                // Li-Ion voltaj-stres aşınma hesabı (şarj ederken % artışına göre)
                if (isPlugged && prevLevel >= 0 && level > prevLevel) {
                    double dPct = level - prevLevel;
                    double wearFactor = computeLiIonWearFactor(level);
                    double deltaWear = (dPct / 100.0) * wearFactor;
                    sessionWearCycles += deltaWear;
                    double totalWear = state.optDouble("totalWearCycles", 0.0) + deltaWear;
                    state.put("totalWearCycles", Math.round(totalWear * 10000.0) / 10000.0);
                    stateDirty = true;
                }
            }

            if (!Double.isNaN(ccMah)) sessionEndChargeCounter = ccMah;
            if (!Double.isNaN(powerW) && Math.abs(powerW) > sessionPeakW) sessionPeakW = Math.abs(powerW);
            if (!Double.isNaN(curMa) && Math.abs(curMa) > sessionPeakMa) sessionPeakMa = Math.abs(curMa);
            if (tempC > sessionPeakTempC) sessionPeakTempC = tempC;
            if (tempC > 0) { sessionTempSum += tempC; sessionTempCount++; }
            if (voltMv > 0) {
                if (voltMv < sessionMinMv) sessionMinMv = voltMv;
                if (voltMv > sessionMaxMv) sessionMaxMv = voltMv;
            }

            // 4. Koruma Alarmlarını Değerlendir
            evaluateAlarms(settings, state, now, level, isPlugged, isCharging, isFull, tempC, voltMv);

            // 5. Rolling grafik geçmişine ekle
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

            if (stateDirty || (now - lastStatePersistTs) > 30000L) {
                PilStorage.saveStateObject(this, state);
                lastStatePersistTs = now;
            }

            // Bildirim & Floating HUD güncelle
            if (forceUi || (now - lastNotifUpdateTs) >= 2500L) {
                updateMonitorNotification(snap);
                lastNotifUpdateTs = now;
            }
            if (hudManager != null && hudManager.isAttached()) {
                hudManager.update(snap);
            }

            // Açık WebView varsa anlık it
            MainActivity.pushLiveTick(buildTelemetryPayloadJson());
        } catch (Throwable ignored) {}
    }

    /**
     * Li-Ion elektrokimyasal aşınma katsayısı:
     * %0-70 arası düşük voltaj stresi (~0.25x), %70-80 orta (~0.55x),
     * %80-90 yüksek (~1.4x), %90-100 çok yüksek (~2.6x).
     * 0->100% toplamı ~1.0 tam aşınma döngüsüne denk gelir.
     */
    public static double computeLiIonWearFactor(double levelPct) {
        if (levelPct <= 60.0) return 0.25;
        if (levelPct <= 75.0) return 0.50;
        if (levelPct <= 85.0) return 1.35;
        if (levelPct <= 92.0) return 2.80;
        return 5.55;
    }

    private void startSession(boolean charging, long now, double level, double ccMah, int pluggedType, long deepSleepMs) {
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
        sessionPeakTempC = 0.0;
        sessionTempSum = 0.0;
        sessionTempCount = 0;
        sessionMinMv = Integer.MAX_VALUE;
        sessionMaxMv = 0;
        sessionScreenOnMs = 0L;
        sessionScreenOffMs = 0L;
        sessionDeepSleepStart = deepSleepMs;
        sessionPluggedType = pluggedType;
    }

    private void finalizeActiveSessionIfMeaningful() {
        try {
            JSONObject state = PilStorage.loadStateObject(this);
            if (finalizeActiveSession(state)) {
                PilStorage.saveStateObject(this, state);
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

        // En az 1 dakika ve %2 değişim varsa anlamlı oturum olarak kaydet
        if (durMs < 60000L || deltaLevel < 2.0) {
            sessionActive = false;
            return false;
        }

        try {
            double deltaCcMah = (!Double.isNaN(sessionStartChargeCounter) && !Double.isNaN(sessionEndChargeCounter))
                ? Math.abs(sessionEndChargeCounter - sessionStartChargeCounter)
                : Double.NaN;

            // Fuel-gauge charge_counter farkı makulse onu, değilse Coulomb entegrasyonunu kullan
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
            // 1. Şarj Limiti Alarmı (Pil Ömrü Koruyucu — örn. %80)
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

            // 2. Tam Şarj (%100) Alarmı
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

            // 3. Düşük Pil Alarmı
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

            // 4. Yüksek Sıcaklık Alarmı
            double highTemp = s.optDouble("highTempC", 42.0);
            if (s.optBoolean("highTempEnabled", true) && tempC >= highTemp && (now - lastHighTempAlarmTs) > 300000L) {
                lastHighTempAlarmTs = now;
                triggerAlarm("high_temp",
                    "🔥 Yüksek Batarya Sıcaklığı (" + String.format(Locale.US, "%.1f°C", tempC) + ")",
                    String.format(Locale.US, "Batarya sıcaklığı %.1f°C sınırını aştı! Şarjı veya ağır yükü durdurmanız önerilir.", highTemp),
                    true);
                logAlarm(state, now, "Yüksek Sıcaklık", String.format(Locale.US, "%.1f°C ölçüldü", tempC));
            }

            // 5. Düşük Sıcaklık Alarmı
            double lowTemp = s.optDouble("lowTempC", 5.0);
            if (s.optBoolean("lowTempEnabled", false) && tempC > -30 && tempC <= lowTemp && (now - lastLowTempAlarmTs) > 300000L) {
                lastLowTempAlarmTs = now;
                triggerAlarm("low_temp",
                    "❄️ Düşük Batarya Sıcaklığı (" + String.format(Locale.US, "%.1f°C", tempC) + ")",
                    "Soğuk ortamda şarj etmek lityum kaplama (plating) riski oluşturur.",
                    false);
                logAlarm(state, now, "Düşük Sıcaklık", String.format(Locale.US, "%.1f°C ölçüldü", tempC));
            }

            // 6. Yüksek Voltaj Alarmı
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

        String title = "Pil Doktoru Pro — Canlı İzleme Aktif";
        String body = "Pil verileri gerçek zamanlı ölçülüyor...";

        if (snap != null) {
            double pct = snap.optDouble("level", 0);
            boolean chg = snap.optBoolean("isCharging", false);
            boolean full = snap.optBoolean("isFull", false);
            double w = snap.isNull("powerW") ? Double.NaN : snap.optDouble("powerW", Double.NaN);
            double ma = snap.isNull("currentMa") ? Double.NaN : snap.optDouble("currentMa", Double.NaN);
            double temp = snap.optDouble("tempC", 0);
            int mv = snap.optInt("voltageMv", 0);

            String stateTxt = full ? "Dolu" : (chg ? "Şarj Oluyor" : "Deşarj");
            String wTxt = Double.isNaN(w) ? "" : String.format(Locale.US, " • %+.1fW", w);
            title = String.format(Locale.US, "%s %%%.0f%s • %.1f°C",
                chg ? "⚡" : (full ? "✅" : "🔋"), pct, wTxt, temp);

            String maTxt = Double.isNaN(ma) ? "-- mA" : String.format(Locale.US, "%+.0f mA", ma);
            String vTxt = mv > 0 ? String.format(Locale.US, "%.2f V", mv / 1000.0) : "-- V";
            body = String.format(Locale.US, "%s • %s • %s • Derin Uyku %%%.0f",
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

    /** UI için canlı anlık veri + aktif oturum + grafik noktaları + durum özetini JSON olarak üretir. */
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

            out.put("snapshot", snap);
            out.put("serviceRunning", running);
            out.put("overlayActive", hudManager != null && hudManager.isAttached());

            JSONObject curSess = new JSONObject();
            curSess.put("active", sessionActive);
            curSess.put("charging", sessionCharging);
            curSess.put("startTs", sessionStartTs);
            curSess.put("durationMs", sessionActive ? Math.max(0L, System.currentTimeMillis() - sessionStartTs) : 0L);
            curSess.put("startLevel", sessionStartLevel);
            curSess.put("coulombMah", Math.round(sessionCoulombMah * 10.0) / 10.0);
            curSess.put("energyWh", Math.round(sessionEnergyWh * 100.0) / 100.0);
            curSess.put("peakW", Math.round(sessionPeakW * 10.0) / 10.0);
            curSess.put("peakMa", Math.round(sessionPeakMa));
            curSess.put("peakTempC", Math.round(sessionPeakTempC * 10.0) / 10.0);
            curSess.put("minMv", sessionMinMv == Integer.MAX_VALUE ? 0 : sessionMinMv);
            curSess.put("maxMv", sessionMaxMv);
            curSess.put("wearCycles", Math.round(sessionWearCycles * 1000.0) / 1000.0);
            curSess.put("screenOnMs", sessionScreenOnMs);
            curSess.put("screenOffMs", sessionScreenOffMs);
            out.put("activeSession", curSess);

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
