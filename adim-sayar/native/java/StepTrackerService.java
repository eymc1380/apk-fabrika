package com.erhan.adimsayar;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.text.NumberFormat;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Adım Sayar Pro — Pil Dostu 7/24 Donanım Adım Sensörü & Akıllı Yürüyüş Kronometre Servisi.
 *
 * - Öncelik 1: Sensor.TYPE_STEP_COUNTER (donanım sensör hub'ı — Derin Uyku dostu, sıfır adım kaybı).
 * - Öncelik 2: Sensor.TYPE_STEP_DETECTOR.
 * - Öncelik 3: Akıllı İvmeölçer (TYPE_ACCELEROMETER) yedek algoritması.
 * - Ekran kapalı ve kronometre durgunken zamanlayıcı çalışmaz; yalnızca olay tabanlı günceller.
 */
public class StepTrackerService extends Service implements SensorEventListener {
    public static final String ACTION_START = "com.erhan.adimsayar.START";
    public static final String ACTION_STOP = "com.erhan.adimsayar.STOP";
    public static final String ACTION_SW_TOGGLE = "com.erhan.adimsayar.SW_TOGGLE";
    public static final String ACTION_SW_START = "com.erhan.adimsayar.SW_START";
    public static final String ACTION_SW_PAUSE = "com.erhan.adimsayar.SW_PAUSE";
    public static final String ACTION_SW_LAP = "com.erhan.adimsayar.SW_LAP";
    public static final String ACTION_SW_RESET = "com.erhan.adimsayar.SW_RESET";
    public static final String ACTION_SW_SAVE_RESET = "com.erhan.adimsayar.SW_SAVE_RESET";
    public static final String ACTION_REFRESH = "com.erhan.adimsayar.REFRESH";

    private static final String CH_TRACKER = "adim_tracker_live";
    private static final String CH_MILESTONE = "adim_milestones";
    private static final int NOTIF_TRACKER_ID = 8201;
    private static final int NOTIF_MILESTONE_BASE = 8300;

    private static volatile boolean running = false;
    private static volatile boolean uiVisible = false;
    private static volatile StepTrackerService instance = null;

    private SensorManager sensorManager;
    private Sensor activeSensor;
    private String activeSensorType = "NONE";
    private String activeSensorName = "Sensör bekleniyor";
    private boolean screenInteractive = true;

    private HandlerThread workerThread;
    private Handler workerHandler;

    // Canlı kadans ve otomatik kronometre başlatma tamponları
    private final Deque<Long> recentStepTimes = new ArrayDeque<Long>();
    private final Deque<Long> autoStartBurst = new ArrayDeque<Long>();
    private long lastActivityStepTs = 0L;
    private long lastPersistTs = 0L;
    private long lastWidgetPushTs = 0L;
    private long lastNotifPushTs = 0L;
    private long lastInactivityNotifyTs = 0L;

    // İvmeölçer yedek adım dedektörü durumu
    private float accelGravity = 9.81f;
    private float accelPrevFiltered = 0f;
    private long accelLastStepTs = 0L;
    private int accelBurstCount = 0;

    private final Runnable tickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            handlePeriodicTick();
            scheduleNextTick();
        }
    };

    private final BroadcastReceiver sysReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null || workerHandler == null) return;
            final String act = intent.getAction();
            workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (Intent.ACTION_SCREEN_ON.equals(act)) {
                        screenInteractive = true;
                        reRegisterSensorForPowerMode();
                        checkRolloverAndNotify(true);
                        scheduleNextTick();
                    } else if (Intent.ACTION_SCREEN_OFF.equals(act)) {
                        screenInteractive = false;
                        StepStorage.persistCachedState(getApplicationContext());
                        reRegisterSensorForPowerMode();
                        scheduleNextTick();
                    } else if (Intent.ACTION_DATE_CHANGED.equals(act) || Intent.ACTION_TIME_CHANGED.equals(act)) {
                        checkRolloverAndNotify(true);
                    }
                }
            });
        }
    };

    public static boolean isRunning() {
        return running;
    }

    public static StepTrackerService getInstance() {
        return instance;
    }

    public static void setUiVisible(boolean visible) {
        uiVisible = visible;
        StepTrackerService svc = instance;
        if (svc != null && svc.workerHandler != null) {
            svc.workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    StepTrackerService cur = instance;
                    if (cur != null) {
                        cur.checkRolloverAndNotify(false);
                        cur.scheduleNextTick();
                        if (uiVisible) {
                            MainActivity.pushLiveTick(cur.buildLivePayloadJson());
                        }
                    }
                }
            });
        }
    }

    public static void startTracker(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), StepTrackerService.class);
            i.setAction(ACTION_START);
            if (Build.VERSION.SDK_INT >= 26) {
                ContextCompat.startForegroundService(ctx.getApplicationContext(), i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static void stopTracker(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), StepTrackerService.class);
            i.setAction(ACTION_STOP);
            ctx.getApplicationContext().startService(i);
        } catch (Throwable ignored) {}
    }

    public static void sendAction(Context ctx, String action) {
        if (ctx == null || action == null) return;
        try {
            Intent i = new Intent(ctx.getApplicationContext(), StepTrackerService.class);
            i.setAction(action);
            if (Build.VERSION.SDK_INT >= 26 && !running) {
                ContextCompat.startForegroundService(ctx.getApplicationContext(), i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static boolean hasActivityRecognitionPermission(Context ctx) {
        if (Build.VERSION.SDK_INT < 29) return true;
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION)
            == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        running = true;

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            screenInteractive = Build.VERSION.SDK_INT >= 20 ? pm.isInteractive() : true;
        }

        createNotificationChannels();
        startForegroundSafe();

        workerThread = new HandlerThread("AdimSayarWorker");
        workerThread.start();
        workerHandler = new Handler(workerThread.getLooper());

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_DATE_CHANGED);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(sysReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(sysReceiver, filter);
            }
        } catch (Throwable ignored) {}

        workerHandler.post(new Runnable() {
            @Override
            public void run() {
                registerBestSensor();
                checkRolloverAndNotify(true);
                scheduleNextTick();
            }
        });
    }

    @Override
    public int onStartCommand(final Intent intent, int flags, int startId) {
        running = true;
        startForegroundSafe();
        final String action = intent != null ? intent.getAction() : ACTION_START;

        if (ACTION_STOP.equals(action)) {
            running = false;
            StepStorage.persistCachedState(getApplicationContext());
            try { stopForeground(true); } catch (Throwable ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }

        if (workerHandler != null) {
            workerHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (activeSensor == null) registerBestSensor();
                    if (ACTION_SW_TOGGLE.equals(action)) {
                        toggleStopwatchInternal();
                    } else if (ACTION_SW_START.equals(action)) {
                        startStopwatchInternal(false);
                    } else if (ACTION_SW_PAUSE.equals(action)) {
                        pauseStopwatchInternal(false);
                    } else if (ACTION_SW_LAP.equals(action)) {
                        String label = intent != null ? intent.getStringExtra("label") : "";
                        lapStopwatchInternal(label);
                    } else if (ACTION_SW_RESET.equals(action)) {
                        resetStopwatchInternal(false, "");
                    } else if (ACTION_SW_SAVE_RESET.equals(action)) {
                        String note = intent != null ? intent.getStringExtra("note") : "";
                        resetStopwatchInternal(true, note);
                    } else if (ACTION_REFRESH.equals(action)) {
                        registerBestSensor();
                        checkRolloverAndNotify(true);
                    } else {
                        checkRolloverAndNotify(true);
                    }
                    scheduleNextTick();
                }
            });
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        try { unregisterReceiver(sysReceiver); } catch (Throwable ignored) {}
        try {
            if (sensorManager != null) sensorManager.unregisterListener(this);
        } catch (Throwable ignored) {}
        if (workerHandler != null) {
            workerHandler.removeCallbacksAndMessages(null);
        }
        StepStorage.persistCachedState(getApplicationContext());
        if (workerThread != null) {
            try { workerThread.quitSafely(); } catch (Throwable ignored) {}
        }
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public void reloadSensorAndSettings() {
        if (workerHandler == null) return;
        workerHandler.post(new Runnable() {
            @Override
            public void run() {
                registerBestSensor();
                checkRolloverAndNotify(true);
                scheduleNextTick();
            }
        });
    }

    private void registerBestSensor() {
        if (sensorManager == null) return;
        try {
            sensorManager.unregisterListener(this);
        } catch (Throwable ignored) {}

        activeSensor = null;
        activeSensorType = "NONE";
        activeSensorName = "Sensör bulunamadı";

        boolean hasPerm = hasActivityRecognitionPermission(this);
        if (hasPerm) {
            Sensor stepCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
            if (stepCounter != null) {
                activeSensor = stepCounter;
                activeSensorType = "STEP_COUNTER";
                activeSensorName = stepCounter.getName() != null ? stepCounter.getName() : "Donanım Adım Sayacı";
            } else {
                Sensor stepDetector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR);
                if (stepDetector != null) {
                    activeSensor = stepDetector;
                    activeSensorType = "STEP_DETECTOR";
                    activeSensorName = stepDetector.getName() != null ? stepDetector.getName() : "Donanım Adım Algılayıcı";
                }
            }
        }

        if (activeSensor == null) {
            Sensor accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (accel != null) {
                activeSensor = accel;
                activeSensorType = hasPerm ? "ACCELEROMETER" : "ACCELEROMETER_FALLBACK";
                activeSensorName = hasPerm
                    ? "İvmeölçer Yedek Motoru"
                    : "İvmeölçer (Aktivite izni bekleniyor)";
            }
        }

        if (activeSensor != null) {
            reRegisterSensorForPowerMode();
        }

        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                JSONObject sensorObj = st.optJSONObject("sensor");
                if (sensorObj != null) {
                    sensorObj.put("activeSensorType", activeSensorType);
                    sensorObj.put("activeSensorName", activeSensorName);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void reRegisterSensorForPowerMode() {
        if (sensorManager == null || activeSensor == null) return;
        try {
            sensorManager.unregisterListener(this);
            if ("STEP_COUNTER".equals(activeSensorType)) {
                // Ekran açıkken anlık (0 gecikme), ekran kapalıyken donanım batch (pil dostu 8 sn)
                int latencyUs = (screenInteractive || uiVisible || isStopwatchRunningFast()) ? 0 : 8_000_000;
                if (Build.VERSION.SDK_INT >= 19) {
                    sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_NORMAL, latencyUs, workerHandler);
                } else {
                    sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_NORMAL, workerHandler);
                }
            } else if ("STEP_DETECTOR".equals(activeSensorType)) {
                sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_NORMAL, workerHandler);
            } else {
                sensorManager.registerListener(this, activeSensor, SensorManager.SENSOR_DELAY_GAME, workerHandler);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.sensor == null || event.values == null || event.values.length == 0) return;
        int type = event.sensor.getType();
        if (type == Sensor.TYPE_STEP_COUNTER) {
            float rawTotal = event.values[0];
            if (Float.isNaN(rawTotal) || rawTotal < 0f) return;
            int delta = 0;
            synchronized (StepStorage.getLock()) {
                try {
                    JSONObject st = StepStorage.loadStateObject(this);
                    JSONObject sensorObj = st.optJSONObject("sensor");
                    double prevRaw = sensorObj != null ? sensorObj.optDouble("lastRawCounter", -1.0) : -1.0;
                    if (prevRaw < 0.0) {
                        // İlk okuma: başlangıç referansı olarak kaydet
                        delta = 0;
                    } else if (rawTotal >= prevRaw) {
                        delta = (int) Math.round(rawTotal - prevRaw);
                    } else {
                        // Cihaz yeniden başlamış (donanım sayacı sıfırlanmış)
                        delta = (int) Math.round(rawTotal);
                    }
                    // Aşırı anormal sıçramayı koru
                    if (delta > 25000) delta = 0;
                    if (sensorObj != null) {
                        sensorObj.put("lastRawCounter", (double) rawTotal);
                    }
                } catch (Throwable ignored) {}
            }
            if (delta > 0) {
                onStepsDetected(delta);
            } else {
                checkRolloverAndNotify(false);
            }
        } else if (type == Sensor.TYPE_STEP_DETECTOR) {
            onStepsDetected(1);
        } else if (type == Sensor.TYPE_ACCELEROMETER) {
            processAccelerometerSample(event.values[0], event.values[1], event.values[2]);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
        // Bilinçli olarak boş
    }

    private void processAccelerometerSample(float ax, float ay, float az) {
        float mag = (float) Math.sqrt(ax * ax + ay * ay + az * az);
        accelGravity = 0.88f * accelGravity + 0.12f * mag;
        float linear = mag - accelGravity;

        JSONObject settings = StepStorage.getSettings(this);
        String sens = settings != null ? settings.optString("sensitivity", "medium") : "medium";
        float threshold = "high".equals(sens) ? 1.55f : ("low".equals(sens) ? 2.65f : 2.05f);

        long now = System.currentTimeMillis();
        if (accelPrevFiltered <= threshold && linear > threshold) {
            long dt = now - accelLastStepTs;
            if (dt >= 290L) {
                if (dt > 1800L) {
                    accelBurstCount = 1;
                } else {
                    accelBurstCount++;
                }
                accelLastStepTs = now;
                if (accelBurstCount == 3) {
                    onStepsDetected(3);
                } else if (accelBurstCount > 3) {
                    onStepsDetected(1);
                }
            }
        }
        accelPrevFiltered = linear;
    }

    private void onStepsDetected(int deltaSteps) {
        if (deltaSteps <= 0) return;
        long now = System.currentTimeMillis();

        // Canlı kadans tamponu
        int cap = Math.min(deltaSteps, 30);
        for (int i = 0; i < cap; i++) {
            recentStepTimes.addLast(now);
            autoStartBurst.addLast(now);
        }
        trimDeques(now);

        boolean celebrateGoal = false;
        boolean celebrateRecord = false;
        int recordNewSteps = 0;
        double recordNewKm = 0.0;
        int kmMilestoneHit = 0;
        int goalStepsVal = 10000;
        boolean vibrateEnabled = true;

        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                StepStorage.rolloverDayIfNeededLocked(st);
                JSONObject settings = st.optJSONObject("settings");
                JSONObject today = st.optJSONObject("today");
                JSONObject sw = st.optJSONObject("stopwatch");

                double strideCm = StepStorage.computeStrideCm(settings);
                double deltaKm = StepStorage.stepsToKm(deltaSteps, strideCm);
                vibrateEnabled = settings.optBoolean("vibrateOnAlerts", true);
                goalStepsVal = settings.optInt("dailyGoal", 10000);

                // Bugünün adım ve KM değerini artır
                int newTodaySteps = today.optInt("steps", 0) + deltaSteps;
                double newTodayKm = StepStorage.stepsToKm(newTodaySteps, strideCm);
                today.put("steps", newTodaySteps);
                today.put("distanceKm", newTodayKm);

                if (today.optLong("firstStepTime", 0L) == 0L) {
                    today.put("firstStepTime", now);
                }
                long prevLastStep = today.optLong("lastStepTime", 0L);
                if (prevLastStep > 0L) {
                    long gap = now - prevLastStep;
                    if (gap > 0L && gap <= 12000L) {
                        today.put("activeMs", today.optLong("activeMs", 0L) + gap);
                    } else {
                        // Batch sensör raporu: adım başına ~550ms tahmini aktif süre
                        today.put("activeMs", today.optLong("activeMs", 0L) + Math.min(deltaSteps * 550L, 60000L));
                    }
                } else {
                    today.put("activeMs", today.optLong("activeMs", 0L) + deltaSteps * 550L);
                }
                today.put("lastStepTime", now);

                // Saatlik dağılım
                int hr = StepStorage.currentHourOfDay();
                JSONArray hourly = today.optJSONArray("hourly");
                if (hourly != null && hr >= 0 && hr < 24) {
                    hourly.put(hr, hourly.optInt(hr, 0) + deltaSteps);
                }

                // Ömür boyu toplamlar
                st.put("lifetimeSteps", st.optLong("lifetimeSteps", 0L) + deltaSteps);
                st.put("lifetimeKm", st.optDouble("lifetimeKm", 0.0) + deltaKm);

                // Akıllı Adım Başlangıç Kronometresi
                boolean swRunning = sw.optBoolean("running", false);
                boolean swPausedByAuto = sw.optBoolean("pausedByAuto", false);
                boolean swManualPause = sw.optBoolean("manuallyPaused", false);
                boolean autoStartSw = settings.optBoolean("autoStartStopwatch", true);

                if (swRunning) {
                    sw.put("steps", sw.optInt("steps", 0) + deltaSteps);
                    sw.put("distanceKm", StepStorage.stepsToKm(sw.optInt("steps", 0), strideCm));
                } else if (autoStartSw && swPausedByAuto) {
                    // Otomatik duraklatılmış kronometreyi adım gelince otomatik devam ettir
                    sw.put("running", true);
                    sw.put("pausedByAuto", false);
                    sw.put("startEpochMs", now);
                    sw.put("steps", sw.optInt("steps", 0) + deltaSteps);
                    sw.put("distanceKm", StepStorage.stepsToKm(sw.optInt("steps", 0), strideCm));
                } else if (autoStartSw && !swManualPause && sw.optLong("accumulatedMs", 0L) == 0L && autoStartBurst.size() >= 4) {
                    // 6 saniye içinde en az 4 adım algılandı -> yürüyüş kronometresini otomatik başlat!
                    long burstStart = autoStartBurst.peekFirst() != null ? autoStartBurst.peekFirst() : now;
                    int burstSteps = Math.max(deltaSteps, autoStartBurst.size());
                    sw.put("running", true);
                    sw.put("pausedByAuto", false);
                    sw.put("manuallyPaused", false);
                    sw.put("autoStarted", true);
                    sw.put("startEpochMs", burstStart);
                    sw.put("sessionStartedAt", burstStart);
                    sw.put("accumulatedMs", 0L);
                    sw.put("steps", burstSteps);
                    sw.put("distanceKm", StepStorage.stepsToKm(burstSteps, strideCm));
                }

                // Rekorları yeniden hesapla
                StepStorage.recomputeRecordsLocked(st);

                // Hedef kutlaması
                if (settings.optBoolean("goalAlert", true) && !today.optBoolean("goalCelebrated", false) && newTodaySteps >= goalStepsVal) {
                    today.put("goalCelebrated", true);
                    celebrateGoal = true;
                }

                // Kendi rekoru kırılma kutlaması (daha önceki bir rekoru geçince!)
                int prevRecordRef = today.optInt("dayStartRecordSteps", 0);
                if (settings.optBoolean("recordAlert", true)
                    && prevRecordRef > 0
                    && !today.optBoolean("recordCelebrated", false)
                    && newTodaySteps > prevRecordRef) {
                    today.put("recordCelebrated", true);
                    celebrateRecord = true;
                    recordNewSteps = newTodaySteps;
                    recordNewKm = newTodayKm;
                }

                // Her 1 KM dönüm noktası bildirimi
                int wholeKm = (int) Math.floor(newTodayKm);
                int prevKmMark = today.optInt("lastKmMilestone", 0);
                if (settings.optBoolean("kmMilestoneAlert", true) && wholeKm > prevKmMark && wholeKm >= 1) {
                    today.put("lastKmMilestone", wholeKm);
                    kmMilestoneHit = wholeKm;
                }
            } catch (Throwable ignored) {}
        }

        lastActivityStepTs = now;

        // Kutlama bildirimleri
        if (celebrateRecord) {
            fireMilestoneNotification(
                NOTIF_MILESTONE_BASE + 1,
                "🏆 YENİ KİŞİSEL REKOR!",
                String.format(Locale.US, "Tebrikler! %s adım (%.2f km) ile kendi rekorunuzu kırdınız!", formatInt(recordNewSteps), recordNewKm),
                vibrateEnabled,
                true
            );
        } else if (celebrateGoal) {
            fireMilestoneNotification(
                NOTIF_MILESTONE_BASE + 2,
                "🎯 Günlük Hedef Tamamlandı!",
                String.format(Locale.US, "Harika! Bugünkü %s adım hedefinize ulaştınız.", formatInt(goalStepsVal)),
                vibrateEnabled,
                false
            );
        } else if (kmMilestoneHit > 0) {
            fireMilestoneNotification(
                NOTIF_MILESTONE_BASE + 3,
                "📍 " + kmMilestoneHit + " KM Tamamlandı!",
                "Yürüyüşünüz harika gidiyor. Adım Sayar Pro ile devam!",
                vibrateEnabled,
                false
            );
        }

        // Diske akıllı kısıtlamayla yaz (her 15 sn'de bir veya kutlama anında)
        if (celebrateGoal || celebrateRecord || kmMilestoneHit > 0 || (now - lastPersistTs >= 15000L)) {
            StepStorage.persistCachedState(getApplicationContext());
            lastPersistTs = now;
        }

        // Bildirim ve widget güncellemesi (kısıtlamalı)
        if (now - lastNotifPushTs >= 2500L || celebrateGoal || celebrateRecord) {
            updateOngoingNotification();
            lastNotifPushTs = now;
        }
        if (now - lastWidgetPushTs >= 4000L || celebrateGoal || celebrateRecord) {
            pushWidgetsNow();
            lastWidgetPushTs = now;
        }

        if (uiVisible) {
            MainActivity.pushLiveTick(buildLivePayloadJson());
        }
        scheduleNextTick();
    }

    private void handlePeriodicTick() {
        long now = System.currentTimeMillis();
        trimDeques(now);

        boolean swChanged = false;
        boolean swRunning = false;
        boolean inactivityHit = false;
        int inactMins = 60;
        boolean vibrate = true;

        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                boolean rolled = StepStorage.rolloverDayIfNeededLocked(st);
                JSONObject settings = st.optJSONObject("settings");
                JSONObject sw = st.optJSONObject("stopwatch");
                JSONObject today = st.optJSONObject("today");
                vibrate = settings.optBoolean("vibrateOnAlerts", true);

                swRunning = sw.optBoolean("running", false);
                int autoPauseSec = settings.optInt("autoPauseStopwatchSec", 20);
                if (swRunning && autoPauseSec > 0 && lastActivityStepTs > 0L) {
                    long idleSec = (now - lastActivityStepTs) / 1000L;
                    // Sadece kronometre en az autoPauseSec süredir açıksa otomatik duraklat
                    long runSinceStartSec = (now - sw.optLong("startEpochMs", now)) / 1000L;
                    if (idleSec >= autoPauseSec && runSinceStartSec >= autoPauseSec) {
                        long elapsedPart = Math.max(0L, now - sw.optLong("startEpochMs", now));
                        sw.put("accumulatedMs", sw.optLong("accumulatedMs", 0L) + elapsedPart);
                        sw.put("running", false);
                        sw.put("pausedByAuto", true);
                        swRunning = false;
                        swChanged = true;
                    }
                }

                // Hareketsizlik uyarısı (sadece 09:00 - 21:00 arası, ekran açıkken)
                if (screenInteractive && settings.optBoolean("inactivityAlert", false)) {
                    int hr = StepStorage.currentHourOfDay();
                    inactMins = Math.max(20, settings.optInt("inactivityMinutes", 60));
                    long lastStep = today.optLong("lastStepTime", 0L);
                    if (hr >= 9 && hr <= 21 && lastStep > 0L) {
                        long idleMs = now - lastStep;
                        if (idleMs >= inactMins * 60_000L && (now - lastInactivityNotifyTs) >= inactMins * 60_000L) {
                            inactivityHit = true;
                            lastInactivityNotifyTs = now;
                        }
                    }
                }

                if (rolled || swChanged) {
                    StepStorage.persistCachedState(getApplicationContext());
                }
            } catch (Throwable ignored) {}
        }

        if (inactivityHit) {
            fireMilestoneNotification(
                NOTIF_MILESTONE_BASE + 4,
                "🚶 Hareket Zamanı!",
                inactMins + " dakikadır hareketsizsiniz. Kısa bir yürüyüş enerjinizi tazeler!",
                vibrate,
                false
            );
        }

        if (swChanged || swRunning || uiVisible) {
            if (now - lastNotifPushTs >= (swRunning ? 5000L : 15000L) || swChanged) {
                updateOngoingNotification();
                lastNotifPushTs = now;
            }
            if (swChanged || (swRunning && now - lastWidgetPushTs >= 15000L)) {
                pushWidgetsNow();
                lastWidgetPushTs = now;
            }
        }

        if (uiVisible) {
            MainActivity.pushLiveTick(buildLivePayloadJson());
        }
    }

    private void scheduleNextTick() {
        if (workerHandler == null) return;
        workerHandler.removeCallbacks(tickerRunnable);
        if (!running) return;

        boolean swRunning = isStopwatchRunningFast();
        if (uiVisible) {
            // Arayüz açıkken akıcı 1 saniyelik güncelleme
            workerHandler.postDelayed(tickerRunnable, 1000L);
        } else if (swRunning) {
            // Kronometre aktifken otomatik duraklatma + bildirim için 5 saniyede bir hafif kontrol
            workerHandler.postDelayed(tickerRunnable, 5000L);
        } else if (screenInteractive) {
            // Ekran açık, kronometre kapalı: yalnızca hareketsizlik / gün değişimi için 60 saniye
            workerHandler.postDelayed(tickerRunnable, 60000L);
        }
        // Ekran kapalı ve kronometre çalışmıyorken: SIFIR zamanlayıcı! %100 Derin Uyku!
    }

    private boolean isStopwatchRunningFast() {
        synchronized (StepStorage.getLock()) {
            JSONObject st = StepStorage.loadStateObject(this);
            JSONObject sw = st.optJSONObject("stopwatch");
            return sw != null && sw.optBoolean("running", false);
        }
    }

    private void trimDeques(long now) {
        while (!recentStepTimes.isEmpty() && (now - recentStepTimes.peekFirst()) > 20000L) {
            recentStepTimes.removeFirst();
        }
        while (!autoStartBurst.isEmpty() && (now - autoStartBurst.peekFirst()) > 6500L) {
            autoStartBurst.removeFirst();
        }
    }

    // === KRONOMETRE KONTROL METOTLARI ===

    public String toggleStopwatchSync() {
        toggleStopwatchInternal();
        return buildLivePayloadJson();
    }

    public String startStopwatchSync() {
        startStopwatchInternal(false);
        return buildLivePayloadJson();
    }

    public String pauseStopwatchSync() {
        pauseStopwatchInternal(false);
        return buildLivePayloadJson();
    }

    public String lapStopwatchSync(String label) {
        lapStopwatchInternal(label);
        return buildLivePayloadJson();
    }

    public String resetStopwatchSync(boolean saveSession, String note) {
        resetStopwatchInternal(saveSession, note);
        return buildLivePayloadJson();
    }

    private void toggleStopwatchInternal() {
        boolean isRun = isStopwatchRunningFast();
        if (isRun) pauseStopwatchInternal(false);
        else startStopwatchInternal(false);
    }

    private void startStopwatchInternal(boolean auto) {
        long now = System.currentTimeMillis();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                StepStorage.rolloverDayIfNeededLocked(st);
                JSONObject sw = st.optJSONObject("stopwatch");
                if (!sw.optBoolean("running", false)) {
                    sw.put("running", true);
                    sw.put("pausedByAuto", false);
                    sw.put("manuallyPaused", false);
                    sw.put("startEpochMs", now);
                    if (sw.optLong("sessionStartedAt", 0L) == 0L) {
                        sw.put("sessionStartedAt", now);
                        sw.put("autoStarted", auto);
                    }
                    StepStorage.persistCachedState(getApplicationContext());
                }
            } catch (Throwable ignored) {}
        }
        lastActivityStepTs = now;
        reRegisterSensorForPowerMode();
        updateOngoingNotification();
        pushWidgetsNow();
        if (uiVisible) MainActivity.pushLiveTick(buildLivePayloadJson());
        scheduleNextTick();
    }

    private void pauseStopwatchInternal(boolean byAuto) {
        long now = System.currentTimeMillis();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                JSONObject sw = st.optJSONObject("stopwatch");
                if (sw.optBoolean("running", false)) {
                    long delta = Math.max(0L, now - sw.optLong("startEpochMs", now));
                    sw.put("accumulatedMs", sw.optLong("accumulatedMs", 0L) + delta);
                    sw.put("running", false);
                    sw.put("pausedByAuto", byAuto);
                    sw.put("manuallyPaused", !byAuto);
                    StepStorage.persistCachedState(getApplicationContext());
                }
            } catch (Throwable ignored) {}
        }
        reRegisterSensorForPowerMode();
        updateOngoingNotification();
        pushWidgetsNow();
        if (uiVisible) MainActivity.pushLiveTick(buildLivePayloadJson());
        scheduleNextTick();
    }

    private void lapStopwatchInternal(String customLabel) {
        long now = System.currentTimeMillis();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                JSONObject sw = st.optJSONObject("stopwatch");
                long totalMs = computeStopwatchElapsedMsLocked(sw, now);
                if (totalMs <= 0L) return;

                int totalSteps = sw.optInt("steps", 0);
                double totalKm = sw.optDouble("distanceKm", 0.0);

                long splitMs = Math.max(0L, totalMs - sw.optLong("lastLapElapsedMs", 0L));
                int splitSteps = Math.max(0, totalSteps - sw.optInt("lastLapSteps", 0));
                double splitKm = Math.max(0.0, totalKm - sw.optDouble("lastLapKm", 0.0));

                JSONArray laps = sw.optJSONArray("laps");
                if (laps == null) laps = new JSONArray();
                int idx = laps.length() + 1;

                JSONObject lap = new JSONObject();
                lap.put("index", idx);
                lap.put("label", (customLabel != null && !customLabel.trim().isEmpty()) ? customLabel.trim() : ("Tur " + idx));
                lap.put("splitMs", splitMs);
                lap.put("totalMs", totalMs);
                lap.put("steps", splitSteps);
                lap.put("km", Math.round(splitKm * 1000.0) / 1000.0);
                double pace = splitKm >= 0.02 ? (splitMs / 60000.0) / splitKm : 0.0;
                lap.put("paceMinPerKm", Math.round(pace * 100.0) / 100.0);
                lap.put("ts", now);

                // En yeni tur en üstte
                JSONArray nextLaps = new JSONArray();
                nextLaps.put(lap);
                for (int i = 0; i < Math.min(99, laps.length()); i++) {
                    nextLaps.put(laps.get(i));
                }
                sw.put("laps", nextLaps);
                sw.put("lastLapElapsedMs", totalMs);
                sw.put("lastLapSteps", totalSteps);
                sw.put("lastLapKm", totalKm);
                StepStorage.persistCachedState(getApplicationContext());
            } catch (Throwable ignored) {}
        }
        if (uiVisible) MainActivity.pushLiveTick(buildLivePayloadJson());
    }

    private void resetStopwatchInternal(boolean saveSession, String note) {
        long now = System.currentTimeMillis();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                JSONObject sw = st.optJSONObject("stopwatch");
                JSONObject settings = st.optJSONObject("settings");
                long totalMs = computeStopwatchElapsedMsLocked(sw, now);
                int steps = sw.optInt("steps", 0);
                double km = sw.optDouble("distanceKm", 0.0);

                if (saveSession && (totalMs >= 5000L || steps >= 10)) {
                    int weight = settings != null ? settings.optInt("weightKg", 75) : 75;
                    double calories = StepStorage.estimateCalories(steps, km, weight, totalMs);
                    double hours = totalMs / 3_600_000.0;
                    double mins = totalMs / 60_000.0;
                    double avgSpeed = hours > 0.0005 ? (km / hours) : 0.0;
                    double avgCadence = mins > 0.05 ? (steps / mins) : 0.0;
                    double pace = km >= 0.02 ? (mins / km) : 0.0;

                    JSONObject sess = new JSONObject();
                    sess.put("id", "sess_" + now);
                    sess.put("startedAt", sw.optLong("sessionStartedAt", now - totalMs));
                    sess.put("endedAt", now);
                    sess.put("durationMs", totalMs);
                    sess.put("steps", steps);
                    sess.put("km", Math.round(km * 1000.0) / 1000.0);
                    sess.put("calories", calories);
                    sess.put("avgSpeedKmh", Math.round(avgSpeed * 10.0) / 10.0);
                    sess.put("avgCadence", Math.round(avgCadence));
                    sess.put("paceMinPerKm", Math.round(pace * 100.0) / 100.0);
                    JSONArray laps = sw.optJSONArray("laps");
                    sess.put("lapsCount", laps != null ? laps.length() : 0);
                    sess.put("note", note != null ? note.trim() : "");

                    JSONArray sessions = st.optJSONArray("sessions");
                    if (sessions == null) sessions = new JSONArray();
                    JSONArray next = new JSONArray();
                    next.put(sess);
                    for (int i = 0; i < Math.min(99, sessions.length()); i++) {
                        next.put(sessions.get(i));
                    }
                    st.put("sessions", next);
                }

                st.put("stopwatch", StepStorage.defaultStopwatch());
                StepStorage.recomputeRecordsLocked(st);
                StepStorage.persistCachedState(getApplicationContext());
            } catch (Throwable ignored) {}
        }
        autoStartBurst.clear();
        reRegisterSensorForPowerMode();
        updateOngoingNotification();
        pushWidgetsNow();
        if (uiVisible) MainActivity.pushLiveTick(buildLivePayloadJson());
        scheduleNextTick();
    }

    public static long computeStopwatchElapsedMsLocked(JSONObject sw, long nowMs) {
        if (sw == null) return 0L;
        long acc = sw.optLong("accumulatedMs", 0L);
        if (sw.optBoolean("running", false)) {
            long start = sw.optLong("startEpochMs", nowMs);
            acc += Math.max(0L, nowMs - start);
        }
        return acc;
    }

    public String buildLivePayloadJson() {
        long now = System.currentTimeMillis();
        trimDeques(now);
        JSONObject out = new JSONObject();
        synchronized (StepStorage.getLock()) {
            try {
                JSONObject st = StepStorage.loadStateObject(this);
                StepStorage.rolloverDayIfNeededLocked(st);
                StepStorage.recomputeRecordsLocked(st);
                JSONObject settings = st.optJSONObject("settings");
                JSONObject today = st.optJSONObject("today");
                JSONObject records = st.optJSONObject("records");
                JSONObject sw = st.optJSONObject("stopwatch");

                double strideCm = StepStorage.computeStrideCm(settings);
                int steps = today.optInt("steps", 0);
                double km = StepStorage.stepsToKm(steps, strideCm);
                today.put("distanceKm", km);

                int goal = Math.max(500, settings.optInt("dailyGoal", 10000));
                int prevRecordSteps = today.optInt("dayStartRecordSteps", 0);
                double prevRecordKm = today.optDouble("dayStartRecordKm", 0.0);
                int bestSteps = records.optInt("bestDaySteps", 0);
                double bestKm = records.optDouble("bestDayKm", 0.0);

                boolean hasPriorRecord = prevRecordSteps > 0;
                boolean recordBrokenToday = hasPriorRecord && steps > prevRecordSteps;
                int remainingToRecord = hasPriorRecord ? Math.max(0, (prevRecordSteps + 1) - steps) : 0;
                double remainingKmToRecord = hasPriorRecord ? Math.max(0.0, StepStorage.stepsToKm(remainingToRecord, strideCm)) : 0.0;
                int recordMarginSteps = recordBrokenToday ? (steps - prevRecordSteps) : 0;

                // Canlı kadans ve anlık hız
                int liveCadence = recentStepTimes.size() * 3; // son 20 sn * 3 = adım/dk
                double liveSpeedKmh = (liveCadence * 60.0 * strideCm) / 100000.0;
                boolean isWalkingNow = !recentStepTimes.isEmpty() && (now - recentStepTimes.peekLast()) <= 4500L;

                long swElapsed = computeStopwatchElapsedMsLocked(sw, now);
                double swKm = sw.optDouble("distanceKm", 0.0);
                int swSteps = sw.optInt("steps", 0);
                double swSpeed = swElapsed > 3000L ? (swKm / (swElapsed / 3_600_000.0)) : 0.0;
                double swPace = swKm >= 0.02 ? ((swElapsed / 60_000.0) / swKm) : 0.0;

                JSONObject live = new JSONObject();
                live.put("nowMs", now);
                live.put("serviceRunning", running);
                live.put("sensorType", activeSensorType);
                live.put("sensorName", activeSensorName);
                live.put("hasActivityPermission", hasActivityRecognitionPermission(this));
                live.put("strideCm", strideCm);
                live.put("todaySteps", steps);
                live.put("todayKm", Math.round(km * 1000.0) / 1000.0);
                live.put("todayCalories", StepStorage.estimateCalories(steps, km, settings.optInt("weightKg", 75), today.optLong("activeMs", 0L)));
                live.put("dailyGoal", goal);
                live.put("goalRemaining", Math.max(0, goal - steps));
                live.put("goalPercent", Math.min(100.0, Math.round((steps * 1000.0) / goal) / 10.0));

                live.put("bestDaySteps", bestSteps);
                live.put("bestDayKm", Math.round(bestKm * 1000.0) / 1000.0);
                live.put("bestDayDate", records.optString("bestDayDate", ""));
                live.put("prevRecordSteps", prevRecordSteps);
                live.put("prevRecordKm", Math.round(prevRecordKm * 1000.0) / 1000.0);
                live.put("hasPriorRecord", hasPriorRecord);
                live.put("recordBrokenToday", recordBrokenToday);
                live.put("remainingToRecord", remainingToRecord);
                live.put("remainingKmToRecord", Math.round(remainingKmToRecord * 1000.0) / 1000.0);
                live.put("recordMarginSteps", recordMarginSteps);

                live.put("liveCadence", isWalkingNow ? liveCadence : 0);
                live.put("liveSpeedKmh", isWalkingNow ? (Math.round(liveSpeedKmh * 10.0) / 10.0) : 0.0);
                live.put("isWalkingNow", isWalkingNow);

                live.put("swRunning", sw.optBoolean("running", false));
                live.put("swPausedByAuto", sw.optBoolean("pausedByAuto", false));
                live.put("swAutoStarted", sw.optBoolean("autoStarted", false));
                live.put("swElapsedMs", swElapsed);
                live.put("swSteps", swSteps);
                live.put("swKm", Math.round(swKm * 1000.0) / 1000.0);
                live.put("swSpeedKmh", Math.round(swSpeed * 10.0) / 10.0);
                live.put("swPaceMinPerKm", Math.round(swPace * 100.0) / 100.0);

                out.put("live", live);
                out.put("state", new JSONObject(st.toString()));
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private void checkRolloverAndNotify(boolean forceWidget) {
        synchronized (StepStorage.getLock()) {
            JSONObject st = StepStorage.loadStateObject(this);
            boolean rolled = StepStorage.rolloverDayIfNeededLocked(st);
            StepStorage.recomputeRecordsLocked(st);
            if (rolled) {
                StepStorage.persistCachedState(getApplicationContext());
            }
        }
        updateOngoingNotification();
        if (forceWidget) pushWidgetsNow();
        if (uiVisible) MainActivity.pushLiveTick(buildLivePayloadJson());
    }

    private void pushWidgetsNow() {
        StepWidgetProvider.updateAllWidgets(getApplicationContext());
        StepCompactWidgetProvider.updateAllWidgets(getApplicationContext());
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel liveCh = new NotificationChannel(
            CH_TRACKER,
            "Canlı Adım Sayacı & Kronometre",
            NotificationManager.IMPORTANCE_LOW
        );
        liveCh.setDescription("Günlük adım, km, rekor durumu ve yürüyüş kronometresini gösterir.");
        liveCh.setShowBadge(false);
        nm.createNotificationChannel(liveCh);

        NotificationChannel mileCh = new NotificationChannel(
            CH_MILESTONE,
            "Rekor & Hedef Kutlamaları",
            NotificationManager.IMPORTANCE_HIGH
        );
        mileCh.setDescription("Kişisel rekor, günlük hedef ve kilometre bildirimleri.");
        nm.createNotificationChannel(mileCh);
    }

    private void startForegroundSafe() {
        Notification notif = buildOngoingNotification();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                int fgsType = hasActivityRecognitionPermission(this)
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                startForeground(NOTIF_TRACKER_ID, notif, fgsType);
            } else if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_TRACKER_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE);
            } else {
                startForeground(NOTIF_TRACKER_ID, notif);
            }
        } catch (Throwable t) {
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NOTIF_TRACKER_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NOTIF_TRACKER_ID, notif);
                }
            } catch (Throwable ignored) {}
        }
    }

    private void updateOngoingNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_TRACKER_ID, buildOngoingNotification());
            }
        } catch (Throwable ignored) {}
    }

    private Notification buildOngoingNotification() {
        int steps = 0;
        double km = 0.0;
        int goal = 10000;
        int prevRec = 0;
        boolean swRun = false;
        long swMs = 0L;

        synchronized (StepStorage.getLock()) {
            JSONObject st = StepStorage.loadStateObject(this);
            JSONObject settings = st.optJSONObject("settings");
            JSONObject today = st.optJSONObject("today");
            JSONObject sw = st.optJSONObject("stopwatch");
            if (settings != null) goal = Math.max(500, settings.optInt("dailyGoal", 10000));
            if (today != null) {
                steps = today.optInt("steps", 0);
                km = today.optDouble("distanceKm", 0.0);
                prevRec = today.optInt("dayStartRecordSteps", 0);
            }
            if (sw != null) {
                swRun = sw.optBoolean("running", false);
                swMs = computeStopwatchElapsedMsLocked(sw, System.currentTimeMillis());
            }
        }

        int pct = Math.min(100, (int) Math.round((steps * 100.0) / goal));
        String title = String.format(Locale.US, "%s adım • %.2f km (%%%d)", formatInt(steps), km, pct);
        StringBuilder sub = new StringBuilder();
        if (prevRec > 0) {
            if (steps > prevRec) {
                sub.append("🏆 YENİ REKOR (+").append(formatInt(steps - prevRec)).append(")");
            } else {
                sub.append("🏆 Rekora ").append(formatInt((prevRec + 1) - steps)).append(" adım");
            }
        } else {
            sub.append("Hedefe ").append(formatInt(Math.max(0, goal - steps))).append(" adım");
        }
        if (swRun || swMs > 0L) {
            sub.append(" • ⏱ ").append(formatDurationShort(swMs)).append(swRun ? " (Açık)" : " (Duraklat)");
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 8201, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent swIntent = new Intent(this, StepTrackerService.class);
        swIntent.setAction(ACTION_SW_TOGGLE);
        PendingIntent swPi = PendingIntent.getService(this, 8202, swIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        int iconId = getResources().getIdentifier("ic_stat_steps", "drawable", getPackageName());
        if (iconId == 0) iconId = android.R.drawable.ic_menu_compass;

        return new NotificationCompat.Builder(this, CH_TRACKER)
            .setSmallIcon(iconId)
            .setContentTitle(title)
            .setContentText(sub.toString())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, swRun ? "⏸ Kronometreyi Duraklat" : "▶ Kronometreyi Başlat", swPi)
            .build();
    }

    private void fireMilestoneNotification(int id, String title, String text, boolean vibrate, boolean celebrationPattern) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent openIntent = new Intent(this, MainActivity.class);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent openPi = PendingIntent.getActivity(this, id, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            int iconId = getResources().getIdentifier("ic_stat_steps", "drawable", getPackageName());
            if (iconId == 0) iconId = android.R.drawable.ic_menu_compass;

            Notification n = new NotificationCompat.Builder(this, CH_MILESTONE)
                .setSmallIcon(iconId)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openPi)
                .build();
            nm.notify(id, n);

            if (vibrate) {
                Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (vib != null && vib.hasVibrator()) {
                    long[] pattern = celebrationPattern
                        ? new long[] { 0, 140, 90, 180, 90, 260 }
                        : new long[] { 0, 160, 80, 160 };
                    if (Build.VERSION.SDK_INT >= 26) {
                        vib.vibrate(VibrationEffect.createWaveform(pattern, -1));
                    } else {
                        vib.vibrate(pattern, -1);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    public static String formatInt(int n) {
        try {
            return NumberFormat.getIntegerInstance(new Locale("tr", "TR")).format(n);
        } catch (Throwable ignored) {
            return String.valueOf(n);
        }
    }

    public static String formatDurationShort(long ms) {
        long sec = Math.max(0L, ms / 1000L);
        long h = sec / 3600L;
        long m = (sec % 3600L) / 60L;
        long s = sec % 60L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }
}
