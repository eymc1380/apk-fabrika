package com.erhan.adimsayar;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Adım Sayar Pro — Atomik JSON Durum ve Geçmiş Deposu.
 * Yalnızca uygulamanın kendi dahili files/ ve cache/ dizinini kullanır.
 */
public class StepStorage {
    private static final String STATE_FILE = "adim_sayar_state.json";
    private static final Object LOCK = new Object();
    private static JSONObject cachedState = null;

    public static String todayDateKey() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        return sdf.format(new Date());
    }

    public static int currentHourOfDay() {
        return Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
    }

    public static JSONObject defaultSettings() {
        JSONObject s = new JSONObject();
        try {
            s.put("dailyGoal", 10000);
            s.put("heightCm", 175);
            s.put("weightKg", 75);
            s.put("age", 34);
            s.put("gender", "male");
            s.put("strideMode", "auto");
            s.put("customStrideCm", 73.0);
            s.put("sensitivity", "medium");
            s.put("serviceEnabled", true);
            s.put("autoStartOnBoot", true);
            s.put("showOngoingNotification", true);
            s.put("autoStartStopwatch", true);
            s.put("autoPauseStopwatchSec", 20);
            s.put("kmMilestoneAlert", true);
            s.put("goalAlert", true);
            s.put("recordAlert", true);
            s.put("inactivityAlert", false);
            s.put("inactivityMinutes", 60);
            s.put("waterGoalGlasses", 8);
            s.put("keepScreenOnBigMode", true);
            s.put("vibrateOnAlerts", true);
        } catch (Throwable ignored) {}
        return s;
    }

    public static double computeStrideCm(JSONObject settings) {
        if (settings == null) return 73.0;
        String mode = settings.optString("strideMode", "auto");
        if ("custom".equals(mode)) {
            double custom = settings.optDouble("customStrideCm", 73.0);
            return Math.max(35.0, Math.min(140.0, custom));
        }
        int heightCm = Math.max(120, Math.min(230, settings.optInt("heightCm", 175)));
        String gender = settings.optString("gender", "male");
        double factor = "female".equals(gender) ? 0.413 : 0.415;
        return Math.round(heightCm * factor * 10.0) / 10.0;
    }

    public static double stepsToKm(int steps, double strideCm) {
        if (steps <= 0 || strideCm <= 0) return 0.0;
        return (steps * strideCm) / 100000.0;
    }

    public static double estimateCalories(int steps, double distanceKm, int weightKg, long activeMs) {
        if (steps <= 0) return 0.0;
        int w = Math.max(35, Math.min(200, weightKg > 0 ? weightKg : 75));
        // Mesafe tabanlı fizyolojik yürüyüş kalorisi (~0.72 kcal / kg / km), adım bazlı alt sınırla
        double distCal = distanceKm * w * 0.72;
        double stepCal = steps * (w * 0.00055);
        return Math.round(Math.max(distCal, stepCal) * 10.0) / 10.0;
    }

    public static JSONObject defaultToday(String dateKey, int dayStartRecordSteps, double dayStartRecordKm, String dayStartRecordDate) {
        JSONObject t = new JSONObject();
        try {
            t.put("date", dateKey);
            t.put("steps", 0);
            t.put("distanceKm", 0.0);
            t.put("activeMs", 0L);
            t.put("firstStepTime", 0L);
            t.put("lastStepTime", 0L);
            t.put("waterGlasses", 0);
            t.put("goalCelebrated", false);
            t.put("recordCelebrated", false);
            t.put("lastKmMilestone", 0);
            t.put("dayStartRecordSteps", Math.max(0, dayStartRecordSteps));
            t.put("dayStartRecordKm", Math.max(0.0, dayStartRecordKm));
            t.put("dayStartRecordDate", dayStartRecordDate != null ? dayStartRecordDate : "");
            JSONArray hourly = new JSONArray();
            for (int i = 0; i < 24; i++) hourly.put(0);
            t.put("hourly", hourly);
        } catch (Throwable ignored) {}
        return t;
    }

    public static JSONObject defaultRecords() {
        JSONObject r = new JSONObject();
        try {
            r.put("bestDaySteps", 0);
            r.put("bestDayDate", "");
            r.put("bestDayKm", 0.0);
            r.put("bestKmDate", "");
            r.put("bestHourSteps", 0);
            r.put("bestHourDate", "");
            r.put("bestSessionSteps", 0);
            r.put("bestSessionKm", 0.0);
            r.put("bestSessionDurationMs", 0L);
            r.put("bestStreakDays", 0);
            r.put("currentStreakDays", 0);
            r.put("manualBaselineSteps", 0);
            r.put("manualBaselineKm", 0.0);
            r.put("manualBaselineDate", "");
        } catch (Throwable ignored) {}
        return r;
    }

    public static JSONObject defaultStopwatch() {
        JSONObject sw = new JSONObject();
        try {
            sw.put("running", false);
            sw.put("pausedByAuto", false);
            sw.put("manuallyPaused", false);
            sw.put("autoStarted", false);
            sw.put("startEpochMs", 0L);
            sw.put("sessionStartedAt", 0L);
            sw.put("accumulatedMs", 0L);
            sw.put("steps", 0);
            sw.put("distanceKm", 0.0);
            sw.put("lastLapElapsedMs", 0L);
            sw.put("lastLapSteps", 0);
            sw.put("lastLapKm", 0.0);
            sw.put("laps", new JSONArray());
        } catch (Throwable ignored) {}
        return sw;
    }

    public static JSONObject defaultSensor() {
        JSONObject s = new JSONObject();
        try {
            s.put("lastRawCounter", -1.0);
            s.put("activeSensorType", "NONE");
            s.put("activeSensorName", "Sensör bekleniyor");
        } catch (Throwable ignored) {}
        return s;
    }

    public static JSONObject defaultState() {
        JSONObject root = new JSONObject();
        try {
            root.put("schemaVersion", 1);
            root.put("settings", defaultSettings());
            root.put("today", defaultToday(todayDateKey(), 0, 0.0, ""));
            root.put("records", defaultRecords());
            root.put("stopwatch", defaultStopwatch());
            root.put("sensor", defaultSensor());
            root.put("history", new JSONArray());
            root.put("sessions", new JSONArray());
            root.put("lifetimeSteps", 0L);
            root.put("lifetimeKm", 0.0);
            root.put("updatedAt", System.currentTimeMillis());
        } catch (Throwable ignored) {}
        return root;
    }

    public static JSONObject loadStateObject(Context ctx) {
        synchronized (LOCK) {
            if (cachedState == null) {
                cachedState = readFromDisk(ctx);
            }
            ensureSchema(cachedState);
            return cachedState;
        }
    }

    public static JSONObject cloneStateSnapshot(Context ctx) {
        synchronized (LOCK) {
            JSONObject st = loadStateObject(ctx);
            try {
                return new JSONObject(st.toString());
            } catch (Throwable ignored) {
                return defaultState();
            }
        }
    }

    public static JSONObject getSettings(Context ctx) {
        synchronized (LOCK) {
            JSONObject st = loadStateObject(ctx);
            JSONObject s = st.optJSONObject("settings");
            return s != null ? s : defaultSettings();
        }
    }

    public static boolean saveStateObject(Context ctx, JSONObject state) {
        synchronized (LOCK) {
            if (state == null) return false;
            ensureSchema(state);
            try {
                state.put("updatedAt", System.currentTimeMillis());
            } catch (Throwable ignored) {}
            cachedState = state;
            return writeToDisk(ctx, state);
        }
    }

    public static void persistCachedState(Context ctx) {
        synchronized (LOCK) {
            if (cachedState == null) return;
            try {
                cachedState.put("updatedAt", System.currentTimeMillis());
            } catch (Throwable ignored) {}
            writeToDisk(ctx, cachedState);
        }
    }

    public static boolean updateSettings(Context ctx, String settingsJson) {
        synchronized (LOCK) {
            try {
                JSONObject st = loadStateObject(ctx);
                JSONObject cur = st.optJSONObject("settings");
                if (cur == null) cur = defaultSettings();
                JSONObject incoming = new JSONObject(settingsJson);
                JSONArray names = incoming.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String k = names.getString(i);
                        cur.put(k, incoming.get(k));
                    }
                }
                st.put("settings", cur);

                // Adım uzunluğu değiştiyse bugünün KM değerini anında yeniden hesapla
                JSONObject today = st.optJSONObject("today");
                if (today != null) {
                    double stride = computeStrideCm(cur);
                    double km = stepsToKm(today.optInt("steps", 0), stride);
                    today.put("distanceKm", km);
                    recomputeRecordsLocked(st);
                }
                return saveStateObject(ctx, st);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean setManualRecord(Context ctx, int steps, double km, String dateStr) {
        synchronized (LOCK) {
            try {
                JSONObject st = loadStateObject(ctx);
                JSONObject rec = st.optJSONObject("records");
                JSONObject today = st.optJSONObject("today");
                JSONObject settings = st.optJSONObject("settings");
                if (rec == null) rec = defaultRecords();
                if (today == null) today = defaultToday(todayDateKey(), 0, 0.0, "");

                int cleanSteps = Math.max(0, steps);
                double stride = computeStrideCm(settings);
                double cleanKm = km > 0 ? km : stepsToKm(cleanSteps, stride);
                String cleanDate = (dateStr != null && !dateStr.trim().isEmpty()) ? dateStr.trim() : "Önceki Rekor";

                rec.put("manualBaselineSteps", cleanSteps);
                rec.put("manualBaselineKm", Math.round(cleanKm * 1000.0) / 1000.0);
                rec.put("manualBaselineDate", cleanDate);

                // Bugün için başlangıç rekor referansını da güncelle ki "rekora kalan" anında yansısın
                int histMaxSteps = findHistoryMaxSteps(st);
                double histMaxKm = findHistoryMaxKm(st);
                int refSteps = Math.max(cleanSteps, histMaxSteps);
                double refKm = Math.max(cleanKm, histMaxKm);
                today.put("dayStartRecordSteps", refSteps);
                today.put("dayStartRecordKm", Math.round(refKm * 1000.0) / 1000.0);
                today.put("dayStartRecordDate", refSteps == cleanSteps ? cleanDate : findHistoryMaxStepsDate(st));

                if (today.optInt("steps", 0) < refSteps) {
                    today.put("recordCelebrated", false);
                }

                st.put("records", rec);
                st.put("today", today);
                recomputeRecordsLocked(st);
                return saveStateObject(ctx, st);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean setWaterGlasses(Context ctx, int glasses) {
        synchronized (LOCK) {
            try {
                JSONObject st = loadStateObject(ctx);
                rolloverDayIfNeededLocked(st);
                JSONObject today = st.optJSONObject("today");
                today.put("waterGlasses", Math.max(0, Math.min(40, glasses)));
                return saveStateObject(ctx, st);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean adjustTodaySteps(Context ctx, int deltaSteps) {
        synchronized (LOCK) {
            try {
                JSONObject st = loadStateObject(ctx);
                rolloverDayIfNeededLocked(st);
                JSONObject today = st.optJSONObject("today");
                JSONObject settings = st.optJSONObject("settings");
                int oldSteps = today.optInt("steps", 0);
                int newSteps = Math.max(0, oldSteps + deltaSteps);
                int actualDelta = newSteps - oldSteps;
                if (actualDelta == 0) return true;

                double stride = computeStrideCm(settings);
                double oldKm = today.optDouble("distanceKm", 0.0);
                double newKm = stepsToKm(newSteps, stride);
                today.put("steps", newSteps);
                today.put("distanceKm", newKm);
                if (actualDelta > 0) {
                    long now = System.currentTimeMillis();
                    if (today.optLong("firstStepTime", 0L) == 0L) today.put("firstStepTime", now);
                    today.put("lastStepTime", now);
                }

                int hr = currentHourOfDay();
                JSONArray hourly = today.optJSONArray("hourly");
                if (hourly != null && hr >= 0 && hr < 24) {
                    int hVal = Math.max(0, hourly.optInt(hr, 0) + actualDelta);
                    hourly.put(hr, hVal);
                }

                long lifeSteps = Math.max(0L, st.optLong("lifetimeSteps", 0L) + actualDelta);
                double lifeKm = Math.max(0.0, st.optDouble("lifetimeKm", 0.0) + (newKm - oldKm));
                st.put("lifetimeSteps", lifeSteps);
                st.put("lifetimeKm", lifeKm);

                recomputeRecordsLocked(st);
                return saveStateObject(ctx, st);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean importBackupJson(Context ctx, String backupJson) {
        synchronized (LOCK) {
            try {
                JSONObject parsed = new JSONObject(backupJson);
                if (!parsed.has("today") && !parsed.has("history") && !parsed.has("records")) {
                    return false;
                }
                ensureSchema(parsed);
                // Sensör ham sayacını sıfırla ki mevcut cihaz sensörüyle çakışmasın
                JSONObject sensor = parsed.optJSONObject("sensor");
                if (sensor != null) {
                    sensor.put("lastRawCounter", -1.0);
                }
                rolloverDayIfNeededLocked(parsed);
                recomputeRecordsLocked(parsed);
                return saveStateObject(ctx, parsed);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    public static boolean clearSessions(Context ctx) {
        synchronized (LOCK) {
            try {
                JSONObject st = loadStateObject(ctx);
                st.put("sessions", new JSONArray());
                return saveStateObject(ctx, st);
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    /**
     * Gün değiştiyse dünün kaydını history'ye arşivler ve yeni günü başlatır.
     * LOCK içinde çağrılmalıdır.
     */
    public static boolean rolloverDayIfNeededLocked(JSONObject st) {
        if (st == null) return false;
        String nowDate = todayDateKey();
        JSONObject today = st.optJSONObject("today");
        if (today == null) {
            try {
                st.put("today", defaultToday(nowDate, 0, 0.0, ""));
            } catch (Throwable ignored) {}
            return true;
        }
        String storedDate = today.optString("date", nowDate);
        if (nowDate.equals(storedDate)) return false;

        try {
            JSONObject settings = st.optJSONObject("settings");
            if (settings == null) settings = defaultSettings();
            int oldSteps = today.optInt("steps", 0);
            double stride = computeStrideCm(settings);
            double oldKm = today.optDouble("distanceKm", stepsToKm(oldSteps, stride));
            long activeMs = today.optLong("activeMs", 0L);
            int goal = settings.optInt("dailyGoal", 10000);
            int weight = settings.optInt("weightKg", 75);

            if (oldSteps > 0) {
                JSONArray history = st.optJSONArray("history");
                if (history == null) history = new JSONArray();

                // Aynı tarih varsa güncelle, yoksa başa ekle
                int existingIdx = -1;
                for (int i = 0; i < history.length(); i++) {
                    JSONObject item = history.optJSONObject(i);
                    if (item != null && storedDate.equals(item.optString("date", ""))) {
                        existingIdx = i;
                        break;
                    }
                }

                int peakHour = 0;
                int peakHourSteps = 0;
                JSONArray hourly = today.optJSONArray("hourly");
                if (hourly != null) {
                    for (int h = 0; h < Math.min(24, hourly.length()); h++) {
                        int v = hourly.optInt(h, 0);
                        if (v > peakHourSteps) {
                            peakHourSteps = v;
                            peakHour = h;
                        }
                    }
                }

                JSONObject recEntry = new JSONObject();
                recEntry.put("date", storedDate);
                recEntry.put("steps", oldSteps);
                recEntry.put("km", Math.round(oldKm * 1000.0) / 1000.0);
                recEntry.put("activeMs", activeMs);
                recEntry.put("goal", goal);
                recEntry.put("goalMet", oldSteps >= goal);
                recEntry.put("strideCm", stride);
                recEntry.put("calories", estimateCalories(oldSteps, oldKm, weight, activeMs));
                recEntry.put("firstStepTime", today.optLong("firstStepTime", 0L));
                recEntry.put("peakHour", peakHour);
                recEntry.put("peakHourSteps", peakHourSteps);

                if (existingIdx >= 0) {
                    history.put(existingIdx, recEntry);
                } else {
                    JSONArray next = new JSONArray();
                    next.put(recEntry);
                    for (int i = 0; i < Math.min(364, history.length()); i++) {
                        next.put(history.get(i));
                    }
                    history = next;
                }
                st.put("history", history);
            }

            // Rekorları güncelle ve yeni günün başlangıç rekor referansını belirle
            recomputeRecordsLocked(st);
            JSONObject records = st.optJSONObject("records");
            int prevBestSteps = records != null ? records.optInt("bestDaySteps", 0) : 0;
            double prevBestKm = records != null ? records.optDouble("bestDayKm", 0.0) : 0.0;
            String prevBestDate = records != null ? records.optString("bestDayDate", "") : "";

            st.put("today", defaultToday(nowDate, prevBestSteps, prevBestKm, prevBestDate));
            recomputeRecordsLocked(st);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Tüm rekorları (günlük adım, rekor KM, saatlik rekor, seans rekoru, streak) tutarlı şekilde yeniden hesaplar.
     * LOCK içinde çağrılmalıdır.
     */
    public static void recomputeRecordsLocked(JSONObject st) {
        if (st == null) return;
        try {
            JSONObject rec = st.optJSONObject("records");
            if (rec == null) rec = defaultRecords();
            JSONObject today = st.optJSONObject("today");
            JSONObject settings = st.optJSONObject("settings");
            if (settings == null) settings = defaultSettings();

            int bestSteps = rec.optInt("manualBaselineSteps", 0);
            String bestStepsDate = rec.optString("manualBaselineDate", "");
            double bestKm = rec.optDouble("manualBaselineKm", 0.0);
            String bestKmDate = bestStepsDate;

            // Geçmiş günleri tara
            JSONArray history = st.optJSONArray("history");
            if (history != null) {
                for (int i = 0; i < history.length(); i++) {
                    JSONObject item = history.optJSONObject(i);
                    if (item == null) continue;
                    int s = item.optInt("steps", 0);
                    double km = item.optDouble("km", 0.0);
                    String d = item.optString("date", "");
                    if (s > bestSteps) {
                        bestSteps = s;
                        bestStepsDate = d;
                    }
                    if (km > bestKm) {
                        bestKm = km;
                        bestKmDate = d;
                    }
                    int ph = item.optInt("peakHourSteps", 0);
                    if (ph > rec.optInt("bestHourSteps", 0)) {
                        rec.put("bestHourSteps", ph);
                        rec.put("bestHourDate", d);
                    }
                }
            }

            // Bugünü kontrol et
            if (today != null) {
                int ts = today.optInt("steps", 0);
                double tkm = today.optDouble("distanceKm", 0.0);
                String td = today.optString("date", todayDateKey());
                if (ts > bestSteps) {
                    bestSteps = ts;
                    bestStepsDate = td;
                }
                if (tkm > bestKm) {
                    bestKm = tkm;
                    bestKmDate = td;
                }
                JSONArray hourly = today.optJSONArray("hourly");
                if (hourly != null) {
                    for (int h = 0; h < Math.min(24, hourly.length()); h++) {
                        int hv = hourly.optInt(h, 0);
                        if (hv > rec.optInt("bestHourSteps", 0)) {
                            rec.put("bestHourSteps", hv);
                            rec.put("bestHourDate", td + String.format(Locale.US, " %02d:00", h));
                        }
                    }
                }
            }

            // Seans rekorları
            int bestSessSteps = rec.optInt("bestSessionSteps", 0);
            double bestSessKm = rec.optDouble("bestSessionKm", 0.0);
            long bestSessDur = rec.optLong("bestSessionDurationMs", 0L);
            JSONArray sessions = st.optJSONArray("sessions");
            if (sessions != null) {
                for (int i = 0; i < sessions.length(); i++) {
                    JSONObject sess = sessions.optJSONObject(i);
                    if (sess == null) continue;
                    if (sess.optInt("steps", 0) > bestSessSteps) bestSessSteps = sess.optInt("steps", 0);
                    if (sess.optDouble("km", 0.0) > bestSessKm) bestSessKm = sess.optDouble("km", 0.0);
                    if (sess.optLong("durationMs", 0L) > bestSessDur) bestSessDur = sess.optLong("durationMs", 0L);
                }
            }

            // Hedef serisi (Streak) hesapla
            int goal = Math.max(500, settings.optInt("dailyGoal", 10000));
            int currentStreak = 0;
            if (today != null && today.optInt("steps", 0) >= goal) {
                currentStreak = 1;
            }
            if (history != null) {
                for (int i = 0; i < history.length(); i++) {
                    JSONObject item = history.optJSONObject(i);
                    if (item == null) continue;
                    boolean met = item.optBoolean("goalMet", item.optInt("steps", 0) >= item.optInt("goal", goal));
                    if (met) currentStreak++;
                    else break;
                }
            }
            int bestStreak = Math.max(rec.optInt("bestStreakDays", 0), currentStreak);

            rec.put("bestDaySteps", bestSteps);
            rec.put("bestDayDate", bestStepsDate);
            rec.put("bestDayKm", Math.round(bestKm * 1000.0) / 1000.0);
            rec.put("bestKmDate", bestKmDate);
            rec.put("bestSessionSteps", bestSessSteps);
            rec.put("bestSessionKm", Math.round(bestSessKm * 1000.0) / 1000.0);
            rec.put("bestSessionDurationMs", bestSessDur);
            rec.put("currentStreakDays", currentStreak);
            rec.put("bestStreakDays", bestStreak);
            st.put("records", rec);
        } catch (Throwable ignored) {}
    }

    private static int findHistoryMaxSteps(JSONObject st) {
        int max = 0;
        JSONArray history = st.optJSONArray("history");
        if (history != null) {
            for (int i = 0; i < history.length(); i++) {
                JSONObject item = history.optJSONObject(i);
                if (item != null && item.optInt("steps", 0) > max) {
                    max = item.optInt("steps", 0);
                }
            }
        }
        return max;
    }

    private static String findHistoryMaxStepsDate(JSONObject st) {
        int max = 0;
        String date = "";
        JSONArray history = st.optJSONArray("history");
        if (history != null) {
            for (int i = 0; i < history.length(); i++) {
                JSONObject item = history.optJSONObject(i);
                if (item != null && item.optInt("steps", 0) > max) {
                    max = item.optInt("steps", 0);
                    date = item.optString("date", "");
                }
            }
        }
        return date;
    }

    private static double findHistoryMaxKm(JSONObject st) {
        double max = 0.0;
        JSONArray history = st.optJSONArray("history");
        if (history != null) {
            for (int i = 0; i < history.length(); i++) {
                JSONObject item = history.optJSONObject(i);
                if (item != null && item.optDouble("km", 0.0) > max) {
                    max = item.optDouble("km", 0.0);
                }
            }
        }
        return max;
    }

    public static File writeExportFile(Context ctx, String filename, String content) {
        try {
            File dir = new File(ctx.getCacheDir(), "exports");
            if (!dir.exists()) dir.mkdirs();
            String safe = (filename != null && !filename.trim().isEmpty())
                ? filename.replaceAll("[^a-zA-Z0-9._-]", "_")
                : "adim_sayar_rapor.txt";
            File out = new File(dir, safe);
            FileOutputStream fos = new FileOutputStream(out);
            try {
                fos.write((content != null ? content : "").getBytes("UTF-8"));
                fos.flush();
            } finally {
                fos.close();
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Object getLock() {
        return LOCK;
    }

    private static void ensureSchema(JSONObject st) {
        if (st == null) return;
        try {
            if (st.optJSONObject("settings") == null) st.put("settings", defaultSettings());
            else {
                JSONObject def = defaultSettings();
                JSONObject cur = st.optJSONObject("settings");
                JSONArray names = def.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String k = names.getString(i);
                        if (!cur.has(k)) cur.put(k, def.get(k));
                    }
                }
            }
            if (st.optJSONObject("records") == null) st.put("records", defaultRecords());
            if (st.optJSONObject("today") == null) {
                JSONObject rec = st.optJSONObject("records");
                st.put("today", defaultToday(
                    todayDateKey(),
                    rec.optInt("bestDaySteps", 0),
                    rec.optDouble("bestDayKm", 0.0),
                    rec.optString("bestDayDate", "")
                ));
            }
            if (st.optJSONObject("stopwatch") == null) st.put("stopwatch", defaultStopwatch());
            if (st.optJSONObject("sensor") == null) st.put("sensor", defaultSensor());
            if (st.optJSONArray("history") == null) st.put("history", new JSONArray());
            if (st.optJSONArray("sessions") == null) st.put("sessions", new JSONArray());
        } catch (Throwable ignored) {}
    }

    private static JSONObject readFromDisk(Context ctx) {
        try {
            File f = new File(ctx.getApplicationContext().getFilesDir(), STATE_FILE);
            if (!f.exists() || f.length() == 0) return defaultState();
            FileInputStream fis = new FileInputStream(f);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = fis.read(buf)) != -1) {
                    baos.write(buf, 0, n);
                }
            } finally {
                fis.close();
            }
            return new JSONObject(baos.toString("UTF-8"));
        } catch (Throwable ignored) {
            return defaultState();
        }
    }

    private static boolean writeToDisk(Context ctx, JSONObject state) {
        try {
            File dir = ctx.getApplicationContext().getFilesDir();
            File tmp = new File(dir, STATE_FILE + ".tmp");
            File target = new File(dir, STATE_FILE);
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                fos.write(state.toString().getBytes("UTF-8"));
                fos.flush();
                try { fos.getFD().sync(); } catch (Throwable ignored) {}
            } finally {
                fos.close();
            }
            if (target.exists() && !tmp.renameTo(target)) {
                target.delete();
                return tmp.renameTo(target);
            }
            return tmp.renameTo(target);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
