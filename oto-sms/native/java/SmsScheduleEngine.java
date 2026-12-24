package com.erhan.otosms;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class SmsScheduleEngine {
    public static final String ACTION_TRIGGER_SMS = "com.erhan.otosms.ACTION_TRIGGER_SMS";
    public static final String EXTRA_TASK_ID = "task_id";
    public static final String EXTRA_TRIGGER_AT = "trigger_at";

    public static String normalizePhone(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '0' && c <= '9') {
                sb.append(c);
            } else if (c == '+' && sb.length() == 0) {
                sb.append(c);
            }
        }
        String cleaned = sb.toString();
        if (cleaned.startsWith("00") && cleaned.length() > 4) {
            cleaned = "+" + cleaned.substring(2);
        }
        return cleaned;
    }

    public static String phoneKey(String raw) {
        String n = normalizePhone(raw);
        if (n.isEmpty()) return "";
        String digits = n.startsWith("+") ? n.substring(1) : n;
        if (digits.startsWith("90") && digits.length() == 12) {
            return digits.substring(2);
        }
        if (digits.startsWith("0") && digits.length() == 11) {
            return digits.substring(1);
        }
        return digits;
    }

    public static List<JSONObject> resolveRecipientsForTask(JSONObject state, JSONObject task) {
        List<JSONObject> list = new ArrayList<JSONObject>();
        Set<String> seenKeys = new HashSet<String>();
        if (task == null) return list;

        // 1. Doğrudan görev alıcıları
        JSONArray direct = task.optJSONArray("recipients");
        if (direct != null) {
            for (int i = 0; i < direct.length(); i++) {
                JSONObject r = direct.optJSONObject(i);
                if (r == null) continue;
                String phone = normalizePhone(r.optString("phone", ""));
                String key = phoneKey(phone);
                if (!phone.isEmpty() && !key.isEmpty() && !seenKeys.contains(key)) {
                    seenKeys.add(key);
                    try {
                        JSONObject copy = new JSONObject();
                        copy.put("name", r.optString("name", phone));
                        copy.put("phone", phone);
                        list.add(copy);
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // 2. Seçili gruplardaki üyeler (canlı gruptan çözümlenir, grup güncellenince görev de güncellenir!)
        JSONArray groupIds = task.optJSONArray("groupIds");
        if (groupIds != null && groupIds.length() > 0 && state != null) {
            Map<String, JSONObject> groupMap = new HashMap<String, JSONObject>();
            JSONArray groups = state.optJSONArray("groups");
            if (groups != null) {
                for (int i = 0; i < groups.length(); i++) {
                    JSONObject g = groups.optJSONObject(i);
                    if (g != null && g.has("id")) {
                        groupMap.put(g.optString("id"), g);
                    }
                }
            }

            for (int i = 0; i < groupIds.length(); i++) {
                String gid = groupIds.optString(i, "");
                JSONObject group = groupMap.get(gid);
                if (group == null) continue;
                JSONArray members = group.optJSONArray("members");
                if (members == null) continue;
                for (int j = 0; j < members.length(); j++) {
                    JSONObject m = members.optJSONObject(j);
                    if (m == null) continue;
                    String phone = normalizePhone(m.optString("phone", ""));
                    String key = phoneKey(phone);
                    if (!phone.isEmpty() && !key.isEmpty() && !seenKeys.contains(key)) {
                        seenKeys.add(key);
                        try {
                            JSONObject copy = new JSONObject();
                            copy.put("name", m.optString("name", phone));
                            copy.put("phone", phone);
                            list.add(copy);
                        } catch (Exception ignored) {
                        }
                    }
                }
            }
        }
        return list;
    }

    private static int[] parseTime(String timeStr) {
        int hour = 9;
        int minute = 0;
        if (timeStr != null && timeStr.contains(":")) {
            String[] parts = timeStr.split(":");
            try {
                hour = Math.max(0, Math.min(23, Integer.parseInt(parts[0].trim())));
                minute = Math.max(0, Math.min(59, Integer.parseInt(parts[1].trim())));
            } catch (Exception ignored) {
            }
        }
        return new int[]{hour, minute};
    }

    private static int[] parseDate(String dateStr) {
        if (dateStr != null && dateStr.contains("-")) {
            String[] parts = dateStr.split("-");
            if (parts.length == 3) {
                try {
                    int y = Integer.parseInt(parts[0].trim());
                    int m = Integer.parseInt(parts[1].trim());
                    int d = Integer.parseInt(parts[2].trim());
                    if (y >= 2000 && m >= 1 && m <= 12 && d >= 1 && d <= 31) {
                        return new int[]{y, m, d};
                    }
                } catch (Exception ignored) {
                }
            }
        }
        Calendar now = Calendar.getInstance();
        return new int[]{now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH)};
    }

    private static int calendarDayToIso(int calDow) {
        // Calendar.MONDAY=2..SATURDAY=7, SUNDAY=1 -> ISO 1=Pzt..7=Paz
        if (calDow == Calendar.SUNDAY) return 7;
        return calDow - 1;
    }

    public static long computeNextTriggerAt(JSONObject task, long afterMillis) {
        if (task == null) return 0L;
        String type = task.optString("scheduleType", "once");
        int[] hm = parseTime(task.optString("time", "09:00"));
        int hour = hm[0];
        int minute = hm[1];

        Calendar base = Calendar.getInstance();
        base.setTimeInMillis(afterMillis);

        if ("once".equals(type)) {
            int[] ymd = parseDate(task.optString("startDate", ""));
            Calendar target = Calendar.getInstance();
            target.set(Calendar.YEAR, ymd[0]);
            target.set(Calendar.MONTH, ymd[1] - 1);
            int maxDay = target.getActualMaximum(Calendar.DAY_OF_MONTH);
            target.set(Calendar.DAY_OF_MONTH, Math.min(ymd[2], maxDay));
            target.set(Calendar.HOUR_OF_DAY, hour);
            target.set(Calendar.MINUTE, minute);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);
            return target.getTimeInMillis();
        }

        // Başlangıç tarihi gelecekteyse ondan önce tetiklenmesin
        long floorMillis = afterMillis;
        String startDateStr = task.optString("startDate", "");
        if (startDateStr != null && startDateStr.length() == 10) {
            int[] ymd = parseDate(startDateStr);
            Calendar startCal = Calendar.getInstance();
            startCal.set(Calendar.YEAR, ymd[0]);
            startCal.set(Calendar.MONTH, ymd[1] - 1);
            startCal.set(Calendar.DAY_OF_MONTH, Math.min(ymd[2], startCal.getActualMaximum(Calendar.DAY_OF_MONTH)));
            startCal.set(Calendar.HOUR_OF_DAY, 0);
            startCal.set(Calendar.MINUTE, 0);
            startCal.set(Calendar.SECOND, 0);
            startCal.set(Calendar.MILLISECOND, 0);
            if (startCal.getTimeInMillis() > floorMillis) {
                floorMillis = startCal.getTimeInMillis() - 1L;
            }
        }

        if ("daily".equals(type)) {
            Calendar cand = Calendar.getInstance();
            cand.setTimeInMillis(floorMillis);
            cand.set(Calendar.HOUR_OF_DAY, hour);
            cand.set(Calendar.MINUTE, minute);
            cand.set(Calendar.SECOND, 0);
            cand.set(Calendar.MILLISECOND, 0);
            if (cand.getTimeInMillis() <= floorMillis) {
                cand.add(Calendar.DAY_OF_MONTH, 1);
            }
            return cand.getTimeInMillis();
        }

        if ("weekly".equals(type)) {
            Set<Integer> allowed = new HashSet<Integer>();
            JSONArray daysArr = task.optJSONArray("weekDays");
            if (daysArr != null) {
                for (int i = 0; i < daysArr.length(); i++) {
                    int d = daysArr.optInt(i, -1);
                    if (d >= 1 && d <= 7) allowed.add(d);
                }
            }
            if (allowed.isEmpty()) {
                allowed.add(calendarDayToIso(base.get(Calendar.DAY_OF_WEEK)));
            }
            Calendar cand = Calendar.getInstance();
            cand.setTimeInMillis(floorMillis);
            cand.set(Calendar.HOUR_OF_DAY, hour);
            cand.set(Calendar.MINUTE, minute);
            cand.set(Calendar.SECOND, 0);
            cand.set(Calendar.MILLISECOND, 0);
            for (int offset = 0; offset <= 8; offset++) {
                Calendar check = (Calendar) cand.clone();
                check.add(Calendar.DAY_OF_MONTH, offset);
                int isoDow = calendarDayToIso(check.get(Calendar.DAY_OF_WEEK));
                if (allowed.contains(isoDow) && check.getTimeInMillis() > floorMillis) {
                    return check.getTimeInMillis();
                }
            }
            return 0L;
        }

        if ("monthly".equals(type)) {
            int desiredDay = Math.max(1, Math.min(31, task.optInt("monthDay", 1)));
            Calendar ref = Calendar.getInstance();
            ref.setTimeInMillis(floorMillis);
            int startYear = ref.get(Calendar.YEAR);
            int startMonth = ref.get(Calendar.MONTH);
            for (int mOffset = 0; mOffset <= 24; mOffset++) {
                Calendar check = Calendar.getInstance();
                check.set(Calendar.DAY_OF_MONTH, 1);
                check.set(Calendar.YEAR, startYear);
                check.set(Calendar.MONTH, startMonth + mOffset);
                int maxDay = check.getActualMaximum(Calendar.DAY_OF_MONTH);
                check.set(Calendar.DAY_OF_MONTH, Math.min(desiredDay, maxDay));
                check.set(Calendar.HOUR_OF_DAY, hour);
                check.set(Calendar.MINUTE, minute);
                check.set(Calendar.SECOND, 0);
                check.set(Calendar.MILLISECOND, 0);
                if (check.getTimeInMillis() > floorMillis) {
                    return check.getTimeInMillis();
                }
            }
            return 0L;
        }

        if ("yearly".equals(type)) {
            int desiredMonth = Math.max(1, Math.min(12, task.optInt("yearMonth", 1)));
            int desiredDay = Math.max(1, Math.min(31, task.optInt("yearDay", 1)));
            Calendar ref = Calendar.getInstance();
            ref.setTimeInMillis(floorMillis);
            int startYear = ref.get(Calendar.YEAR);
            for (int yOffset = 0; yOffset <= 8; yOffset++) {
                Calendar check = Calendar.getInstance();
                check.set(Calendar.DAY_OF_MONTH, 1);
                check.set(Calendar.YEAR, startYear + yOffset);
                check.set(Calendar.MONTH, desiredMonth - 1);
                int maxDay = check.getActualMaximum(Calendar.DAY_OF_MONTH);
                check.set(Calendar.DAY_OF_MONTH, Math.min(desiredDay, maxDay));
                check.set(Calendar.HOUR_OF_DAY, hour);
                check.set(Calendar.MINUTE, minute);
                check.set(Calendar.SECOND, 0);
                check.set(Calendar.MILLISECOND, 0);
                if (check.getTimeInMillis() > floorMillis) {
                    return check.getTimeInMillis();
                }
            }
            return 0L;
        }

        return 0L;
    }

    public static int requestCodeForTask(String taskId) {
        if (taskId == null) return 1001;
        return 10000 + (Math.abs(taskId.hashCode()) % 800000);
    }

    private static PendingIntent buildAlarmPendingIntent(Context ctx, String taskId, long triggerAt) {
        Intent intent = new Intent(ctx, SmsAlarmReceiver.class);
        intent.setAction(ACTION_TRIGGER_SMS);
        intent.putExtra(EXTRA_TASK_ID, taskId);
        intent.putExtra(EXTRA_TRIGGER_AT, triggerAt);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, requestCodeForTask(taskId), intent, flags);
    }

    private static PendingIntent buildShowAppIntent(Context ctx) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(ctx, 9001, intent, flags);
    }

    public static void cancelTaskAlarm(Context ctx, String taskId) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null || taskId == null || taskId.isEmpty()) return;
            PendingIntent pi = buildAlarmPendingIntent(ctx, taskId, 0L);
            am.cancel(pi);
            pi.cancel();
        } catch (Exception ignored) {
        }
    }

    public static void scheduleTaskAlarm(Context ctx, String taskId, long triggerAt) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null || taskId == null || taskId.isEmpty() || triggerAt <= 0L) return;

            long effectiveTrigger = Math.max(triggerAt, System.currentTimeMillis() + 1000L);
            PendingIntent pi = buildAlarmPendingIntent(ctx, taskId, triggerAt);

            boolean canExact = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                canExact = am.canScheduleExactAlarms();
            }

            if (canExact) {
                try {
                    AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(effectiveTrigger, buildShowAppIntent(ctx));
                    am.setAlarmClock(info, pi);
                    return;
                } catch (SecurityException ignored) {
                }
            }

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (canExact) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, effectiveTrigger, pi);
                    } else {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, effectiveTrigger, pi);
                    }
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, effectiveTrigger, pi);
                }
            } catch (SecurityException e) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, effectiveTrigger, pi);
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, effectiveTrigger, pi);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void scheduleAllAlarms(Context ctx) {
        synchronized (SmsStorage.LOCK) {
            JSONObject state = SmsStorage.loadStateObject(ctx);
            JSONArray tasks = state.optJSONArray("tasks");
            boolean stateMutated = false;
            int activeCount = 0;
            long now = System.currentTimeMillis();

            if (tasks != null) {
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject task = tasks.optJSONObject(i);
                    if (task == null) continue;
                    String id = task.optString("id", "");
                    if (id.isEmpty()) continue;

                    boolean enabled = task.optBoolean("enabled", false);
                    String status = task.optString("status", "scheduled");

                    if (!enabled || "completed".equals(status) || "paused".equals(status)) {
                        cancelTaskAlarm(ctx, id);
                        continue;
                    }

                    long nextTrigger = task.optLong("nextTriggerAt", 0L);
                    String type = task.optString("scheduleType", "once");

                    // Eğer nextTrigger hiç hesaplanmadıysa veya tekrarlı görevde çok eski kaldıysa tazele
                    if (nextTrigger <= 0L) {
                        nextTrigger = computeNextTriggerAt(task, now);
                        try {
                            task.put("nextTriggerAt", nextTrigger);
                            stateMutated = true;
                        } catch (Exception ignored) {
                        }
                    } else if (!"once".equals(type) && nextTrigger < now - 15 * 60 * 1000L) {
                        // Cihaz uzun süre kapalı kalmışsa tekrarlı görevde bir sonraki geçerli saate al
                        nextTrigger = computeNextTriggerAt(task, now);
                        try {
                            task.put("nextTriggerAt", nextTrigger);
                            stateMutated = true;
                        } catch (Exception ignored) {
                        }
                    }

                    if (nextTrigger > 0L) {
                        scheduleTaskAlarm(ctx, id, nextTrigger);
                        activeCount++;
                    }
                }
            }

            if (stateMutated) {
                SmsStorage.saveStateObject(ctx, state);
            }

            JSONObject settings = state.optJSONObject("settings");
            boolean keepAlive = settings == null || settings.optBoolean("keepAliveService", true);
            if (keepAlive && activeCount > 0) {
                SmsSchedulerService.startOrRefresh(ctx);
            } else if (!keepAlive || activeCount == 0) {
                SmsSchedulerService.stopService(ctx);
            }
        }
    }

    public static JSONObject findNextUpcomingTask(JSONObject state) {
        if (state == null) return null;
        JSONArray tasks = state.optJSONArray("tasks");
        if (tasks == null) return null;
        JSONObject best = null;
        long bestTime = Long.MAX_VALUE;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            if (!t.optBoolean("enabled", false)) continue;
            String st = t.optString("status", "scheduled");
            if ("completed".equals(st) || "paused".equals(st)) continue;
            long nt = t.optLong("nextTriggerAt", 0L);
            if (nt > 0L && nt < bestTime) {
                bestTime = nt;
                best = t;
            }
        }
        return best;
    }

    public static int countActiveTasks(JSONObject state) {
        if (state == null) return 0;
        JSONArray tasks = state.optJSONArray("tasks");
        if (tasks == null) return 0;
        int count = 0;
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.optJSONObject(i);
            if (t == null) continue;
            if (!t.optBoolean("enabled", false)) continue;
            String st = t.optString("status", "scheduled");
            if (!"completed".equals(st) && !"paused".equals(st) && t.optLong("nextTriggerAt", 0L) > 0L) {
                count++;
            }
        }
        return count;
    }
}
