package com.erhan.yztv;

import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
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
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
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
 * - TR ses dili ve TR altyazı gösterimi birbirinden tamamen bağımsız kontrol edilir
 * - Senkron altyazı seslendirme kuyruğu: cümleleri yarım kesmez, biriken satırlarda akıllı hızlanır ve yayın sesini kısar (ducking)
 * - Doğal ses motorları: Gemini Studio İnsan Sesi (gemini-3.8-flash-lite-tts) veya Cihaz HD/Ağ TTS motoru
 * - Oynatıcı içi Motor Seçici (Media3, HLS.js, Shaka, dash.js, mpegts.js, HTML5, Harici) ve kanala kaydetme
 * - Ekranda sürükleme: sol yarı parlaklık, sağ yarı medya sesi
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends AppCompatActivity {
    public static final String EXTRA_PLAYLIST = "playlist";
    public static final String EXTRA_PLAYLIST_FILE = "playlist_file";
    public static final String EXTRA_INDEX = "index";
    public static final String EXTRA_CHANNEL_ID = "channel_id";
    public static final String EXTRA_URL_INDEX = "url_index";
    public static final String EXTRA_SWITCH_ENGINE = "switch_engine";
    public static final String EXTRA_SAVED_ENGINE = "saved_engine";
    public static final String EXTRA_DELETE_CHANNEL = "delete_channel";
    private static final String UA_BROWSER =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
    private static final String UA_VLC = "VLC/3.0.20 LibVLC/3.0.20";

    private static final String[] ENGINE_IDS = { "native", "hls", "shaka", "dash", "mpegts", "html5", "external" };
    private static final String[] ENGINE_NAMES = {
        "Media3 / ExoPlayer (Yerel)",
        "HLS.js (v1.7.5)",
        "Shaka Player (v5.3.8)",
        "dash.js (v5.3.0)",
        "mpegts.js (v1.8.2)",
        "HTML5 Yerleşik <video>",
        "Harici Oynatıcı (VLC / MX / Kodi)"
    };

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
        String id, name, engine;
        List<Stream> streams = new ArrayList<>();
    }

    private final List<Channel> channels = new ArrayList<>();
    private int chIndex = 0;
    private int streamIndex = 0;
    private boolean retriedOnce = false;
    private boolean retriedWithAltUa = false;
    private boolean forcedHls = false;
    private int resizeIdx = 0;
    private String savedChannelIdResult = "";
    private String savedEngineResult = "";

    // Bağımsız TR ses, TR altyazı ve seslendirme ayarları
    private boolean autoTrAudio = true;
    private boolean subVisible = false;
    private boolean ttsEnabled = false;
    private String ttsEngine = "auto";
    private String androidTtsPkg = "";
    private String androidTtsVoice = "auto";
    private String geminiVoice = "Aoede";
    private float ttsRate = 1.08f;
    private String geminiKey = "";
    private String geminiModel = "gemini-flash-latest";

    private ExoPlayer exo;
    private PlayerView playerView;
    private TextView overlay;
    private TextView gestureHud;
    private TextView subBanner;
    private LinearLayout hudBar;
    private Button btnAspect;
    private Button btnLink;
    private Button btnAudio;
    private Button btnSub;
    private Button btnTts;
    private Button btnEngine;
    private ListView drawer;
    private AlertDialog failedDialog;
    private String currentVideoRes = "";
    private String currentAudioInfo = "";

    private TtsHelper ttsHelper;
    private final Object queueLock = new Object();
    private final Deque<String> speechQueue = new ArrayDeque<>();
    private boolean speechWorkerRunning = false;
    private volatile boolean destroyed = false;
    private String pendingCueRaw = "";
    private String lastCommittedCue = "";
    private final ExecutorService speechExec = Executors.newSingleThreadExecutor();
    private final Map<String, String> translateCache = Collections.synchronizedMap(
        new LinkedHashMap<String, String>(100, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > 100;
            }
        });

    private AudioManager audioManager;
    private int maxVolume = 15;
    private int touchSlop = 24;
    private float startX, startY;
    private boolean gestureDragging = false;
    private int gestureMode = 0;
    private float startBrightness = 0.6f;
    private float startVolumeFloat = 0.5f;

    private final StringBuilder digitBuffer = new StringBuilder();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideOverlay = () -> overlay.setVisibility(View.GONE);
    private final Runnable hideGesture = () -> gestureHud.setVisibility(View.GONE);
    private final Runnable hideSubBanner = () -> subBanner.setVisibility(View.GONE);
    private final Runnable commitDigits = this::applyNumericZap;
    private final Runnable commitPendingCue = this::commitDebouncedCue;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } catch (Throwable ignored) { }

        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audioManager != null) maxVolume = Math.max(1, audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        ttsHelper = new TtsHelper(this);
        loadSavedSettings();
        String playlistPath = getIntent().getStringExtra(EXTRA_PLAYLIST_FILE);
        String playlistJson = null;
        if (playlistPath != null && !playlistPath.isEmpty()) {
            playlistJson = readTextFileSafe(new File(playlistPath));
        }
        if (playlistJson == null || playlistJson.isEmpty()) {
            playlistJson = getIntent().getStringExtra(EXTRA_PLAYLIST);
        }
        parsePlaylist(playlistJson);
        if (channels.isEmpty()) {
            Toast.makeText(this, "Oynatılacak kanal yok", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        chIndex = Math.max(0, Math.min(getIntent().getIntExtra(EXTRA_INDEX, 0), channels.size() - 1));
        buildUi();
        hideSystemBars();
        buildPlayer();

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

    private String readTextFileSafe(File f) {
        if (f == null || !f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toString(StandardCharsets.UTF_8.name());
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void loadSavedSettings() {
        try {
            File f = new File(getFilesDir(), "yztv_state.json");
            if (!f.exists()) return;
            String raw = readTextFileSafe(f);
            if (raw.isEmpty()) return;
            JSONObject root = new JSONObject(raw);
            JSONObject s = root.optJSONObject("settings");
            if (s != null) {
                autoTrAudio = s.optBoolean("autoTrAudio", s.optBoolean("autoTr", true));
                subVisible = s.optBoolean("autoTrSub", false);
                ttsEnabled = s.optBoolean("ttsSub", false);
                ttsEngine = s.optString("ttsEngine", "auto").trim();
                androidTtsPkg = s.optString("androidTtsPkg", "").trim();
                androidTtsVoice = s.optString("androidTtsVoice", "auto").trim();
                geminiVoice = s.optString("geminiVoice", "Aoede").trim();
                ttsRate = (float) s.optDouble("ttsRate", 1.08);
                geminiKey = s.optString("geminiKey", "").trim();
                geminiModel = s.optString("geminiModel", "gemini-flash-latest").trim();
            }
        } catch (Throwable ignored) { }
    }

    private void parsePlaylist(String json) {
        try {
            JSONArray arr = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Channel ch = new Channel();
                ch.id = o.optString("id", "");
                ch.name = o.optString("name", "Kanal");
                ch.engine = o.optString("engine", "auto");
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
        } catch (Throwable ignored) { }
    }

    private Button makeHudButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        b.setPadding(22, 11, 22, 11);

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(0xBD10182B);
        normal.setCornerRadius(18);
        normal.setStroke(2, 0x777C5CFF);

        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0xE81C2E54);
        focused.setCornerRadius(18);
        focused.setStroke(4, 0xFF22D3EE);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_focused }, focused);
        sld.addState(new int[] { android.R.attr.state_pressed }, focused);
        sld.addState(new int[] { }, normal);
        b.setBackground(sld);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(5, 0, 5, 0);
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
        playerView.setControllerShowTimeoutMs(4000);
        root.addView(playerView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new TextView(this);
        overlay.setTextColor(Color.WHITE);
        overlay.setTextSize(18);
        overlay.setPadding(30, 16, 30, 16);
        GradientDrawable ovBg = new GradientDrawable();
        ovBg.setColor(0xD4070B16);
        ovBg.setCornerRadius(20);
        ovBg.setStroke(2, 0x5522D3EE);
        overlay.setBackground(ovBg);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(32, 28, 32, 28);
        root.addView(overlay, lp);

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

        hudBar = new LinearLayout(this);
        hudBar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnList = makeHudButton("📺 Kanallar");
        btnList.setOnClickListener(v -> toggleDrawer());
        btnEngine = makeHudButton("🎬 Motor");
        btnEngine.setOnClickListener(v -> openEnginePicker());
        btnAudio = makeHudButton("🔊 Ses");
        btnAudio.setOnClickListener(v -> openAudioTrackPicker());
        btnSub = makeHudButton(subVisible ? "💬 Altyazı: Açık" : "💬 Altyazı");
        btnSub.setOnClickListener(v -> openSubtitlePicker());
        btnTts = makeHudButton(ttsEnabled ? "🗣️ Seslendir: Açık" : "🗣️ Seslendir");
        btnTts.setOnClickListener(v -> toggleTts());
        btnAspect = makeHudButton("⛶ " + RESIZE_LABELS[resizeIdx]);
        btnAspect.setOnClickListener(v -> cycleAspect());
        btnLink = makeHudButton("🔗 Link");
        btnLink.setOnClickListener(v -> nextBackupLink());
        hudBar.addView(btnList);
        hudBar.addView(btnEngine);
        hudBar.addView(btnAudio);
        hudBar.addView(btnSub);
        hudBar.addView(btnTts);
        hudBar.addView(btnAspect);
        hudBar.addView(btnLink);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.END;
        hlp.setMargins(18, 24, 18, 24);
        root.addView(hudBar, hlp);

        playerView.setControllerVisibilityListener(
            (PlayerView.ControllerVisibilityListener) visibility -> hudBar.setVisibility(visibility));

        drawer = new ListView(this);
        drawer.setBackgroundColor(0xEE0B1120);
        drawer.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        StateListDrawable drawerSel = new StateListDrawable();
        drawerSel.addState(new int[] { android.R.attr.state_focused }, new ColorDrawable(0x6622D3EE));
        drawerSel.addState(new int[] { android.R.attr.state_pressed }, new ColorDrawable(0x667C5CFF));
        drawerSel.addState(new int[] { android.R.attr.state_activated }, new ColorDrawable(0x4422D3EE));
        drawerSel.addState(new int[] { }, new ColorDrawable(Color.TRANSPARENT));
        drawer.setSelector(drawerSel);
        drawer.setVisibility(View.GONE);
        List<String> titles = new ArrayList<>();
        for (int i = 0; i < channels.size(); i++) titles.add((i + 1) + ". " + channels.get(i).name);
        drawer.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, titles) {
            @NonNull
            @Override
            public View getView(int position, View convertView, @NonNull ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                tv.setTextColor(position == chIndex ? 0xFF22D3EE : Color.WHITE);
                tv.setTextSize(17);
                tv.setPadding(36, 22, 36, 22);
                return tv;
            }
        });
        drawer.setOnItemClickListener((parent, view, pos, id) -> {
            drawer.setVisibility(View.GONE);
            startChannel(pos);
        });
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(640, ViewGroup.LayoutParams.MATCH_PARENT);
        dlp.gravity = Gravity.START;
        root.addView(drawer, dlp);

        setContentView(root);
    }

    private void openAudioTrackPicker() {
        if (exo == null) return;
        Tracks tracks = exo.getCurrentTracks();
        final List<String> labels = new ArrayList<>();
        final List<TrackGroup> groups = new ArrayList<>();
        final List<Integer> trackIdxs = new ArrayList<>();
        int checked = 0;
        labels.add("Varsayılan / Otomatik (" + (autoTrAudio ? "Türkçe" : "Akış") + ")");
        groups.add(null);
        trackIdxs.add(-1);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
            for (int i = 0; i < g.length; i++) {
                if (!g.isTrackSupported(i)) continue;
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? f.language.toUpperCase(Locale.US) : "UND";
                String name = f.label != null ? f.label : lang;
                String ch = f.channelCount > 0 ? (" · " + f.channelCount + "ch") : "";
                labels.add(name + " (" + lang + ")" + ch);
                groups.add(g.getMediaTrackGroup());
                trackIdxs.add(i);
                if (g.isTrackSelected(i)) checked = labels.size() - 1;
            }
        }
        if (labels.size() <= 1) {
            Toast.makeText(this, "Bu yayında alternatif ses kanalı bulunamadı", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("🔊 Ses Dili Seç")
            .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                TrackSelectionParameters.Builder b = exo.getTrackSelectionParameters().buildUpon();
                if (which == 0) {
                    b.clearOverridesOfType(C.TRACK_TYPE_AUDIO);
                    if (autoTrAudio) b.setPreferredAudioLanguages("tr", "tur", "tr-TR");
                } else {
                    b.setOverrideForType(new TrackSelectionOverride(groups.get(which), trackIdxs.get(which)));
                }
                exo.setTrackSelectionParameters(b.build());
                d.dismiss();
                Toast.makeText(this, "Ses: " + labels.get(which), Toast.LENGTH_SHORT).show();
            })
            .setNegativeButton("Kapat", null)
            .show();
    }

    private void openSubtitlePicker() {
        if (exo == null) { toggleSubtitles(); return; }
        Tracks tracks = exo.getCurrentTracks();
        final List<String> labels = new ArrayList<>();
        final List<TrackGroup> groups = new ArrayList<>();
        final List<Integer> trackIdxs = new ArrayList<>();
        int checked = 0;
        labels.add("Altyazı Kapalı");
        groups.add(null);
        trackIdxs.add(-1);
        for (Tracks.Group g : tracks.getGroups()) {
            if (g.getType() != C.TRACK_TYPE_TEXT) continue;
            for (int i = 0; i < g.length; i++) {
                Format f = g.getTrackFormat(i);
                String lang = f.language != null ? f.language.toUpperCase(Locale.US) : "TR/Oto";
                String name = f.label != null ? f.label : lang;
                labels.add(name + " (" + lang + ")");
                groups.add(g.getMediaTrackGroup());
                trackIdxs.add(i);
                if (subVisible && g.isTrackSelected(i)) checked = labels.size() - 1;
            }
        }
        if (labels.size() <= 2) {
            toggleSubtitles();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle("💬 Altyazı Seçimi")
            .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                if (which == 0) {
                    subVisible = false;
                } else {
                    subVisible = true;
                    TrackSelectionParameters.Builder b = exo.getTrackSelectionParameters().buildUpon();
                    b.setOverrideForType(new TrackSelectionOverride(groups.get(which), trackIdxs.get(which)));
                    exo.setTrackSelectionParameters(b.build());
                }
                btnSub.setText(subVisible ? "💬 Altyazı: Açık" : "💬 Altyazı");
                applyTrackPreferences();
                d.dismiss();
            })
            .setNegativeButton("Kapat", null)
            .show();
    }

    private void openEnginePicker() {
        final Channel ch = channels.get(chIndex);
        int checked = 0;
        for (int i = 0; i < ENGINE_IDS.length; i++) {
            if (ENGINE_IDS[i].equals(ch.engine)) { checked = i; break; }
        }
        final int[] picked = { checked };
        new AlertDialog.Builder(this)
            .setTitle("Oynatıcı Motoru · " + ch.name)
            .setSingleChoiceItems(ENGINE_NAMES, checked, (d, which) -> picked[0] = which)
            .setPositiveButton("💾 Kaydet & Aç", (d, w) -> applyEngineChoice(ENGINE_IDS[picked[0]], true))
            .setNeutralButton("▶ Sadece Dene", (d, w) -> applyEngineChoice(ENGINE_IDS[picked[0]], false))
            .setNegativeButton("İptal", null)
            .show();
    }

    private void applyEngineChoice(String engineId, boolean save) {
        Channel ch = channels.get(chIndex);
        if (save) {
            ch.engine = engineId;
            savedChannelIdResult = ch.id != null ? ch.id : "";
            savedEngineResult = engineId;
            Intent stayRes = new Intent();
            stayRes.putExtra(EXTRA_CHANNEL_ID, savedChannelIdResult);
            stayRes.putExtra(EXTRA_URL_INDEX, streamIndex);
            stayRes.putExtra(EXTRA_SWITCH_ENGINE, "");
            stayRes.putExtra(EXTRA_SAVED_ENGINE, savedEngineResult);
            setResult(RESULT_OK, stayRes);
        }
        if ("native".equals(engineId)) {
            Toast.makeText(this, save ? "💾 Media3 kanala kaydedildi" : "Media3 kullanılıyor", Toast.LENGTH_SHORT).show();
            return;
        }
        if ("external".equals(engineId)) {
            try {
                Stream s = ch.streams.get(streamIndex);
                Intent ext = new Intent(Intent.ACTION_VIEW);
                ext.setDataAndType(Uri.parse(s.url), "video/*");
                ext.putExtra("title", ch.name);
                ext.putExtra(Intent.EXTRA_TITLE, ch.name);
                startActivity(Intent.createChooser(ext, "Oynatıcı seç"));
            } catch (Exception ignored) { }
            if (save) Toast.makeText(this, "💾 Harici oynatıcı kaydedildi", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent sw = new Intent();
        sw.putExtra(EXTRA_CHANNEL_ID, ch.id != null ? ch.id : "");
        sw.putExtra(EXTRA_URL_INDEX, streamIndex);
        sw.putExtra(EXTRA_SWITCH_ENGINE, engineId);
        sw.putExtra(EXTRA_SAVED_ENGINE, save ? engineId : "");
        setResult(RESULT_OK, sw);
        finish();
    }

    private void applyTrackPreferences() {
        if (exo == null) return;
        TrackSelectionParameters.Builder b = exo.getTrackSelectionParameters().buildUpon();
        if (autoTrAudio) {
            b.setPreferredAudioLanguages("tr", "tur", "tr-TR");
        } else {
            b.setPreferredAudioLanguages();
        }
        boolean needTextCues = subVisible || ttsEnabled;
        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !needTextCues);
        if (needTextCues) {
            b.setPreferredTextLanguages("tr", "tur", "tr-TR").setSelectUndeterminedTextLanguage(true);
        }
        exo.setTrackSelectionParameters(b.build());

        if (playerView.getSubtitleView() != null) {
            playerView.getSubtitleView().setVisibility(subVisible ? View.VISIBLE : View.GONE);
        }
        if (!subVisible) {
            subBanner.setVisibility(View.GONE);
        }
    }

    private void toggleSubtitles() {
        subVisible = !subVisible;
        btnSub.setText(subVisible ? "💬 Altyazı: Açık" : "💬 Altyazı");
        applyTrackPreferences();
        showOverlay(subVisible ? "Altyazı gösterimi açıldı" : "Altyazı gösterimi kapatıldı");
        ui.postDelayed(hideOverlay, 1500);
    }

    private void toggleTts() {
        ttsEnabled = !ttsEnabled;
        btnTts.setText(ttsEnabled ? "🗣️ Seslendir: Açık" : "🗣️ Seslendir");
        if (!ttsEnabled) {
            clearSpeechQueue();
            setStreamVolume(1.0f);
        }
        applyTrackPreferences();
        showOverlay(ttsEnabled ? "Türkçe seslendirme açıldı" : "Türkçe seslendirme kapatıldı");
        ui.postDelayed(hideOverlay, 1500);
    }

    private void clearSpeechQueue() {
        ui.removeCallbacks(commitPendingCue);
        synchronized (queueLock) {
            speechQueue.clear();
        }
        pendingCueRaw = "";
        lastCommittedCue = "";
        if (ttsHelper != null) ttsHelper.stopCurrent();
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
        retriedWithAltUa = false;
        forcedHls = false;
        playCurrent();
    }

    private void hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
            WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
            if (c != null) {
                c.hide(WindowInsetsCompat.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } catch (Throwable ignored) { }
    }

    private void buildPlayer() {
        try {
            DefaultRenderersFactory renderers = new DefaultRenderersFactory(this)
                .setEnableDecoderFallback(true)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
            DefaultLoadControl load = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(15000, 50000, 1500, 3000)
                .build();
            exo = new ExoPlayer.Builder(this, renderers).setLoadControl(load).build();
        } catch (Throwable t) {
            exo = new ExoPlayer.Builder(this).build();
        }
        applyTrackPreferences();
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
                    updateOsdOverlay(false);
                    ui.postDelayed(hideOverlay, 2800);
                }
            }

            @Override
            public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    currentVideoRes = videoSize.width + "x" + videoSize.height;
                    if (exo != null && exo.getPlaybackState() == Player.STATE_READY) updateOsdOverlay(false);
                }
            }

            @Override
            public void onTracksChanged(@NonNull Tracks tracks) {
                currentAudioInfo = "";
                for (Tracks.Group g : tracks.getGroups()) {
                    if (g.getType() == C.TRACK_TYPE_AUDIO) {
                        for (int i = 0; i < g.length; i++) {
                            if (g.isTrackSelected(i)) {
                                Format f = g.getTrackFormat(i);
                                if (f.language != null) currentAudioInfo = f.language.toUpperCase(Locale.US);
                                break;
                            }
                        }
                    }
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

    // ---------------- Senkron Altyazı Seslendirme Kuyruğu & Akıllı Çakışma Temizleme ----------------
    private void handleSubtitleCues(CueGroup cueGroup) {
        if (!ttsEnabled || cueGroup == null || cueGroup.cues == null || cueGroup.cues.isEmpty()) return;
        StringBuilder sb = new StringBuilder();
        for (Cue c : cueGroup.cues) {
            if (c.text != null && c.text.length() > 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(c.text.toString().replace('\n', ' ').trim());
            }
        }
        String raw = sb.toString().replaceAll("\\s+", " ").trim();
        if (raw.isEmpty()) return;
        pendingCueRaw = raw;
        ui.removeCallbacks(commitPendingCue);
        ui.postDelayed(commitPendingCue, 180);
    }

    private void commitDebouncedCue() {
        if (!ttsEnabled || destroyed) return;
        String raw = pendingCueRaw;
        if (raw.isEmpty()) return;

        // Kayan (rolling) altyazıda eski satır tekrarlanırsa veya satır sadece eksilirse atla/kırp
        if (raw.equals(lastCommittedCue) || (lastCommittedCue.length() > 6 && lastCommittedCue.contains(raw))) {
            return;
        }
        String toSpeak = raw;
        if (!lastCommittedCue.isEmpty() && raw.startsWith(lastCommittedCue)) {
            toSpeak = raw.substring(lastCommittedCue.length()).trim();
        } else if (!lastCommittedCue.isEmpty()) {
            toSpeak = stripWordOverlap(lastCommittedCue, raw);
        }
        lastCommittedCue = raw;
        if (toSpeak.length() < 2) return;

        synchronized (queueLock) {
            // Çok fazla birikirse en eski başlanmamış satırı düşür, mevcut konuşmayı KESME
            while (speechQueue.size() >= 3) {
                speechQueue.pollFirst();
            }
            speechQueue.addLast(toSpeak);
            if (!speechWorkerRunning) {
                speechWorkerRunning = true;
                speechExec.execute(this::runSpeechLoop);
            }
        }
    }

    private static String stripWordOverlap(String prev, String next) {
        String[] pw = prev.split(" ");
        String[] nw = next.split(" ");
        int maxOverlap = Math.min(pw.length, nw.length);
        for (int k = maxOverlap; k >= 2; k--) {
            boolean match = true;
            for (int i = 0; i < k; i++) {
                if (!pw[pw.length - k + i].equalsIgnoreCase(nw[i])) { match = false; break; }
            }
            if (match) {
                StringBuilder sb = new StringBuilder();
                for (int i = k; i < nw.length; i++) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(nw[i]);
                }
                return sb.toString().trim();
            }
        }
        return next;
    }

    private void runSpeechLoop() {
        setStreamVolume(0.24f);
        try {
            while (!destroyed && ttsEnabled) {
                String nextText;
                int remaining;
                synchronized (queueLock) {
                    nextText = speechQueue.pollFirst();
                    if (nextText == null) {
                        speechWorkerRunning = false;
                        break;
                    }
                    remaining = speechQueue.size();
                }

                String spoken = nextText;
                boolean looksTurkish = nextText.matches(".*[çğıöşüÇĞİÖŞÜ].*");
                if (!looksTurkish && !geminiKey.isEmpty()) {
                    String cached = translateCache.get(nextText);
                    if (cached != null) {
                        spoken = cached;
                    } else {
                        String tr = translateToTurkish(nextText);
                        if (tr != null && !tr.isEmpty()) {
                            translateCache.put(nextText, tr);
                            spoken = tr;
                        }
                    }
                }
                if (!ttsEnabled || destroyed) break;

                if (subVisible && !spoken.equals(nextText)) {
                    final String show = spoken;
                    ui.post(() -> showSubTranslation(show));
                }

                // Kuyruk birikmişse cümleyi kesmeden hızı hafifçe artırarak yetiş
                float effectiveRate = remaining >= 1 ? Math.min(1.45f, ttsRate + 0.18f) : ttsRate;
                ttsHelper.speakBlocking(spoken, ttsEngine, androidTtsPkg, androidTtsVoice, effectiveRate, geminiKey, geminiVoice);
            }
        } finally {
            synchronized (queueLock) { speechWorkerRunning = false; }
            setStreamVolume(1.0f);
        }
    }

    private void setStreamVolume(float vol) {
        ui.post(() -> {
            if (exo != null) exo.setVolume(vol);
        });
    }

    private void showSubTranslation(String tr) {
        ui.removeCallbacks(hideSubBanner);
        subBanner.setText(tr);
        subBanner.setVisibility(View.VISIBLE);
        ui.postDelayed(hideSubBanner, 4500);
    }

    private String translateToTurkish(String text) {
        HttpURLConnection c = null;
        try {
            String model = geminiModel.isEmpty() ? "gemini-flash-latest" : geminiModel;
            String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + URLEncoder.encode(model, "UTF-8")
                + ":generateContent?key=" + URLEncoder.encode(geminiKey, "UTF-8");
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(3500);
            c.setReadTimeout(4500);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setDoOutput(true);
            JSONObject payload = new JSONObject();
            payload.put("contents", new JSONArray().put(new JSONObject()
                .put("parts", new JSONArray().put(new JSONObject()
                    .put("text", "Şu TV altyazısını doğal ve kısa Türkçeye çevir, yalnız çeviriyi yaz:\n" + text)))));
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
        dismissFailedDialog();
        chIndex = idx;
        streamIndex = 0;
        retriedOnce = false;
        retriedWithAltUa = false;
        forcedHls = false;
        clearSpeechQueue();
        subBanner.setVisibility(View.GONE);
        playCurrent();
    }

    private void playCurrent() {
        if (exo == null || channels.isEmpty()) return;
        chIndex = Math.max(0, Math.min(chIndex, channels.size() - 1));
        Channel ch = channels.get(chIndex);
        if (ch.streams.isEmpty()) return;
        streamIndex = Math.max(0, Math.min(streamIndex, ch.streams.size() - 1));
        currentVideoRes = "";
        currentAudioInfo = "";
        Stream s = ch.streams.get(streamIndex);
        btnLink.setVisibility(ch.streams.size() > 1 ? View.VISIBLE : View.GONE);
        if (ch.streams.size() > 1) btnLink.setText("🔗 Link " + (streamIndex + 1) + "/" + ch.streams.size());
        updateOsdOverlay(false);

        try {
            Map<String, String> headers = new HashMap<>();
            if (s.ref != null && !s.ref.isEmpty()) {
                headers.put("Referer", s.ref);
                try {
                    Uri r = Uri.parse(s.ref);
                    if (r.getScheme() != null && r.getHost() != null) {
                        headers.put("Origin", r.getScheme() + "://" + r.getHost());
                    }
                } catch (Throwable ignored) { }
            }
            String effectiveUa = (s.ua != null && !s.ua.isEmpty()) ? s.ua : (retriedWithAltUa ? UA_VLC : UA_BROWSER);
            DefaultHttpDataSource.Factory http = new DefaultHttpDataSource.Factory()
                .setUserAgent(effectiveUa)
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
        } catch (Throwable t) {
            if (streamIndex + 1 < ch.streams.size()) {
                streamIndex++;
                retriedOnce = false;
                retriedWithAltUa = false;
                forcedHls = false;
                playCurrent();
            } else {
                String errReason = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                showOverlay(ch.name + "\nAçılamadı: " + errReason
                    + "\nYukarı/Aşağı kanal değiştirin veya üstten 🎬 Motor ile başka oynatıcı deneyin.");
                ui.removeCallbacks(hideOverlay);
                showPlaybackFailedDialog(ch, errReason);
            }
        }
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
        Stream cur = ch.streams.get(streamIndex);
        String url = cur.url.toLowerCase();
        boolean hasCustomUa = cur.ua != null && !cur.ua.isEmpty();
        boolean looksHls = url.contains(".m3u8") || url.contains("/hls/");
        boolean isHttp = url.startsWith("http");
        if (!retriedWithAltUa && !hasCustomUa && isHttp) {
            retriedWithAltUa = true;
            playCurrent();
            return;
        }
        if (!forcedHls && !looksHls && isHttp) {
            forcedHls = true;
            retriedWithAltUa = false;
            playCurrent();
            return;
        }
        if (!retriedOnce) {
            retriedOnce = true;
            showOverlay(ch.name + "\nYeniden bağlanılıyor…");
            ui.postDelayed(() -> {
                if (exo != null && !destroyed) playCurrent();
            }, 900);
            return;
        }
        if (streamIndex + 1 < ch.streams.size()) {
            streamIndex++;
            retriedOnce = false;
            retriedWithAltUa = false;
            forcedHls = false;
            playCurrent();
            return;
        }
        String errCode = e.getErrorCodeName();
        showOverlay(ch.name + "\nAçılamadı: " + errCode
            + "\nYukarı/Aşağı kanal değiştirin veya üstten 🎬 Motor ile başka oynatıcı deneyin.");
        ui.removeCallbacks(hideOverlay);
        showPlaybackFailedDialog(ch, errCode);
    }

    private void dismissFailedDialog() {
        if (failedDialog != null) {
            try { failedDialog.dismiss(); } catch (Throwable ignored) { }
            failedDialog = null;
        }
    }

    private void showPlaybackFailedDialog(final Channel ch, String reason) {
        if (destroyed || isFinishing() || isDestroyed() || ch == null) return;
        dismissFailedDialog();
        boolean hasSavedId = ch.id != null && !ch.id.isEmpty();
        try {
            AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle("⚠️ Yayın Açılamadı · " + ch.name)
                .setMessage("Media3 oynatıcısında açılamadı (" + reason + ").\nDiğer motorlarla deneyebilir"
                    + (hasSavedId ? " veya çalışmıyorsa kanalı silebilirsiniz." : "."))
                .setPositiveButton("🔄 Diğer Motorları Dene", (d, w) -> applyEngineChoice("__try_web_all__", false))
                .setNegativeButton("Kapat", null);
            if (hasSavedId) {
                b.setNeutralButton("🗑️ Kanalı Sil", (d, w) -> {
                    Intent delRes = new Intent();
                    delRes.putExtra(EXTRA_CHANNEL_ID, ch.id);
                    delRes.putExtra(EXTRA_URL_INDEX, streamIndex);
                    delRes.putExtra(EXTRA_SWITCH_ENGINE, "");
                    delRes.putExtra(EXTRA_SAVED_ENGINE, "");
                    delRes.putExtra(EXTRA_DELETE_CHANNEL, ch.id);
                    setResult(RESULT_OK, delRes);
                    finish();
                });
            }
            failedDialog = b.show();
        } catch (Throwable ignored) { }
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

    private void updateOsdOverlay(boolean autoHide) {
        if (channels.isEmpty()) return;
        Channel ch = channels.get(chIndex);
        String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        StringBuilder sb = new StringBuilder();
        sb.append((chIndex + 1)).append(". ").append(ch.name).append("   ").append(now);
        sb.append("\nMedia3");
        if (!currentVideoRes.isEmpty()) sb.append(" · ").append(currentVideoRes);
        if (!currentAudioInfo.isEmpty()) sb.append(" · ").append(currentAudioInfo);
        if (forcedHls) sb.append(" · HLS");
        if (ch.streams.size() > 1) sb.append(" · Link ").append(streamIndex + 1).append('/').append(ch.streams.size());
        showOverlay(sb.toString());
        if (autoHide) ui.postDelayed(hideOverlay, 3000);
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
            if (k == KeyEvent.KEYCODE_MENU || k == KeyEvent.KEYCODE_GUIDE || k == KeyEvent.KEYCODE_PROG_BLUE) {
                toggleDrawer();
                return true;
            }
            if (k == KeyEvent.KEYCODE_INFO) {
                updateOsdOverlay(true);
                playerView.showController();
                return true;
            }
            if (k == KeyEvent.KEYCODE_CAPTIONS || k == KeyEvent.KEYCODE_PROG_RED) {
                toggleSubtitles();
                return true;
            }
            if (k == KeyEvent.KEYCODE_PROG_GREEN) {
                toggleTts();
                return true;
            }
            if (k == KeyEvent.KEYCODE_PROG_YELLOW) {
                openEnginePicker();
                return true;
            }
            if (k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == KeyEvent.KEYCODE_MEDIA_PLAY || k == KeyEvent.KEYCODE_MEDIA_PAUSE) {
                if (exo != null) {
                    if (exo.isPlaying()) exo.pause();
                    else exo.play();
                    playerView.showController();
                }
                return true;
            }
            boolean drawerHidden = drawer.getVisibility() != View.VISIBLE;
            boolean controllerHidden = !playerView.isControllerFullyVisible();
            if (drawerHidden && controllerHidden && k == KeyEvent.KEYCODE_DPAD_LEFT) {
                toggleDrawer();
                return true;
            }
            if (drawerHidden && controllerHidden && k == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (channels.get(chIndex).streams.size() > 1) nextBackupLink();
                else openEnginePicker();
                return true;
            }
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
                updateOsdOverlay(true);
                playerView.showController();
                if (btnEngine != null) btnEngine.requestFocus();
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
        clearSpeechQueue();
        if (exo != null) exo.pause();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        dismissFailedDialog();
        ui.removeCallbacksAndMessages(null);
        clearSpeechQueue();
        speechExec.shutdownNow();
        if (ttsHelper != null) {
            ttsHelper.shutdown();
            ttsHelper = null;
        }
        if (exo != null) {
            exo.release();
            exo = null;
        }
        super.onDestroy();
    }
}
