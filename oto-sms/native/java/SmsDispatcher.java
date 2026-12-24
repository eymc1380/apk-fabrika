package com.erhan.otosms;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PowerManager;
import android.telephony.SmsManager;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

public class SmsDispatcher {
    public static final String CHANNEL_REPORTS = "oto_sms_reports";
    private static final Object DISPATCH_LOCK = new Object();

    public static void dispatchDueTasks(Context ctx, String priorityTaskId) {
        synchronized (DISPATCH_LOCK) {
            PowerManager.WakeLock wakeLock = null;
            try {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OtoSMS:DispatchWakeLock");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire(120_000L);
                }

                long now = System.currentTimeMillis();
                List<String> dueTaskIds = new ArrayList<String>();

                synchronized (SmsStorage.LOCK) {
                    JSONObject state = SmsStorage.loadStateObject(ctx);
                    JSONArray tasks = state.optJSONArray("tasks");
                    if (tasks != null) {
                        for (int i = 0; i < tasks.length(); i++) {
                            JSONObject task = tasks.optJSONObject(i);
                            if (task == null) continue;
                            String id = task.optString("id", "");
                            if (id.isEmpty()) continue;
                            if (!task.optBoolean("enabled", false)) continue;
                            String status = task.optString("status", "scheduled");
                            if ("completed".equals(status) || "paused".equals(status)) continue;

                            long nextTrigger = task.optLong("nextTriggerAt", 0L);
                            long lastSentTrigger = task.optLong("lastSentTriggerAt", 0L);
                            if (nextTrigger <= 0L) continue;
                            if (nextTrigger == lastSentTrigger) continue;

                            // AlarmManager zamanında veya 20 sn toleransla geldiyse çalıştır
                            boolean isPriority = priorityTaskId != null && priorityTaskId.equals(id) && nextTrigger <= now + 30_000L;
                            boolean isDue = nextTrigger <= now + 15_000L;
                            if (isPriority || isDue) {
                                dueTaskIds.add(id);
                            }
                        }
                    }
                }

                for (String taskId : dueTaskIds) {
                    executeTask(ctx, taskId, false);
                }

                SmsScheduleEngine.scheduleAllAlarms(ctx);
                MainActivity.notifyStateChanged();
            } finally {
                if (wakeLock != null && wakeLock.isHeld()) {
                    try {
                        wakeLock.release();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    public static JSONObject executeTask(Context ctx, String taskId, boolean manualTrigger) {
        synchronized (DISPATCH_LOCK) {
            JSONObject summary = new JSONObject();
            try {
                summary.put("ok", false);
                JSONObject taskCopy = null;
                List<JSONObject> recipients = new ArrayList<JSONObject>();
                int defaultSimId = -1;
                boolean notifyOnSend = true;
                long expectedTriggerAt = 0L;

                synchronized (SmsStorage.LOCK) {
                    JSONObject state = SmsStorage.loadStateObject(ctx);
                    JSONObject settings = state.optJSONObject("settings");
                    if (settings != null) {
                        defaultSimId = settings.optInt("defaultSimId", -1);
                        notifyOnSend = settings.optBoolean("notifyOnSend", true);
                    }
                    JSONArray tasks = state.optJSONArray("tasks");
                    if (tasks != null) {
                        for (int i = 0; i < tasks.length(); i++) {
                            JSONObject t = tasks.optJSONObject(i);
                            if (t != null && taskId.equals(t.optString("id", ""))) {
                                expectedTriggerAt = t.optLong("nextTriggerAt", 0L);
                                if (!manualTrigger) {
                                    long lastTrigger = t.optLong("lastSentTriggerAt", 0L);
                                    if (expectedTriggerAt > 0L && expectedTriggerAt == lastTrigger) {
                                        summary.put("reason", "already_sent");
                                        return summary;
                                    }
                                    // Çift gönderimi önlemek için anında kilitle
                                    t.put("lastSentTriggerAt", expectedTriggerAt);
                                }
                                taskCopy = new JSONObject(t.toString());
                                recipients = SmsScheduleEngine.resolveRecipientsForTask(state, t);
                                SmsStorage.saveStateObject(ctx, state);
                                break;
                            }
                        }
                    }
                }

                if (taskCopy == null) {
                    summary.put("reason", "task_not_found");
                    return summary;
                }

                String taskTitle = taskCopy.optString("title", "Zamanlı SMS");
                String message = taskCopy.optString("message", "");
                int simId = taskCopy.optInt("simId", -1);
                if (simId < 0) simId = defaultSimId;

                String logId = "l_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 6);
                JSONArray results = new JSONArray();
                int successCount = 0;
                int failCount = 0;

                boolean hasSmsPerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;

                if (!hasSmsPerm) {
                    for (JSONObject r : recipients) {
                        JSONObject resObj = new JSONObject();
                        resObj.put("name", r.optString("name", ""));
                        resObj.put("phone", r.optString("phone", ""));
                        resObj.put("status", "failed");
                        resObj.put("detail", "SMS gönderme izni verilmemiş");
                        results.put(resObj);
                        failCount++;
                    }
                } else if (message.trim().isEmpty()) {
                    failCount = recipients.size();
                    for (JSONObject r : recipients) {
                        JSONObject resObj = new JSONObject();
                        resObj.put("name", r.optString("name", ""));
                        resObj.put("phone", r.optString("phone", ""));
                        resObj.put("status", "failed");
                        resObj.put("detail", "Mesaj metni boş");
                        results.put(resObj);
                    }
                } else {
                    SmsManager smsManager = resolveSmsManager(ctx, simId);
                    ArrayList<String> parts = smsManager.divideMessage(message);

                    for (int idx = 0; idx < recipients.size(); idx++) {
                        JSONObject r = recipients.get(idx);
                        String name = r.optString("name", "");
                        String phone = r.optString("phone", "");
                        JSONObject resObj = new JSONObject();
                        resObj.put("name", name);
                        resObj.put("phone", phone);

                        try {
                            if (parts != null && parts.size() > 1) {
                                ArrayList<PendingIntent> sentIntents = new ArrayList<PendingIntent>();
                                for (int p = 0; p < parts.size(); p++) {
                                    sentIntents.add(createSentPendingIntent(ctx, logId, idx, phone, p, parts.size()));
                                }
                                smsManager.sendMultipartTextMessage(phone, null, parts, sentIntents, null);
                            } else {
                                PendingIntent sentIntent = createSentPendingIntent(ctx, logId, idx, phone, 0, 1);
                                smsManager.sendTextMessage(phone, null, message, sentIntent, null);
                            }
                            resObj.put("status", "sent");
                            resObj.put("detail", "Operatöre iletildi (" + (parts != null ? parts.size() : 1) + " parça)");
                            successCount++;
                        } catch (Exception ex) {
                            resObj.put("status", "failed");
                            resObj.put("detail", ex.getMessage() != null ? ex.getMessage() : "Gönderim hatası");
                            failCount++;
                        }
                        results.put(resObj);

                        // Çoklu gönderimde modem/operatör kuyruğu için kısa nefes payı
                        if (idx < recipients.size() - 1) {
                            try {
                                Thread.sleep(350);
                            } catch (InterruptedException ignored) {
                            }
                        }
                    }
                }

                long sentAt = System.currentTimeMillis();

                // Görevi ilerlet ve geçmişe yaz
                synchronized (SmsStorage.LOCK) {
                    JSONObject state = SmsStorage.loadStateObject(ctx);
                    JSONArray tasks = state.optJSONArray("tasks");
                    if (tasks != null) {
                        for (int i = 0; i < tasks.length(); i++) {
                            JSONObject t = tasks.optJSONObject(i);
                            if (t != null && taskId.equals(t.optString("id", ""))) {
                                t.put("lastSentAt", sentAt);
                                t.put("sentCount", t.optInt("sentCount", 0) + 1);
                                t.put("updatedAt", sentAt);

                                if (!manualTrigger) {
                                    String type = t.optString("scheduleType", "once");
                                    if ("once".equals(type)) {
                                        t.put("enabled", false);
                                        t.put("status", "completed");
                                        t.put("nextTriggerAt", 0L);
                                    } else {
                                        long baseAfter = Math.max(sentAt, expectedTriggerAt) + 1000L;
                                        long next = SmsScheduleEngine.computeNextTriggerAt(t, baseAfter);
                                        t.put("nextTriggerAt", next);
                                        t.put("status", next > 0L ? "scheduled" : "completed");
                                        if (next <= 0L) t.put("enabled", false);
                                    }
                                }
                                break;
                            }
                        }
                    }

                    JSONObject logEntry = new JSONObject();
                    logEntry.put("id", logId);
                    logEntry.put("taskId", taskId);
                    logEntry.put("taskTitle", taskTitle);
                    logEntry.put("message", message);
                    logEntry.put("sentAt", sentAt);
                    logEntry.put("manual", manualTrigger);
                    logEntry.put("totalCount", recipients.size());
                    logEntry.put("successCount", successCount);
                    logEntry.put("failCount", failCount);
                    logEntry.put("results", results);

                    JSONArray oldLogs = state.optJSONArray("logs");
                    JSONArray newLogs = new JSONArray();
                    newLogs.put(logEntry);
                    if (oldLogs != null) {
                        int maxKeep = Math.min(oldLogs.length(), 299);
                        for (int i = 0; i < maxKeep; i++) {
                            newLogs.put(oldLogs.get(i));
                        }
                    }
                    state.put("logs", newLogs);
                    SmsStorage.saveStateObject(ctx, state);
                }

                if (notifyOnSend) {
                    showDispatchNotification(ctx, taskTitle, recipients.size(), successCount, failCount, !hasSmsPerm);
                }

                if (manualTrigger) {
                    SmsScheduleEngine.scheduleAllAlarms(ctx);
                    MainActivity.notifyStateChanged();
                }

                summary.put("ok", true);
                summary.put("logId", logId);
                summary.put("totalCount", recipients.size());
                summary.put("successCount", successCount);
                summary.put("failCount", failCount);
                return summary;
            } catch (Exception e) {
                try {
                    summary.put("reason", e.getMessage());
                } catch (Exception ignored) {
                }
                return summary;
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static SmsManager resolveSmsManager(Context ctx, int simId) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SmsManager base = ctx.getSystemService(SmsManager.class);
                if (base != null) {
                    if (simId > 0) {
                        return base.createForSubscriptionId(simId);
                    }
                    return base;
                }
            }
            if (simId > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                return SmsManager.getSmsManagerForSubscriptionId(simId);
            }
        } catch (Exception ignored) {
        }
        return SmsManager.getDefault();
    }

    private static PendingIntent createSentPendingIntent(Context ctx, String logId, int recipientIndex, String phone, int partIndex, int totalParts) {
        Intent intent = new Intent(ctx, SmsResultReceiver.class);
        intent.setAction(SmsResultReceiver.ACTION_SMS_SENT);
        intent.putExtra("logId", logId);
        intent.putExtra("recipientIndex", recipientIndex);
        intent.putExtra("phone", phone);
        intent.putExtra("partIndex", partIndex);
        intent.putExtra("totalParts", totalParts);

        int reqCode = Math.abs((logId + "_" + recipientIndex + "_" + partIndex).hashCode());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, reqCode, intent, flags);
    }

    private static void showDispatchNotification(Context ctx, String title, int total, int ok, int fail, boolean permMissing) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                    CHANNEL_REPORTS,
                    "SMS Gönderim Raporları",
                    NotificationManager.IMPORTANCE_DEFAULT
                );
                ch.setDescription("Zamanlı SMS gönderim sonuç bildirimleri");
                nm.createNotificationChannel(ch);
            }

            String text;
            if (permMissing) {
                text = "SMS gönderme izni eksik olduğu için gönderilemedi.";
            } else if (fail == 0) {
                text = total + " alıcıya SMS otomatik gönderildi.";
            } else {
                text = ok + " başarılı, " + fail + " hatalı (Toplam " + total + " alıcı).";
            }

            Intent openIntent = new Intent(ctx, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, 9002, openIntent, flags);

            NotificationCompat.Builder builder = new NotificationCompat.Builder(ctx, CHANNEL_REPORTS)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("Oto SMS • " + title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);

            nm.notify((int) (System.currentTimeMillis() % 100000), builder.build());
        } catch (Exception ignored) {
        }
    }
}
