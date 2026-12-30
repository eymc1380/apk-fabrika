(function () {
  'use strict';

  var Native = window.LockNative || null;
  var Logic = window.LockLogic;

  var state = {
    status: null,
    apps: [],
    icons: {},
    iconsRequested: {},
    profiles: [],
    logs: [],
    intruderPhotos: [],
    activeTab: 'tab-home',
    appFilterTab: 'all',
    searchQuery: '',
    includeHiddenSystem: false,
    updateInfo: null,
    updateCheckDoneOnce: false
  };

  function $(id) {
    return document.getElementById(id);
  }

  function safeParse(raw, fallback) {
    if (typeof raw !== 'string') return raw || fallback;
    try {
      return JSON.parse(raw);
    } catch (e) {
      return fallback;
    }
  }

  function escHtml(s) {
    return String(s || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  var toastTimer = null;
  function showToast(msg) {
    var el = $('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      el.classList.remove('show');
    }, 2600);
  }

  // ---------- Native Callback Köprüleri ----------

  window.onNativeStatusUpdated = function (jsonStr) {
    var st = safeParse(jsonStr, null);
    if (!st) return;
    state.status = st;
    renderStatus();
    if (state.apps.length > 0) {
      // Kilitli durumları senkronize tutmak için listeyi gerekirse yeniden çek
      renderApps();
    }
  };

  window.onNativeAppsLoaded = function (jsonStr) {
    var list = safeParse(jsonStr, []);
    state.apps = Array.isArray(list) ? list : [];
    renderApps();
  };

  window.onNativeIconsLoaded = function (jsonStr) {
    var map = safeParse(jsonStr, {});
    var keys = Object.keys(map || {});
    for (var i = 0; i < keys.length; i++) {
      var pkg = keys[i];
      state.icons[pkg] = map[pkg];
      var img = document.querySelector('img[data-icon-pkg="' + CSS.escape(pkg) + '"]');
      if (img) {
        img.src = map[pkg];
        img.style.display = 'block';
        if (img.nextElementSibling) img.nextElementSibling.style.display = 'none';
      }
    }
  };

  window.onNativeIntruderPhotosLoaded = function (jsonStr) {
    state.intruderPhotos = safeParse(jsonStr, []);
    renderIntruderGallery();
  };

  window.onNativeUpdateCheckResult = function (jsonStr) {
    var res = safeParse(jsonStr, {});
    state.updateInfo = res;
    var statusEl = $('updateStatusText');
    var btnInstall = $('btnInstallUpdate');
    if (!res.ok) {
      if (statusEl) statusEl.textContent = res.error || 'Güncelleme kontrol edilemedi.';
      if (btnInstall) btnInstall.style.display = 'none';
      return;
    }
    if (res.hasUpdate) {
      var mb = res.sizeBytes ? (' (' + (res.sizeBytes / (1024 * 1024)).toFixed(1) + ' MB)') : '';
      if (statusEl) {
        statusEl.textContent = 'Yeni sürüm hazır: v' + res.latestVersion + mb + ' — tek tıkla tarayıcısız güncelleyin.';
      }
      if (btnInstall) {
        btnInstall.style.display = 'inline-flex';
        btnInstall.textContent = res.cachedApkReady ? '📦 Hazır APK\'yı Kur' : '⬇️ v' + res.latestVersion + ' İndir ve Kur';
      }
    } else {
      if (statusEl) statusEl.textContent = 'En güncel sürümü (v' + res.currentVersion + ') kullanıyorsunuz.';
      if (btnInstall) btnInstall.style.display = 'none';
    }
  };

  window.onNativeUpdateProgress = function (jsonStr) {
    var p = safeParse(jsonStr, {});
    var wrap = $('updateProgressWrap');
    var fill = $('updateProgressFill');
    var lbl = $('updateProgressLabel');
    if (wrap) wrap.style.display = 'block';
    if (fill) fill.style.width = (p.pct || 0) + '%';
    if (lbl) lbl.textContent = (p.status || 'İndiriliyor...') + ' %' + (p.pct || 0);
  };

  window.onNativeUpdateDownloadResult = function (jsonStr) {
    var res = safeParse(jsonStr, {});
    var wrap = $('updateProgressWrap');
    if (wrap) wrap.style.display = 'none';
    if (res.needsPermission) {
      showToast('APK hazır! Bilinmeyen kaynak kurulum iznini açın.');
      if (Native) Native.openUnknownSourcesSettings();
      if ($('btnInstallUpdate')) {
        $('btnInstallUpdate').style.display = 'inline-flex';
        $('btnInstallUpdate').textContent = '📦 İndirilen APK\'yı Kur';
      }
      return;
    }
    if (!res.ok) {
      showToast(res.error || 'Güncelleme başarısız oldu.');
      return;
    }
    showToast(res.message || 'Paket yükleyici açıldı.');
  };

  window.handleNativeBack = function () {
    // Açık modal varsa kapat
    var modals = ['pinModal', 'patternModal', 'recoveryModal'];
    for (var i = 0; i < modals.length; i++) {
      var m = $(modals[i]);
      if (m && m.classList.contains('open')) {
        m.classList.remove('open');
        return 'true';
      }
    }
    if (state.activeTab !== 'tab-home') {
      switchTab('tab-home');
      return 'true';
    }
    return 'false';
  };

  // ---------- Başlangıç ve Durum Yükleme ----------

  function refreshAll() {
    if (Native) {
      state.status = safeParse(Native.getStatus(), null);
      state.profiles = safeParse(Native.getProfiles(), []);
      state.logs = safeParse(Native.getAuditLogs(), []);
      renderStatus();
      renderCustomProfiles();
      renderAuditLogs();
      Native.loadInstalledAppsAsync();
      Native.loadIntruderPhotosAsync();
    } else {
      // Tarayıcı önizleme fallback verisi
      state.status = {
        setupComplete: true,
        hasPin: true,
        hasPattern: false,
        hasRecovery: true,
        recoveryQuestion: 'İlk okulunuzun adı nedir?',
        biometricAvailable: true,
        biometricStatusText: 'Parmak izi hazır ve aktif',
        overlayGranted: true,
        usageStatsGranted: true,
        accessibilityActive: true,
        batteryIgnored: true,
        cameraGranted: false,
        notifGranted: true,
        lockedCount: 2,
        installerCount: 2,
        installerPackages: ['com.samsung.android.packageinstaller', 'com.google.android.packageinstaller'],
        installersLocked: true,
        settingsLocked: true,
        playStoreLocked: false,
        galaxyStoreLocked: false,
        versionName: '1.0.0',
        settings: {
          protectionEnabled: true,
          authMode: 'pin',
          biometricEnabled: true,
          autoBiometric: true,
          relockMode: 'immediate',
          scrambleKeypad: false,
          hidePatternPath: false,
          fakeCrashEnabled: false,
          intruderSelfieEnabled: false,
          autoLockNewApp: false,
          alertNewApp: true,
          protectSelf: true,
          vibrateFeedback: true,
          scheduleEnabled: false,
          scheduleStart: '09:00',
          scheduleEnd: '18:00'
        }
      };
      state.apps = [
        { pkg: 'com.samsung.android.packageinstaller', name: 'Paket yükleyici', isSystem: true, isUserApp: false, hasLauncher: false, isInstaller: true, isSettings: false, isImportantSystem: true, category: 'installer', locked: true },
        { pkg: 'com.android.settings', name: 'Ayarlar', isSystem: true, isUserApp: false, hasLauncher: true, isInstaller: false, isSettings: true, isImportantSystem: true, category: 'installer', locked: true },
        { pkg: 'com.whatsapp', name: 'WhatsApp', isSystem: false, isUserApp: true, hasLauncher: true, isInstaller: false, isSettings: false, isImportantSystem: false, category: 'social', locked: false }
      ];
      renderStatus();
      renderApps();
      renderCustomProfiles();
      renderAuditLogs();
    }

    // Açılışta yalnızca 1 kez sessiz güncelleme kontrolü
    if (Native && !state.updateCheckDoneOnce) {
      state.updateCheckDoneOnce = true;
      setTimeout(function () {
        if (!document.hidden && Native) Native.checkForUpdateAsync();
      }, 2200);
    }
  }

  function renderStatus() {
    var st = state.status;
    if (!st) return;
    var s = st.settings || {};

    // Sürüm rozetleri
    var ver = 'v' + (st.versionName || '1.0.0');
    if ($('versionBadge')) $('versionBadge').textContent = ver;
    if ($('updateCurVer')) $('updateCurVer').textContent = ver;

    // İlk kurulum sihirbazı kontrolü
    var setupModal = $('setupModal');
    if (setupModal) {
      if (!st.setupComplete) {
        setupModal.classList.add('open');
      } else {
        setupModal.classList.remove('open');
      }
    }

    // Güvenlik skoru & Hero kart
    var sc = Logic.computeSecurityScore(st);
    var orb = $('heroOrb');
    if (orb) {
      orb.className = 'shield-orb' + (sc.tone === 'warn' ? ' warn' : sc.tone === 'danger' ? ' danger' : '');
      orb.textContent = sc.tone === 'danger' ? '⚠️' : '🛡️';
    }
    if ($('heroTitle')) $('heroTitle').textContent = sc.label;
    if ($('scoreBarFill')) $('scoreBarFill').style.width = sc.score + '%';
    if ($('statLockedCount')) $('statLockedCount').textContent = String(st.lockedCount || 0);
    if ($('statScore')) $('statScore').textContent = sc.score + '%';

    var engineLabel = st.accessibilityActive ? 'Turbo 0ms' : (st.usageStatsGranted ? 'Uyumlu' : 'İzin Yok');
    if ($('statEngine')) $('statEngine').textContent = engineLabel;
    if ($('topbarEngineSub')) {
      $('topbarEngineSub').textContent = (s.protectionEnabled ? 'Aktif' : 'Duraklatıldı') + ' • ' + engineLabel;
    }

    if ($('heroSub')) {
      if (!s.protectionEnabled) {
        $('heroSub').textContent = 'Koruma duraklatıldı. Sağdaki anahtarla hemen etkinleştirin.';
      } else if (!st.overlayGranted || (!st.accessibilityActive && !st.usageStatsGranted)) {
        $('heroSub').textContent = 'Kilidin çalışması için aşağıdaki Üstte Gösterme + Motor iznini açın.';
      } else {
        $('heroSub').textContent = (st.biometricAvailable ? 'Parmak izi hazır • ' : '') + (st.lockedCount || 0) + ' uygulama korunuyor.';
      }
    }

    if ($('masterProtectionToggle')) $('masterProtectionToggle').checked = !!s.protectionEnabled;

    // Yükleyici & Kurcalama Kalkanı
    var instBadge = $('installerShieldBadge');
    if (instBadge) {
      if (st.installersLocked) {
        instBadge.textContent = 'Korunuyor';
        instBadge.className = 'badge badge-ok';
      } else {
        instBadge.textContent = 'Kapalı';
        instBadge.className = 'badge badge-warn';
      }
    }
    var instText = $('installerPackagesText');
    if (instText) {
      var pkgs = Array.isArray(st.installerPackages) ? st.installerPackages : [];
      instText.textContent = pkgs.length > 0
        ? ('Tespit edilen: ' + pkgs.join(', '))
        : 'Sistem paket yükleyicisi kilitlenerek izinsiz APK kurulumu engellenir.';
    }
    if ($('toggleInstallerShield')) $('toggleInstallerShield').checked = !!st.installersLocked;
    if ($('toggleSettingsLock')) $('toggleSettingsLock').checked = !!st.settingsLocked;
    if ($('toggleStoresLock')) $('toggleStoresLock').checked = !!(st.playStoreLocked || st.galaxyStoreLocked);

    // İzin rozetleri
    setBadge('badgeBio', st.biometricAvailable ? 'Hazır' : 'Yok', st.biometricAvailable ? 'badge-ok' : 'badge-warn');
    if ($('bioStatusSub')) $('bioStatusSub').textContent = st.biometricStatusText || '';

    setBadge('badgeOverlay', st.overlayGranted ? 'Verildi' : 'Gerekli', st.overlayGranted ? 'badge-ok' : 'badge-danger');
    setBadge('badgeUsage', st.usageStatsGranted ? 'Aktif' : 'Kapalı', st.usageStatsGranted ? 'badge-ok' : 'badge-warn');
    setBadge('badgeAcc', st.accessibilityActive ? 'Turbo Aktif' : 'Kapalı', st.accessibilityActive ? 'badge-ok' : 'badge-sys');
    setBadge('badgeCam', st.cameraGranted ? 'İzinli' : 'İsteğe Bağlı', st.cameraGranted ? 'badge-ok' : 'badge-sys');

    // Ayarlar kontrollerini senkronize et
    syncChecked('setBiometric', s.biometricEnabled !== false);
    syncChecked('setAutoBio', s.autoBiometric !== false);
    syncValue('setAuthMode', s.authMode || 'pin');
    syncValue('setRelockMode', s.relockMode || 'immediate');
    syncChecked('setScramble', !!s.scrambleKeypad);
    syncChecked('setHidePattern', !!s.hidePatternPath);
    syncChecked('setFakeCrash', !!s.fakeCrashEnabled);
    syncChecked('setIntruderSelfie', !!s.intruderSelfieEnabled);
    syncChecked('setAutoLockNew', !!s.autoLockNewApp);
    syncChecked('setAlertNewApp', s.alertNewApp !== false);
    syncChecked('setProtectSelf', s.protectSelf !== false);
    syncChecked('setVibrate', s.vibrateFeedback !== false);
    syncChecked('toggleSchedule', !!s.scheduleEnabled);
    syncChecked('toggleWeekdaySchedule', s.weekdayScheduleEnabled !== false);
    syncValue('weekdayStart', s.weekdayStart || s.scheduleStart || '09:00');
    syncValue('weekdayEnd', s.weekdayEnd || s.scheduleEnd || '18:00');
    syncChecked('toggleWeekendSchedule', s.weekendScheduleEnabled !== false);
    syncValue('weekendStart', s.weekendStart || '10:00');
    syncValue('weekendEnd', s.weekendEnd || '22:00');
  }

  function setBadge(id, text, cls) {
    var el = $(id);
    if (!el) return;
    el.textContent = text;
    el.className = 'badge ' + cls;
  }

  function syncChecked(id, val) {
    var el = $(id);
    if (el) el.checked = !!val;
  }

  function syncValue(id, val) {
    var el = $(id);
    if (el && val !== undefined) el.value = val;
  }

  // ---------- Uygulamalar Listesi ----------

  function renderApps() {
    var container = $('appsListContainer');
    if (!container) return;

    var filtered = Logic.filterApps(state.apps, {
      query: state.searchQuery,
      tab: state.appFilterTab,
      includeHiddenSystem: state.includeHiddenSystem
    });

    var lockedTotal = state.apps.filter(function (a) { return a.locked; }).length;
    if ($('appsCountBadge')) {
      $('appsCountBadge').textContent = filtered.length + ' / ' + state.apps.length + ' (' + lockedTotal + ' kilitli)';
    }

    if (filtered.length === 0) {
      container.innerHTML = '<div class="empty-state">Bu filtreye uygun uygulama bulunamadı. Aradığınız sistem uygulaması görünmüyorsa yukarıdaki "Tüm gizli sistem paketlerini de göster" seçeneğini açın.</div>';
      return;
    }

    var html = [];
    var needIcons = [];
    // Performans için ilk 160 öğeyi hemen çiz (arama yapılınca zaten daralır)
    var limit = Math.min(filtered.length, 180);
    for (var i = 0; i < limit; i++) {
      var app = filtered[i];
      var iconSrc = state.icons[app.pkg] || '';
      if (!iconSrc && !state.iconsRequested[app.pkg] && needIcons.length < 40) {
        needIcons.push(app.pkg);
        state.iconsRequested[app.pkg] = true;
      }

      var tagHtml = '';
      if (app.isInstaller) {
        tagHtml = '<span class="badge badge-danger">Yükleyici</span>';
      } else if (app.isSettings) {
        tagHtml = '<span class="badge badge-warn">Ayarlar</span>';
      } else if (app.isSystem) {
        tagHtml = '<span class="badge badge-sys">Sistem</span>';
      } else {
        tagHtml = '<span class="badge badge-cyan">Yüklenen</span>';
      }

      var initial = escHtml((app.name || app.pkg).charAt(0).toUpperCase());
      html.push(
        '<div class="app-row">' +
          '<div class="app-icon-box">' +
            '<img data-icon-pkg="' + escHtml(app.pkg) + '" src="' + escHtml(iconSrc) + '" style="display:' + (iconSrc ? 'block' : 'none') + ';" alt="" />' +
            '<span style="display:' + (iconSrc ? 'none' : 'inline') + ';">' + initial + '</span>' +
          '</div>' +
          '<div class="app-meta">' +
            '<div class="app-name">' + escHtml(app.name) + tagHtml + '</div>' +
            '<div class="app-pkg">' + escHtml(app.pkg) + '</div>' +
          '</div>' +
          '<label class="switch">' +
            '<input type="checkbox" data-app-pkg="' + escHtml(app.pkg) + '"' + (app.locked ? ' checked' : '') + ' />' +
            '<span class="slider"></span>' +
          '</label>' +
        '</div>'
      );
    }

    if (filtered.length > limit) {
      html.push('<div class="empty-state">Toplam ' + filtered.length + ' uygulamadan ilk ' + limit + ' tanesi gösteriliyor. Daha spesifik sonuç için yukarıdan arama yapın.</div>');
    }

    container.innerHTML = html.join('');

    if (Native && needIcons.length > 0) {
      Native.loadAppIconsBatchAsync(JSON.stringify(needIcons));
    }
  }

  // ---------- Profiller, Günlük ve İzinsiz Giriş ----------

  function renderCustomProfiles() {
    var wrap = $('customProfilesList');
    if (!wrap) return;
    if (!state.profiles || state.profiles.length === 0) {
      wrap.innerHTML = '';
      return;
    }
    var html = [];
    for (var i = 0; i < state.profiles.length; i++) {
      var p = state.profiles[i];
      html.push(
        '<div class="row-item">' +
          '<div class="row-main">' +
            '<div class="row-title">⭐ ' + escHtml(p.name) + '</div>' +
            '<div class="row-sub">' + (p.packages ? p.packages.length : 0) + ' kilitli uygulama</div>' +
          '</div>' +
          '<div style="display:flex;gap:6px;">' +
            '<button class="btn btn-sm btn-cyan" data-apply-profile="' + i + '" type="button">Uygula</button>' +
            '<button class="btn btn-sm btn-danger" data-del-profile="' + i + '" type="button">Sil</button>' +
          '</div>' +
        '</div>'
      );
    }
    wrap.innerHTML = html.join('');
  }

  function renderAuditLogs() {
    var el = $('auditLogList');
    if (!el) return;
    if (!state.logs || state.logs.length === 0) {
      el.innerHTML = '<div class="empty-state">Henüz kilit etkinliği kaydedilmedi.</div>';
      return;
    }
    var methodNames = { biometric: 'Parmak İzi', pin: 'PIN', pattern: 'Desen', recovery: 'Kurtarma' };
    var html = [];
    var max = Math.min(state.logs.length, 40);
    for (var i = 0; i < max; i++) {
      var log = state.logs[i];
      var ok = !!log.success;
      var m = methodNames[log.method] || log.method || 'PIN';
      html.push(
        '<div class="row-item">' +
          '<div class="row-main">' +
            '<div class="row-title">' + escHtml(log.appName || log.pkg) +
              '<span class="badge ' + (ok ? 'badge-ok' : 'badge-danger') + '">' + (ok ? 'Açıldı' : 'Hatalı') + '</span>' +
            '</div>' +
            '<div class="row-sub">' + escHtml(m) + ' • ' + escHtml(Logic.formatRelativeTime(log.ts)) + (log.photo ? ' • 📸 Fotoğraf çekildi' : '') + '</div>' +
          '</div>' +
        '</div>'
      );
    }
    el.innerHTML = html.join('');
  }

  function renderIntruderGallery() {
    var el = $('intruderGallery');
    if (!el) return;
    if (!state.intruderPhotos || state.intruderPhotos.length === 0) {
      el.className = 'empty-state';
      el.innerHTML = 'Kayıtlı izinsiz giriş fotoğrafı yok.';
      return;
    }
    el.className = 'intruder-grid';
    el.innerHTML = state.intruderPhotos.map(function (ph) {
      return '<div class="intruder-thumb">' +
        '<img src="' + escHtml(ph.dataUrl) + '" alt="İzinsiz giriş" />' +
        '<span>' + escHtml(Logic.formatRelativeTime(ph.ts)) + '</span>' +
      '</div>';
    }).join('');
  }

  // ---------- Sekme Geçişi ----------

  function switchTab(targetId) {
    state.activeTab = targetId;
    var panels = document.querySelectorAll('.tab-panel');
    for (var i = 0; i < panels.length; i++) {
      panels[i].classList.toggle('active', panels[i].id === targetId);
    }
    var navs = document.querySelectorAll('.nav-btn');
    for (var j = 0; j < navs.length; j++) {
      navs[j].classList.toggle('active', navs[j].getAttribute('data-target') === targetId);
    }
    window.scrollTo(0, 0);
    if (targetId === 'tab-profiles' && Native) {
      state.logs = safeParse(Native.getAuditLogs(), []);
      renderAuditLogs();
      Native.loadIntruderPhotosAsync();
    }
  }

  // ---------- Ayar Güncelleme Yardımcısı ----------

  function patchSettings(obj) {
    if (Native) {
      Native.updateSettings(JSON.stringify(obj));
    } else if (state.status && state.status.settings) {
      Object.assign(state.status.settings, obj);
      renderStatus();
    }
  }

  function applyLockedPackagesSet(pkgList, label) {
    var set = {};
    for (var i = 0; i < pkgList.length; i++) set[pkgList[i]] = true;
    for (var j = 0; j < state.apps.length; j++) {
      state.apps[j].locked = !!set[state.apps[j].pkg];
    }
    if (Native) {
      Native.setLockedAppsBatch(JSON.stringify(pkgList));
    }
    renderApps();
    showToast(label + ' (' + pkgList.length + ' uygulama kilitlendi)');
  }

  // ---------- İnteraktif 3x3 Desen Canvas Çizici ----------

  var patternStep = 1;
  var firstDrawnPattern = '';
  var patSelected = [];
  var patDrawing = false;
  var patTouch = null;

  function initPatternCanvas() {
    var canvas = $('patternCanvas');
    if (!canvas) return;
    var ctx = canvas.getContext('2d');
    var nodes = [];
    var pad = 42;
    var step = (240 - pad * 2) / 2;
    for (var r = 0; r < 3; r++) {
      for (var c = 0; c < 3; c++) {
        nodes.push({ x: pad + c * step, y: pad + r * step });
      }
    }

    function draw() {
      ctx.clearRect(0, 0, 240, 240);
      if (patSelected.length > 0) {
        ctx.strokeStyle = '#22d3ee';
        ctx.lineWidth = 4;
        ctx.lineCap = 'round';
        ctx.beginPath();
        for (var i = 0; i < patSelected.length; i++) {
          var p = nodes[patSelected[i]];
          if (i === 0) ctx.moveTo(p.x, p.y);
          else ctx.lineTo(p.x, p.y);
        }
        if (patDrawing && patTouch) {
          ctx.lineTo(patTouch.x, patTouch.y);
        }
        ctx.stroke();
      }
      for (var n = 0; n < 9; n++) {
        var active = patSelected.indexOf(n) !== -1;
        ctx.beginPath();
        ctx.arc(nodes[n].x, nodes[n].y, active ? 18 : 13, 0, Math.PI * 2);
        ctx.strokeStyle = active ? '#22d3ee' : '#334155';
        ctx.lineWidth = 2;
        ctx.stroke();

        ctx.beginPath();
        ctx.arc(nodes[n].x, nodes[n].y, active ? 7 : 5, 0, Math.PI * 2);
        ctx.fillStyle = active ? '#6366f1' : '#64748b';
        ctx.fill();
      }
    }

    function getPos(ev) {
      var rect = canvas.getBoundingClientRect();
      var pt = ev.touches && ev.touches[0] ? ev.touches[0] : ev;
      return {
        x: (pt.clientX - rect.left) * (240 / rect.width),
        y: (pt.clientY - rect.top) * (240 / rect.height)
      };
    }

    function checkHit(pos) {
      for (var i = 0; i < 9; i++) {
        if (patSelected.indexOf(i) !== -1) continue;
        var dx = pos.x - nodes[i].x;
        var dy = pos.y - nodes[i].y;
        if (dx * dx + dy * dy <= 26 * 26) {
          patSelected.push(i);
          break;
        }
      }
    }

    function onStart(ev) {
      ev.preventDefault();
      patSelected = [];
      patDrawing = true;
      patTouch = getPos(ev);
      checkHit(patTouch);
      draw();
    }

    function onMove(ev) {
      if (!patDrawing) return;
      ev.preventDefault();
      patTouch = getPos(ev);
      checkHit(patTouch);
      draw();
    }

    function onEnd() {
      if (!patDrawing) return;
      patDrawing = false;
      patTouch = null;
      draw();
      var csv = patSelected.join('-');
      var check = Logic.validatePattern(csv);
      if (!check.ok) {
        $('patternModalErr').textContent = check.error;
        patSelected = [];
        draw();
        return;
      }
      if (patternStep === 1) {
        firstDrawnPattern = check.value;
        patternStep = 2;
        patSelected = [];
        draw();
        $('patternModalHint').textContent = 'Doğrulamak için aynı deseni tekrar çizin.';
        $('patternModalErr').textContent = '';
      } else {
        if (check.value !== firstDrawnPattern) {
          $('patternModalErr').textContent = 'Desenler eşleşmedi, baştan çizin.';
          patternStep = 1;
          firstDrawnPattern = '';
          patSelected = [];
          draw();
          $('patternModalHint').textContent = 'En az 4 noktayı parmağınızla birleştirin.';
          return;
        }
        if (Native) {
          var res = safeParse(Native.updatePattern(check.value), {});
          if (!res.ok) {
            $('patternModalErr').textContent = res.error || 'Desen kaydedilemedi.';
            return;
          }
        }
        $('patternModal').classList.remove('open');
        showToast('3×3 Desen kilidi kaydedildi!');
        refreshAll();
      }
    }

    canvas.addEventListener('touchstart', onStart, { passive: false });
    canvas.addEventListener('touchmove', onMove, { passive: false });
    canvas.addEventListener('touchend', onEnd);
    canvas.addEventListener('mousedown', onStart);
    canvas.addEventListener('mousemove', onMove);
    window.addEventListener('mouseup', onEnd);

    window.resetPatternDrawer = function () {
      patternStep = 1;
      firstDrawnPattern = '';
      patSelected = [];
      patDrawing = false;
      $('patternModalHint').textContent = 'En az 4 noktayı parmağınızla birleştirin.';
      $('patternModalErr').textContent = '';
      draw();
    };
    draw();
  }

  // ---------- Olay Dinleyicileri ----------

  function bindEvents() {
    // Alt menü
    var navBtns = document.querySelectorAll('.nav-btn');
    for (var i = 0; i < navBtns.length; i++) {
      navBtns[i].addEventListener('click', function () {
        switchTab(this.getAttribute('data-target'));
      });
    }

    // Üst "Şimdi Kilitle"
    $('btnQuickRelock').addEventListener('click', function () {
      if (Native) Native.relockAllNow();
      showToast('Tüm açık uygulama oturumları hemen kilitlendi!');
    });

    // Ana koruma anahtarı
    $('masterProtectionToggle').addEventListener('change', function () {
      patchSettings({ protectionEnabled: this.checked });
      showToast(this.checked ? 'Koruma kalkanı etkinleştirildi' : 'Koruma duraklatıldı');
    });

    $('btnTestLock').addEventListener('click', function () {
      if (Native) Native.testLockScreen();
      else showToast('Native test kilit ekranı Android cihazda açılır.');
    });

    $('btnGoApps').addEventListener('click', function () {
      switchTab('tab-apps');
    });

    // Yükleyici & Kurcalama Kalkanı anahtarları
    $('toggleInstallerShield').addEventListener('change', function () {
      var on = this.checked;
      if (Native) {
        Native.toggleInstallerShield(on, false, false);
        Native.loadInstalledAppsAsync();
      }
      showToast(on ? 'Uygulama Yükleyici (APK) parmak iziyle kilitlendi!' : 'Uygulama Yükleyici kilidi kaldırıldı');
    });

    $('toggleSettingsLock').addEventListener('change', function () {
      var on = this.checked;
      if (Native) {
        Native.toggleAppLock('com.android.settings', on);
        Native.loadInstalledAppsAsync();
        state.status = safeParse(Native.getStatus(), state.status);
        renderStatus();
      }
      showToast(on ? 'Ayarlar uygulaması kilitlendi (kaldırma koruması)' : 'Ayarlar kilidi kaldırıldı');
    });

    $('toggleStoresLock').addEventListener('change', function () {
      var on = this.checked;
      if (Native) {
        Native.toggleAppLock('com.android.vending', on);
        Native.toggleAppLock('com.sec.android.app.samsungapps', on);
        Native.loadInstalledAppsAsync();
        state.status = safeParse(Native.getStatus(), state.status);
        renderStatus();
      }
      showToast(on ? 'Play Store & Galaxy Store kilitlendi' : 'Mağaza kilidi kaldırıldı');
    });

    // İzin butonları
    $('btnRefreshStatus').addEventListener('click', function () {
      refreshAll();
      showToast('Durum ve uygulama listesi yenilendi');
    });
    $('btnPermOverlay').addEventListener('click', function () { if (Native) Native.openOverlaySettings(); });
    $('btnPermUsage').addEventListener('click', function () { if (Native) Native.openUsageStatsSettings(); });
    $('btnPermAcc').addEventListener('click', function () { if (Native) Native.openAccessibilitySettings(); });
    $('btnOpenAppInfo').addEventListener('click', function () { if (Native) Native.openAppInfoSettings(); });
    $('btnPermBattery').addEventListener('click', function () { if (Native) Native.openBatterySettings(); });

    // Uygulama arama & filtre çipleri
    $('appSearchInput').addEventListener('input', function () {
      state.searchQuery = this.value || '';
      renderApps();
    });

    $('appFilterChips').addEventListener('click', function (ev) {
      var btn = ev.target.closest('.chip');
      if (!btn) return;
      state.appFilterTab = btn.getAttribute('data-tab') || 'all';
      var all = document.querySelectorAll('#appFilterChips .chip');
      for (var k = 0; k < all.length; k++) all[k].classList.remove('active');
      btn.classList.add('active');
      renderApps();
    });

    $('toggleShowHiddenSystem').addEventListener('change', function () {
      state.includeHiddenSystem = this.checked;
      renderApps();
    });

    // Uygulama satırı switch delegation
    $('appsListContainer').addEventListener('change', function (ev) {
      var inp = ev.target;
      if (!inp || !inp.getAttribute('data-app-pkg')) return;
      var pkg = inp.getAttribute('data-app-pkg');
      var locked = !!inp.checked;
      for (var i = 0; i < state.apps.length; i++) {
        if (state.apps[i].pkg === pkg) {
          state.apps[i].locked = locked;
          break;
        }
      }
      if (Native) {
        Native.toggleAppLock(pkg, locked);
        state.status = safeParse(Native.getStatus(), state.status);
        renderStatus();
      }
    });

    $('btnLockRecommended').addEventListener('click', function () {
      var rec = Logic.buildPresetPackages(state.apps, 'recommended');
      var curLocked = state.apps.filter(function (a) { return a.locked; }).map(function (a) { return a.pkg; });
      var merged = Array.from(new Set(curLocked.concat(rec)));
      applyLockedPackagesSet(merged, 'Önerilen hassas uygulamalar eklendi');
    });

    $('btnLockFiltered').addEventListener('click', function () {
      var visible = Logic.filterApps(state.apps, {
        query: state.searchQuery,
        tab: state.appFilterTab,
        includeHiddenSystem: state.includeHiddenSystem
      });
      var curLocked = state.apps.filter(function (a) { return a.locked; }).map(function (a) { return a.pkg; });
      var merged = Array.from(new Set(curLocked.concat(visible.map(function (a) { return a.pkg; }))));
      applyLockedPackagesSet(merged, 'Görünen uygulamalar kilitlendi');
    });

    // Profiller
    var presetCards = document.querySelectorAll('.profile-card[data-preset]');
    for (var p = 0; p < presetCards.length; p++) {
      presetCards[p].addEventListener('click', function () {
        var pid = this.getAttribute('data-preset');
        var pkgs = Logic.buildPresetPackages(state.apps, pid);
        applyLockedPackagesSet(pkgs, 'Profil uygulandı');
      });
    }

    $('btnSaveCustomProfile').addEventListener('click', function () {
      var lockedPkgs = state.apps.filter(function (a) { return a.locked; }).map(function (a) { return a.pkg; });
      if (lockedPkgs.length === 0) {
        showToast('Önce en az 1 uygulama kilitleyin.');
        return;
      }
      var name = window.prompt('Özel profil adı (örn. Gece Modu, Kardeşimde):', 'Özel Profil ' + (state.profiles.length + 1));
      if (!name || !name.trim()) return;
      state.profiles.push({ name: name.trim(), packages: lockedPkgs });
      if (Native) Native.saveProfiles(JSON.stringify(state.profiles));
      renderCustomProfiles();
      showToast('Profil kaydedildi: ' + name.trim());
    });

    $('customProfilesList').addEventListener('click', function (ev) {
      var applyBtn = ev.target.closest('[data-apply-profile]');
      if (applyBtn) {
        var idx = Number(applyBtn.getAttribute('data-apply-profile'));
        var prof = state.profiles[idx];
        if (prof && Array.isArray(prof.packages)) {
          applyLockedPackagesSet(prof.packages, prof.name + ' uygulandı');
        }
        return;
      }
      var delBtn = ev.target.closest('[data-del-profile]');
      if (delBtn) {
        var dIdx = Number(delBtn.getAttribute('data-del-profile'));
        state.profiles.splice(dIdx, 1);
        if (Native) Native.saveProfiles(JSON.stringify(state.profiles));
        renderCustomProfiles();
        showToast('Profil silindi');
      }
    });

    // Zamanlama (Hafta İçi / Hafta Sonu)
    $('toggleSchedule').addEventListener('change', function () {
      patchSettings({ scheduleEnabled: this.checked });
      showToast(this.checked ? 'Hafta içi / sonu zamanlaması aktif' : '7/24 sürekli koruma aktif');
    });
    $('toggleWeekdaySchedule').addEventListener('change', function () {
      patchSettings({ weekdayScheduleEnabled: this.checked });
      showToast(this.checked ? 'Hafta içi koruması açık' : 'Hafta içi koruması kapalı');
    });
    $('weekdayStart').addEventListener('change', function () { patchSettings({ weekdayStart: this.value, scheduleStart: this.value }); });
    $('weekdayEnd').addEventListener('change', function () { patchSettings({ weekdayEnd: this.value, scheduleEnd: this.value }); });
    $('toggleWeekendSchedule').addEventListener('change', function () {
      patchSettings({ weekendScheduleEnabled: this.checked });
      showToast(this.checked ? 'Hafta sonu koruması açık' : 'Hafta sonu koruması kapalı');
    });
    $('weekendStart').addEventListener('change', function () { patchSettings({ weekendStart: this.value }); });
    $('weekendEnd').addEventListener('change', function () { patchSettings({ weekendEnd: this.value }); });

    // Günlük ve izinsiz giriş fotoğrafları
    $('btnClearLogs').addEventListener('click', function () {
      if (Native) Native.clearAuditLogs();
      state.logs = [];
      renderAuditLogs();
      showToast('Güvenlik günlüğü temizlendi');
    });
    $('btnClearIntruders').addEventListener('click', function () {
      if (Native) Native.clearIntruderPhotos();
      state.intruderPhotos = [];
      renderIntruderGallery();
      showToast('İzinsiz giriş fotoğrafları silindi');
    });

    // Ayarlar anahtarları
    $('setBiometric').addEventListener('change', function () { patchSettings({ biometricEnabled: this.checked }); });
    $('setAutoBio').addEventListener('change', function () { patchSettings({ autoBiometric: this.checked }); });
    $('setAuthMode').addEventListener('change', function () {
      if (this.value === 'pattern' && state.status && !state.status.hasPattern) {
        showToast('Önce bir 3×3 Desen belirleyin.');
        window.resetPatternDrawer();
        $('patternModal').classList.add('open');
      }
      patchSettings({ authMode: this.value });
    });
    $('setRelockMode').addEventListener('change', function () {
      patchSettings({ relockMode: this.value });
      showToast('Yeniden kilitleme politikası güncellendi');
    });
    $('setScramble').addEventListener('change', function () { patchSettings({ scrambleKeypad: this.checked }); });
    $('setHidePattern').addEventListener('change', function () { patchSettings({ hidePatternPath: this.checked }); });
    $('setFakeCrash').addEventListener('change', function () {
      patchSettings({ fakeCrashEnabled: this.checked });
      if (this.checked) {
        showToast('Gizli Mod aktif: "Uygulamayı kapat"a uzun basınca kilit açılır!');
      }
    });
    $('setIntruderSelfie').addEventListener('change', function () {
      if (this.checked && state.status && !state.status.cameraGranted && Native) {
        Native.requestCameraPermission();
      }
      patchSettings({ intruderSelfieEnabled: this.checked });
    });
    $('setAutoLockNew').addEventListener('change', function () { patchSettings({ autoLockNewApp: this.checked }); });
    $('setAlertNewApp').addEventListener('change', function () { patchSettings({ alertNewApp: this.checked }); });
    $('setProtectSelf').addEventListener('change', function () { patchSettings({ protectSelf: this.checked }); });
    $('setVibrate').addEventListener('change', function () { patchSettings({ vibrateFeedback: this.checked }); });

    // İlk Kurulum Sihirbazı
    $('btnCompleteSetup').addEventListener('click', function () {
      var p1 = $('setupPin1').value || '';
      var p2 = $('setupPin2').value || '';
      var check = Logic.validatePin(p1);
      if (!check.ok) {
        $('setupError').textContent = check.error;
        return;
      }
      if (p1.trim() !== p2.trim()) {
        $('setupError').textContent = 'İki PIN kodu birbiriyle eşleşmiyor.';
        return;
      }
      var rq = ($('setupRecQ').value || '').trim();
      var ra = ($('setupRecA').value || '').trim();
      if (Native) {
        var res = safeParse(Native.completeSetup(check.value, '', 'pin', rq, ra), {});
        if (!res.ok) {
          $('setupError').textContent = res.error || 'Kurulum kaydedilemedi.';
          return;
        }
        // Kurulumda bildirim iznini de nazikçe iste (Android 13+)
        Native.requestNotificationPermission();
      }
      $('setupModal').classList.remove('open');
      showToast('Kurulum tamamlandı! Şimdi izinleri verip kilitlenecek uygulamaları seçin.');
      refreshAll();
    });

    // PIN Değiştir Modalı
    $('btnOpenPinModal').addEventListener('click', function () {
      $('newPin1').value = '';
      $('newPin2').value = '';
      $('pinModalErr').textContent = '';
      $('pinModal').classList.add('open');
    });
    $('btnClosePinModal').addEventListener('click', function () { $('pinModal').classList.remove('open'); });
    $('btnSavePinModal').addEventListener('click', function () {
      var p1 = $('newPin1').value || '';
      var p2 = $('newPin2').value || '';
      var check = Logic.validatePin(p1);
      if (!check.ok) { $('pinModalErr').textContent = check.error; return; }
      if (p1.trim() !== p2.trim()) { $('pinModalErr').textContent = 'PIN kodları eşleşmiyor.'; return; }
      if (Native) Native.updatePin(check.value);
      $('pinModal').classList.remove('open');
      showToast('PIN kodunuz güncellendi!');
    });

    // Desen Modalı
    $('btnOpenPatternModal').addEventListener('click', function () {
      window.resetPatternDrawer();
      $('patternModal').classList.add('open');
    });
    $('btnClosePatternModal').addEventListener('click', function () { $('patternModal').classList.remove('open'); });
    $('btnResetPatternModal').addEventListener('click', function () { window.resetPatternDrawer(); });

    // Kurtarma Sorusu Modalı
    $('btnOpenRecoveryModal').addEventListener('click', function () {
      $('recModalQ').value = (state.status && state.status.recoveryQuestion) || 'İlk okulunuzun adı nedir?';
      $('recModalA').value = '';
      $('recModalErr').textContent = '';
      $('recoveryModal').classList.add('open');
    });
    $('btnCloseRecModal').addEventListener('click', function () { $('recoveryModal').classList.remove('open'); });
    $('btnSaveRecModal').addEventListener('click', function () {
      var q = ($('recModalQ').value || '').trim();
      var a = ($('recModalA').value || '').trim();
      if (!q || a.length < 2) {
        $('recModalErr').textContent = 'Geçerli bir soru ve en az 2 karakterlik yanıt girin.';
        return;
      }
      if (Native) Native.saveRecovery(q, a);
      $('recoveryModal').classList.remove('open');
      showToast('Kurtarma sorusu kaydedildi!');
      refreshAll();
    });

    // Güncelleyici butonları
    $('btnCheckUpdate').addEventListener('click', function () {
      $('updateStatusText').textContent = 'GitHub üzerinden yeni sürüm kontrol ediliyor...';
      if (Native) Native.checkForUpdateAsync();
    });
    $('btnInstallUpdate').addEventListener('click', function () {
      if (!Native) return;
      if (state.updateInfo && state.updateInfo.cachedApkReady) {
        Native.installCachedApkAsync();
      } else if (state.updateInfo && state.updateInfo.downloadUrl) {
        Native.downloadAndInstallUpdateAsync(state.updateInfo.downloadUrl, state.updateInfo.assetName || 'uygulama-kilidi-update.apk');
      }
    });
  }

  document.addEventListener('DOMContentLoaded', function () {
    initPatternCanvas();
    bindEvents();
    refreshAll();
  });
})();
