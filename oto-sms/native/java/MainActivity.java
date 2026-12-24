package com.erhan.otosms;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlarmManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.BridgeActivity;
import java.io.File;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private static final int REQ_CORE_PERMS = 3001;
    private static final int REQ_IMPORT_REPLACE = 3002;
    private static final int REQ_IMPORT_MERGE = 3003;
    private static final int REQ_EXPORT_FILE = 3004;

    private static WeakReference<MainActivity> activeInstance = new WeakReference<MainActivity>(null);
    private final ExecutorService bgExecutor = Executors.newCachedThreadPool();
    private String pendingExportJson = "";

    public static void notifyStateChanged() {
        final MainActivity activity = activeInstance.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (activity.getBridge() == null || activity.getBridge().getWebView() == null) return;
                    activity.getBridge().getWebView().evaluateJavascript(
                        "window.onNativeStateChanged && window.onNativeStateChanged();",
                        null
                    );
                } catch (Exception ignored) {
                }
            }
        });
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        activeInstance = new WeakReference<MainActivity>(this);

        // Açılışta depoyu hazırlayıp alarmları senkronize et
        bgExecutor.execute(new Runnable() {
            @Override
            public void run() {
                SmsStorage.loadState(getApplicationContext());
                SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
            }
        });

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public String loadState() {
                return SmsStorage.loadState(MainActivity.this);
            }

            @JavascriptInterface
            public boolean saveState(final String json) {
                boolean ok = SmsStorage.saveState(MainActivity.this, json);
                if (ok) {
                    bgExecutor.execute(new Runnable() {
                        @Override
                        public void run() {
                            SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
                        }
                    });
                }
                return ok;
            }

            @JavascriptInterface
            public void syncAlarms() {
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
                    }
                });
            }

            @JavascriptInterface
            public void sendTaskNow(final String taskId) {
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final JSONObject res = SmsDispatcher.executeTask(getApplicationContext(), taskId, true);
                        notifyWebCallback("onNativeManualSendDone", res.toString());
                    }
                });
            }

            @JavascriptInterface
            public String getStoragePath() {
                return SmsStorage.getStorageDisplayPath(MainActivity.this);
            }

            @JavascriptInterface
            public String createManualBackup(String json) {
                return SmsStorage.createManualBackup(MainActivity.this, json);
            }

            @JavascriptInterface
            public String listBackupFiles() {
                return SmsStorage.listBackupFiles(MainActivity.this);
            }

            @JavascriptInterface
            public String restoreBackupFile(String fileName, boolean merge) {
                String restored = SmsStorage.restoreBackupFile(MainActivity.this, fileName, merge);
                if (restored != null && !restored.isEmpty()) {
                    bgExecutor.execute(new Runnable() {
                        @Override
                        public void run() {
                            SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
                        }
                    });
                }
                return restored;
            }

            @JavascriptInterface
            public void openExportFilePicker(String json) {
                pendingExportJson = (json != null && !json.trim().isEmpty()) ? json : SmsStorage.loadState(MainActivity.this);
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            String ts = new SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.getDefault()).format(new Date());
                            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("application/json");
                            intent.putExtra(Intent.EXTRA_TITLE, "oto_sms_yedek_" + ts + ".json");
                            startActivityForResult(intent, REQ_EXPORT_FILE);
                        } catch (Exception e) {
                            notifyWebToast("Yedek kaydetme ekranı açılamadı");
                        }
                    }
                });
            }

            @JavascriptInterface
            public void openImportFilePicker(final boolean merge) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                            intent.addCategory(Intent.CATEGORY_OPENABLE);
                            intent.setType("*/*");
                            startActivityForResult(intent, merge ? REQ_IMPORT_MERGE : REQ_IMPORT_REPLACE);
                        } catch (Exception e) {
                            notifyWebToast("Dosya seçici açılamadı");
                        }
                    }
                });
            }

            @JavascriptInterface
            public void shareBackupFile(final String json) {
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        final File file = SmsStorage.prepareShareableBackupFile(MainActivity.this, json);
                        if (file == null) {
                            notifyWebToast("Paylaşılacak yedek dosyası hazırlanamadı");
                            return;
                        }
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    Uri uri = FileProvider.getUriForFile(
                                        MainActivity.this,
                                        getPackageName() + ".fileprovider",
                                        file
                                    );
                                    Intent share = new Intent(Intent.ACTION_SEND);
                                    share.setType("application/json");
                                    share.putExtra(Intent.EXTRA_STREAM, uri);
                                    share.putExtra(Intent.EXTRA_SUBJECT, "Oto SMS Yedek Dosyası");
                                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    startActivity(Intent.createChooser(share, "Oto SMS Yedeğini Paylaş"));
                                } catch (Exception e) {
                                    notifyWebToast("Paylaşım ekranı açılamadı");
                                }
                            }
                        });
                    }
                });
            }

            @JavascriptInterface
            public String getPermissionStatus() {
                return buildPermissionStatusJson();
            }

            @JavascriptInterface
            public void requestCorePermissions() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        requestMissingCorePermissions();
                    }
                });
            }

            @JavascriptInterface
            @SuppressLint("BatteryLife")
            public void requestBatteryExemption() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                                    Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                                    intent.setData(Uri.parse("package:" + getPackageName()));
                                    startActivity(intent);
                                    return;
                                }
                            }
                            Intent fallback = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                            startActivity(fallback);
                        } catch (Exception e) {
                            openAppDetailsSettings();
                        }
                    }
                });
            }

            @JavascriptInterface
            public void requestExactAlarmPermission() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                Intent intent = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                                intent.setData(Uri.parse("package:" + getPackageName()));
                                startActivity(intent);
                                return;
                            }
                        } catch (Exception ignored) {
                        }
                        openAppDetailsSettings();
                    }
                });
            }

            @JavascriptInterface
            public void requestAllFilesAccess() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                                intent.setData(Uri.parse("package:" + getPackageName()));
                                startActivity(intent);
                                return;
                            }
                        } catch (Exception ignored) {
                        }
                        requestMissingCorePermissions();
                    }
                });
            }

            @JavascriptInterface
            public void openAppSettings() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        openAppDetailsSettings();
                    }
                });
            }

            @JavascriptInterface
            public void loadDeviceContactsAsync() {
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        String json = readDeviceContactsJson();
                        notifyWebCallback("onNativeContactsLoaded", json);
                    }
                });
            }

            @JavascriptInterface
            public String getSimCards() {
                return readSimCardsJson();
            }

            @JavascriptInterface
            public void copyToClipboard(final String text) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(ClipData.newPlainText("Oto SMS", text != null ? text : ""));
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
            }

            @JavascriptInterface
            public void hapticTick() {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            webView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                            if (v != null && v.hasVibrator()) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    v.vibrate(VibrationEffect.createOneShot(10, VibrationEffect.DEFAULT_AMPLITUDE));
                                } else {
                                    v.vibrate(10);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
            }

        }, "AndroidBridge");

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return typeof window.handleAndroidBack === 'function' ? window.handleAndroidBack() : false; })()",
                    new ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (!"true".equals(value)) {
                                setEnabled(false);
                                getOnBackPressedDispatcher().onBackPressed();
                                setEnabled(true);
                            }
                        }
                    }
                );
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        activeInstance = new WeakReference<MainActivity>(this);
        notifyWebCallback("onNativePermissionsUpdated", buildPermissionStatusJson());
        notifyStateChanged();
    }

    @Override
    public void onDestroy() {
        if (activeInstance.get() == this) {
            activeInstance = new WeakReference<MainActivity>(null);
        }
        super.onDestroy();
    }

    private void openAppDetailsSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    private void requestMissingCorePermissions() {
        List<String> needed = new ArrayList<String>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.SEND_SMS);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CONTACTS);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS);
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQ_CORE_PERMS);
        } else {
            notifyWebCallback("onNativePermissionsUpdated", buildPermissionStatusJson());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CORE_PERMS) {
            notifyWebCallback("onNativePermissionsUpdated", buildPermissionStatusJson());
            bgExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
                }
            });
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();

        if (requestCode == REQ_IMPORT_REPLACE || requestCode == REQ_IMPORT_MERGE) {
            boolean merge = (requestCode == REQ_IMPORT_MERGE);
            String content = SmsStorage.readTextFromUri(this, uri);
            if (SmsStorage.isValidStateJson(content)) {
                String finalJson = merge
                    ? SmsStorage.mergeJsonStates(SmsStorage.loadState(this), content)
                    : SmsStorage.normalizeStateJson(content);
                SmsStorage.saveState(this, finalJson);
                bgExecutor.execute(new Runnable() {
                    @Override
                    public void run() {
                        SmsScheduleEngine.scheduleAllAlarms(getApplicationContext());
                    }
                });
                notifyWebCallback("onNativeDataImported", finalJson);
            } else {
                notifyWebToast("Geçerli bir Oto SMS yedek dosyası (.json) seçin");
            }
        } else if (requestCode == REQ_EXPORT_FILE) {
            boolean ok = SmsStorage.writeTextToUri(this, uri, pendingExportJson);
            notifyWebToast(ok ? "Yedek dosyası seçilen konuma kaydedildi" : "Yedek dosyası kaydedilemedi");
        }
    }

    private String buildPermissionStatusJson() {
        JSONObject obj = new JSONObject();
        try {
            boolean sms = ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED;
            boolean contacts = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
            boolean phoneState = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED;
            boolean notifications = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifications = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
            }
            boolean exactAlarm = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                exactAlarm = am != null && am.canScheduleExactAlarms();
            }
            boolean batteryIgnored = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                batteryIgnored = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            }
            boolean allFiles = true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                allFiles = Environment.isExternalStorageManager();
            } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                allFiles = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            }

            obj.put("sms", sms);
            obj.put("contacts", contacts);
            obj.put("phoneState", phoneState);
            obj.put("notifications", notifications);
            obj.put("exactAlarm", exactAlarm);
            obj.put("batteryIgnored", batteryIgnored);
            obj.put("allFiles", allFiles);
            obj.put("sdkInt", Build.VERSION.SDK_INT);
            obj.put("manufacturer", Build.MANUFACTURER != null ? Build.MANUFACTURER : "");
        } catch (Exception ignored) {
        }
        return obj.toString();
    }

    private String readDeviceContactsJson() {
        JSONObject result = new JSONObject();
        JSONArray items = new JSONArray();
        try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                result.put("permissionDenied", true);
                result.put("contacts", items);
                return result.toString();
            }

            Map<String, JSONObject> unique = new LinkedHashMap<String, JSONObject>();
            Cursor cursor = null;
            try {
                String[] projection = new String[]{
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                };
                cursor = getContentResolver().query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    projection,
                    null,
                    null,
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
                );
                if (cursor != null) {
                    int nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME);
                    int numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER);
                    while (cursor.moveToNext()) {
                        String name = nameIdx >= 0 ? cursor.getString(nameIdx) : "";
                        String rawPhone = numIdx >= 0 ? cursor.getString(numIdx) : "";
                        String phone = SmsScheduleEngine.normalizePhone(rawPhone);
                        String key = SmsScheduleEngine.phoneKey(phone);
                        if (phone.length() < 3 || key.isEmpty()) continue;
                        if (!unique.containsKey(key)) {
                            JSONObject c = new JSONObject();
                            c.put("name", (name != null && !name.trim().isEmpty()) ? name.trim() : phone);
                            c.put("phone", phone);
                            unique.put(key, c);
                        }
                    }
                }
            } finally {
                if (cursor != null) cursor.close();
            }

            for (JSONObject c : unique.values()) {
                items.put(c);
            }
            result.put("permissionDenied", false);
            result.put("contacts", items);
        } catch (Exception e) {
            try {
                result.put("error", e.getMessage());
                result.put("contacts", items);
            } catch (Exception ignored) {
            }
        }
        return result.toString();
    }

    @SuppressLint("MissingPermission")
    private String readSimCardsJson() {
        JSONArray sims = new JSONArray();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                    SubscriptionManager sm = (SubscriptionManager) getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                    if (sm != null) {
                        List<SubscriptionInfo> list = sm.getActiveSubscriptionInfoList();
                        if (list != null) {
                            for (SubscriptionInfo info : list) {
                                JSONObject s = new JSONObject();
                                s.put("id", info.getSubscriptionId());
                                s.put("slot", info.getSimSlotIndex() + 1);
                                CharSequence display = info.getDisplayName();
                                CharSequence carrier = info.getCarrierName();
                                String label = "SIM " + (info.getSimSlotIndex() + 1);
                                if (display != null && display.length() > 0) {
                                    label += " (" + display.toString() + ")";
                                } else if (carrier != null && carrier.length() > 0) {
                                    label += " (" + carrier.toString() + ")";
                                }
                                s.put("label", label);
                                sims.put(s);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return sims.toString();
    }

    private void notifyWebCallback(final String fnName, final String payload) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (getBridge() == null || getBridge().getWebView() == null) return;
                    final String quoted = JSONObject.quote(payload != null ? payload : "");
                    getBridge().getWebView().evaluateJavascript(
                        "window." + fnName + " && window." + fnName + "(" + quoted + ");",
                        null
                    );
                } catch (Exception ignored) {
                }
            }
        });
    }

    private void notifyWebToast(final String message) {
        notifyWebCallback("onNativeToast", message);
    }
}
