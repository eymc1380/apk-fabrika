package com.erhan.antigravitytablet;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.URLUtil;
import android.widget.EditText;
import android.widget.LinearLayout;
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
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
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
import org.mozilla.geckoview.WebExtension;
import org.mozilla.geckoview.WebResponse;

/**
 * Antigravity Tablet v1.1.0 — Tam Ekran Yerel Tablet Çalışma Alanı (GeckoView 153).
 *
 * - Tarayıcı çubuğu olmayan kenardan kenara uygulama arayüzü + yerel açılış (splash) ekranı
 * - Sol kenardan kaydırılan Projelerim / Drive APK / GitHub çekmecesi
 * - Sürüklenebilir kompakt yüzen AG kontrol kapsülü
 * - Türkçe sesli dikte (tr-TR) + özelleştirilebilir hızlı komut şablonları + doğrudan sohbet köprüsü
 * - Çevrimdışı taslak/not defteri + 10" yatay bölünmüş yan panel (Taslaklar veya canlı Drive/GitHub)
 * - Uzun derleme görevleri için Ekranı Açık Tut anahtarı + tarayıcısız tek-tık güncelleyici
 */
public class MainActivity extends AppCompatActivity {

    private AppPrefs prefs;
    private GeckoRuntime runtime;

    private DrawerLayout drawerLayout;
    private ProgressBar loadProgress;
    private LinearLayout workspaceSplitRow;
    private GeckoView geckoView;
    private View companionDivider;
    private LinearLayout companionPanel;
    private View companionDraftPane;
    private View companionWebPane;
    private GeckoView companionGeckoView;

    private TextView tabCompanionDraft;
    private TextView tabCompanionWeb;
    private TextView btnCloseCompanion;
    private LinearLayout templatesContainer;
    private EditText draftEditText;
    private TextView btnDraftVoice;
    private TextView btnDraftSend;
    private TextView btnDraftClear;
    private TextView btnAddTemplate;
    private TextView btnCompDrive;
    private TextView btnCompActions;
    private TextView btnCompRepo;
    private TextView btnCompReload;

    private View floatingDock;
    private View dockDragHandle;
    private TextView dockBtnDrawer;
    private TextView dockBtnVoice;
    private TextView dockBtnSplit;
    private TextView btnClosePopup;

    private View splashOverlay;
    private TextView splashVersion;
    private TextView splashStatus;
    private boolean splashDismissed = false;

    // Çekmece elemanları
    private TextView drawerCurrentLabel;
    private TextView versionBadge;
    private TextView btnBack;
    private TextView btnForward;
    private TextView btnReload;
    private TextView btnEditUrl;
    private TextView btnPinCurrent;
    private LinearLayout bookmarksContainer;
    private TextView btnToggleKeepScreen;
    private TextView btnToggleSplit;
    private TextView btnDrawerVoice;
    private TextView btnToggleDesktop;
    private TextView btnFontScale;
    private TextView btnStartupMode;
    private TextView btnCheckUpdate;
    private TextView btnOpenFirefox;
    private TextView btnClearCache;

    // Oturum yığını (ana oturum + Google OAuth / yeni sekme açılır pencereleri)
    private final Deque<GeckoSession> sessionStack = new ArrayDeque<>();
    private GeckoSession activeSession;
    private GeckoSession companionSession;
    private String companionCurrentUrl = AppPrefs.DRIVE_APK_FOLDER_URL;

    // Yerleşik sohbet aktarım köprüsü (GeckoView WebExtension)
    private volatile WebExtension.Port bridgePort;

    private boolean canGoBack = false;
    private boolean canGoForward = false;
    private boolean isLoading = false;
    private boolean companionOpen = false;
    private boolean companionWebTabActive = false;
    private boolean voiceTargetIsDraft = false;
    private String currentUrl = UrlRules.DEFAULT_HOME_URL;
    private String currentTitle = "Antigravity";

    private boolean pendingInstallAfterPermission = false;
    private JSONObject cachedUpdateInfo = null;

    private GeckoSession.PromptDelegate.FilePrompt pendingFilePrompt = null;
    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> pendingFileResult = null;
    private GeckoSession.PermissionDelegate.Callback pendingAndroidPermCallback = null;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();

    private ActivityResultLauncher<Intent> filePickerLauncher;
    private ActivityResultLauncher<String[]> androidPermLauncher;
    private ActivityResultLauncher<Intent> voiceLauncher;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        prefs = new AppPrefs(this);
        initActivityLaunchers();
        bindViews();
        setupDraggableDock();
        applyKeepScreenOn(prefs.isKeepScreenOn());

        String installedVer = AppUpdater.getInstalledVersionName(this);
        versionBadge.setText("v" + installedVer);
        splashVersion.setText("v" + installedVer);

        // Taslak ve dinamik listeleri yükle
        draftEditText.setText(prefs.getDraftText());
        renderBookmarks();
        renderTemplates();
        refreshDrawerToggles();
        updateSplitGeometry();

        runtime = GeckoEngineHolder.getRuntime(this, prefs.getFontScalePercent());

        String startUrl = extractIntentUrl(getIntent());
        if (startUrl == null || startUrl.isEmpty()) {
            startUrl = prefs.resolveInitialUrl();
        }
        currentUrl = startUrl;
        updateCurrentLabel();

        GeckoSession rootSession = createConfiguredSession(true);
        pushAndActivateSession(rootSession);
        attachBridgeToSession(rootSession);
        rootSession.loadUri(startUrl);

        // Splash ekranı en fazla 4.5 sn sonra her koşulda yumuşakça kapansın
        mainHandler.postDelayed(this::dismissSplash, 4500L);

        setupBackNavigation();
        runSilentStartupUpdateCheck();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        updateSplitGeometry();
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
        if (activeSession != null) activeSession.setActive(true);
        if (companionSession != null && companionOpen && companionWebTabActive) {
            companionSession.setActive(true);
        }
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
        if (activeSession != null) activeSession.setActive(false);
        if (companionSession != null) companionSession.setActive(false);
    }

    @Override
    protected void onDestroy() {
        closeCompanionSession();
        try { geckoView.releaseSession(); } catch (Throwable ignored) {}
        while (!sessionStack.isEmpty()) {
            GeckoSession s = sessionStack.pop();
            try { s.close(); } catch (Throwable ignored) {}
        }
        activeSession = null;
        bridgePort = null;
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
                if (allGranted) cb.grant();
                else cb.reject();
            }
        );

        voiceLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                ArrayList<String> matches = result.getData().getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (matches == null || matches.isEmpty()) return;
                String spoken = matches.get(0);
                if (spoken == null || spoken.trim().isEmpty()) return;

                if (voiceTargetIsDraft) {
                    appendTextToDraft(spoken.trim());
                    toast("Sesli metin taslağa eklendi.");
                } else {
                    insertTextIntoAntigravity(spoken.trim());
                }
            }
        );
    }

    private void bindViews() {
        drawerLayout = findViewById(R.id.drawerLayout);
        loadProgress = findViewById(R.id.loadProgress);
        workspaceSplitRow = findViewById(R.id.workspaceSplitRow);
        geckoView = findViewById(R.id.geckoView);
        companionDivider = findViewById(R.id.companionDivider);
        companionPanel = findViewById(R.id.companionPanel);
        companionDraftPane = findViewById(R.id.companionDraftPane);
        companionWebPane = findViewById(R.id.companionWebPane);
        companionGeckoView = findViewById(R.id.companionGeckoView);

        tabCompanionDraft = findViewById(R.id.tabCompanionDraft);
        tabCompanionWeb = findViewById(R.id.tabCompanionWeb);
        btnCloseCompanion = findViewById(R.id.btnCloseCompanion);
        templatesContainer = findViewById(R.id.templatesContainer);
        draftEditText = findViewById(R.id.draftEditText);
        btnDraftVoice = findViewById(R.id.btnDraftVoice);
        btnDraftSend = findViewById(R.id.btnDraftSend);
        btnDraftClear = findViewById(R.id.btnDraftClear);
        btnAddTemplate = findViewById(R.id.btnAddTemplate);
        btnCompDrive = findViewById(R.id.btnCompDrive);
        btnCompActions = findViewById(R.id.btnCompActions);
        btnCompRepo = findViewById(R.id.btnCompRepo);
        btnCompReload = findViewById(R.id.btnCompReload);

        floatingDock = findViewById(R.id.floatingDock);
        dockDragHandle = findViewById(R.id.dockDragHandle);
        dockBtnDrawer = findViewById(R.id.dockBtnDrawer);
        dockBtnVoice = findViewById(R.id.dockBtnVoice);
        dockBtnSplit = findViewById(R.id.dockBtnSplit);
        btnClosePopup = findViewById(R.id.btnClosePopup);

        splashOverlay = findViewById(R.id.splashOverlay);
        splashVersion = findViewById(R.id.splashVersion);
        splashStatus = findViewById(R.id.splashStatus);

        drawerCurrentLabel = findViewById(R.id.drawerCurrentLabel);
        versionBadge = findViewById(R.id.versionBadge);
        btnBack = findViewById(R.id.btnBack);
        btnForward = findViewById(R.id.btnForward);
        btnReload = findViewById(R.id.btnReload);
        btnEditUrl = findViewById(R.id.btnEditUrl);
        btnPinCurrent = findViewById(R.id.btnPinCurrent);
        bookmarksContainer = findViewById(R.id.bookmarksContainer);
        btnToggleKeepScreen = findViewById(R.id.btnToggleKeepScreen);
        btnToggleSplit = findViewById(R.id.btnToggleSplit);
        btnDrawerVoice = findViewById(R.id.btnDrawerVoice);
        btnToggleDesktop = findViewById(R.id.btnToggleDesktop);
        btnFontScale = findViewById(R.id.btnFontScale);
        btnStartupMode = findViewById(R.id.btnStartupMode);
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate);
        btnOpenFirefox = findViewById(R.id.btnOpenFirefox);
        btnClearCache = findViewById(R.id.btnClearCache);

        // Yüzen AG kontrol kapsülü
        dockBtnDrawer.setOnClickListener(v -> drawerLayout.openDrawer(GravityCompat.START));
        dockBtnVoice.setOnClickListener(v -> startTurkishVoiceDictation(false));
        dockBtnSplit.setOnClickListener(v -> toggleCompanionPanel());
        btnClosePopup.setOnClickListener(v -> closeTopPopupSession());

        // Çekmece üst araçları
        versionBadge.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            if (cachedUpdateInfo != null && cachedUpdateInfo.optBoolean("hasUpdate", false)) {
                showUpdateAvailableDialog(cachedUpdateInfo);
            } else {
                checkUpdateInteractive();
            }
        });

        btnBack.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            if (canGoBack && activeSession != null) activeSession.goBack();
            else if (sessionStack.size() > 1) closeTopPopupSession();
        });

        btnForward.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            if (canGoForward && activeSession != null) activeSession.goForward();
        });

        btnReload.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            if (activeSession == null) return;
            if (isLoading) activeSession.stop();
            else activeSession.reload();
        });

        btnEditUrl.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            showUrlDialog();
        });

        btnPinCurrent.setOnClickListener(v -> showPinCurrentDialog());

        btnToggleKeepScreen.setOnClickListener(v -> {
            boolean next = !prefs.isKeepScreenOn();
            prefs.setKeepScreenOn(next);
            applyKeepScreenOn(next);
            refreshDrawerToggles();
            toast(next ? "Uzun görev modu: Ekran açık tutulacak." : "Ekran normal uyku moduna döndü.");
        });

        btnToggleSplit.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            toggleCompanionPanel();
        });

        btnDrawerVoice.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            startTurkishVoiceDictation(false);
        });

        btnToggleDesktop.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            toggleDesktopMode();
        });

        btnFontScale.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            showFontScaleDialog();
        });

        btnStartupMode.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            showStartupModeDialog();
        });

        btnCheckUpdate.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            checkUpdateInteractive();
        });

        btnOpenFirefox.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            openCurrentUrlInFirefox();
        });

        btnClearCache.setOnClickListener(v -> {
            drawerLayout.closeDrawer(GravityCompat.START);
            clearInternalCacheOnly();
        });

        // Çift Panel (Taslak/Komutlar + Canlı Drive/GitHub)
        tabCompanionDraft.setOnClickListener(v -> selectCompanionTab(false));
        tabCompanionWeb.setOnClickListener(v -> selectCompanionTab(true));
        btnCloseCompanion.setOnClickListener(v -> setCompanionPanelOpen(false));

        btnAddTemplate.setOnClickListener(v -> showAddTemplateDialog());
        btnDraftVoice.setOnClickListener(v -> startTurkishVoiceDictation(true));
        btnDraftSend.setOnClickListener(v -> {
            String text = draftEditText.getText() != null ? draftEditText.getText().toString().trim() : "";
            if (text.isEmpty()) {
                toast("Önce taslak alanına metin yazın veya şablon seçin.");
                return;
            }
            insertTextIntoAntigravity(text);
        });
        btnDraftClear.setOnClickListener(v -> {
            draftEditText.setText("");
            prefs.setDraftText("");
            toast("Taslak temizlendi.");
        });

        draftEditText.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                prefs.setDraftText(s != null ? s.toString() : "");
            }
        });

        btnCompDrive.setOnClickListener(v -> openInCompanionWeb(AppPrefs.DRIVE_APK_FOLDER_URL));
        btnCompActions.setOnClickListener(v -> openInCompanionWeb(AppPrefs.GITHUB_ACTIONS_URL));
        btnCompRepo.setOnClickListener(v -> openInCompanionWeb(AppPrefs.GITHUB_REPO_URL));
        btnCompReload.setOnClickListener(v -> {
            if (companionSession != null) companionSession.reload();
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void setupDraggableDock() {
        floatingDock.setTranslationY(prefs.getDockOffsetY());
        dockDragHandle.setOnTouchListener(new View.OnTouchListener() {
            private float startRawY;
            private float startTransY;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startRawY = event.getRawY();
                        startTransY = floatingDock.getTranslationY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dy = event.getRawY() - startRawY;
                        int maxOffset = Math.max(dp(120), getResources().getDisplayMetrics().heightPixels / 3);
                        float clamped = Math.max(-maxOffset, Math.min(maxOffset, startTransY + dy));
                        floatingDock.setTranslationY(clamped);
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        prefs.setDockOffsetY(floatingDock.getTranslationY());
                        return true;
                    default:
                        return false;
                }
            }
        });
    }

    private void dismissSplash() {
        if (splashDismissed || splashOverlay == null) return;
        splashDismissed = true;
        splashOverlay.animate()
            .alpha(0f)
            .setDuration(240L)
            .withEndAction(() -> splashOverlay.setVisibility(View.GONE))
            .start();
    }

    private void applyKeepScreenOn(boolean keepOn) {
        if (keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void refreshDrawerToggles() {
        boolean keepOn = prefs.isKeepScreenOn();
        btnToggleKeepScreen.setText("☀️ Ekranı Açık Tut: " + (keepOn ? "AÇIK" : "Kapalı"));
        btnToggleKeepScreen.setBackgroundResource(keepOn ? R.drawable.bg_chip_active : R.drawable.bg_chip);

        btnToggleSplit.setText("◫ Çift Panel (Taslak / Yan Sayfa): " + (companionOpen ? "AÇIK" : "Kapalı"));
        btnToggleSplit.setBackgroundResource(companionOpen ? R.drawable.bg_chip_active : R.drawable.bg_chip);
        dockBtnSplit.setTextColor(ContextCompat.getColor(this,
            companionOpen ? R.color.accent_cyan : R.color.text_primary));

        boolean desktop = prefs.isDesktopMode();
        btnToggleDesktop.setText("🖥 Masaüstü Görünümü: " + (desktop ? "AÇIK" : "Kapalı"));
        btnToggleDesktop.setBackgroundResource(desktop ? R.drawable.bg_chip_active : R.drawable.bg_chip);

        btnFontScale.setText("🔤 Yazı Boyutu: %" + prefs.getFontScalePercent());
    }

    private void renderBookmarks() {
        bookmarksContainer.removeAllViews();
        List<AppPrefs.BookmarkItem> list = prefs.getBookmarks();
        for (int i = 0; i < list.size(); i++) {
            final int index = i;
            final AppPrefs.BookmarkItem item = list.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackgroundResource(R.drawable.bg_chip);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);
            row.setPadding(dp(10), 0, dp(6), 0);

            TextView label = new TextView(this);
            label.setText(item.icon + " " + item.title);
            label.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            label.setTextSize(13f);
            label.setMaxLines(1);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            label.setLayoutParams(llp);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setOnClickListener(v -> {
                drawerLayout.closeDrawer(GravityCompat.START);
                closeAllPopups();
                if (activeSession != null) activeSession.loadUri(item.url);
            });
            if (!item.builtin) {
                label.setOnLongClickListener(v -> {
                    new AlertDialog.Builder(this)
                        .setTitle("Kısayolu Sil")
                        .setMessage("'" + item.title + "' kısayolu kaldırılsın mı?")
                        .setPositiveButton("Sil", (d, w) -> {
                            prefs.removeBookmarkAt(index);
                            renderBookmarks();
                            toast("Kısayol silindi.");
                        })
                        .setNegativeButton("İptal", null)
                        .show();
                    return true;
                });
            }
            row.addView(label);

            // Yan panelde açma kısa düğmesi (◫)
            TextView splitBtn = new TextView(this);
            splitBtn.setText("◫");
            splitBtn.setTextColor(ContextCompat.getColor(this, R.color.accent_cyan));
            splitBtn.setTextSize(16f);
            splitBtn.setGravity(Gravity.CENTER);
            splitBtn.setBackgroundResource(R.drawable.bg_toolbar_btn);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(32), dp(32));
            splitBtn.setLayoutParams(slp);
            splitBtn.setOnClickListener(v -> {
                drawerLayout.closeDrawer(GravityCompat.START);
                openInCompanionWeb(item.url);
            });
            row.addView(splitBtn);

            bookmarksContainer.addView(row);
        }
    }

    private void renderTemplates() {
        templatesContainer.removeAllViews();
        List<String> templates = prefs.getTemplates();
        for (int i = 0; i < templates.size(); i++) {
            final int index = i;
            final String tpl = templates.get(i);

            TextView chip = new TextView(this);
            chip.setText("⚡ " + tpl);
            chip.setTextColor(ContextCompat.getColor(this, R.color.text_primary));
            chip.setTextSize(12.5f);
            chip.setBackgroundResource(R.drawable.bg_chip);
            chip.setPadding(dp(12), dp(9), dp(12), dp(9));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(6);
            chip.setLayoutParams(lp);

            chip.setOnClickListener(v -> {
                String curDraft = draftEditText.getText() != null ? draftEditText.getText().toString().trim() : "";
                if (curDraft.isEmpty()) {
                    insertTextIntoAntigravity(tpl);
                } else {
                    appendTextToDraft(tpl);
                    toast("Şablon mevcut taslağa eklendi.");
                }
            });

            chip.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                    .setTitle("Hızlı Komutu Sil")
                    .setMessage("\"" + tpl + "\" şablonu silinsin mi?")
                    .setPositiveButton("Sil", (d, w) -> {
                        prefs.removeTemplateAt(index);
                        renderTemplates();
                    })
                    .setNegativeButton("İptal", null)
                    .show();
                return true;
            });

            templatesContainer.addView(chip);
        }
    }

    private void showPinCurrentDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(12), pad, dp(4));

        EditText titleInput = new EditText(this);
        titleInput.setHint("Kısayol adı (örn. Yeni Projem)");
        titleInput.setText(currentTitle != null ? currentTitle : "Projem");
        box.addView(titleInput);

        new AlertDialog.Builder(this)
            .setTitle("Mevcut Sayfayı Sabitle")
            .setMessage(UrlRules.formatCompactLabel(currentUrl, currentTitle))
            .setView(box)
            .setPositiveButton("Kaydet", (d, w) -> {
                prefs.addBookmark(titleInput.getText().toString(), currentUrl);
                renderBookmarks();
                toast("Çekmeceye sabitlendi.");
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void showAddTemplateDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(18);
        box.setPadding(pad, dp(12), pad, dp(4));

        EditText input = new EditText(this);
        input.setHint("Örn: Yeni APK oluştur ve Drive'a yükle");
        box.addView(input);

        new AlertDialog.Builder(this)
            .setTitle("Yeni Hızlı Komut Ekle")
            .setView(box)
            .setPositiveButton("Ekle", (d, w) -> {
                String txt = input.getText().toString().trim();
                if (!txt.isEmpty()) {
                    prefs.addTemplate(txt);
                    renderTemplates();
                    toast("Hızlı komut eklendi.");
                }
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void toggleCompanionPanel() {
        setCompanionPanelOpen(!companionOpen);
    }

    private void setCompanionPanelOpen(boolean open) {
        companionOpen = open;
        companionPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        companionDivider.setVisibility(open ? View.VISIBLE : View.GONE);
        updateSplitGeometry();
        if (!open) {
            // RAM tasarrufu: yan panel kapatılınca ikincil web oturumunu serbest bırak
            closeCompanionSession();
        } else if (companionWebTabActive) {
            ensureCompanionSession();
        }
        refreshDrawerToggles();
    }

    private void selectCompanionTab(boolean webTab) {
        companionWebTabActive = webTab;
        companionDraftPane.setVisibility(webTab ? View.GONE : View.VISIBLE);
        companionWebPane.setVisibility(webTab ? View.VISIBLE : View.GONE);
        tabCompanionDraft.setBackgroundResource(webTab ? R.drawable.bg_chip : R.drawable.bg_chip_active);
        tabCompanionDraft.setTextColor(ContextCompat.getColor(this,
            webTab ? R.color.text_secondary : R.color.text_primary));
        tabCompanionWeb.setBackgroundResource(webTab ? R.drawable.bg_chip_active : R.drawable.bg_chip);
        tabCompanionWeb.setTextColor(ContextCompat.getColor(this,
            webTab ? R.color.text_primary : R.color.text_secondary));

        if (webTab && companionOpen) {
            ensureCompanionSession();
        } else if (!webTab && companionSession != null) {
            companionSession.setActive(false);
        }
    }

    private void openInCompanionWeb(String url) {
        companionCurrentUrl = UrlRules.normalizeUserUrl(url);
        if (!companionOpen) {
            companionOpen = true;
            companionPanel.setVisibility(View.VISIBLE);
            companionDivider.setVisibility(View.VISIBLE);
            updateSplitGeometry();
        }
        selectCompanionTab(true);
        ensureCompanionSession();
        if (companionSession != null) {
            companionSession.loadUri(companionCurrentUrl);
        }
        refreshDrawerToggles();
    }

    private void ensureCompanionSession() {
        if (companionSession != null) {
            companionSession.setActive(true);
            return;
        }
        companionSession = createConfiguredSession(false);
        companionGeckoView.setSession(companionSession);
        companionSession.setActive(true);
        companionSession.loadUri(companionCurrentUrl);
    }

    private void closeCompanionSession() {
        if (companionSession != null) {
            try { companionGeckoView.releaseSession(); } catch (Throwable ignored) {}
            try { companionSession.close(); } catch (Throwable ignored) {}
            companionSession = null;
        }
    }

    /**
     * 10" yatay tablet ekranında yan yana %62 / %38, dikey dar ekranda alt-üst %55 / %45 bölünme sağlar.
     */
    private void updateSplitGeometry() {
        int widthPx = getResources().getDisplayMetrics().widthPixels;
        float density = getResources().getDisplayMetrics().density;
        float widthDp = widthPx / density;
        boolean landscapeWide = widthDp >= 680f;

        workspaceSplitRow.setOrientation(landscapeWide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);

        LinearLayout.LayoutParams mainLp = new LinearLayout.LayoutParams(
            landscapeWide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
            landscapeWide ? ViewGroup.LayoutParams.MATCH_PARENT : 0,
            landscapeWide ? 1.6f : 1.25f
        );
        geckoView.setLayoutParams(mainLp);

        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
            landscapeWide ? dp(1) : ViewGroup.LayoutParams.MATCH_PARENT,
            landscapeWide ? ViewGroup.LayoutParams.MATCH_PARENT : dp(1)
        );
        companionDivider.setLayoutParams(divLp);

        LinearLayout.LayoutParams compLp = new LinearLayout.LayoutParams(
            landscapeWide ? 0 : ViewGroup.LayoutParams.MATCH_PARENT,
            landscapeWide ? ViewGroup.LayoutParams.MATCH_PARENT : 0,
            landscapeWide ? 1.0f : 1.0f
        );
        companionPanel.setLayoutParams(compLp);
    }

    private void startTurkishVoiceDictation(boolean intoDraft) {
        voiceTargetIsDraft = intoDraft;
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "tr-TR");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "tr-TR");
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT,
            intoDraft ? "Taslağa eklemek için konuşun..." : "Antigravity'ye göndermek için konuşun...");
        try {
            voiceLauncher.launch(intent);
        } catch (Throwable t) {
            toast("Bu tablette yerleşik ses tanıma servisi bulunamadı.");
        }
    }

    private void appendTextToDraft(String addition) {
        String existing = draftEditText.getText() != null ? draftEditText.getText().toString() : "";
        String sep = (!existing.isEmpty() && !existing.endsWith(" ") && !existing.endsWith("\n")) ? "\n" : "";
        draftEditText.setText(existing + sep + addition);
        draftEditText.setSelection(draftEditText.getText().length());
    }

    /**
     * Metni hem panoya kopyalar hem de yerleşik WebExtension köprüsü üzerinden doğrudan
     * Antigravity sohbet giriş kutusuna aktarır.
     */
    private void insertTextIntoAntigravity(String text) {
        copyToClipboard(text);
        WebExtension.Port port = bridgePort;
        if (port != null) {
            try {
                JSONObject payload = new JSONObject();
                payload.put("action", "insertText");
                payload.put("text", text);
                port.postMessage(payload);
                return;
            } catch (Throwable ignored) {}
        }
        toast("Panoya kopyalandı — sohbet kutusuna uzun basıp yapıştırabilirsiniz.");
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Antigravity", text));
            }
        } catch (Throwable ignored) {}
    }

    private void attachBridgeToSession(@NonNull GeckoSession session) {
        GeckoEngineHolder.ensureBridgeExtension(runtime, extension -> mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                session.getWebExtensionController().setMessageDelegate(
                    extension,
                    new WebExtension.MessageDelegate() {
                        @Override
                        public void onConnect(@NonNull WebExtension.Port port) {
                            bridgePort = port;
                            port.setDelegate(new WebExtension.PortDelegate() {
                                @Override
                                public void onPortMessage(@NonNull Object message, @NonNull WebExtension.Port p) {
                                    if (message instanceof JSONObject) {
                                        JSONObject obj = (JSONObject) message;
                                        if ("insertResult".equals(obj.optString("action"))) {
                                            boolean ok = obj.optBoolean("ok", false);
                                            mainHandler.post(() -> toast(ok
                                                ? "Sohbet kutusuna aktarıldı!"
                                                : "Panoya kopyalandı — sohbet kutusuna yapıştırabilirsiniz."));
                                        }
                                    }
                                }

                                @Override
                                public void onDisconnect(@NonNull WebExtension.Port p) {
                                    if (bridgePort == p) bridgePort = null;
                                }
                            });
                        }
                    },
                    GeckoEngineHolder.BRIDGE_NATIVE_APP
                );
            } catch (Throwable ignored) {}
        }));
    }

    private void setupBackNavigation() {
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    drawerLayout.closeDrawer(GravityCompat.START);
                } else if (companionOpen) {
                    setCompanionPanelOpen(false);
                } else if (canGoBack && activeSession != null) {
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
        return (s.startsWith("https://") || s.startsWith("http://")) ? s : null;
    }

    private GeckoSession createConfiguredSession(boolean isPrimary) {
        return createConfiguredSession(isPrimary, true);
    }

    private GeckoSession createConfiguredSession(boolean isPrimary, boolean openNow) {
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
        attachDelegates(session, isPrimary);
        if (openNow) {
            session.open(runtime);
        }
        return session;
    }

    private boolean tryOpenInGoogleDriveApp(@Nullable String url) {
        if (url == null || !UrlRules.isGoogleDriveFileUrl(url)) return false;
        try {
            PackageManager pm = getPackageManager();
            pm.getPackageInfo("com.google.android.apps.docs", 0);
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.setPackage("com.google.android.apps.docs");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void pushAndActivateSession(@NonNull GeckoSession session) {
        if (activeSession != null) activeSession.setActive(false);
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
        btnReload.setText(isLoading ? "✕ Durdur" : "↻ Yenile");
    }

    private void updateCurrentLabel() {
        drawerCurrentLabel.setText(UrlRules.formatCompactLabel(currentUrl, currentTitle));
    }

    private void attachDelegates(@NonNull GeckoSession session, boolean isPrimary) {
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public void onLocationChange(
                @NonNull GeckoSession s,
                @Nullable String url,
                @NonNull List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                @NonNull Boolean hasUserGesture
            ) {
                if (url == null) return;
                if (isPrimary && s == activeSession) {
                    currentUrl = url;
                    prefs.setLastVisitedUrl(url);
                    updateCurrentLabel();
                } else if (!isPrimary && s == companionSession) {
                    companionCurrentUrl = url;
                }
            }

            @Override
            public void onCanGoBack(@NonNull GeckoSession s, boolean value) {
                if (isPrimary && s == activeSession) {
                    canGoBack = value;
                    updateNavButtons();
                }
            }

            @Override
            public void onCanGoForward(@NonNull GeckoSession s, boolean value) {
                if (isPrimary && s == activeSession) {
                    canGoForward = value;
                    updateNavButtons();
                }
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
                if (isPrimary && request.isDirectNavigation && tryOpenInGoogleDriveApp(uri)) {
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
                if (!isPrimary) {
                    if (uri != null && !uri.isEmpty()) s.loadUri(uri);
                    return GeckoResult.fromValue(null);
                }
                // Google Drive dosya bağlantısıysa doğrudan yerel Google Drive uygulamasında aç
                if (tryOpenInGoogleDriveApp(uri)) {
                    return GeckoResult.fromValue(null);
                }
                // KRİTİK: GeckoView, onNewSession'dan dönen GeckoSession'ın AÇILMAMIŞ olmasını zorunlu kılar;
                // open(runtime, newSessionId) çağrısını GeckoView kendisi yapar.
                GeckoSession popup = createConfiguredSession(true, false);
                pushAndActivateSession(popup);
                return GeckoResult.fromValue(popup);
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(@NonNull GeckoSession s, @NonNull String url) {
                if (!isPrimary || s != activeSession) return;
                isLoading = true;
                loadProgress.setVisibility(View.VISIBLE);
                loadProgress.setProgress(15);
                updateNavButtons();
            }

            @Override
            public void onProgressChange(@NonNull GeckoSession s, int progress) {
                if (!isPrimary || s != activeSession) return;
                loadProgress.setVisibility(progress >= 100 ? View.GONE : View.VISIBLE);
                loadProgress.setProgress(Math.max(5, Math.min(100, progress)));
                if (progress >= 85) dismissSplash();
            }

            @Override
            public void onPageStop(@NonNull GeckoSession s, boolean success) {
                if (!isPrimary || s != activeSession) return;
                isLoading = false;
                loadProgress.setVisibility(View.GONE);
                updateNavButtons();
                dismissSplash();
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(@NonNull GeckoSession s, @Nullable String title) {
                if (!isPrimary || s != activeSession) return;
                currentTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "Antigravity";
                updateCurrentLabel();
            }

            @Override
            public void onCloseRequest(@NonNull GeckoSession s) {
                if (isPrimary && s == activeSession && sessionStack.size() > 1) {
                    closeTopPopupSession();
                }
            }

            @Override
            public void onFullScreen(@NonNull GeckoSession s, boolean fullScreen) {
                if (fullScreen) {
                    getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                    floatingDock.setVisibility(View.GONE);
                } else {
                    getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                    floatingDock.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onExternalResponse(@NonNull GeckoSession s, @NonNull WebResponse response) {
                handleExternalDownload(response);
            }

            @Override
            public void onCrash(@NonNull GeckoSession s) {
                recoverSession(s, isPrimary);
            }

            @Override
            public void onKill(@NonNull GeckoSession s) {
                recoverSession(s, isPrimary);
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

    private void recoverSession(@NonNull GeckoSession crashed, boolean isPrimary) {
        if (isFinishing() || isDestroyed()) return;
        mainHandler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            try {
                crashed.open(runtime);
                String target = isPrimary
                    ? ((currentUrl != null && !currentUrl.isEmpty()) ? currentUrl : UrlRules.DEFAULT_HOME_URL)
                    : companionCurrentUrl;
                crashed.loadUri(target);
                if (isPrimary) toast("Oturum bellekten yeniden yüklendi.");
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
                copyToClipboard(currentUrl);
                toast("Adres panoya kopyalandı.");
            })
            .setNegativeButton("İptal", null)
            .show();
    }

    private void showStartupModeDialog() {
        String[] labels = new String[] {
            "Antigravity Ana Sayfa (antigravity.google.com/remote)",
            "Kayıtlı Proje Kısayolu (apk-fabrika)",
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
        refreshDrawerToggles();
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
                refreshDrawerToggles();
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
                    dockBtnDrawer.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald));
                    btnCheckUpdate.setText("⬆️ Yeni Sürüm Hazır: v" + latest);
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
