package com.erhan.yztv;

import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Media3 ExoPlayer tabanlı yerel oynatıcı.
 * - HLS, MPEG-DASH, SmoothStreaming, RTSP, RTMP, MPEG-TS, MKV, MP4/WebM/AAC/MP3
 * - Otomatik Türkçe ses ve Türkçe altyazı tercihi
 * - İsteğe bağlı Türkçe altyazı seslendirme (TTS) ve Gemini ile anlık TR çeviri
 * - Ekranda dikey sürükleme: sol taraf parlaklık, sağ taraf ses kontrolü
 * - Kanal çekmecesi, ekran oranı döngüsü, yedek link ve TV kumandasıyla sayısal zap
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends AppCompatActivity {
    public static final String EXTRA_PLAYLIST = "playlist";
    public static final String EXTRA_INDEX = "index";
    private static final String UA_DEFAULT = "VLC/3.0.20 LibVLC/3.0.20";

    private static final int[] RESIZE_MODES = {
        AspectRatioFrameLayout.RESIZE_MODE_FIT,
        AspectRatioFrameLayout.RESIZE_MODE_FILL,
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    };
    private static final String[] RESIZE_LABELS = { "Sığdır", "Tam Doldur", "Yakınlaştır" };

    private static class Stream {
        String url, ua, ref;
    }

    private static class Channel {
        String name;
        List<Stream> streams = new ArrayList<>();
    }

    private final List<Channel> channels = new ArrayList<>();
    private int chIndex = 0;
    private int streamIndex = 0;
    private boolean retriedOnce = false;
    private boolean forcedHls = false;
    private int resizeIdx = 0;

    private boolean autoTr = true;
    private boolean ttsEnabled = false;
    private String geminiKey = "";
    private String geminiModel = "gemini-2.5-flash";

    private ExoPlayer exo;
    private PlayerView playerView;
    private TextView overlay;
    private TextView gestureHud;
    private TextView subBanner;
    private LinearLayout hudBar;
    private Button btnAspect;
    private Button btnLink;
    private Button btnTts;
    private ListView drawer;

    private TextToSpeech tts;
    private boolean ttsReady = false;
    private String lastSpokenCue = "";
    private final ExecutorService translateExec = Executors.newSingleThreadExecutor();
    private final Map<String, String> translateCache = Collections.synchronizedMap(
        new LinkedHashMap<String, String>(80, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > 80;
            }
        });

    private AudioManager audioManager;
    private int maxVolume = 15;
    private int touchSlop = 24;
    private float startX, startY;
    private boolean gestureDragging = false;
    private int gestureMode = 0; // 1 = brightness, 2 = volume
    private float startBrightness = 0.6f;
    private float startVolumeFloat = 0.5f;

    private final StringBuilder digitBuffer = new StringBuilder();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideOverlay = () -> overlay.setVisibility(View.GONE);
    private final Runnable hideGesture = () -> gestureHud.setVisibility(View.GONE);
    private final Runnable hideSubBanner = () -> subBanner.setVisibility(View.GONE);
    private final Runnable commitDigits = this::applyNumericZap;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);

        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audioManager != null) maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        loadSavedSettings();
        parsePlaylist(getIntent().getStringExtra(EXTRA_PLAYLIST));
        chIndex = Math.max(0, Math.min(getIntent().getIntExtra(EXTRA_INDEX, 0), channels.size() - 1));
        if (channels.isEmpty()) {
            Toast.makeText(this, "Oynatılacak kanal yok", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        buildUi();
        hideSystemBars();
        buildPlayer();
        if (ttsEnabled) initTts();

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (drawer.getVisibility() == View.VISIBLE) {
                    drawer.setVisibility(View.GONE);
                } else {
                    finish();
                }
            }
        });
        startChannel(chIndex);
    }

    private void loadSavedSettings() {
        try {
            File f = new File(getFilesDir(), "yztv_state.json");
            if (!f.exists()) return;
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            in.close();
            JSONObject root = new JSONObject(bos.toString(StandardCharsets.UTF_8.name()));
            JSONObject s = root.optJSONObject("settings");
            if (s != null) {
                autoTr = s.optBoolean("autoTr", true);
                ttsEnabled = s.optBoolean("ttsSub", false);
                geminiKey = s.optString("geminiKey", "").trim();
                geminiModel = s.optString("geminiModel", "gemini-2.5-flash").trim();
            }
        } catch (Exception ignored) { }
    }

    private void parsePlaylist(String json) {
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Channel ch = new Channel();
                ch.name = o.optString("name", "Kanal");
                JSONArray urls = o.optJSONArray("urls");
                if (urls != null) {
                    for (int j = 0; j < urls.length(); j++) {
                        JSONObject u = urls.getJSONObject(j);
                        Stream s = new Stream();
                        s.url = u.optString("url", "");
                        s.ua = u.optString("ua", "");
                        s.ref = u.optString("ref", "");
                        if (!s.url.isEmpty()) ch.streams.add(s);
                    }
                }
                if (!ch.streams.isEmpty()) channels.add(ch);
            }
        } catch (Exception ignored) { }
    }

    private Button makeHudButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setPadding(22, 10, 22, 10);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xBD10182B);
        bg.setCornerRadius(20);
        bg.setStroke(2, 0x777C5CFF);
        b.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(6, 0, 6, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        playerView = new PlayerView(this);
        playerView.setKeepScreenOn(true);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        playerView.setResizeMode(RESIZE_MODES[resizeIdx]);
        playerView.setShowSubtitleButton(true);
        playerView.setControllerShowTimeoutMs(3500);
        root.addView(playerView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Sol üst kanal bilgi kutusu
        overlay = new TextView(this);
        overlay.setTextColor(Color.WHITE);
        overlay.setTextSize(18);
        overlay.setPadding(30, 16, 30, 16);
        GradientDrawable ovBg = new GradientDrawable();
        ovBg.setColor(0xCC070B16);
        ovBg.setCornerRadius(20);
        overlay.setBackground(ovBg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(28, 28, 28, 28);
        root.addView(overlay, lp);

        // Orta parlaklık/ses sürükleme göstergesi
        gestureHud = new TextView(this);
        gestureHud.setTextColor(Color.WHITE);
        gestureHud.setTextSize(20);
        gestureHud.setPadding(40, 22, 40, 22);
        GradientDrawable gBg = new GradientDrawable();
        gBg.setColor(0xD9070B16);
        gBg.setCornerRadius(26);
        gBg.setStroke(2, 0x8822D3EE);
        gestureHud.setBackground(gBg);
        gestureHud.setVisibility(View.GONE);
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.gravity = Gravity.CENTER;
        root.addView(gestureHud, glp);

        // Alt Türkçe çeviri altyazı bandı (yalnızca anlık çeviride gösterilir)
        subBanner = new TextView(this);
        subBanner.setTextColor(Color.WHITE);
        subBanner.setTextSize(17);
        subBanner.setGravity(Gravity.CENTER);
        subBanner.setPadding(28, 12, 28, 12);
        subBanner.setBackgroundColor(0xB3000000);
        subBanner.setVisibility(View.GONE);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        slp.setMargins(32, 0, 32, 110);
        root.addView(subBanner, slp);

        // Sağ üst hızlı kontroller
        hudBar = new LinearLayout(this);
        hudBar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnList = makeHudButton("📺 Kanallar");
        btnList.setOnClickListener(v -> toggleDrawer());
        btnTts = makeHudButton(ttsEnabled ? "🗣️ Seslendir: Açık" : "🗣️ Seslendir");
        btnTts.setOnClickListener(v -> toggleTts());
        btnAspect = makeHudButton("⛶ " + RESIZE_LABELS[resizeIdx]);
        btnAspect.setOnClickListener(v -> cycleAspect());
        btnLink = makeHudButton("🔗 Link");
        btnLink.setOnClickListener(v -> nextBackupLink());
        hudBar.addView(btnList);
        hudBar.addView(btnTts);
        hudBar.addView(btnAspect);
        hudBar.addView(btnLink);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.END;
        hlp.setMargins(20, 24, 20, 24);
        root.addView(hudBar, hlp);

        playerView.setControllerVisibilityListener(
            (PlayerView.ControllerVisibilityListener) visibility -> hudBar.setVisibility(visibility));

        // Sol yan kanal çekmecesi
        drawer = new ListView(this);
        drawer.setBackgroundColor(0xEB0E1526);
        drawer.setVisibility(View.GONE);
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < channels.size(); i++) titles.add((i + 1) + ". " + channels.get(i).name);
        drawer.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, titles) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(position == chIndex ? 0xFF22D3EE : Color.WHITE);
                tv.setTextSize(16);
                tv.setPadding(36, 22, 36, 22);
                return tv;
            }
        });
        drawer.setOnItemClickListener((parent, view, pos, id) -> {
            drawer.setVisibility(View.GONE);
            startChannel(pos);
        });
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(620, ViewGroup.LayoutParams.MATCH_PARENT);
        dlp.gravity = Gravity.START;
        root.addView(drawer, dlp);

        setContentView(root);
    }

    private void initTts() {
        if (tts != null) return;
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int res = tts.setLanguage(new Locale("tr", "TR"));
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED;
                if (!ttsReady) tts.setLanguage(Locale.getDefault());
                ttsReady = true;
            }
        });
    }

    private void toggleTts() {
        ttsEnabled = !ttsEnabled;
        btnTts.setText(ttsEnabled ? "🗣️ Seslendir: Açık" : "🗣️ Seslendir");
        if (ttsEnabled) {
            initTts();
            showOverlay("Türkçe altyazı seslendirme açıldı");
        } else {
            if (tts != null) tts.stop();
            subBanner.setVisibility(View.GONE);
            showOverlay("Altyazı seslendirme kapatıldı");
        }
        ui.postDelayed(hideOverlay, 1600);
    }

    private void toggleDrawer() {
        if (drawer.getVisibility() == View.VISIBLE) {
            drawer.setVisibility(View.GONE);
        } else {
            ((ArrayAdapter<?>) drawer.getAdapter()).notifyDataSetChanged();
            drawer.setSelection(chIndex);
            drawer.setVisibility(View.VISIBLE);
            drawer.requestFocus();
        }
    }

    private void cycleAspect() {
        resizeIdx = (resizeIdx + 1) % RESIZE_MODES.length;
        playerView.setResizeMode(RESIZE_MODES[resizeIdx]);
        btnAspect.setText("⛶ " + RESIZE_LABELS[resizeIdx]);
        showOverlay("Ekran: " + RESIZE_LABELS[resizeIdx]);
        ui.postDelayed(hideOverlay, 1500);
    }

    private void nextBackupLink() {
        Channel ch = channels.get(chIndex);
        if (ch.streams.size() < 2) return;
        streamIndex = (streamIndex + 1) % ch.streams.size();
        retriedOnce = false;
        forcedHls = false;
        playCurrent();
    }

    private void hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.hide(WindowInsetsCompat.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private void buildPlayer() {
        DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        DefaultLoadControl load = new DefaultLoadControl.Builder()
            .setBufferDurationsMs(15000, 50000, 1500, 3000)
            .build();
        exo = new ExoPlayer.Builder(this, renderers).setLoadControl(load).build();
        if (autoTr) {
            TrackSelectionParameters tsp = exo.getTrackSelectionParameters().buildUpon()
                .setPreferredAudioLanguages("tr", "tur", "tr-TR")
                .setPreferredTextLanguages("tr", "tur", "tr-TR")
                .setSelectUndeterminedTextLanguage(false)
                .build();
            exo.setTrackSelectionParameters(tsp);
        }
        exo.setPlayWhenReady(true);
        exo.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                handleError(error);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    retriedOnce = false;
                    ui.postDelayed(hideOverlay, 2500);
                }
            }

            @Override
            public void onCues(@NonNull CueGroup cueGroup) {
                handleSubtitleCues(cueGroup);
            }
        });

        ForwardingPlayer zapping = new ForwardingPlayer(exo) {
            @Override
            public boolean isCommandAvailable(int command) {
                if (isZapCommand(command)) return channels.size() > 1;
                return super.isCommandAvailable(command);
            }

            @NonNull
            @Override
            public Commands getAvailableCommands() {
                Commands.Builder b = super.getAvailableCommands().buildUpon();
                if (channels.size() > 1) {
                    b.addAll(COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_PREVIOUS,
                        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM);
                }
                return b.build();
            }

            @Override public void seekToNext() { zap(1); }
            @Override public void seekToPrevious() { zap(-1); }
            @Override public void seekToNextMediaItem() { zap(1); }
            @Override public void seekToPreviousMediaItem() { zap(-1); }
        };
        playerView.setPlayer(zapping);
    }

    private void handleSubtitleCues(CueGroup cueGroup) {
        if (!ttsEnabled || cueGroup == null || cueGroup.cues == null || cueGroup.cues.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Cue c : cueGroup.cues) {
            if (c.text != null && c.text.length() > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(c.text.toString().replace('\n', ' ').trim());
            }
        }
        String raw = sb.toString().trim();
        if (raw.isEmpty() || raw.equals(lastSpokenCue)) return;
        lastSpokenCue = raw;

        boolean looksTurkish = raw.matches(".*[çğıöşüÇĞİÖŞÜ].*");
        if (looksTurkish || geminiKey.isEmpty()) {
            speakTurkish(raw);
            return;
        }
        String cached = translateCache.get(raw);
        if (cached != null) {
            showSubTranslation(cached);
            speakTurkish(cached);
            return;
        }
        translateExec.execute(() -> {
            String tr = translateToTurkish(raw);
            if (tr == null || tr.isEmpty()) tr = raw;
            translateCache.put(raw, tr);
            final String out = tr;
            ui.post(() -> {
                if (ttsEnabled) {
                    showSubTranslation(out);
                    speakTurkish(out);
                }
            });
        });
    }

    private void showSubTranslation(String tr) {
        ui.removeCallbacks(hideSubBanner);
        subBanner.setText(tr);
        subBanner.setVisibility(View.VISIBLE);
        ui.postDelayed(hideSubBanner, 4500);
    }

    private void speakTurkish(String text) {
        if (tts != null && ttsReady && text != null && !text.isEmpty()) {
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "yz_cue");
        }
    }

    private String translateToTurkish(String text) {
        HttpURLConnection c = null;
        try {
            String model = geminiModel.isEmpty() ? "gemini-2.5-flash" : geminiModel;
            String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + URLEncoder.encode(model, "UTF-8")
                + ":generateContent?key=" + URLEncoder.encode(geminiKey, "UTF-8");
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(5000);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setDoOutput(true);
            JSONObject payload = new JSONObject();
            JSONArray contents = new JSONArray();
            JSONObject item = new JSONObject();
            JSONArray parts = new JSONArray();
            parts.put(new JSONObject().put("text",
                "Şu TV altyazı satırını doğal ve kısa şekilde Türkçeye çevir, sadece çeviriyi yaz:\n" + text));
            item.put("parts", parts);
            contents.put(item);
            payload.put("contents", contents);
            OutputStream os = c.getOutputStream();
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            os.close();
            if (c.getResponseCode() >= 200 && c.getResponseCode() < 300) {
                InputStream in = c.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                in.close();
                JSONObject resp = new JSONObject(bos.toString(StandardCharsets.UTF_8.name()));
                return resp.getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts").getJSONObject(0)
                    .getString("text").trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
    }

    private static boolean isZapCommand(int c) {
        return c == Player.COMMAND_SEEK_TO_NEXT || c == Player.COMMAND_SEEK_TO_PREVIOUS
            || c == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM || c == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM;
    }

    private void zap(int dir) {
        int n = channels.size();
        if (n < 2) return;
        startChannel(((chIndex + dir) % n + n) % n);
    }

    private void startChannel(int idx) {
        chIndex = idx;
        streamIndex = 0;
        retriedOnce = false;
        forcedHls = false;
        lastSpokenCue = "";
        if (tts != null) tts.stop();
        subBanner.setVisibility(View.GONE);
        playCurrent();
    }

    private void playCurrent() {
        Channel ch = channels.get(chIndex);
        Stream s = ch.streams.get(streamIndex);
        btnLink.setVisibility(ch.streams.size() > 1 ? View.VISIBLE : View.GONE);
        if (ch.streams.size() > 1) btnLink.setText("🔗 Link " + (streamIndex + 1) + "/" + ch.streams.size());

        String label = (chIndex + 1) + ". " + ch.name;
        if (ch.streams.size() > 1) label += "  ·  link " + (streamIndex + 1) + "/" + ch.streams.size();
        if (forcedHls) label += "  ·  HLS";
        showOverlay(label);

        Map<String, String> headers = new HashMap<>();
        if (s.ref != null && !s.ref.isEmpty()) {
            headers.put("Referer", s.ref);
            try {
                Uri r = Uri.parse(s.ref);
                headers.put("Origin", r.getScheme() + "://" + r.getHost());
            } catch (Exception ignored) { }
        }
        DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
            .setUserAgent(s.ua != null && !s.ua.isEmpty() ? s.ua : UA_DEFAULT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12000)
            .setReadTimeoutMs(20000)
            .setDefaultRequestProperties(headers);
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
            .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES
                | DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
            .setConstantBitrateSeekingEnabled(true);
        DefaultMediaSourceFactory msf = new DefaultMediaSourceFactory(new DefaultDataSource.Factory(this, http), extractors);
        exo.setMediaSource(msf.createMediaSource(buildItem(ch.name, s.url)));
        exo.prepare();
        exo.play();
    }

    private MediaItem buildItem(String name, String url) {
        MediaItem.Builder b = new MediaItem.Builder()
            .setUri(url)
            .setMediaMetadata(new MediaMetadata.Builder().setTitle(name).build())
            .setLiveConfiguration(new MediaItem.LiveConfiguration.Builder().setTargetOffsetMs(C.TIME_UNSET).build());
        String lower = url.toLowerCase();
        if (forcedHls || lower.contains(".m3u8") || lower.contains("/hls/") || lower.contains("type=m3u")) {
            b.setMimeType(MimeTypes.APPLICATION_M3U8);
        } else if (lower.contains(".mpd")) {
            b.setMimeType(MimeTypes.APPLICATION_MPD);
        } else if (lower.contains(".ism") || lower.contains("/manifest")) {
            b.setMimeType(MimeTypes.APPLICATION_SS);
        }
        return b.build();
    }

    private void handleError(PlaybackException e) {
        if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            exo.seekToDefaultPosition();
            exo.prepare();
            return;
        }
        Channel ch = channels.get(chIndex);
        String url = ch.streams.get(streamIndex).url.toLowerCase();
        boolean looksHls = url.contains(".m3u8") || url.contains("/hls/");
        boolean isHttp = url.startsWith("http");
        if (!forcedHls && !looksHls && isHttp) {
            forcedHls = true;
            playCurrent();
            return;
        }
        if (!retriedOnce) {
            retriedOnce = true;
            showOverlay(ch.name + "\nYeniden bağlanılıyor…");
            ui.postDelayed(() -> {
                if (exo != null) playCurrent();
            }, 900);
            return;
        }
        if (streamIndex + 1 < ch.streams.size()) {
            streamIndex++;
            retriedOnce = false;
            forcedHls = false;
            playCurrent();
            return;
        }
        showOverlay(ch.name + "\nAçılamadı: " + e.getErrorCodeName()
            + "\nYukarı/Aşağı ile kanal değiştirin veya geri dönüp başka motor deneyin.");
        ui.removeCallbacks(hideOverlay);
    }

    private void applyNumericZap() {
        if (digitBuffer.length() == 0) return;
        try {
            int num = Integer.parseInt(digitBuffer.toString());
            digitBuffer.setLength(0);
            if (num >= 1 && num <= channels.size()) {
                startChannel(num - 1);
            } else {
                showOverlay("Kanal #" + num + " bulunamadı");
                ui.postDelayed(hideOverlay, 1500);
            }
        } catch (NumberFormatException ignored) {
            digitBuffer.setLength(0);
        }
    }

    private void showOverlay(String text) {
        ui.removeCallbacks(hideOverlay);
        overlay.setText(text);
        overlay.setVisibility(View.VISIBLE);
    }

    private void showGestureHud(String text) {
        ui.removeCallbacks(hideGesture);
        gestureHud.setText(text);
        gestureHud.setVisibility(View.VISIBLE);
        ui.postDelayed(hideGesture, 900);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (drawer != null && drawer.getVisibility() == View.VISIBLE) {
            return super.dispatchTouchEvent(ev);
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            startX = ev.getX();
            startY = ev.getY();
            gestureDragging = false;
            int w = getWindow().getDecorView().getWidth();
            gestureMode = (w > 0 && startX < w / 2f) ? 1 : 2;
            float curB = getWindow().getAttributes().screenBrightness;
            startBrightness = curB < 0 ? 0.55f : curB;
            if (audioManager != null) {
                startVolumeFloat = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / (float) maxVolume;
            }
        } else if (action == MotionEvent.ACTION_MOVE && ev.getPointerCount() == 1) {
            float dy = startY - ev.getY();
            float dx = Math.abs(ev.getX() - startX);
            if (!gestureDragging && Math.abs(dy) > touchSlop && Math.abs(dy) > dx * 1.25f) {
                gestureDragging = true;
                MotionEvent cancel = MotionEvent.obtain(ev);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (gestureDragging) {
                int h = Math.max(300, getWindow().getDecorView().getHeight());
                float delta = dy / (h * 0.6f);
                if (gestureMode == 1) {
                    float nb = Math.max(0.02f, Math.min(1.0f, startBrightness + delta));
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = nb;
                    getWindow().setAttributes(lp);
                    showGestureHud("☀️ Parlaklık %" + Math.round(nb * 100));
                } else if (audioManager != null) {
                    float nv = Math.max(0f, Math.min(1f, startVolumeFloat + delta));
                    int target = Math.round(nv * maxVolume);
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    showGestureHud("🔊 Ses %" + Math.round(nv * 100));
                }
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (gestureDragging) {
                gestureDragging = false;
                return true;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            if (k >= KeyEvent.KEYCODE_0 && k <= KeyEvent.KEYCODE_9) {
                if (digitBuffer.length() < 4) digitBuffer.append((char) ('0' + (k - KeyEvent.KEYCODE_0)));
                showOverlay("Kanal: " + digitBuffer + "_");
                ui.removeCallbacks(commitDigits);
                ui.postDelayed(commitDigits, 1100);
                return true;
            }
            if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_INFO) {
                toggleDrawer();
                return true;
            }
            boolean drawerHidden = drawer.getVisibility() != View.VISIBLE;
            boolean controllerHidden = !playerView.isControllerFullyVisible();
            if (drawerHidden && (k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP
                || (controllerHidden && k == KeyEvent.KEYCODE_DPAD_UP))) {
                zap(-1);
                return true;
            }
            if (drawerHidden && (k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN
                || (controllerHidden && k == KeyEvent.KEYCODE_DPAD_DOWN))) {
                zap(1);
                return true;
            }
            if (drawerHidden && controllerHidden && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) {
                playerView.showController();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (exo != null) exo.play();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (exo != null) exo.pause();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        translateExec.shutdownNow();
        if (tts != null) {
            try { tts.stop(); tts.shutdown(); } catch (Exception ignored) { }
            tts = null;
        }
        if (exo != null) {
            exo.release();
            exo = null;
        }
        super.onDestroy();
    }
}
