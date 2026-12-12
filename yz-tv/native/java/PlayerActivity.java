package com.erhan.yztv;

import android.content.pm.ActivityInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Media3 ExoPlayer tabanlı yerel oynatıcı.
 * Desteklenenler: HLS (m3u8), MPEG-DASH (mpd), SmoothStreaming, RTSP, RTMP, MPEG-TS, MP4/MKV/WebM, MP3/AAC.
 * Her kanalın yedek linkleri sırayla denenir; uzantısız linklerde HLS zorlaması yapılır.
 * Kumanda: Yukarı/Aşağı veya CH+/CH- kanal değiştirir, OK kontrolleri açar.
 */
@OptIn(markerClass = UnstableApi.class)
public class PlayerActivity extends AppCompatActivity {
    public static final String EXTRA_PLAYLIST = "playlist";
    public static final String EXTRA_INDEX = "index";
    private static final String UA_DEFAULT = "VLC/3.0.20 LibVLC/3.0.20";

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
    private boolean forcedHls = false;

    private ExoPlayer exo;
    private PlayerView playerView;
    private TextView overlay;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable hideOverlay = () -> overlay.setVisibility(View.GONE);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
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
        startChannel(chIndex);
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
        } catch (Exception ignored) {
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        playerView = new PlayerView(this);
        playerView.setKeepScreenOn(true);
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setControllerShowTimeoutMs(3500);
        root.addView(playerView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        overlay = new TextView(this);
        overlay.setTextColor(Color.WHITE);
        overlay.setTextSize(20);
        overlay.setPadding(36, 20, 36, 20);
        overlay.setBackgroundColor(0xB3000000);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins(40, 40, 40, 40);
        root.addView(overlay, lp);
        setContentView(root);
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
        exo.setPlayWhenReady(true);
        exo.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                handleError(error);
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) ui.postDelayed(hideOverlay, 2500);
            }
        });

        // Kontrol çubuğundaki önceki/sonraki düğmeleri kanal değiştirsin.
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
        forcedHls = false;
        playCurrent();
    }

    private void playCurrent() {
        Channel ch = channels.get(chIndex);
        Stream s = ch.streams.get(streamIndex);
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
        // DefaultDataSource; http(s), rtmp (media3-datasource-rtmp), file, content şemalarını yönetir.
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
            // Uzantısız / tanınmayan linkler çoğunlukla HLS olur, bir de böyle dene.
            forcedHls = true;
            playCurrent();
            return;
        }
        if (streamIndex + 1 < ch.streams.size()) {
            streamIndex++;
            forcedHls = false;
            playCurrent();
            return;
        }
        showOverlay(ch.name + "\nAçılamadı: " + e.getErrorCodeName()
            + "\nYukarı/Aşağı ile kanal değiştirin veya geri dönüp başka motor deneyin.");
        ui.removeCallbacks(hideOverlay);
    }

    private void showOverlay(String text) {
        ui.removeCallbacks(hideOverlay);
        overlay.setText(text);
        overlay.setVisibility(View.VISIBLE);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            int k = event.getKeyCode();
            boolean controllerHidden = !playerView.isControllerFullyVisible();
            if (k == KeyEvent.KEYCODE_CHANNEL_UP || k == KeyEvent.KEYCODE_PAGE_UP
                || (controllerHidden && k == KeyEvent.KEYCODE_DPAD_UP)) {
                zap(-1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_CHANNEL_DOWN || k == KeyEvent.KEYCODE_PAGE_DOWN
                || (controllerHidden && k == KeyEvent.KEYCODE_DPAD_DOWN)) {
                zap(1);
                return true;
            }
            if (controllerHidden && (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER)) {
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
        if (exo != null) {
            exo.release();
            exo = null;
        }
        super.onDestroy();
    }
}
