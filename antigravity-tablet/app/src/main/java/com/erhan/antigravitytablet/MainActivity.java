package com.erhan.antigravitytablet;

import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.URLUtil;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.StorageController;
import org.mozilla.geckoview.WebResponse;

/**
 * Antigravity Tablet — Bağımsız GeckoView (Firefox motorlu) Android 8/9+ Tablet Uygulaması.
 *
 * - Sistem WebView / Chrome / Edge'den tamamen bağımsız modern Gecko motoru kullanır.
 * - OAuth açılır pencereleri (Google Oturum Açma) ve yeni sekmeler için oturum yığını destekler.
 * - Dosya yükleme/indirme, HTML seçim menüleri, tam ekran çubuk gizleme ve tek-tık güncelleme içerir.
 */
public class MainActivity extends AppCompatActivity {

    private AppPrefs prefs;
    private GeckoRuntime runtime;
    private GeckoView geckoView;

    private View topToolbar;
    private ProgressBar loadProgress;
    private TextView btnBack;
    private TextView btnForward;
    private TextView btnReload;
    private TextView btnHome;
    private TextView urlPill;
    private TextView btnClosePopup;
    private TextView versionBadge;
    private TextView btnHideBar;
    private TextView btnMenu;
    private TextView btnShowBar;

    private final Deque<GeckoSession> sessionStack = new ArrayDeque<>();
    private GeckoSession activeSession;
    private boolean canGoBack = false;
    private boolean canGoForward = false;
    private boolean isLoading = false;
    private String currentUrl = UrlRules.DEFAULT_HOME_URL;
    private String currentTitle = "Antigravity";

    private boolean pendingInstallAfterPermission = false;
    private JSONObject cachedUpdateInfo = null;

    // Bekleyen dosya seçimi ve Android runtime izin geri çağrıları
    private GeckoSession.PromptDelegate.FilePrompt pendingFilePrompt = null;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> pendingFileResult = null;
    private GeckoSession.PermissionDelegate.Callback pendingAndroidPermCallback = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();

    private ActivityResultLauncher<Intent> filePickerLauncher;
    private ActivityResultLauncher<String[]> androidPermLauncher;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new AppPrefs(this);
        initActivityLaunchers();
        bindViews();
        applyToolbarVisibility(prefs.isToolbarHidden());

        String installedVer = AppUpdater.getInstalledVersionName(this);
        versionBadge.setText("v" + installedVer);

        runtime = GeckoEngineHolder.getRuntime(this, prefs.getFontScalePercent());

        String startUrl = extractIntentUrl(getIntent());
        if (startUrl == null || startUrl.isEmpty()) {
            startUrl = prefs.resolveInitialUrl();
        }
        currentUrl = startUrl;
        updateUrlPill();

        GeckoSession rootSession = createConfiguredSession();
        pushAndActivateSession(rootSession);
        rootSession.loadUri(startUrl);

        setupBackNavigation();
        runSilentStartupUpdateCheck();
    }

    @Override
    protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = extractIntentUrl(intent);
        if (url != null && !url.isEmpty() && activeSession != null) {
            activeSession.loadUri(url);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (activeSession != null) {
            activeSession.setActive(true);
        }
        // Kullanıcı Bilinmeyen Uygulamaları Yükle iznini açıp döndüyse indirilmiş APK'yı hemen kur
        if (pendingInstallAfterPermission && AppUpdater.canInstallPackages(this)) {
            pendingInstallAfterPermission = false;
            JSONObject res = AppUpdater.installCachedApk(this);
            if (!res.optBoolean("ok", false)) {
                toast(res.optString("error", "Kurulum başlatılamadı."));
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (activeSession != null) {
            activeSession.setActive(false);
        }
    }

    @Override
    protected void onDestroy() {
        try {
            geckoView.releaseSession();
        } catch (Throwable ignored) {}
        while (!sessionStack.isEmpty()) {
            GeckoSession s = sessionStack.pop();
            try { s.close(); } catch (Throwable ignored) {}
        }
        activeSession = null;
        bgExecutor.shutdownNow();
        super.onDestroy();
    }

    private void initActivityLaunchers() {
        filePickerLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                GeckoSession.PromptDelegate.FilePrompt prompt = pendingFilePrompt;
                GeckoResult<GeckoSession.PromptDelegate.PromptResponse> resFuture = pendingFileResult;
                pendingFilePrompt = null;
                pendingFileResult = null;
                if (prompt == null || resFuture == null) return;

                Intent data = result.getData();
                if (result.getResultCode() != RESULT_OK || data == null) {
                    resFuture.complete(prompt.dismiss());
                    return;
                }

                List<Uri> uris = new ArrayList<>();
                ClipData clip = data.getClipData();
                if (clip != null) {
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        Uri u = clip.getItemAt(i).getUri();
                        if (u != null) uris.add(u);
                    }
                } else if (data.getData() != null) {
                    uris.add(data.getData());
                }

                if (uris.isEmpty()) {
                    resFuture.complete(prompt.dismiss());
                } else if (uris.size() == 1) {
                    resFuture.complete(prompt.confirm(this, uris.get(0)));
                } else {
                    resFuture.complete(prompt.confirm(this, uris.toArray(new Uri[0])));
                }
            }
        );

        androidPermLauncher = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(),
            grants -> {
                GeckoSession.PermissionDelegate.Callback cb = pendingAndroidPermCallback;
                pendingAndroidPermCallback = null;
                if (cb == null) return;
                boolean allGranted = true;
                for (Boolean granted : grants.values()) {
                    if (granted == null || !granted) {
                        allGranted = false;
                        break;
                    }
                }
                if (allGranted) {
                    cb.grant();
                } else {
                    cb.reject();
                }
            }
        );
    }

    private void bindViews() {
        topToolbar = findViewById(R.id.topToolbar);
        loadProgress = findViewById(R.id.loadProgress);
        btnBack = findViewById(R.id.btnBack);
        btnForward = findViewById(R.id.btnForward);
        btnReload = findViewById(R.id.btnReload);
        btnHome = findViewById(R.id.btnHome);
        urlPill = findViewById(R.id.urlPill);
        btnClosePopup = findViewById(R.id.btnClosePopup);
        versionBadge = findViewById(R.id.versionBadge);
        btnHideBar = findViewById(R.id.btnHideBar);
        btnMenu = findViewById(R.id.btnMenu);
        btnShowBar = findViewById(R.id.btnShowBar);
        geckoView = findViewById(R.id.geckoView);

        btnBack.setOnClickListener(v -> {
            if (canGoBack && activeSession != null) {
                activeSession.goBack();
            } else if (sessionStack.size() > 1) {
                closeTopPopupSession();
            }
        });

        btnForward.setOnClickListener(v -> {
            if (canGoForward && activeSession != null) {
                activeSession.goForward();
            }
        });

        btnReload.setOnClickListener(v -> {
            if (activeSession == null) return;
            if (isLoading) {
                activeSession.stop();
            } else {
                activeSession.reload();
            }
        });

        btnHome.setOnClickListener(v -> {
            closeAllPopups();
            if (activeSession != null) {
                activeSession.loadUri(UrlRules.DEFAULT_HOME_URL);
            }
        });

        urlPill.setOnClickListener(v -> showUrlDialog());
        btnClosePopup.setOnClickListener(v -> closeTopPopupSession());

        versionBadge.setOnClickListener(v -> {
            if (cachedUpdateInfo != null && cachedUpdateInfo.optBoolean("hasUpdate", false)) {
                showUpdateAvailableDialog(cachedUpdateInfo);
            } else {
                checkUpdateInteractive();
            }
        });

        btnHideBar.setOnClickListener(v -> {
            prefs.setToolbarHidden(true);
            applyToolbarVisibility(true);
            toast("Tam ekran modu açıldı. Sağ üstten çubuğu geri getirebilirsiniz.");
        });

        btnShowBar.setOnClickListener(v -> {
            prefs.setToolbarHidden(false);
            applyToolbarVisibility(false);
        });

        btnMenu.setOnClickListener(this::showOverflowMenu);
    }

    private void applyToolbarVisibility(boolean hidden) {
        topToolbar.setVisibility(hidden ? View.GONE : View.VISIBLE);
        btnShowBar.setVisibility(hidden ? View.VISIBLE : View.GONE);
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (canGoBack && activeSession != null) {
                    activeSession.goBack();
                } else if (sessionStack.size() > 1) {
                    closeTopPopupSession();
                } else {
                    moveTaskToBack(true);
                }
            }
        });
    }

    @Nullable
    private String extractIntentUrl(@Nullable Intent intent) {
        if (intent == null) return null;
        Uri data = intent.getData();
        if (data == null) return null;
        String s = data.toString();
        if (s.startsWith("https://") || s.startsWith("http://")) {
            return s;
        }
        return null;
    }

    private GeckoSession createConfiguredSession() {
        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .allowJavascript(true)
            .userAgentMode(prefs.isDesktopMode()
                ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .viewportMode(prefs.isDesktopMode()
                ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
            .build();

        GeckoSession session = new GeckoSession(settings);
        attachDelegates(session);
        session.open(runtime);
        return session;
    }

    private void pushAndActivateSession(@NonNull GeckoSession session) {
        if (activeSession != null) {
            activeSession.setActive(false);
        }
        sessionStack.push(session);
        activeSession = session;
        geckoView.releaseSession();
        geckoView.setSession(session);
        session.setActive(true);
        updatePopupBadge();
    }

    private void closeTopPopupSession() {
        if (sessionStack.size() <= 1) return;
        GeckoSession top = sessionStack.pop();
        geckoView.releaseSession();
        try { top.close(); } catch (Throwable ignored) {}

        activeSession = sessionStack.peek();
        if (activeSession != null) {
            geckoView.setSession(activeSession);
            activeSession.setActive(true);
        }
        updatePopupBadge();
    }

    private void closeAllPopups() {
        while (sessionStack.size() > 1) {
            GeckoSession top = sessionStack.pop();
            try { top.close(); } catch (Throwable ignored) {}
        }
        activeSession = sessionStack.peek();
        if (activeSession != null) {
            geckoView.releaseSession();
            geckoView.setSession(activeSession);
            activeSession.setActive(true);
        }
        updatePopupBadge();
    }

    private void updatePopupBadge() {
        btnClosePopup.setVisibility(sessionStack.size() > 1 ? View.VISIBLE : View.GONE);
    }

    private void updateNavButtons() {
        int enabledColor = ContextCompat.getColor(this, R.color.text_primary);
        int disabledColor = ContextCompat.getColor(this, R.color.text_secondary);
        btnBack.setTextColor((canGoBack || sessionStack.size() > 1) ? enabledColor : disabledColor);
        btnForward.setTextColor(canGoForward ? enabledColor : disabledColor);
        btnReload.setText(isLoading ? "✕" : "↻");
    }

    private void updateUrlPill() {
        urlPill.setText(UrlRules.formatCompactLabel(currentUrl, currentTitle));
    }

    private void attachDelegates(@NonNull GeckoSession session) {
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public void onLocationChange(
                @NonNull GeckoSession s,
                @Nullable String url,
                @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                @NonNull Boolean hasUserGesture
            ) {
                if (s != activeSession || url == null) return;
                currentUrl = url;
                prefs.setLastVisitedUrl(url);
                updateUrlPill();
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession s, boolean value) {
                if (s != activeSession) return;
                canGoBack = value;
                updateNavButtons();
            }

            @Override
            public void onCanGoForward(@NonNull GeckoSession s, boolean value) {
                if (s != activeSession) return;
                canGoForward = value;
                updateNavButtons();
            }

            @Nullable
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(
                @NonNull GeckoSession s,
                @NonNull LoadRequest request
            ) {
                String uri = request.uri;
                if (UrlRules.isExternalScheme(uri)) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(intent);
                    } catch (Throwable ignored) {}
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW);
            }

            @Nullable
            @Override
            public GeckoResult<GeckoSession> onNewSession(
                @NonNull GeckoSession s,
                @NonNull String uri
            ) {
                // Google OAuth açılır pencereleri ve yeni sekme bağlantıları için gerçek GeckoSession döndür
                GeckoSession popup = createConfiguredSession();
                pushAndActivateSession(popup);
                return GeckoResult.fromValue(popup);
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
                if (s != activeSession) return;
                isLoading = true;
                loadProgress.setVisibility(View.VISIBLE);
                loadProgress.setProgress(12);
                updateNavButtons();
            }

            @Override
            public void onProgressChange(@NonNull GeckoSession s, int progress) {
                if (s != activeSession) return;
                loadProgress.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
                loadProgress.setProgress(Math.max(5, Math.min(100, progress)));
            }

            @Override
            public void onPageStop(@NonNull GeckoSession s, boolean success) {
                if (s != activeSession) return;
                isLoading = false;
                loadProgress.setVisibility(View.GONE);
                updateNavButtons();
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(@NonNull GeckoSession s, @Nullable String title) {
                if (s != activeSession) return;
                currentTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Antigravity";
                updateUrlPill();
            }

            @Override
            public void onCloseRequest(@NonNull GeckoSession s) {
                if (s == activeSession && sessionStack.size() > 1) {
                    closeTopPopupSession();
                }
            }

            @Override
            public void onFullScreen(@NonNull GeckoSession s, boolean fullScreen) {
                if (fullScreen) {
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                    topToolbar.setVisibility(View.GONE);
                } else {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                    applyToolbarVisibility(prefs.isToolbarHidden());
                }
            }

            @Override
            public void onExternalResponse(@NonNull GeckoSession s, @NonNull WebResponse response) {
                handleExternalDownload(response);
            }

            @Override
            public void onCrash(@NonNull GeckoSession s) {
                recoverSession(s);
            }

            @Override
            public void onKill(@NonNull GeckoSession s) {
                recoverSession(s);
            }
        });

        session.setPermissionDelegate(new GeckoSession.PermissionDelegate() {
            @Nullable
            @Override
            public GeckoResult<Integer> onContentPermissionRequest(
                @NonNull GeckoSession s,
                @NonNull ContentPermission perm
            ) {
                int type = perm.permission;
                if (type == PERMISSION_AUTOPLAY_INAUDIBLE
                        || type == PERMISSION_AUTOPLAY_AUDIBLE
                        || type == PERMISSION_PERSISTENT_STORAGE
                        || type == PERMISSION_STORAGE_ACCESS
                        || type == PERMISSION_MEDIA_KEY_SYSTEM_ACCESS) {
                    return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW);
                }
                GeckoResult<Integer> res = new GeckoResult<>();
                String label = "Bu site izin istiyor: " + (perm.uri != null ? perm.uri : "");
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Site İzni")
                    .setMessage(label)
                    .setPositiveButton("İzin Ver", (d, w) -> res.complete(ContentPermission.VALUE_ALLOW))
                    .setNegativeButton("Reddet", (d, w) -> res.complete(ContentPermission.VALUE_DENY))
                    .setOnCancelListener(d -> res.complete(ContentPermission.VALUE_DENY))
                    .show();
                return res;
            }

            @Override
            public void onAndroidPermissionsRequest(
                @NonNull GeckoSession s,
                @Nullable String[] permissions,
                @NonNull Callback callback
            ) {
                if (permissions == null || permissions.length == 0) {
                    callback.grant();
                    return;
                }
                pendingAndroidPermCallback = callback;
                androidPermLauncher.launch(permissions);
            }
        });

        session.setPromptDelegate(new GeckoSession.PromptDelegate() {
            @Nullable
            @Override
            public GeckoResult<PromptResponse> onAlertPrompt(
                @NonNull GeckoSession s,
                @NonNull AlertPrompt prompt
            ) {
                GeckoResult<PromptResponse> res = new GeckoResult<>();
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title != null ? prompt.title : "Antigravity")
                    .setMessage(prompt.message != null ? prompt.message : "")
                    .setPositiveButton("Tamam", (d, w) -> res.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> res.complete(prompt.dismiss()))
                    .show();
                return res;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onButtonPrompt(
                @NonNull GeckoSession s,
                @NonNull ButtonPrompt prompt
            ) {
                GeckoResult<PromptResponse> res = new GeckoResult<>();
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title != null ? prompt.title : "Onay")
                    .setMessage(prompt.message != null ? prompt.message : "")
                    .setPositiveButton("Tamam", (d, w) -> res.complete(prompt.confirm(ButtonPrompt.Type.POSITIVE)))
                    .setNegativeButton("İptal", (d, w) -> res.complete(prompt.confirm(ButtonPrompt.Type.NEGATIVE)))
                    .setOnCancelListener(d -> res.complete(prompt.dismiss()))
                    .show();
                return res;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onTextPrompt(
                @NonNull GeckoSession s,
                @NonNull TextPrompt prompt
            ) {
                GeckoResult<PromptResponse> res = new GeckoResult<>();
                EditText input = new EditText(MainActivity.this);
                if (prompt.defaultValue != null) input.setText(prompt.defaultValue);
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle(prompt.title != null ? prompt.title : "Giriş")
                    .setMessage(prompt.message != null ? prompt.message : "")
                    .setView(input)
                    .setPositiveButton("Tamam", (d, w) -> res.complete(prompt.confirm(input.getText().toString())))
                    .setNegativeButton("İptal", (d, w) -> res.complete(prompt.dismiss()))
                    .setOnCancelListener(d -> res.complete(prompt.dismiss()))
                    .show();
                return res;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onChoicePrompt(
                @NonNull GeckoSession s,
                @NonNull ChoicePrompt prompt
            ) {
                GeckoResult<PromptResponse> res = new GeckoResult<>();
                ChoicePrompt.Choice[] choices = prompt.choices;
                if (choices == null || choices.length == 0) {
                    res.complete(prompt.dismiss());
                    return res;
                }
                List<ChoicePrompt.Choice> flatChoices = new ArrayList<>();
                List<String> labels = new ArrayList<>();
                for (ChoicePrompt.Choice c : choices) {
                    if (c.items != null && c.items.length > 0) {
                        for (ChoicePrompt.Choice sub : c.items) {
                            flatChoices.add(sub);
                            labels.add(sub.label != null ? sub.label : "");
                        }
                    } else {
                        flatChoices.add(c);
                        labels.add(c.label != null ? c.label : "");
                    }
                }
                String[] labelArr = labels.toArray(new String[0]);

                if (prompt.type == ChoicePrompt.Type.MULTIPLE) {
                    boolean[] checked = new boolean[flatChoices.size()];
                    for (int i = 0; i < flatChoices.size(); i++) {
                        checked[i] = flatChoices.get(i).selected;
                    }
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : "Seçim")
                        .setMultiChoiceItems(labelArr, checked, (d, which, isChecked) -> checked[which] = isChecked)
                        .setPositiveButton("Tamam", (d, w) -> {
                            List<String> selectedIds = new ArrayList<>();
                            for (int i = 0; i < flatChoices.size(); i++) {
                                if (checked[i]) selectedIds.add(flatChoices.get(i).id);
                            }
                            res.complete(prompt.confirm(selectedIds.toArray(new String[0])));
                        })
                        .setNegativeButton("İptal", (d, w) -> res.complete(prompt.dismiss()))
                        .setOnCancelListener(d -> res.complete(prompt.dismiss()))
                        .show();
                } else {
                    int selectedIndex = -1;
                    for (int i = 0; i < flatChoices.size(); i++) {
                        if (flatChoices.get(i).selected) {
                            selectedIndex = i;
                            break;
                        }
                    }
                    new AlertDialog.Builder(MainActivity.this)
                        .setTitle(prompt.title != null ? prompt.title : "Seçim")
                        .setSingleChoiceItems(labelArr, selectedIndex, (d, which) -> {
                            res.complete(prompt.confirm(flatChoices.get(which)));
                            d.dismiss();
                        })
                        .setNegativeButton("İptal", (d, w) -> res.complete(prompt.dismiss()))
                        .setOnCancelListener(d -> res.complete(prompt.dismiss()))
                        .show();
                }
                return res;
            }

            @Nullable
            @Override
            public GeckoResult<PromptResponse> onFilePrompt(
                @NonNull GeckoSession s,
                @NonNull FilePrompt prompt
            ) {
                GeckoResult<PromptResponse> res = new GeckoResult<>();
                pendingFilePrompt = prompt;
                pendingFileResult = res;

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                if (prompt.mimeTypes != null && prompt.mimeTypes.length > 0) {
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, prompt.mimeTypes);
                }
                if (prompt.type == FilePrompt.Type.MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                try {
                    filePickerLauncher.launch(Intent.createChooser(intent, "Dosya Seç"));
                } catch (Throwable t) {
                    pendingFilePrompt = null;
                    pendingFileResult = null;
                    res.complete(prompt.dismiss());
                }
                return res;
            }
        });
    }

    private void recoverSession(@NonNull GeckoSession crashed) {
        if (isFinishing() || isDestroyed()) return;
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                crashed.open(runtime);
                String target = (currentUrl != null && !currentUrl.isEmpty())
                    ? currentUrl
                    : UrlRules.DEFAULT_HOME_URL;
                crashed.loadUri(target);
                toast("Oturum bellekten yeniden yüklendi.");
            } catch (Throwable ignored) {}
        });
    }

    private void handleExternalDownload(@NonNull WebResponse response) {
        String uri = response.uri;
        if (uri == null || uri.isEmpty()) return;
        if (uri.startsWith("http://") || uri.startsWith("https://")) {
            try {
                String contentDisposition = response.headers.get("content-disposition");
                String mimeType = response.headers.get("content-type");
                String fileName = URLUtil.guessFileName(uri, contentDisposition, mimeType);
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm != null) {
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(uri));
                    req.setTitle(fileName);
                    req.setDescription("Antigravity Tablet indirmesi");
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);
                    dm.enqueue(req);
                    toast("İndirme başladı: " + fileName);
                    return;
                }
            } catch (Throwable ignored) {}
        }
        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            viewIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(viewIntent);
        } catch (Throwable ignored) {
            toast("Bu dosya indirilemedi.");
        }
    }

    private void showUrlDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(12), pad, dp(4));

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(currentUrl);
        input.setSelection(input.getText().length());
        box.addView(input);

        new AlertDialog.Builder(this)
            .setTitle("Adres (URL) Gir veya Kopyala")
            .setView(box)
            .setPositiveButton("Git", (d, w) -> {
                String target = UrlRules.normalizeUserUrl(input.getText().toString());
                if (activeSession != null) activeSession.loadUri(target);
            })
            .setNeutralButton("Kopyala", (d, w) -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Antigravity URL", currentUrl));
                    toast("Adres panoya kopyalandı.");
                }
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void showOverflowMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor, Gravity.END);
        menu.getMenu().add(0, 1, 1, "Kayıtlı Projeyi Aç");
        menu.getMenu().add(0, 2, 2, "Bu Sayfayı Proje Kısayolu Yap");
        menu.getMenu().add(0, 3, 3, "Açılış Sayfası Ayarı");
        menu.getMenu().add(0, 4, 4, prefs.isDesktopMode()
            ? "✓ Masaüstü Görünümü (Kapat)"
            : "Masaüstü Görünümü (Aç)");
        menu.getMenu().add(0, 5, 5, "Yazı Boyutu (%" + prefs.getFontScalePercent() + ")");
        menu.getMenu().add(0, 6, 6, "Adres Gir / Yapıştır");
        menu.getMenu().add(0, 7, 7, "Firefox'ta Aç");
        menu.getMenu().add(0, 8, 8, "Güncelleme Kontrol Et");
        menu.getMenu().add(0, 9, 9, "Dahili Önbelleği Temizle");

        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    closeAllPopups();
                    if (activeSession != null) activeSession.loadUri(prefs.getSavedProjectUrl());
                    return true;
                case 2:
                    prefs.setSavedProjectUrl(currentUrl);
                    toast("Mevcut sayfa proje kısayolu olarak kaydedildi.");
                    return true;
                case 3:
                    showStartupModeDialog();
                    return true;
                case 4:
                    toggleDesktopMode();
                    return true;
                case 5:
                    showFontScaleDialog();
                    return true;
                case 6:
                    showUrlDialog();
                    return true;
                case 7:
                    openCurrentUrlInFirefox();
                    return true;
                case 8:
                    checkUpdateInteractive();
                    return true;
                case 9:
                    clearInternalCacheOnly();
                    return true;
                default:
                    return false;
            }
        });
        menu.show();
    }

    private void showStartupModeDialog() {
        String[] labels = new String[] {
            "Antigravity Ana Sayfa (antigravity.google.com/remote)",
            "Kayıtlı Proje Kısayolu",
            "Son Kaldığım Antigravity Sayfası"
        };
        String[] modes = new String[] {
            AppPrefs.STARTUP_HOME,
            AppPrefs.STARTUP_PROJECT,
            AppPrefs.STARTUP_LAST
        };
        String cur = prefs.getStartupMode();
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this)
            .setTitle("Açılış Sayfası")
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                prefs.setStartupMode(modes[which]);
                toast("Açılış tercihi kaydedildi.");
                d.dismiss();
            })
            .setNegativeButton("Kapat", null)
            .show();
    }

    private void toggleDesktopMode() {
        boolean next = !prefs.isDesktopMode();
        prefs.setDesktopMode(next);
        if (activeSession != null) {
            activeSession.getSettings().setUserAgentMode(next
                ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
            activeSession.getSettings().setViewportMode(next
                ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
            activeSession.reload();
        }
        toast(next ? "Masaüstü görünümü açıldı." : "Mobil/Tablet görünümüne dönüldü.");
    }

    private void showFontScaleDialog() {
        final int[] scales = new int[] { 85, 95, 100, 110, 120, 130 };
        String[] labels = new String[scales.length];
        int cur = prefs.getFontScalePercent();
        int checked = 2;
        for (int i = 0; i < scales.length; i++) {
            labels[i] = "%" + scales[i] + (scales[i] == 100 ? " (Varsayılan)" : "");
            if (scales[i] == cur) checked = i;
        }
        new AlertDialog.Builder(this)
            .setTitle("Yazı Boyutu")
            .setSingleChoiceItems(labels, checked, (d, which) -> {
                int val = scales[which];
                prefs.setFontScalePercent(val);
                GeckoEngineHolder.applyFontScale(val);
                if (activeSession != null) activeSession.reload();
                toast("Yazı boyutu %" + val + " yapıldı.");
                d.dismiss();
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void openCurrentUrlInFirefox() {
        String target = (currentUrl != null && !currentUrl.isEmpty()) ? currentUrl : UrlRules.DEFAULT_HOME_URL;
        String[] firefoxPkgs = new String[] {
            "org.mozilla.firefox",
            "org.mozilla.firefox_beta",
            "org.mozilla.fenix"
        };
        PackageManager pm = getPackageManager();
        for (String pkg : firefoxPkgs) {
            try {
                pm.getPackageInfo(pkg, 0);
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(target));
                intent.setPackage(pkg);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
                return;
            } catch (Throwable ignored) {}
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (Throwable ignored) {
            toast("Harici tarayıcı açılamadı.");
        }
    }

    private void clearInternalCacheOnly() {
        try {
            runtime.getStorageController().clearData(StorageController.ClearFlags.ALL_CACHES);
            File updatesDir = new File(getCacheDir(), "updates");
            File[] files = updatesDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    try { f.delete(); } catch (Throwable ignored) {}
                }
            }
            toast("Dahili önbellek temizlendi (Google oturumunuz korundu).");
        } catch (Throwable ignored) {
            toast("Önbellek temizlenemedi.");
        }
    }

    private void runSilentStartupUpdateCheck() {
        bgExecutor.execute(() -> {
            JSONObject info = AppUpdater.checkForUpdate(this);
            if (info.optBoolean("ok", false) && info.optBoolean("hasUpdate", false)) {
                cachedUpdateInfo = info;
                String latest = info.optString("latestVersion", "");
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    versionBadge.setBackgroundResource(R.drawable.bg_version_badge_update);
                    versionBadge.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
                    versionBadge.setText("↑ v" + latest);
                });
            }
        });
    }

    private void checkUpdateInteractive() {
        toast("Güncelleme kontrol ediliyor...");
        bgExecutor.execute(() -> {
            JSONObject info = AppUpdater.checkForUpdate(this);
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (!info.optBoolean("ok", false)) {
                    toast(info.optString("error", "Güncelleme kontrol edilemedi."));
                    return;
                }
                if (info.optBoolean("hasUpdate", false)) {
                    cachedUpdateInfo = info;
                    showUpdateAvailableDialog(info);
                } else {
                    String cur = info.optString("currentVersion", AppUpdater.getInstalledVersionName(this));
                    new AlertDialog.Builder(this)
                        .setTitle("Uygulama Güncel")
                        .setMessage("Antigravity Tablet v" + cur + " en son sürümdür.")
                        .setPositiveButton("Tamam", null)
                        .show();
                }
            });
        });
    }

    private void showUpdateAvailableDialog(@NonNull JSONObject info) {
        String cur = info.optString("currentVersion", "");
        String latest = info.optString("latestVersion", "");
        String downloadUrl = info.optString("downloadUrl", "");
        String assetName = info.optString("assetName", "antigravity-tablet-v" + latest + ".apk");
        long sizeBytes = info.optLong("sizeBytes", 0L);
        String sizeLabel = sizeBytes > 0
            ? String.format(Locale.US, " (%.1f MB)", sizeBytes / (1024.0 * 1024.0))
            : "";

        new AlertDialog.Builder(this)
            .setTitle("Yeni Sürüm Hazır: v" + latest)
            .setMessage("Mevcut: v" + cur + "\nYeni: v" + latest + sizeLabel
                + "\n\nTarayıcı açmadan doğrudan uygulama içinden indirip üzerine kurabilirsiniz.")
            .setPositiveButton("İndir ve Güncelle", (d, w) -> startInAppUpdateDownload(downloadUrl, assetName))
            .setNegativeButton("Sonra", null)
            .show();
    }

    private void startInAppUpdateDownload(String downloadUrl, String assetName) {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        container.setPadding(pad, dp(14), pad, dp(10));

        TextView statusTv = new TextView(this);
        statusTv.setText("İndirme başlatılıyor...");
        statusTv.setTextSize(14f);
        container.addView(statusTv);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        pb.setLayoutParams(lp);
        container.addView(pb);

        AlertDialog progressDialog = new AlertDialog.Builder(this)
            .setTitle("Güncelleme İndiriliyor")
            .setView(container)
            .setCancelable(false)
            .create();
        progressDialog.show();

        bgExecutor.execute(() -> {
            JSONObject res = AppUpdater.downloadAndInstall(this, downloadUrl, assetName, (pct, dl, total, status) ->
                mainHandler.post(() -> {
                    if (!progressDialog.isShowing()) return;
                    pb.setProgress(pct);
                    if (total > 0) {
                        statusTv.setText(String.format(
                            Locale.US,
                            "%s %%%d (%.1f / %.1f MB)",
                            status,
                            pct,
                            dl / (1024.0 * 1024.0),
                            total / (1024.0 * 1024.0)
                        ));
                    } else {
                        statusTv.setText(status);
                    }
                })
            );

            mainHandler.post(() -> {
                if (progressDialog.isShowing()) progressDialog.dismiss();
                if (isFinishing() || isDestroyed()) return;

                if (res.optBoolean("needsPermission", false)) {
                    pendingInstallAfterPermission = true;
                    new AlertDialog.Builder(this)
                        .setTitle("Kurulum İzni Gerekli")
                        .setMessage("APK indirildi ve hazır! Kurulumu başlatmak için 'Bu kaynaktan izin ver' seçeneğini açın, geri döndüğünüzde kurulum otomatik başlayacaktır.")
                        .setPositiveButton("İzni Aç", (d, w) -> {
                            if (Build.VERSION.SDK_INT >= 26) {
                                Intent i = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + getPackageName())
                                );
                                startActivity(i);
                            }
                        })
                        .setNegativeButton("İptal", (d, w) -> pendingInstallAfterPermission = false)
                        .show();
                    return;
                }

                if (!res.optBoolean("ok", false)) {
                    toast(res.optString("error", "Güncelleme başarısız oldu."));
                }
            });
        });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
