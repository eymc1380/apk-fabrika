package com.erhan.otosms;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.SmsManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class SmsResultReceiver extends BroadcastReceiver {
    public static final String ACTION_SMS_SENT = "com.erhan.otosms.ACTION_SMS_SENT";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context context, final Intent intent) {
        if (intent == null || !ACTION_SMS_SENT.equals(intent.getAction())) return;
        final Context appCtx = context.getApplicationContext();
        final int resultCode = getResultCode();
        final String logId = intent.getStringExtra("logId");
        final int recipientIndex = intent.getIntExtra("recipientIndex", -1);
        final int partIndex = intent.getIntExtra("partIndex", 0);
        final int totalParts = intent.getIntExtra("totalParts", 1);

        if (logId == null || logId.isEmpty() || recipientIndex < 0) return;

        final PendingResult pendingResult = goAsync();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    boolean isOk = (resultCode == Activity.RESULT_OK);
                    String detail = describeResult(resultCode, partIndex, totalParts);

                    synchronized (SmsStorage.LOCK) {
                        JSONObject state = SmsStorage.loadStateObject(appCtx);
                        JSONArray logs = state.optJSONArray("logs");
                        if (logs == null) return;

                        for (int i = 0; i < logs.length(); i++) {
                            JSONObject log = logs.optJSONObject(i);
                            if (log == null || !logId.equals(log.optString("id", ""))) continue;

                            JSONArray results = log.optJSONArray("results");
                            if (results != null && recipientIndex < results.length()) {
                                JSONObject rec = results.optJSONObject(recipientIndex);
                                if (rec != null) {
                                    String prevStatus = rec.optString("status", "sent");
                                    if (!isOk) {
                                        rec.put("status", "failed");
                                        rec.put("detail", detail);
                                    } else if (!"failed".equals(prevStatus)) {
                                        rec.put("status", "sent_ok");
                                        rec.put("detail", detail);
                                    }
                                }
                                int okCount = 0;
                                int errCount = 0;
                                for (int r = 0; r < results.length(); r++) {
                                    JSONObject item = results.optJSONObject(r);
                                    if (item == null) continue;
                                    if ("failed".equals(item.optString("status"))) errCount++;
                                    else okCount++;
                                }
                                log.put("successCount", okCount);
                                log.put("failCount", errCount);
                                SmsStorage.saveStateObject(appCtx, state);
                            }
                            break;
                        }
                    }
                    MainActivity.notifyStateChanged();
                } catch (Exception ignored) {
                } finally {
                    try {
                        pendingResult.finish();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }

    private static String describeResult(int code, int partIndex, int totalParts) {
        String suffix = totalParts > 1 ? (" (" + (partIndex + 1) + "/" + totalParts + ")") : "";
        switch (code) {
            case Activity.RESULT_OK:
                return "Şebekeye başarıyla gönderildi" + suffix;
            case SmsManager.RESULT_ERROR_NO_SERVICE:
                return "Hata: Mobil şebeke yok" + suffix;
            case SmsManager.RESULT_ERROR_RADIO_OFF:
                return "Hata: Uçak modu / radyo kapalı" + suffix;
            case SmsManager.RESULT_ERROR_NULL_PDU:
                return "Hata: PDU oluşturulamadı" + suffix;
            case SmsManager.RESULT_ERROR_GENERIC_FAILURE:
                return "Hata: Operatör / bakiye / SIM hatası" + suffix;
            default:
                return "Gönderim hatası (Kod: " + code + ")" + suffix;
        }
    }
}
