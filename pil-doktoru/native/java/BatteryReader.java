package com.erhan.pildoktoru;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.TrafficStats;
import android.net.TransportInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.os.Process;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.CellSignalStrength;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;
import androidx.core.content.ContextCompat;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Pil, şarj, termal bölge, CPU, RAM, depolama, ekran, ağ, sensör, kernel sysfs
 * ve uygulama kullanım verilerini yüksek doğruluk ve düşük güç tüketimiyle okuyan yerel motor.
 */
public final class BatteryReader {
    private BatteryReader() {}

    private static volatile double cachedDesignMah = -1;
    private static volatile Boolean autoInvertedPolarity = null; // Yalnızca prizsiz (!isPlugged) kesin gözlemden
    private static volatile Boolean tentativePluggedInvert = null; // Prizsiz gözlem yoksa geçici tahmin
    private static volatile boolean polarityLoadedFromDisk = false;
    private static volatile boolean currentUnitIsMicroAmps = false;

    // Yavaş değişen sysfs alanları için 30 saniyelik bellek önbelleği (pil tasarrufu)
    private static volatile long lastSlowSysfsTs = 0L;
    private static volatile int lastSlowPlugged = -999;
    private static volatile double cachedKernelFullMah = Double.NaN;
    private static volatile double cachedSysfsCycle = Double.NaN;
    private static volatile double cachedKernelSoh = Double.NaN;
    private static volatile double cachedBattRes = Double.NaN;
    private static volatile String cachedUsbType = null;
    private static volatile double cachedUsbMaxCur = Double.NaN;
    private static volatile double cachedUsbMaxVolt = Double.NaN;

    // Canlı ağ indirme/yükleme hızı hesabı için son trafik örneği
    private static volatile long prevTrafficTs = 0L;
    private static volatile long prevTotalRx = -1L;
    private static volatile long prevTotalTx = -1L;

    public static String readLine(String path) {
        BufferedReader br = null;
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile() || !f.canRead()) return null;
            br = new BufferedReader(new FileReader(f));
            String line = br.readLine();
            return line != null ? line.trim() : null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { if (br != null) br.close(); } catch (Throwable ignored) {}
        }
    }

    private static double parseDoubleSafe(String s, double fallback) {
        if (s == null || s.isEmpty()) return fallback;
        try {
            return Double.parseDouble(s.trim());
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static double sysfsNumber(String[] dirs, String[] names) {
        for (String d : dirs) {
            for (String n : names) {
                String raw = readLine(d + n);
                if (raw != null && !raw.isEmpty()) {
                    double v = parseDoubleSafe(raw, Double.NaN);
                    if (!Double.isNaN(v)) return v;
                }
            }
        }
        return Double.NaN;
    }

    private static String sysfsString(String[] dirs, String[] names) {
        for (String d : dirs) {
            for (String n : names) {
                String raw = readLine(d + n);
                if (raw != null && !raw.isEmpty()) return raw;
            }
        }
        return null;
    }

    private static final String[] BATT_DIRS = new String[]{
        "/sys/class/power_supply/battery/",
        "/sys/class/power_supply/Battery/",
        "/sys/class/power_supply/bms/",
        "/sys/class/power_supply/max170xx_battery/",
        "/sys/class/power_supply/mtk-gauge/"
    };

    private static final String[] USB_DIRS = new String[]{
        "/sys/class/power_supply/usb/",
        "/sys/class/power_supply/pc_port/",
        "/sys/class/power_supply/charger/",
        "/sys/class/power_supply/ac/",
        "/sys/class/power_supply/main/"
    };

    /** Fabrika tasarım kapasitesi (mAh). Önce PowerProfile, sonra kernel sysfs dener. */
    public static double readDesignCapacityMah(Context ctx) {
        if (cachedDesignMah > 200) return cachedDesignMah;
        double cap = -1;
        try {
            Class<?> cls = Class.forName("com.android.internal.os.PowerProfile");
            Object pp = cls.getConstructor(Context.class).newInstance(ctx.getApplicationContext());
            Object res = cls.getMethod("getBatteryCapacity").invoke(pp);
            if (res instanceof Double) {
                double d = (Double) res;
                if (d > 200 && d < 30000) cap = d;
            }
        } catch (Throwable ignored) {}

        if (cap <= 200) {
            double s = sysfsNumber(BATT_DIRS, new String[]{
                "charge_full_design", "energy_full_design", "batt_capacity_max"
            });
            if (!Double.isNaN(s) && s > 0) {
                cap = normalizeCapacityMah(s);
            }
        }
        if (cap > 200) cachedDesignMah = cap;
        return cap;
    }

    private static double normalizeCapacityMah(double raw) {
        if (raw <= 0) return -1;
        if (raw > 100000) return raw / 1000.0; // uAh -> mAh
        return raw;
    }

    private static double normalizeCurrentMa(long raw) {
        if (raw == Long.MIN_VALUE || raw == Integer.MIN_VALUE) return Double.NaN;
        double d = (double) raw;
        // Android BatteryManager standardı uA'dır; bazı eski/OEM cihazlar mA döndürür.
        // Cihaz bir kez >= 15000 uA verdiyse uA birimini kilitle (düşük 5-14 mA bekleme akımları bozulmasın).
        if (Math.abs(d) >= 15000) {
            currentUnitIsMicroAmps = true;
            return d / 1000.0;
        }
        if (currentUnitIsMicroAmps) {
            return d / 1000.0;
        }
        return d;
    }

    public static void flipUncalibratedPolarity() {
        if (autoInvertedPolarity == null) {
            tentativePluggedInvert = !Boolean.TRUE.equals(tentativePluggedInvert);
        }
    }

    private static int normalizeVoltageMv(int raw) {
        if (raw <= 0) return 0;
        if (raw < 25) return raw * 1000;      // Volt -> mV
        if (raw > 100000) return raw / 1000;  // uV -> mV
        return raw;
    }

    /**
     * Anlık pil telemetrisi okur.
     * polarityMode: "auto", "normal", "invert"
     * dualCell: true ise seri çift hücreli (2S) batarya düzeltmesi uygular
     */
    public static JSONObject readBatterySnapshot(Context ctx, String polarityMode, boolean dualCell, double customDesignMah) {
        JSONObject o = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();
            if (!polarityLoadedFromDisk) {
                int savedPol = PilStorage.getDetectedInvertedPolarity(appCtx);
                if (savedPol == 1) autoInvertedPolarity = Boolean.TRUE;
                else if (savedPol == 0) autoInvertedPolarity = Boolean.FALSE;
                polarityLoadedFromDisk = true;
            }
            Intent intent = appCtx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            BatteryManager bm = (BatteryManager) appCtx.getSystemService(Context.BATTERY_SERVICE);

            int level = -1;
            int scale = 100;
            int status = BatteryManager.BATTERY_STATUS_UNKNOWN;
            int plugged = 0;
            int health = BatteryManager.BATTERY_HEALTH_UNKNOWN;
            double tempC = 0;
            int voltageMv = 0;
            String tech = "";
            boolean present = true;
            int cycleCount = -1;
            int chargingStatusApi34 = -1;
            int maxChargingCurRaw = -1;
            int maxChargingVoltRaw = -1;
            boolean hvCharger = false;
            int samsungOnline = -1;
            int samsungChargeType = -1;

            if (intent != null) {
                level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
                plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                health = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN);
                tempC = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
                voltageMv = normalizeVoltageMv(intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0));
                String t = intent.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY);
                if (t != null) tech = t;
                present = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true);

                // Android SystemUI & Kilit Ekranı anlaşmalı adaptör hız verileri (AOSP standart)
                maxChargingCurRaw = intent.getIntExtra("max_charging_current", -1);
                maxChargingVoltRaw = intent.getIntExtra("max_charging_voltage", -1);

                // Samsung One UI Hızlı / Süper Hızlı Şarj belirteçleri
                hvCharger = intent.getBooleanExtra("hv_charger", false)
                    || intent.getBooleanExtra("fast_charging", false);
                samsungOnline = intent.getIntExtra("online", -1);
                samsungChargeType = intent.getIntExtra("charge_type", -1);

                if (Build.VERSION.SDK_INT >= 34) {
                    cycleCount = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1);
                    chargingStatusApi34 = intent.getIntExtra("android.os.extra.CHARGING_STATUS", -1);
                }
            }

            double negotiatedCurrentMa = (maxChargingCurRaw > 0)
                ? (maxChargingCurRaw >= 15000 ? maxChargingCurRaw / 1000.0 : (double) maxChargingCurRaw)
                : Double.NaN;
            int negotiatedVoltageMv = (maxChargingVoltRaw > 0) ? normalizeVoltageMv(maxChargingVoltRaw) : 0;
            double negotiatedMaxW = (!Double.isNaN(negotiatedCurrentMa) && negotiatedVoltageMv > 0)
                ? ((negotiatedVoltageMv / 1000.0) * (negotiatedCurrentMa / 1000.0))
                : Double.NaN;

            double pct = (scale > 0 && level >= 0) ? (level * 100.0 / scale) : level;
            boolean isCharging = (status == BatteryManager.BATTERY_STATUS_CHARGING);
            boolean isFull = (status == BatteryManager.BATTERY_STATUS_FULL);
            boolean isPlugged = (plugged != 0);

            double rawCurrentMa = Double.NaN;
            double rawAvgMa = Double.NaN;
            double chargeCounterMah = Double.NaN;
            long energyNwh = -1;
            long chargeRemainMs = -1;
            int apiStateOfHealth = -1;

            if (bm != null) {
                long cur = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
                long avg = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
                long cc = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
                long en = bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER);

                rawCurrentMa = normalizeCurrentMa(cur);
                rawAvgMa = (avg != 0) ? normalizeCurrentMa(avg) : Double.NaN;
                if (cc > 0 && cc != Long.MIN_VALUE) {
                    chargeCounterMah = cc / 1000.0;
                }
                if (en > 0 && en != Long.MIN_VALUE) {
                    energyNwh = en;
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        chargeRemainMs = bm.computeChargeTimeRemaining();
                    } catch (Throwable ignored) {}
                }
                // Android 16 (API 36) BATTERY_PROPERTY_STATE_OF_HEALTH = 7 (reflection ile güvenli)
                try {
                    int sohVal = bm.getIntProperty(7);
                    if (sohVal > 0 && sohVal <= 105) {
                        apiStateOfHealth = sohVal;
                    }
                } catch (Throwable ignored) {}
            }

            // Sysfs fallback akım okuma (BatteryManager desteklemezse)
            if (Double.isNaN(rawCurrentMa) || rawCurrentMa == 0) {
                double sCur = sysfsNumber(BATT_DIRS, new String[]{"current_now", "batt_current_now", "BatteryAverageCurrent"});
                if (!Double.isNaN(sCur) && sCur != 0) {
                    rawCurrentMa = Math.abs(sCur) >= 15000 ? sCur / 1000.0 : sCur;
                }
            }

            // Akım işareti kalibrasyonu (şarjda pozitif, deşarjda negatif):
            // KRİTİK KURAL: Yalnızca PRİZSİZ (!isPlugged) durum %100 kesin deşarj referansıdır!
            // Prizde zayıf adaptörle ekran açıkken net deşarj oluşabileceğinden, prizsiz öğrenilmiş
            // polarite prizdeyken ASLA tersine çevrilmez!
            boolean invert = false;
            boolean polarityCalibrated = false;
            if ("invert".equals(polarityMode)) {
                invert = true;
                polarityCalibrated = true;
            } else if ("normal".equals(polarityMode)) {
                invert = false;
                polarityCalibrated = true;
            } else {
                if (!isPlugged && !Double.isNaN(rawCurrentMa) && Math.abs(rawCurrentMa) > 25) {
                    boolean detectedInv = rawCurrentMa > 0;
                    autoInvertedPolarity = detectedInv;
                    tentativePluggedInvert = null;
                    PilStorage.setDetectedInvertedPolarity(appCtx, detectedInv);
                }
                if (autoInvertedPolarity != null) {
                    invert = Boolean.TRUE.equals(autoInvertedPolarity);
                    polarityCalibrated = true;
                } else {
                    // Cihaz henüz hiç prizsiz görülmediyse tek seferlik geçici tahmin
                    if (tentativePluggedInvert == null && isCharging && !isFull && !Double.isNaN(rawCurrentMa) && Math.abs(rawCurrentMa) > 120) {
                        tentativePluggedInvert = (rawCurrentMa < 0);
                    }
                    invert = Boolean.TRUE.equals(tentativePluggedInvert);
                    polarityCalibrated = false;
                }
            }

            double signedMa = Double.NaN;
            double signedAvgMa = Double.NaN;
            double rawChargeCounterMah = chargeCounterMah;
            if (!Double.isNaN(rawCurrentMa)) {
                signedMa = invert ? -rawCurrentMa : rawCurrentMa;
                if (dualCell) signedMa *= 2.0;
            }
            if (!Double.isNaN(rawAvgMa)) {
                signedAvgMa = invert ? -rawAvgMa : rawAvgMa;
                if (dualCell) signedAvgMa *= 2.0;
            }
            if (!Double.isNaN(chargeCounterMah) && dualCell) {
                chargeCounterMah *= 2.0;
            }

            // Güç (Watt) = Voltaj(V) * Akım(A)
            double voltV = voltageMv / 1000.0;
            double powerW = (!Double.isNaN(signedMa) && voltageMv > 0) ? (voltV * (signedMa / 1000.0)) : Double.NaN;

            // Tasarım & Kernel tam kapasite
            double detectedDesign = readDesignCapacityMah(appCtx);
            double effectiveDesign = (customDesignMah > 200) ? customDesignMah : detectedDesign;
            if (dualCell && customDesignMah <= 200 && effectiveDesign > 200 && effectiveDesign < 3200) {
                effectiveDesign *= 2.0;
            }

            // Çift Hücreli Mod (2x) uyumsuzluk tespiti: Anlık kapasite tasarımın %115'ini aşıyorsa cihaz tek hücrelidir!
            boolean dualCellSuspect = dualCell
                && !Double.isNaN(chargeCounterMah)
                && effectiveDesign > 200
                && chargeCounterMah > (effectiveDesign * 1.15);

            // Yavaş değişen sysfs alanlarını 30 sn önbellekle (disk/kernel I/O pil tasarrufu)
            long nowMs = System.currentTimeMillis();
            if ((nowMs - lastSlowSysfsTs) > 30000L || plugged != lastSlowPlugged) {
                cachedKernelFullMah = sysfsNumber(BATT_DIRS, new String[]{
                    "charge_full", "fg_fullcapnom", "batt_full_capacity", "full_charge_capacity"
                });
                cachedSysfsCycle = sysfsNumber(BATT_DIRS, new String[]{"cycle_count", "battery_cycle", "fg_cycle"});
                cachedKernelSoh = sysfsNumber(BATT_DIRS, new String[]{"soh", "batt_soh", "health_percentage"});
                cachedBattRes = sysfsNumber(BATT_DIRS, new String[]{"resistance", "resistance_now"});
                if (isPlugged) {
                    cachedUsbType = sysfsString(USB_DIRS, new String[]{"real_type", "usb_type", "type", "charger_type"});
                    cachedUsbMaxCur = sysfsNumber(USB_DIRS, new String[]{"current_max", "input_current_max"});
                    cachedUsbMaxVolt = sysfsNumber(USB_DIRS, new String[]{"voltage_max"});
                } else {
                    cachedUsbType = null;
                    cachedUsbMaxCur = Double.NaN;
                    cachedUsbMaxVolt = Double.NaN;
                }
                lastSlowSysfsTs = nowMs;
                lastSlowPlugged = plugged;
            }

            double kernelFullMah = cachedKernelFullMah;
            if (!Double.isNaN(kernelFullMah)) {
                kernelFullMah = normalizeCapacityMah(kernelFullMah);
                if (dualCell && kernelFullMah > 200 && kernelFullMah < 3200) kernelFullMah *= 2.0;
            }

            if (cycleCount < 0 && !Double.isNaN(cachedSysfsCycle) && cachedSysfsCycle >= 0 && cachedSysfsCycle < 50000) {
                cycleCount = (int) Math.round(cachedSysfsCycle);
            }

            double kernelSoh = cachedKernelSoh;
            int hardwareSoh = -1;
            if (apiStateOfHealth > 0) {
                hardwareSoh = apiStateOfHealth;
            } else if (!Double.isNaN(kernelSoh) && kernelSoh > 10 && kernelSoh <= 105) {
                hardwareSoh = (int) Math.round(kernelSoh);
            } else if (!Double.isNaN(kernelFullMah) && effectiveDesign > 200 && kernelFullMah > 200) {
                int calc = (int) Math.round((kernelFullMah / effectiveDesign) * 100.0);
                if (calc >= 20 && calc <= 110) hardwareSoh = Math.min(100, calc);
            }

            // USB/Adaptör protokol ve voltaj/akım (yalnızca şarja takılıysa oku)
            String usbType = cachedUsbType;
            double usbVoltRaw = isPlugged ? sysfsNumber(USB_DIRS, new String[]{"voltage_now", "input_voltage_now"}) : Double.NaN;
            double usbCurRaw = isPlugged ? sysfsNumber(USB_DIRS, new String[]{"current_now", "input_current_now"}) : Double.NaN;
            double usbMaxCurRaw = cachedUsbMaxCur;
            double usbMaxVoltRaw = cachedUsbMaxVolt;
            double battResRaw = cachedBattRes;

            PowerManager pm = (PowerManager) appCtx.getSystemService(Context.POWER_SERVICE);
            boolean powerSave = false;
            int thermalStatus = 0;
            boolean isScreenOn = true;
            boolean isDoze = false;
            boolean ignoringOpt = false;
            if (pm != null) {
                powerSave = pm.isPowerSaveMode();
                isScreenOn = pm.isInteractive();
                if (Build.VERSION.SDK_INT >= 29) thermalStatus = pm.getCurrentThermalStatus();
                if (Build.VERSION.SDK_INT >= 23) {
                    isDoze = pm.isDeviceIdleMode();
                    ignoringOpt = pm.isIgnoringBatteryOptimizations(appCtx.getPackageName());
                }
            }

            long elapsedMs = SystemClock.elapsedRealtime();
            long uptimeMs = SystemClock.uptimeMillis();
            long deepSleepMs = Math.max(0L, elapsedMs - uptimeMs);

            o.put("ts", System.currentTimeMillis());
            o.put("level", Math.round(pct * 10.0) / 10.0);
            o.put("status", status);
            o.put("plugged", plugged);
            o.put("isCharging", isCharging);
            o.put("isFull", isFull);
            o.put("isPlugged", isPlugged);
            o.put("health", health);
            o.put("tempC", Math.round(tempC * 10.0) / 10.0);
            o.put("voltageMv", voltageMv);
            o.put("technology", tech);
            o.put("present", present);
            o.put("currentMa", Double.isNaN(signedMa) ? JSONObject.NULL : Math.round(signedMa * 10.0) / 10.0);
            o.put("rawCurrentMa", Double.isNaN(rawCurrentMa) ? JSONObject.NULL : Math.round(rawCurrentMa * 10.0) / 10.0);
            o.put("currentAvgMa", Double.isNaN(signedAvgMa) ? JSONObject.NULL : Math.round(signedAvgMa * 10.0) / 10.0);
            o.put("polarityInverted", invert);
            o.put("polarityCalibrated", polarityCalibrated);
            o.put("dualCell", dualCell);
            o.put("dualCellSuspect", dualCellSuspect);
            o.put("powerW", Double.isNaN(powerW) ? JSONObject.NULL : Math.round(powerW * 100.0) / 100.0);
            o.put("chargeCounterMah", Double.isNaN(chargeCounterMah) ? JSONObject.NULL : Math.round(chargeCounterMah * 10.0) / 10.0);
            o.put("rawChargeCounterMah", Double.isNaN(rawChargeCounterMah) ? JSONObject.NULL : Math.round(rawChargeCounterMah * 10.0) / 10.0);
            o.put("energyNwh", energyNwh > 0 ? energyNwh : JSONObject.NULL);
            o.put("chargeRemainMs", chargeRemainMs > 0 ? chargeRemainMs : -1);
            o.put("designMah", effectiveDesign > 200 ? Math.round(effectiveDesign) : JSONObject.NULL);
            o.put("detectedDesignMah", detectedDesign > 200 ? Math.round(detectedDesign) : JSONObject.NULL);
            o.put("kernelFullMah", (!Double.isNaN(kernelFullMah) && kernelFullMah > 200) ? Math.round(kernelFullMah) : JSONObject.NULL);
            o.put("cycleCount", cycleCount >= 0 ? cycleCount : JSONObject.NULL);
            o.put("hardwareSoh", hardwareSoh > 0 ? hardwareSoh : JSONObject.NULL);
            o.put("chargingStatusApi34", chargingStatusApi34);
            o.put("usbType", usbType != null ? usbType : JSONObject.NULL);
            o.put("usbVoltageMv", !Double.isNaN(usbVoltRaw) && usbVoltRaw > 0 ? normalizeVoltageMv((int) usbVoltRaw) : JSONObject.NULL);
            o.put("usbCurrentMa", !Double.isNaN(usbCurRaw) ? Math.round((Math.abs(usbCurRaw) >= 15000 ? usbCurRaw / 1000.0 : usbCurRaw) * 10.0) / 10.0 : JSONObject.NULL);
            o.put("usbMaxCurrentMa", !Double.isNaN(usbMaxCurRaw) && usbMaxCurRaw > 0 ? Math.round(Math.abs(usbMaxCurRaw) >= 15000 ? usbMaxCurRaw / 1000.0 : usbMaxCurRaw) : JSONObject.NULL);
            o.put("usbMaxVoltageMv", !Double.isNaN(usbMaxVoltRaw) && usbMaxVoltRaw > 0 ? normalizeVoltageMv((int) usbMaxVoltRaw) : JSONObject.NULL);
            o.put("negotiatedMaxW", !Double.isNaN(negotiatedMaxW) && negotiatedMaxW > 0 ? Math.round(negotiatedMaxW * 10.0) / 10.0 : JSONObject.NULL);
            o.put("negotiatedVoltageMv", negotiatedVoltageMv > 0 ? negotiatedVoltageMv : JSONObject.NULL);
            o.put("negotiatedCurrentMa", !Double.isNaN(negotiatedCurrentMa) && negotiatedCurrentMa > 0 ? Math.round(negotiatedCurrentMa) : JSONObject.NULL);
            o.put("hvCharger", hvCharger);
            o.put("samsungOnline", samsungOnline);
            o.put("samsungChargeType", samsungChargeType);
            o.put("kernelResistanceMohm", (!Double.isNaN(battResRaw) && battResRaw > 0) ? Math.round(battResRaw > 10000 ? battResRaw / 1000.0 : battResRaw) : JSONObject.NULL);
            o.put("powerSave", powerSave);
            o.put("thermalStatus", thermalStatus);
            o.put("screenOn", isScreenOn);
            o.put("doze", isDoze);
            o.put("ignoringOpt", ignoringOpt);
            o.put("elapsedMs", elapsedMs);
            o.put("uptimeMs", uptimeMs);
            o.put("deepSleepMs", deepSleepMs);
            o.put("deepSleepPct", elapsedMs > 0 ? Math.round((deepSleepMs * 1000.0 / elapsedMs)) / 10.0 : 0.0);
        } catch (Throwable t) {
            try { o.put("error", String.valueOf(t.getMessage())); } catch (Throwable ignored) {}
        }
        return o;
    }

    /** Tüm sistem donanım, CPU çekirdek frekansları, termal bölgeler, RAM, depolama, ekran, ağ ve sensör teşhisi. */
    @SuppressLint("MissingPermission")
    public static String readDeviceDiagnosticsJson(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            Context appCtx = ctx.getApplicationContext();

            // 1. Cihaz ve Yazılım
            JSONObject sys = new JSONObject();
            sys.put("brand", Build.BRAND);
            sys.put("manufacturer", Build.MANUFACTURER);
            sys.put("model", Build.MODEL);
            sys.put("device", Build.DEVICE);
            sys.put("product", Build.PRODUCT);
            sys.put("hardware", Build.HARDWARE);
            sys.put("board", Build.BOARD);
            if (Build.VERSION.SDK_INT >= 31) {
                sys.put("socModel", Build.SOC_MODEL);
                sys.put("socManufacturer", Build.SOC_MANUFACTURER);
            }
            sys.put("android", Build.VERSION.RELEASE);
            sys.put("sdk", Build.VERSION.SDK_INT);
            sys.put("patch", Build.VERSION.SECURITY_PATCH);
            sys.put("buildId", Build.DISPLAY);
            sys.put("kernel", System.getProperty("os.version", ""));
            sys.put("abi", Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "");
            sys.put("abis", Arrays.toString(Build.SUPPORTED_ABIS));
            sys.put("elapsedMs", SystemClock.elapsedRealtime());
            sys.put("uptimeMs", SystemClock.uptimeMillis());
            sys.put("deepSleepMs", Math.max(0L, SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()));
            sys.put("rooted", checkSuBinary());
            o.put("system", sys);

            // 2. CPU Çekirdekleri
            int coreCount = Runtime.getRuntime().availableProcessors();
            JSONArray cores = new JSONArray();
            for (int c = 0; c < coreCount && c < 16; c++) {
                JSONObject core = new JSONObject();
                String base = "/sys/devices/system/cpu/cpu" + c + "/cpufreq/";
                long curKhz = (long) parseDoubleSafe(readLine(base + "scaling_cur_freq"), -1);
                long minKhz = (long) parseDoubleSafe(readLine(base + "cpuinfo_min_freq"), -1);
                long maxKhz = (long) parseDoubleSafe(readLine(base + "cpuinfo_max_freq"), -1);
                String gov = readLine(base + "scaling_governor");
                core.put("index", c);
                core.put("curMhz", curKhz > 0 ? Math.round(curKhz / 1000.0) : -1);
                core.put("minMhz", minKhz > 0 ? Math.round(minKhz / 1000.0) : -1);
                core.put("maxMhz", maxKhz > 0 ? Math.round(maxKhz / 1000.0) : -1);
                core.put("governor", gov != null ? gov : "");
                cores.put(core);
            }
            o.put("cpuCores", cores);
            o.put("coreCount", coreCount);

            // 3. Termal Sensörler (/sys/class/thermal/thermal_zone*)
            JSONArray thermals = new JSONArray();
            File thermalDir = new File("/sys/class/thermal");
            if (thermalDir.exists() && thermalDir.isDirectory()) {
                File[] zones = thermalDir.listFiles();
                if (zones != null) {
                    Arrays.sort(zones, new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return a.getName().compareTo(b.getName());
                        }
                    });
                    for (File z : zones) {
                        if (!z.getName().startsWith("thermal_zone")) continue;
                        String type = readLine(z.getAbsolutePath() + "/type");
                        String tempStr = readLine(z.getAbsolutePath() + "/temp");
                        if (tempStr == null) continue;
                        double rawT = parseDoubleSafe(tempStr, Double.NaN);
                        if (Double.isNaN(rawT)) continue;
                        double tC = Math.abs(rawT) > 200 ? rawT / 1000.0 : rawT;
                        if (tC < -20 || tC > 135) continue;
                        JSONObject tz = new JSONObject();
                        tz.put("zone", z.getName());
                        tz.put("type", type != null ? type : z.getName());
                        tz.put("tempC", Math.round(tC * 10.0) / 10.0);
                        thermals.put(tz);
                        if (thermals.length() >= 36) break;
                    }
                }
            }
            o.put("thermals", thermals);

            // 4. RAM & Depolama
            JSONObject mem = new JSONObject();
            ActivityManager am = (ActivityManager) appCtx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                am.getMemoryInfo(mi);
                mem.put("ramTotal", mi.totalMem);
                mem.put("ramAvail", mi.availMem);
                mem.put("ramUsed", Math.max(0L, mi.totalMem - mi.availMem));
                mem.put("ramThreshold", mi.threshold);
                mem.put("lowMemory", mi.lowMemory);
            }
            StatFs dataFs = new StatFs(Environment.getDataDirectory().getPath());
            long dTotal = dataFs.getTotalBytes();
            long dAvail = dataFs.getAvailableBytes();
            mem.put("diskTotal", dTotal);
            mem.put("diskAvail", dAvail);
            mem.put("diskUsed", Math.max(0L, dTotal - dAvail));
            o.put("memory", mem);

            // 5. Ekran & Parlaklık
            JSONObject disp = new JSONObject();
            DisplayMetrics dm = appCtx.getResources().getDisplayMetrics();
            disp.put("width", dm.widthPixels);
            disp.put("height", dm.heightPixels);
            disp.put("dpi", dm.densityDpi);
            disp.put("density", Math.round(dm.density * 100.0) / 100.0);
            try {
                WindowManager wm = (WindowManager) appCtx.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    Display d = wm.getDefaultDisplay();
                    if (d != null) {
                        disp.put("refreshHz", Math.round(d.getRefreshRate() * 10.0) / 10.0);
                        DisplayMetrics realDm = new DisplayMetrics();
                        d.getRealMetrics(realDm);
                        disp.put("realWidth", realDm.widthPixels);
                        disp.put("realHeight", realDm.heightPixels);
                        double xIn = realDm.widthPixels / (double) realDm.xdpi;
                        double yIn = realDm.heightPixels / (double) realDm.ydpi;
                        double diag = Math.sqrt(xIn * xIn + yIn * yIn);
                        if (diag > 2.0 && diag < 20.0) {
                            disp.put("inches", Math.round(diag * 100.0) / 100.0);
                        }
                    }
                }
            } catch (Throwable ignored) {}
            try {
                int bright = Settings.System.getInt(appCtx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, -1);
                int brightMode = Settings.System.getInt(appCtx.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, -1);
                disp.put("brightnessRaw", bright);
                disp.put("brightnessPct", bright >= 0 ? Math.min(100, Math.round(bright * 100.0 / 255.0)) : -1);
                disp.put("brightnessAuto", brightMode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            } catch (Throwable ignored) {}
            o.put("display", disp);

            // 6. Ağ, Wi-Fi, Hücresel Sinyal ve Canlı Trafik
            JSONObject net = new JSONObject();
            ConnectivityManager cm = (ConnectivityManager) appCtx.getSystemService(Context.CONNECTIVITY_SERVICE);
            String transport = "Bağlantı Yok";
            boolean metered = false;
            boolean vpn = false;
            boolean wifiConnected = false;
            boolean cellConnected = false;
            WifiInfo transportWifiInfo = null;
            String linkIface = "";
            String linkIp = "";

            if (cm != null) {
                Network nw = cm.getActiveNetwork();
                NetworkCapabilities caps = nw != null ? cm.getNetworkCapabilities(nw) : null;
                if (caps != null) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                        transport = "Wi-Fi";
                        wifiConnected = true;
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                        transport = "Mobil Veri";
                        cellConnected = true;
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        transport = "Ethernet";
                    } else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) {
                        transport = "Bluetooth";
                    } else {
                        transport = "Diğer";
                    }
                    vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
                    metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                    net.put("downKbps", caps.getLinkDownstreamBandwidthKbps());
                    net.put("upKbps", caps.getLinkUpstreamBandwidthKbps());
                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            TransportInfo ti = caps.getTransportInfo();
                            if (ti instanceof WifiInfo) transportWifiInfo = (WifiInfo) ti;
                        } catch (Throwable ignored) {}
                    }
                }
                if (nw != null) {
                    try {
                        LinkProperties lp = cm.getLinkProperties(nw);
                        if (lp != null) {
                            if (lp.getInterfaceName() != null) linkIface = lp.getInterfaceName();
                            for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                                InetAddress a = la.getAddress();
                                if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                                    linkIp = a.getHostAddress();
                                    break;
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                // Aktif ağ VPN veya hücresel olsa bile arka plandaki Wi-Fi / hücresel ağları tara
                try {
                    Network[] allNets = cm.getAllNetworks();
                    if (allNets != null) {
                        for (Network an : allNets) {
                            NetworkCapabilities ac = cm.getNetworkCapabilities(an);
                            if (ac == null) continue;
                            if (ac.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                                wifiConnected = true;
                                if (transportWifiInfo == null && Build.VERSION.SDK_INT >= 29) {
                                    TransportInfo ti = ac.getTransportInfo();
                                    if (ti instanceof WifiInfo) transportWifiInfo = (WifiInfo) ti;
                                }
                            }
                            if (ac.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                                cellConnected = true;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
            }
            net.put("transport", transport);
            net.put("wifiConnected", wifiConnected);
            net.put("cellConnected", cellConnected);
            net.put("metered", metered);
            net.put("vpn", vpn);
            net.put("iface", linkIface);
            String resolvedIp = !linkIp.isEmpty() ? linkIp : getLocalIpv4();
            net.put("localIp", resolvedIp);

            // Wi-Fi ayrıntıları (Android 10-16'da networkId == -1 olabilir, bu yüzden rssi/linkSpeed/freq kontrol edilir)
            WifiManager wifiMgr = (WifiManager) appCtx.getSystemService(Context.WIFI_SERVICE);
            boolean wifiEnabled = wifiMgr != null && wifiMgr.isWifiEnabled();
            net.put("wifiEnabled", wifiEnabled);
            WifiInfo wi = transportWifiInfo;
            if (wi == null && wifiMgr != null && wifiEnabled) {
                try { wi = wifiMgr.getConnectionInfo(); } catch (Throwable ignored) {}
            }
            if (wi != null) {
                int rssi = wi.getRssi();
                int linkMbps = wi.getLinkSpeed();
                int freqMhz = wi.getFrequency();
                boolean hasValidWifi = wifiConnected || (rssi > -120 && rssi < 0) || linkMbps > 0 || freqMhz > 1000;
                if (hasValidWifi) {
                    if (rssi > -120 && rssi < 0) {
                        net.put("wifiRssi", rssi);
                        int qual = Math.max(0, Math.min(100, (rssi + 100) * 2));
                        net.put("wifiQualityPct", qual);
                    }
                    if (linkMbps > 0) net.put("wifiLinkMbps", linkMbps);
                    if (Build.VERSION.SDK_INT >= 29) {
                        try {
                            int tx = wi.getTxLinkSpeedMbps();
                            int rx = wi.getRxLinkSpeedMbps();
                            if (tx > 0) net.put("wifiTxMbps", tx);
                            if (rx > 0) net.put("wifiRxMbps", rx);
                        } catch (Throwable ignored) {}
                    }
                    if (freqMhz > 1000) {
                        net.put("wifiFreqMhz", freqMhz);
                        String band = freqMhz >= 5925 ? "6 GHz" : (freqMhz >= 4900 ? "5 GHz" : "2.4 GHz");
                        net.put("wifiBand", band);
                    }
                    String ssid = wi.getSSID();
                    if (ssid != null && !ssid.isEmpty() && !ssid.equals("<unknown ssid>") && !ssid.equals("0x")) {
                        net.put("wifiSsid", ssid.replace("\"", ""));
                    }
                    if (Build.VERSION.SDK_INT >= 30) {
                        try {
                            int std = wi.getWifiStandard();
                            if (std > 0) net.put("wifiStandard", wifiStandardName(std));
                        } catch (Throwable ignored) {}
                    }
                }
            }

            // Hücresel / Mobil Veri ayrıntıları (operatör, 4G/5G tipi, gerçek dBm sinyal, veri durumu)
            TelephonyManager tm = (TelephonyManager) appCtx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                String op = tm.getNetworkOperatorName();
                if (op == null || op.trim().isEmpty()) op = tm.getSimOperatorName();
                if (op != null && !op.trim().isEmpty()) net.put("carrier", op.trim());
                net.put("roaming", tm.isNetworkRoaming());
                net.put("simReady", tm.getSimState() == TelephonyManager.SIM_STATE_READY);

                boolean hasPhonePerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
                if (Build.VERSION.SDK_INT >= 26 && hasPhonePerm) {
                    try { net.put("mobileDataEnabled", tm.isDataEnabled()); } catch (Throwable ignored) {}
                }

                String cellTypeStr = "";
                if (hasPhonePerm) {
                    try {
                        int dataNt = Build.VERSION.SDK_INT >= 24 ? tm.getDataNetworkType() : tm.getNetworkType();
                        if (dataNt != TelephonyManager.NETWORK_TYPE_UNKNOWN) {
                            cellTypeStr = cellularTypeName(dataNt);
                        }
                        if ((cellTypeStr.isEmpty() || "Bilinmiyor".equals(cellTypeStr)) && Build.VERSION.SDK_INT >= 24) {
                            int voiceNt = tm.getVoiceNetworkType();
                            if (voiceNt != TelephonyManager.NETWORK_TYPE_UNKNOWN) {
                                cellTypeStr = cellularTypeName(voiceNt);
                            }
                        }
                    } catch (Throwable ignored) {}
                }

                // Android 9+ (API 28+) SignalStrength: Konum izni olmadan gerçek dBm ve 4G/5G sınıfı verir!
                if (Build.VERSION.SDK_INT >= 28) {
                    try {
                        SignalStrength ss = tm.getSignalStrength();
                        if (ss != null) {
                            net.put("cellLevel", ss.getLevel()); // 0..4
                            if (Build.VERSION.SDK_INT >= 29) {
                                List<CellSignalStrength> cssList = ss.getCellSignalStrengths();
                                if (cssList != null && !cssList.isEmpty()) {
                                    CellSignalStrength best = cssList.get(0);
                                    int dbm = best.getDbm();
                                    int asu = best.getAsuLevel();
                                    if (dbm > -150 && dbm < -20) net.put("cellDbm", dbm);
                                    if (asu >= 0 && asu < 99) net.put("cellAsu", asu);
                                    net.put("cellLevel", best.getLevel());
                                    if (cellTypeStr.isEmpty() || "Bilinmiyor".equals(cellTypeStr)) {
                                        String clsName = best.getClass().getSimpleName();
                                        if (clsName.contains("Nr")) cellTypeStr = "5G NR";
                                        else if (clsName.contains("Lte")) cellTypeStr = "4G LTE";
                                        else if (clsName.contains("Wcdma") || clsName.contains("Tdscdma")) cellTypeStr = "3G";
                                        else if (clsName.contains("Gsm") || clsName.contains("Cdma")) cellTypeStr = "2G";
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }

                if (!cellTypeStr.isEmpty() && !"Bilinmiyor".equals(cellTypeStr)) {
                    net.put("cellType", cellTypeStr);
                }
            }

            // Canlı Ağ Trafiği ve Açılıştan Beri Veri Kullanımı (TrafficStats - ek izin gerektirmez)
            try {
                long nowT = SystemClock.elapsedRealtime();
                long totalRx = TrafficStats.getTotalRxBytes();
                long totalTx = TrafficStats.getTotalTxBytes();
                long mobRx = TrafficStats.getMobileRxBytes();
                long mobTx = TrafficStats.getMobileTxBytes();
                if (totalRx >= 0 && totalTx >= 0) {
                    if (prevTrafficTs > 0 && nowT > prevTrafficTs && prevTotalRx >= 0 && prevTotalTx >= 0) {
                        double dtSec = (nowT - prevTrafficTs) / 1000.0;
                        if (dtSec >= 0.4) {
                            long dRx = Math.max(0L, totalRx - prevTotalRx);
                            long dTx = Math.max(0L, totalTx - prevTotalTx);
                            net.put("rxSpeedBps", Math.round(dRx / dtSec));
                            net.put("txSpeedBps", Math.round(dTx / dtSec));
                        }
                    }
                    prevTrafficTs = nowT;
                    prevTotalRx = totalRx;
                    prevTotalTx = totalTx;

                    long safeMobRx = Math.max(0L, mobRx);
                    long safeMobTx = Math.max(0L, mobTx);
                    net.put("mobileBytes", safeMobRx + safeMobTx);
                    net.put("wifiBytes", Math.max(0L, (totalRx + totalTx) - (safeMobRx + safeMobTx)));
                }
            } catch (Throwable ignored) {}

            o.put("network", net);

            // 7. Tüm Donanım Sensörleri (güç tüketimine göre sıralı)
            JSONArray sensorArr = new JSONArray();
            SensorManager sm = (SensorManager) appCtx.getSystemService(Context.SENSOR_SERVICE);
            if (sm != null) {
                List<Sensor> list = new ArrayList<Sensor>(sm.getSensorList(Sensor.TYPE_ALL));
                Collections.sort(list, new Comparator<Sensor>() {
                    @Override
                    public int compare(Sensor a, Sensor b) {
                        return Float.compare(b.getPower(), a.getPower());
                    }
                });
                for (Sensor s : list) {
                    JSONObject so = new JSONObject();
                    so.put("name", s.getName());
                    so.put("vendor", s.getVendor());
                    so.put("powerMa", Math.round(s.getPower() * 100.0) / 100.0);
                    so.put("maxRange", Math.round(s.getMaximumRange() * 100.0) / 100.0);
                    so.put("type", s.getType());
                    sensorArr.put(so);
                }
            }
            o.put("sensors", sensorArr);
            o.put("sensorCount", sensorArr.length());
            o.put("ts", System.currentTimeMillis());
        } catch (Throwable t) {
            try { o.put("error", String.valueOf(t.getMessage())); } catch (Throwable ignored) {}
        }
        return o.toString();
    }

    /** /sys/class/power_supply/* altındaki tüm okunabilir kernel dosyalarını ve ham Battery Broadcast değerlerini döner. */
    public static String readSysfsDumpJson(Context ctx) {
        JSONArray groups = new JSONArray();
        try {
            // 1. Android ACTION_BATTERY_CHANGED ham alanları (SELinux'a takılmadan her cihazda çalışır)
            if (ctx != null) {
                Intent intent = ctx.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (intent != null && intent.getExtras() != null) {
                    JSONArray bProps = new JSONArray();
                    List<String> keys = new ArrayList<String>(intent.getExtras().keySet());
                    Collections.sort(keys);
                    for (String k : keys) {
                        Object val = intent.getExtras().get(k);
                        if (val != null) {
                            JSONObject p = new JSONObject();
                            p.put("k", k);
                            p.put("v", String.valueOf(val));
                            bProps.put(p);
                        }
                    }
                    // Ham BatteryManager akım & kalibrasyon teşhisi
                    try {
                        BatteryManager bm = (BatteryManager) ctx.getApplicationContext().getSystemService(Context.BATTERY_SERVICE);
                        if (bm != null) {
                            JSONObject p1 = new JSONObject();
                            p1.put("k", "bm_current_now_raw");
                            p1.put("v", String.valueOf(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)));
                            bProps.put(p1);
                            JSONObject p2 = new JSONObject();
                            p2.put("k", "bm_current_avg_raw");
                            p2.put("v", String.valueOf(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)));
                            bProps.put(p2);
                            JSONObject p3 = new JSONObject();
                            p3.put("k", "bm_charge_counter_raw");
                            p3.put("v", String.valueOf(bm.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)));
                            bProps.put(p3);
                        }
                        JSONObject p4 = new JSONObject();
                        p4.put("k", "polarity_unplugged_calibrated");
                        p4.put("v", autoInvertedPolarity == null ? "hayır (henüz prizsiz görülmedi)" : (autoInvertedPolarity ? "evet (ters)" : "evet (normal)"));
                        bProps.put(p4);
                        JSONObject s = PilStorage.getSettings(ctx);
                        if (s != null) {
                            JSONObject p5 = new JSONObject();
                            p5.put("k", "dual_cell_2x_setting");
                            p5.put("v", String.valueOf(s.optBoolean("dualCell", false)));
                            bProps.put(p5);
                        }
                    } catch (Throwable ignored) {}
                    if (bProps.length() > 0) {
                        JSONObject g = new JSONObject();
                        g.put("name", "android_battery_broadcast");
                        g.put("props", bProps);
                        groups.put(g);
                    }
                }
            }
            // 2. Kernel /sys/class/power_supply/* dosyaları
            File root = new File("/sys/class/power_supply");
            if (root.exists() && root.isDirectory()) {
                File[] supplies = root.listFiles();
                if (supplies != null) {
                    Arrays.sort(supplies, new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return a.getName().compareTo(b.getName());
                        }
                    });
                    for (File sup : supplies) {
                        if (!sup.isDirectory()) continue;
                        File[] entries = sup.listFiles();
                        if (entries == null) continue;
                        Arrays.sort(entries, new Comparator<File>() {
                            @Override
                            public int compare(File a, File b) {
                                return a.getName().compareTo(b.getName());
                            }
                        });
                        JSONArray props = new JSONArray();
                        for (File e : entries) {
                            if (!e.isFile() || !e.canRead()) continue;
                            String name = e.getName();
                            if ("uevent".equals(name)) continue;
                            String val = readLine(e.getAbsolutePath());
                            if (val != null && !val.isEmpty() && val.length() <= 120) {
                                JSONObject p = new JSONObject();
                                p.put("k", name);
                                p.put("v", val);
                                props.put(p);
                            }
                        }
                        if (props.length() > 0) {
                            JSONObject g = new JSONObject();
                            g.put("name", sup.getName());
                            g.put("props", props);
                            groups.put(g);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return groups.toString();
    }

    public static boolean hasUsageStatsPermission(Context ctx) {
        try {
            AppOpsManager appOps = (AppOpsManager) ctx.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            } else {
                mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.getPackageName());
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Uygulama bazlı ön plan kullanım süresi ve tahmini pil tüketimi (PACKAGE_USAGE_STATS). */
    public static String readAppUsageJson(Context ctx, int rangeHours, double screenOnDrainMa, double designMah) {
        JSONObject out = new JSONObject();
        JSONArray list = new JSONArray();
        try {
            if (!hasUsageStatsPermission(ctx)) {
                out.put("permissionGranted", false);
                out.put("apps", list);
                return out.toString();
            }
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) {
                out.put("permissionGranted", true);
                out.put("apps", list);
                return out.toString();
            }

            long end = System.currentTimeMillis();
            long start = end - Math.max(1, rangeHours) * 3600L * 1000L;
            List<UsageStats> rawStats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end);

            Map<String, Long> fgMap = new HashMap<String, Long>();
            Map<String, Long> lastMap = new HashMap<String, Long>();
            long totalFgMs = 0L;

            if (rawStats != null) {
                for (UsageStats us : rawStats) {
                    long fg = us.getTotalTimeInForeground();
                    if (fg <= 1000L) continue;
                    String pkg = us.getPackageName();
                    Long prev = fgMap.get(pkg);
                    fgMap.put(pkg, (prev != null ? prev : 0L) + fg);
                    Long prevLast = lastMap.get(pkg);
                    if (prevLast == null || us.getLastTimeUsed() > prevLast) {
                        lastMap.put(pkg, us.getLastTimeUsed());
                    }
                    totalFgMs += fg;
                }
            }

            List<Map.Entry<String, Long>> sorted = new ArrayList<Map.Entry<String, Long>>(fgMap.entrySet());
            Collections.sort(sorted, new Comparator<Map.Entry<String, Long>>() {
                @Override
                public int compare(Map.Entry<String, Long> a, Map.Entry<String, Long> b) {
                    return Long.compare(b.getValue(), a.getValue());
                }
            });

            PackageManager pm = ctx.getPackageManager();
            double effectiveDrainMa = screenOnDrainMa > 80 ? screenOnDrainMa : 420.0;
            double effectiveCap = designMah > 500 ? designMah : 4500.0;

            int limit = Math.min(35, sorted.size());
            for (int i = 0; i < limit; i++) {
                Map.Entry<String, Long> e = sorted.get(i);
                String pkg = e.getKey();
                long fgMs = e.getValue();
                String label = pkg;
                boolean isSystem = false;
                try {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null && cs.length() > 0) label = cs.toString();
                    isSystem = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                } catch (Throwable ignored) {}

                double hours = fgMs / 3600000.0;
                double estMah = hours * effectiveDrainMa;
                double estBattPct = (estMah / effectiveCap) * 100.0;
                double sharePct = totalFgMs > 0 ? (fgMs * 100.0 / totalFgMs) : 0.0;

                JSONObject item = new JSONObject();
                item.put("pkg", pkg);
                item.put("name", label);
                item.put("isSystem", isSystem);
                item.put("fgMs", fgMs);
                item.put("lastUsed", lastMap.containsKey(pkg) ? lastMap.get(pkg) : 0L);
                item.put("sharePct", Math.round(sharePct * 10.0) / 10.0);
                item.put("estMah", Math.round(estMah * 10.0) / 10.0);
                item.put("estBattPct", Math.round(estBattPct * 10.0) / 10.0);
                list.put(item);
            }

            out.put("permissionGranted", true);
            out.put("rangeHours", rangeHours);
            out.put("totalFgMs", totalFgMs);
            out.put("usedDrainRateMa", Math.round(effectiveDrainMa));
            out.put("apps", list);
        } catch (Throwable t) {
            try {
                out.put("permissionGranted", false);
                out.put("error", String.valueOf(t.getMessage()));
                out.put("apps", list);
            } catch (Throwable ignored) {}
        }
        return out.toString();
    }

    private static boolean checkSuBinary() {
        String[] paths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su"};
        for (String p : paths) {
            if (new File(p).exists()) return true;
        }
        return false;
    }

    private static String getLocalIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static String wifiStandardName(int std) {
        switch (std) {
            case 1: return "Wi-Fi 1 (802.11a/b/g)";
            case 4: return "Wi-Fi 4 (802.11n)";
            case 5: return "Wi-Fi 5 (802.11ac)";
            case 6: return "Wi-Fi 6 (802.11ax)";
            case 7: return "Wi-Fi 6E / 7 (802.11be)";
            default: return "Wi-Fi";
        }
    }

    private static String cellularTypeName(int type) {
        switch (type) {
            case TelephonyManager.NETWORK_TYPE_NR: return "5G NR";
            case TelephonyManager.NETWORK_TYPE_LTE: return "4G LTE";
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA: return "3G HSPA+";
            case TelephonyManager.NETWORK_TYPE_UMTS: return "3G UMTS";
            case TelephonyManager.NETWORK_TYPE_EDGE: return "2G EDGE";
            case TelephonyManager.NETWORK_TYPE_GPRS: return "2G GPRS";
            case TelephonyManager.NETWORK_TYPE_GSM: return "2G GSM";
            default: return "Bilinmiyor";
        }
    }
}
