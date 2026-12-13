package com.erhan.yztv;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Doğal Türkçe seslendirme yardımcısı.
 * - Android sistem TTS motorları (Google HD/Ağ sesleri, Samsung, Sherpa-ONNX vb.)
 * - Gemini Doğal Stüdyo TTS (gemini-3.8-flash-lite-tts / gemini-3.8-flash-tts -> 24kHz PCM AudioTrack)
 * - Her iki motorda da cümle bitmeden kesilmeyi önleyen senkron oynatma.
 */
public class TtsHelper {
    private static final String[] GEMINI_TTS_MODELS = {
        "gemini-3.8-flash-lite-tts",
        "gemini-3.8-flash-tts"
    };

    private final Context ctx;
    private TextToSpeech tts;
    private String currentEnginePkg = "";
    private volatile boolean ttsReady = false;
    private volatile boolean stopped = false;
    private volatile AudioTrack activeTrack = null;
    private volatile CountDownLatch activeUtteranceLatch = null;
    private final AtomicInteger uttSeq = new AtomicInteger(1);

    public TtsHelper(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public synchronized boolean ensureAndroidTts(String enginePkg) {
        String wanted = enginePkg == null ? "" : enginePkg.trim();
        if (tts != null && wanted.equals(currentEnginePkg) && ttsReady) return true;
        releaseTtsOnly();
        currentEnginePkg = wanted;
        final CountDownLatch initLatch = new CountDownLatch(1);
        final boolean[] ok = { false };
        TextToSpeech.OnInitListener listener = status -> {
            if (status == TextToSpeech.SUCCESS) {
                ok[0] = true;
            }
            initLatch.countDown();
        };
        try {
            tts = wanted.isEmpty() ? new TextToSpeech(ctx, listener) : new TextToSpeech(ctx, listener, wanted);
            initLatch.await(3500, TimeUnit.MILLISECONDS);
            ttsReady = ok[0];
        } catch (Exception e) {
            ttsReady = false;
        }
        return ttsReady;
    }

    private void selectBestTurkishVoice(String preferredVoiceName) {
        if (tts == null || !ttsReady) return;
        try {
            Set<Voice> voices = tts.getVoices();
            if (voices != null && !voices.isEmpty()) {
                if (preferredVoiceName != null && !preferredVoiceName.isEmpty() && !"auto".equals(preferredVoiceName)) {
                    for (Voice v : voices) {
                        if (v.getName().equals(preferredVoiceName)) {
                            tts.setVoice(v);
                            return;
                        }
                    }
                }
                Voice best = null;
                int bestScore = -1;
                for (Voice v : voices) {
                    Locale loc = v.getLocale();
                    if (loc == null) continue;
                    String lang = loc.getLanguage().toLowerCase(Locale.US);
                    if (!lang.equals("tr") && !lang.equals("tur")) continue;
                    int score = v.getQuality();
                    if (v.isNetworkConnectionRequired()) score += 120; // Ağ/sinirsel sesler çok daha doğaldır
                    if (v.getName().toLowerCase(Locale.US).contains("network")) score += 60;
                    if (score > bestScore) {
                        bestScore = score;
                        best = v;
                    }
                }
                if (best != null) {
                    tts.setVoice(best);
                    return;
                }
            }
        } catch (Exception ignored) { }
        try {
            int res = tts.setLanguage(new Locale("tr", "TR"));
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.getDefault());
            }
        } catch (Exception ignored) { }
    }

    /** Cihazdaki yüklü TTS motorlarını ve Türkçe sesleri JSON olarak döndürür. */
    public static String inspectDeviceTts(Context ctx, String enginePkg) {
        JSONObject out = new JSONObject();
        TtsHelper helper = new TtsHelper(ctx);
        try {
            helper.ensureAndroidTts(enginePkg);
            JSONArray engArr = new JSONArray();
            JSONArray voiceArr = new JSONArray();
            if (helper.tts != null) {
                for (TextToSpeech.EngineInfo info : helper.tts.getEngines()) {
                    JSONObject eo = new JSONObject();
                    eo.put("name", info.name);
                    eo.put("label", info.label);
                    engArr.put(eo);
                }
                if (helper.ttsReady && helper.tts.getVoices() != null) {
                    List<Voice> trVoices = new ArrayList<>();
                    for (Voice v : helper.tts.getVoices()) {
                        Locale loc = v.getLocale();
                        if (loc == null) continue;
                        String lang = loc.getLanguage().toLowerCase(Locale.US);
                        if (lang.equals("tr") || lang.equals("tur")) trVoices.add(v);
                    }
                    Collections.sort(trVoices, (a, b) -> {
                        int sb = b.getQuality() + (b.isNetworkConnectionRequired() ? 120 : 0);
                        int sa = a.getQuality() + (a.isNetworkConnectionRequired() ? 120 : 0);
                        return Integer.compare(sb, sa);
                    });
                    for (Voice v : trVoices) {
                        JSONObject vo = new JSONObject();
                        vo.put("name", v.getName());
                        String qLabel = v.getQuality() >= Voice.QUALITY_VERY_HIGH ? "HD"
                            : (v.getQuality() >= Voice.QUALITY_HIGH ? "Yüksek" : "Standart");
                        String netLabel = v.isNetworkConnectionRequired() ? "Ağ/Doğal" : "Çevrimdışı";
                        vo.put("label", v.getName() + " (" + qLabel + " · " + netLabel + ")");
                        voiceArr.put(vo);
                    }
                }
            }
            out.put("engines", engArr);
            out.put("voices", voiceArr);
        } catch (Exception e) {
            try { out.put("error", e.getMessage()); } catch (Exception ignored) { }
        } finally {
            helper.shutdown();
        }
        return out.toString();
    }

    /**
     * Metni seçilen motorla senkron şekilde (bitene kadar bekleyerek) seslendirir.
     * Gemini seçili ve anahtar varsa önce Gemini TTS dener; hata/kota durumunda otomatik Android HD sese düşer.
     */
    public boolean speakBlocking(
        String text,
        String ttsMode,
        String androidEnginePkg,
        String androidVoiceName,
        float rate,
        String geminiKey,
        String geminiVoice
    ) {
        if (text == null || text.trim().isEmpty()) return false;
        stopped = false;
        String clean = text.trim();

        boolean tryGemini = ("gemini".equals(ttsMode) || "auto".equals(ttsMode))
            && geminiKey != null && !geminiKey.trim().isEmpty();

        if (tryGemini) {
            byte[] pcm = fetchGeminiPcm(clean, geminiKey.trim(), geminiVoice);
            if (pcm != null && pcm.length > 0 && !stopped) {
                if (playPcmBlocking(pcm, rate)) return true;
            }
        }
        if (stopped) return false;
        return speakAndroidBlocking(clean, androidEnginePkg, androidVoiceName, rate);
    }

    private boolean speakAndroidBlocking(String text, String enginePkg, String voiceName, float rate) {
        if (!ensureAndroidTts(enginePkg)) return false;
        selectBestTurkishVoice(voiceName);
        float clampedRate = Math.max(0.7f, Math.min(1.7f, rate));
        tts.setSpeechRate(clampedRate);
        tts.setPitch(1.0f);

        String uid = "utt_" + uttSeq.incrementAndGet();
        final CountDownLatch latch = new CountDownLatch(1);
        activeUtteranceLatch = latch;
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) { }
            @Override public void onDone(String utteranceId) {
                if (uid.equals(utteranceId)) latch.countDown();
            }
            @Override public void onError(String utteranceId) {
                if (uid.equals(utteranceId)) latch.countDown();
            }
            @Override public void onStop(String utteranceId, boolean interrupted) {
                if (uid.equals(utteranceId)) latch.countDown();
            }
        });

        Bundle params = new Bundle();
        params.putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, uid);
        int rc = tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, uid);
        if (rc != TextToSpeech.SUCCESS) {
            activeUtteranceLatch = null;
            return false;
        }
        try {
            long estMs = Math.max(2500L, (long) ((text.length() * 85L) / clampedRate) + 2500L);
            latch.await(Math.min(15000L, estMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        } finally {
            activeUtteranceLatch = null;
        }
        return !stopped;
    }

    private byte[] fetchGeminiPcm(String text, String key, String voiceName) {
        String voice = (voiceName == null || voiceName.trim().isEmpty()) ? "Aoede" : voiceName.trim();
        for (String model : GEMINI_TTS_MODELS) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/interactions").openConnection();
                c.setConnectTimeout(2500);
                c.setReadTimeout(4500);
                c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setRequestProperty("x-goog-api-key", key);
                c.setDoOutput(true);

                JSONObject textNode = new JSONObject()
                    .put("type", "text")
                    .put("text", text)
                    .put("annotations", new JSONArray().put(new JSONObject()
                        .put("type", "speech_metadata")
                        .put("style", "natural Turkish TV dubbing narrator, clear and concise")));
                JSONObject req = new JSONObject()
                    .put("model", model)
                    .put("input", new JSONArray().put(new JSONObject()
                        .put("type", "user_input")
                        .put("content", new JSONArray().put(textNode))))
                    .put("response_format", new JSONObject()
                        .put("type", "audio")
                        .put("mime_type", "audio/l16")
                        .put("sample_rate", 24000))
                    .put("generation_config", new JSONObject()
                        .put("speech_config", new JSONArray().put(new JSONObject().put("voice", voice))));

                OutputStream os = c.getOutputStream();
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
                os.close();

                int code = c.getResponseCode();
                if (code >= 200 && code < 300) {
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                    in.close();
                    JSONObject resp = new JSONObject(bos.toString(StandardCharsets.UTF_8.name()));
                    JSONArray steps = resp.optJSONArray("steps");
                    if (steps != null) {
                        for (int i = steps.length() - 1; i >= 0; i--) {
                            JSONObject st = steps.optJSONObject(i);
                            if (st == null) continue;
                            JSONArray content = st.optJSONArray("content");
                            if (content == null) continue;
                            for (int j = content.length() - 1; j >= 0; j--) {
                                JSONObject item = content.optJSONObject(j);
                                if (item != null && "audio".equals(item.optString("type"))) {
                                    String b64 = item.optString("data", "");
                                    if (!b64.isEmpty()) return extractPcmPayload(Base64.decode(b64, Base64.DEFAULT));
                                }
                            }
                        }
                    }
                } else if (code != 404) {
                    break;
                }
            } catch (Exception ignored) {
                break;
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return null;
    }

    private static byte[] extractPcmPayload(byte[] raw) {
        if (raw == null || raw.length < 44) return raw;
        if (raw[0] == 'R' && raw[1] == 'I' && raw[2] == 'F' && raw[3] == 'F'
            && raw[8] == 'W' && raw[9] == 'A' && raw[10] == 'V' && raw[11] == 'E') {
            int pos = 12;
            while (pos + 8 <= raw.length) {
                int chunkSize = (raw[pos + 4] & 0xFF)
                    | ((raw[pos + 5] & 0xFF) << 8)
                    | ((raw[pos + 6] & 0xFF) << 16)
                    | ((raw[pos + 7] & 0xFF) << 24);
                boolean isData = raw[pos] == 'd' && raw[pos + 1] == 'a' && raw[pos + 2] == 't' && raw[pos + 3] == 'a';
                pos += 8;
                if (isData) {
                    int take = Math.min(Math.max(0, chunkSize), raw.length - pos);
                    if (take <= 0) take = raw.length - pos;
                    byte[] pcm = new byte[take];
                    System.arraycopy(raw, pos, pcm, 0, take);
                    return pcm;
                }
                pos += Math.max(0, chunkSize) + (chunkSize & 1);
            }
            byte[] fallback = new byte[raw.length - 44];
            System.arraycopy(raw, 44, fallback, 0, fallback.length);
            return fallback;
        }
        return raw;
    }

    private boolean playPcmBlocking(byte[] rawAudio, float rate) {
        byte[] pcm = extractPcmPayload(rawAudio);
        if (pcm == null) return false;
        int len = pcm.length & ~1;
        if (len < 64) return false;
        final int sampleRate = 24000;
        final float clampedSpeed = Math.max(0.85f, Math.min(1.45f, rate));
        int totalFrames = len / 2;
        AudioTrack track = null;
        try {
            track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build())
                .setBufferSizeInBytes(len)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build();
            if (track.getState() != AudioTrack.STATE_INITIALIZED) return false;
            activeTrack = track;
            track.write(pcm, 0, len);
            if (Math.abs(clampedSpeed - 1.0f) > 0.03f) {
                try {
                    track.setPlaybackParams(new PlaybackParams().setSpeed(clampedSpeed));
                } catch (Exception ignored) { }
            }
            track.play();
            long deadline = System.currentTimeMillis() + Math.round((totalFrames * 1000L / sampleRate) / clampedSpeed) + 600L;
            while (!stopped && System.currentTimeMillis() < deadline) {
                if (track.getPlaybackHeadPosition() >= totalFrames) break;
                Thread.sleep(25);
            }
            return !stopped;
        } catch (Exception e) {
            return false;
        } finally {
            activeTrack = null;
            if (track != null) {
                try { track.stop(); } catch (Exception ignored) { }
                try { track.release(); } catch (Exception ignored) { }
            }
        }
    }

    public void stopCurrent() {
        stopped = true;
        if (tts != null) {
            try { tts.stop(); } catch (Exception ignored) { }
        }
        CountDownLatch l = activeUtteranceLatch;
        if (l != null) l.countDown();
        AudioTrack tr = activeTrack;
        if (tr != null) {
            try { tr.pause(); tr.flush(); tr.stop(); } catch (Exception ignored) { }
        }
    }

    private void releaseTtsOnly() {
        ttsReady = false;
        if (tts != null) {
            try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { }
            tts = null;
        }
    }

    public void shutdown() {
        stopCurrent();
        releaseTtsOnly();
    }
}
