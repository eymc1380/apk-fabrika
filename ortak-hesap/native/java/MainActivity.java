package com.erhan.ortakhesap;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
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

public class MainActivity extends BridgeActivity {
    private static final String PREFS_NAME = "OrtakHesapPrefs";
    private static final String PREFS_KEY_STATE = "session_state_json";

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final WebView webView = this.getBridge().getWebView();
        webView.addJavascriptInterface(new Object() {

            @JavascriptInterface
            public String loadState() {
                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                return prefs.getString(PREFS_KEY_STATE, "");
            }

            @JavascriptInterface
            public boolean saveState(String json) {
                try {
                    SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                    prefs.edit().putString(PREFS_KEY_STATE, json != null ? json : "").apply();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }

            @JavascriptInterface
            public boolean clearState() {
                try {
                    SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                    prefs.edit().remove(PREFS_KEY_STATE).apply();
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }

            @JavascriptInterface
            public void copyToClipboard(final String text) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                ClipData clip = ClipData.newPlainText("Ortak Hesap", text != null ? text : "");
                                clipboard.setPrimaryClip(clip);
                            }
                        } catch (Exception ignored) {
                        }
                    }
                });
            }

            @JavascriptInterface
            public void shareText(final String subject, final String text) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Intent sendIntent = new Intent(Intent.ACTION_SEND);
                            sendIntent.setType("text/plain");
                            sendIntent.putExtra(Intent.EXTRA_SUBJECT, subject != null ? subject : "Ortak Hesap Özeti");
                            sendIntent.putExtra(Intent.EXTRA_TEXT, text != null ? text : "");
                            startActivity(Intent.createChooser(sendIntent, "Özeti Paylaş"));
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
                                    v.vibrate(VibrationEffect.createOneShot(12, VibrationEffect.DEFAULT_AMPLITUDE));
                                } else {
                                    v.vibrate(12);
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
}
