package com.erhan.kelimekovasi;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.HapticFeedbackConstants;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import androidx.activity.OnBackPressedCallback;
import com.getcapacitor.BridgeActivity;
import org.json.JSONObject;

public class MainActivity extends BridgeActivity {
    private static final String PREFS_NAME = "KelimeKovasiPrefs";
    private static final String KEY_PROFILE = "player_profile_json";
    private static final String KEY_CUSTOM_WORDS = "custom_words_json";

    private LanGameServer lanServer;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        lanServer = new LanGameServer(this);
        lanServer.start();

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public String loadProfile() {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                return prefs.getString(KEY_PROFILE, "");
            }

            @JavascriptInterface
            public boolean saveProfile(String json) {
                try {
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(KEY_PROFILE, json != null ? json : "")
                        .apply();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }

            @JavascriptInterface
            public String loadCustomWords() {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                return prefs.getString(KEY_CUSTOM_WORDS, "");
            }

            @JavascriptInterface
            public boolean saveCustomWords(String json) {
                try {
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                        .edit()
                        .putString(KEY_CUSTOM_WORDS, json != null ? json : "[]")
                        .apply();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }

            @JavascriptInterface
            public String getDeviceInfo() {
                JSONObject o = new JSONObject();
                try {
                    o.put("deviceId", lanServer.getDeviceId());
                    o.put("deviceName", lanServer.getDeviceName());
                    o.put("ip", LanGameServer.getLocalIpv4());
                    o.put("httpPort", lanServer.getActualHttpPort());
                } catch (Exception ignored) { }
                return o.toString();
            }

            @JavascriptInterface
            public String startHostRoom(String configJson) {
                return lanServer.startHostRoom(configJson).toString();
            }

            @JavascriptInterface
            public void stopHostRoom() {
                lanServer.stopHostRoom();
            }

            @JavascriptInterface
            public String scanRooms() {
                return lanServer.scanRoomsSync();
            }

            @JavascriptInterface
            public String httpGet(String url) {
                return lanServer.httpGet(url);
            }

            @JavascriptInterface
            public String httpPost(String url, String bodyJson) {
                return lanServer.httpPost(url, bodyJson);
            }

            @JavascriptInterface
            public void copyToClipboard(final String text) {
                runOnUiThread(() -> {
                    try {
                        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (clipboard != null) {
                            clipboard.setPrimaryClip(ClipData.newPlainText("Kelime Kovası", text != null ? text : ""));
                        }
                    } catch (Exception ignored) { }
                });
            }

            @JavascriptInterface
            public void hapticTick() {
                runOnUiThread(() -> {
                    try {
                        webView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                        if (v != null && v.hasVibrator()) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                v.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
                            } else {
                                v.vibrate(12);
                            }
                        }
                    } catch (Exception ignored) { }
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
    public void onDestroy() {
        if (lanServer != null) {
            lanServer.stop();
        }
        super.onDestroy();
    }
}
