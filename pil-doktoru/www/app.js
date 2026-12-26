(function () {
  'use strict';

  const A = window.PilAnalytics;
  const isNative = typeof window.PilNative !== 'undefined';

  // Uygulama durumu
  let currentTab = 'live';
  let currentHwPane = 'sys';
  let currentChartCh = 'ma';
  let currentSessionFilter = 'charge';
  let currentUsageHours = 24;

  let latestSnap = null;
  let latestActiveSession = null;
  let latestHistory = [];
  let latestState = null;
  let latestPerms = null;
  let latestDevice = null;
  let latestSysfs = [];
  let latestUsage = null;
  let overlayActive = false;

  // 30 sn Kablo & Adaptör Benchmark durumu
  let benchRunning = false;
  let benchStartTs = 0;
  let benchDurationMs = 30000;
  let benchSamples = [];
  let benchTimer = null;

  const $ = function (id) { return document.getElementById(id); };

  function escapeHtml(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  let toastTimer = null;
  function showToast(msg) {
    const el = $('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { el.classList.add('hidden'); }, 2600);
  }

  function haptic() {
    if (isNative && window.PilNative.hapticTick) {
      try { window.PilNative.hapticTick(); } catch (e) {}
    }
  }

  // =========================================================================
  // DEMO / TARAYICI ÖNİZLEME SİMÜLATÖRÜ (Sadece Native Android dışında)
  // =========================================================================
  let currentCmdPane = 'center';
  let currentFlowMinutes = 15;
  let latestControls = null;
  let latestFlowData = null;
  let latestCacheAudit = null;
  let liveFlowSteps = [];
  let ramOptRunning = false;

  // Uygulama içi güncelleyici durumu (v1.3.0)
  let latestVersionInfo = { versionName: '1.4.0', versionCode: 0, canInstall: true, cachedApkReady: false };
  let latestUpdateInfo = null;
  let updateChecking = false;
  let updateDownloading = false;
  let updateCachedReady = false;
  let updateSilentCheck = false;

  // Seçmeli Tek-Tık Önbellek Temizleyici durumu (v1.4.0)
  let cacheSweepRunning = false;
  let manualCacheQueue = [];
  let manualCacheIdx = 0;

  const demoState = {
    settings: {
      monitorEnabled: true, overlayEnabled: false, autoStartOnBoot: true,
      powerMode: 'eco', sampleIntervalMs: 2000, polarityMode: 'auto', dualCell: false, customDesignMah: 0,
      chargeLimitEnabled: true, chargeLimitPct: 80, fullAlarmEnabled: true,
      lowAlarmEnabled: true, lowAlarmPct: 20, highTempEnabled: true, highTempC: 42,
      lowTempEnabled: false, lowTempC: 5, highVoltEnabled: true, highVoltMv: 4480,
      unplugAlarmEnabled: false, alarmSound: true, alarmVibrate: true,
      autoRamGuardEnabled: false, autoRamThresholdPct: 85,
      autoCacheAlertEnabled: false, autoCacheThresholdMb: 500,
      cacheSkipWhitelist: true, cacheIncludeSystem: false
    },
    chargeSessions: [
      {
        id: 1, type: 'charge', startTs: Date.now() - 18000000, endTs: Date.now() - 15600000, durationMs: 2400000,
        startLevel: 24, endLevel: 80, deltaLevel: 56, mah: 2630, wh: 10.9, avgW: 16.4, peakW: 27.8, peakMa: 6420,
        avgTempC: 34.8, peakTempC: 37.1, minMv: 3810, maxMv: 4315, estCapacityMah: 4696, wearCycles: 0.23,
        curve: [
          { pct: 25, avgW: 27.4, tempC: 32.1 },
          { pct: 35, avgW: 26.8, tempC: 34.4 },
          { pct: 50, avgW: 24.5, tempC: 36.2 },
          { pct: 65, avgW: 21.0, tempC: 37.1 },
          { pct: 80, avgW: 14.2, tempC: 35.8 }
        ]
      }
    ],
    dischargeSessions: [
      { id: 2, type: 'discharge', startTs: Date.now() - 42000000, endTs: Date.now() - 18200000, durationMs: 23800000, startLevel: 81, endLevel: 24, deltaLevel: 57, mah: 2610, wh: 10.2, avgW: 1.5, peakW: 6.4, peakMa: 1580, avgTempC: 31.2, peakTempC: 35.4, minMv: 3740, maxMv: 4250, wearCycles: 0 }
    ],
    benchmarks: [],
    capacityEstimates: [{ ts: Date.now() - 15600000, estMah: 4696, deltaPct: 56, weight: 0.93 }],
    resistanceSamples: [{ ts: Date.now() - 16000000, mohm: 98, dV: 62, dI: 630 }],
    totalWearCycles: 14.32,
    screenOnDrainMa: 465,
    screenOffDrainMa: 34,
    alarmLogs: [],
    whitelistPackages: ['com.erhan.pildoktoru', 'com.erhan.otosms', 'com.whatsapp'],
    standbyReports: [
      { id: 10, startTs: Date.now() - 36000000, endTs: Date.now() - 10800000, durationMs: 25200000, startLevel: 82, endLevel: 79, dropPct: 3, pctPerHour: 0.43, deepSleepPct: 91.2, avgTempC: 26.4, topWakeApps: [{ pkg: 'com.whatsapp', name: 'WhatsApp', wakes: 3 }] }
    ],
    actionLogs: []
  };
  let demoStep = 0;

  function buildDemoPayload() {
    demoStep++;
    const now = Date.now();
    const wave = Math.sin(demoStep * 0.35);
    const curMa = Math.round(5420 + wave * 340);
    const mv = Math.round(4265 + wave * 18);
    const powerW = Math.round((mv / 1000) * (curMa / 1000) * 100) / 100;
    const tempC = Math.round((34.4 + wave * 0.4) * 10) / 10;
    const snap = {
      ts: now, level: 68, status: 2, plugged: 1, isCharging: true, isFull: false, isPlugged: true,
      health: 2, tempC: tempC, voltageMv: mv, technology: 'Li-poly', present: true,
      currentMa: curMa, rawCurrentMa: curMa, currentAvgMa: 5380, polarityInverted: false,
      powerW: powerW, chargeCounterMah: 3190, chargeRemainMs: 1420000,
      designMah: 5000, detectedDesignMah: 5000, kernelFullMah: 4720, cycleCount: 112, hardwareSoh: 94,
      usbType: 'USB_PD_PPS', usbVoltageMv: 9020, usbCurrentMa: 2850,
      powerSave: false, thermalStatus: 0, screenOn: true, doze: false, ignoringOpt: true,
      elapsedMs: 54000000, uptimeMs: 19000000, deepSleepMs: 35000000, deepSleepPct: 64.8
    };
    latestHistory.push({ ts: now, level: snap.level, ma: curMa, w: powerW, mv: mv, tempC: tempC });
    if (latestHistory.length > 90) latestHistory.shift();
    return {
      snapshot: snap,
      serviceRunning: true,
      overlayActive: demoState.settings.overlayEnabled,
      activeSession: {
        active: true, charging: true, startTs: now - 720000, durationMs: 720000,
        startLevel: 52, coulombMah: 765, energyWh: 3.18, peakW: 26.8, peakMa: 6250,
        peakTempC: 35.1, minMv: 4120, maxMv: 4295, wearCycles: 0.048, screenOnMs: 420000, screenOffMs: 300000
      },
      history: latestHistory,
      state: demoState
    };
  }

  function buildDemoDevice() {
    return {
      system: {
        brand: 'Demo', manufacturer: 'Pil Doktoru', model: 'Önizleme Cihazı', device: 'demo',
        hardware: 'qcom', board: 'kalama', socModel: 'Snapdragon 8 Gen 3', android: '15', sdk: 35,
        patch: '2026-11-05', kernel: '6.1.75-android15', abi: 'arm64-v8a',
        elapsedMs: 54000000, uptimeMs: 19000000, deepSleepMs: 35000000, rooted: false
      },
      coreCount: 8,
      cpuCores: [0,1,2,3,4,5,6,7].map(function (i) {
        const max = i >= 7 ? 3300 : (i >= 4 ? 2950 : 2020);
        return { index: i, curMhz: Math.round(max * (0.35 + Math.random() * 0.45)), minMhz: 480, maxMhz: max, governor: 'walt' };
      }),
      thermals: [
        { zone: 'thermal_zone0', type: 'battery', tempC: 34.4 },
        { zone: 'thermal_zone1', type: 'cpu-0-0', tempC: 41.2 },
        { zone: 'thermal_zone2', type: 'gpuss-0', tempC: 38.6 },
        { zone: 'thermal_zone3', type: 'pm8550-tz', tempC: 36.1 },
        { zone: 'thermal_zone4', type: 'skin-therm', tempC: 33.8 }
      ],
      memory: { ramTotal: 12 * 1024 ** 3, ramUsed: 6.4 * 1024 ** 3, ramAvail: 5.6 * 1024 ** 3, diskTotal: 256 * 1024 ** 3, diskUsed: 112 * 1024 ** 3, diskAvail: 144 * 1024 ** 3 },
      display: { width: 1080, height: 2400, realWidth: 1080, realHeight: 2400, dpi: 440, refreshHz: 120, inches: 6.67, brightnessPct: 54, brightnessAuto: true },
      network: { transport: 'Wi-Fi', wifiEnabled: true, wifiRssi: -54, wifiLinkMbps: 866, wifiFreqMhz: 5180, wifiStandard: 'Wi-Fi 6 (802.11ax)', localIp: '192.168.1.42', carrier: 'Turkcell', cellType: '5G NR' },
      sensors: [
        { name: 'LSM6DSO Accelerometer', vendor: 'STMicro', powerMa: 0.17, type: 1 },
        { name: 'LSM6DSO Gyroscope', vendor: 'STMicro', powerMa: 0.55, type: 4 },
        { name: 'AK09918 Magnetometer', vendor: 'AKM', powerMa: 1.1, type: 2 }
      ],
      sensorCount: 3
    };
  }

  // =========================================================================
  // NATIVE KÖPRÜ ÇAĞRILARI
  // =========================================================================
  function fetchLiveTelemetry() {
    try {
      if (isNative) {
        const raw = window.PilNative.getLiveTelemetry();
        applyTelemetryPayload(JSON.parse(raw));
      } else {
        applyTelemetryPayload(buildDemoPayload());
      }
    } catch (e) {}
  }

  function fetchPermissions() {
    try {
      if (isNative) {
        latestPerms = JSON.parse(window.PilNative.getPermissionsStatus());
      } else {
        latestPerms = { notifications: true, batteryIgnored: true, usageStats: true, overlay: true, installPackages: true, phoneState: true, location: true, serviceRunning: true, sdkInt: 35, manufacturer: 'Preview' };
      }
      renderPermissions();
      renderUpdaterCard();
    } catch (e) {}
  }

  function fetchAppVersion() {
    try {
      if (isNative && window.PilNative.getAppVersionJson) {
        latestVersionInfo = JSON.parse(window.PilNative.getAppVersionJson());
        updateCachedReady = !!latestVersionInfo.cachedApkReady;
      } else {
        latestVersionInfo = { versionName: '1.3.0', versionCode: 106, canInstall: true, cachedApkReady: false };
      }
      const badge = $('appVersionBadge');
      if (badge && latestVersionInfo.versionName) {
        badge.textContent = 'PRO v' + latestVersionInfo.versionName;
      }
      renderUpdaterCard();
    } catch (e) {}
  }

  function fetchDeviceDiagnostics() {
    try {
      if (isNative) {
        latestDevice = JSON.parse(window.PilNative.getDeviceDiagnostics());
      } else {
        latestDevice = buildDemoDevice();
      }
      renderHardware();
      renderDrainFactors();
    } catch (e) {}
  }

  function fetchSysfs() {
    try {
      if (isNative) {
        latestSysfs = JSON.parse(window.PilNative.getSysfsDump());
      } else {
        latestSysfs = [
          { name: 'battery', props: [{ k: 'capacity', v: '68' }, { k: 'charge_full', v: '4720000' }, { k: 'charge_full_design', v: '5000000' }, { k: 'cycle_count', v: '112' }, { k: 'technology', v: 'Li-poly' }] },
          { name: 'usb', props: [{ k: 'real_type', v: 'USB_PD_PPS' }, { k: 'voltage_now', v: '9020000' }, { k: 'current_now', v: '2850000' }] }
        ];
      }
      renderSysfs();
    } catch (e) {}
  }

  function fetchAppUsage() {
    try {
      if (isNative) {
        latestUsage = JSON.parse(window.PilNative.getAppUsage(currentUsageHours));
      } else {
        latestUsage = {
          permissionGranted: true,
          rangeHours: currentUsageHours,
          usedDrainRateMa: 465,
          apps: [
            { pkg: 'com.google.android.youtube', name: 'YouTube', isSystem: false, fgMs: 5400000, sharePct: 38.2, estMah: 697, estBattPct: 14.8 },
            { pkg: 'com.whatsapp', name: 'WhatsApp', isSystem: false, fgMs: 3100000, sharePct: 21.9, estMah: 400, estBattPct: 8.5 },
            { pkg: 'com.android.chrome', name: 'Chrome', isSystem: false, fgMs: 2250000, sharePct: 15.9, estMah: 290, estBattPct: 6.2 }
          ]
        };
      }
      renderAppUsage();
    } catch (e) {}
  }

  function persistSettingsPatch(patch) {
    const cur = (latestState && latestState.settings) ? Object.assign({}, latestState.settings, patch) : patch;
    if (latestState) latestState.settings = cur;
    if (isNative) {
      window.PilNative.saveSettings(JSON.stringify(patch));
    } else {
      Object.assign(demoState.settings, patch);
    }
  }

  let appVisible = true;
  let serviceRunning = false;
  let uiPollTimer = null;

  function manageUiPolling() {
    if (uiPollTimer) {
      clearInterval(uiPollTimer);
      uiPollTimer = null;
    }
    if (!appVisible || document.hidden) return;
    // Native servis aktifse pil telemetrisini push eder; JS sadece Donanım sekmesinde veya servis kapalıysa hafif aralıkla yeniler
    uiPollTimer = setInterval(function () {
      if (!appVisible || document.hidden) return;
      if (!isNative || !serviceRunning) {
        fetchLiveTelemetry();
      }
      if (currentTab === 'hardware' && (currentHwPane === 'sys' || currentHwPane === 'thermal')) {
        fetchDeviceDiagnostics();
      }
    }, 3000);
  }

  // Native push callback'leri
  window.onNativeTelemetryTick = function (rawJson) {
    if (!appVisible) return;
    try {
      applyTelemetryPayload(JSON.parse(rawJson));
    } catch (e) {}
  };

  window.onNativeAppVisibility = function (flag) {
    appVisible = (flag === true || flag === 'true');
    if (appVisible) {
      fetchLiveTelemetry();
      if (currentTab === 'hardware') fetchDeviceDiagnostics();
      manageUiPolling();
    } else {
      manageUiPolling();
    }
  };

  window.onNativePermissionsUpdated = function (rawJson) {
    try {
      const prevInstall = latestPerms ? !!latestPerms.installPackages : false;
      latestPerms = JSON.parse(rawJson);
      renderPermissions();
      renderUpdaterCard();
      renderCacheAssistantUi();
      if (!prevInstall && latestPerms.installPackages && updateCachedReady) {
        showToast('Yükleme izni açıldı! Hazır APK için "Kurulumu Başlat"a dokunun.');
      }
    } catch (e) {}
  };

  window.onNativeOpenTab = function (target) {
    if (target === 'cache') {
      switchTab('usage');
      switchCmdPane('cache');
    } else if (target === 'protect') {
      switchTab('protect');
    }
  };

  window.onNativeCacheSweepProgress = function (rawJson) {
    cacheSweepRunning = true;
    try {
      const ev = JSON.parse(rawJson);
      const box = $('cacheSweepProgressBox');
      if (box) box.classList.remove('hidden');
      const total = Math.max(1, ev.total || 1);
      const idx = Math.max(1, Math.min(total, ev.index || 1));
      const pct = Math.round((idx / total) * 100);
      if ($('cacheSweepText')) $('cacheSweepText').textContent = ev.message || ('İşleniyor: ' + (ev.appName || ''));
      if ($('cacheSweepCount')) $('cacheSweepCount').textContent = idx + '/' + total;
      if ($('cacheSweepFill')) $('cacheSweepFill').style.width = pct + '%';
      if ($('cacheSweepFreed')) $('cacheSweepFreed').textContent = 'Temizlenen: ' + (ev.cleanedCount || 0) + ' • Tahmini kazanım: ' + A.formatBytes(ev.freedBytesEst || 0);
      renderCacheAssistantUi();
    } catch (e) {}
  };

  window.onNativeCacheSweepDone = function (rawJson) {
    cacheSweepRunning = false;
    try {
      const res = JSON.parse(rawJson);
      const box = $('cacheSweepProgressBox');
      if (box) box.classList.remove('hidden');
      if ($('cacheSweepFill')) $('cacheSweepFill').style.width = '100%';
      const cleaned = res.cleanedCount || 0;
      const freed = A.formatBytes(res.freedBytesEst || 0);
      if ($('cacheSweepText')) {
        $('cacheSweepText').textContent = res.aborted
          ? ('Durduruldu (' + cleaned + ' uygulama temizlendi)')
          : ('Tamamlandı: ' + cleaned + ' uygulama önbelleği temizlendi!');
      }
      if ($('cacheSweepCount')) $('cacheSweepCount').textContent = cleaned + '/' + (res.total || cleaned);
      if ($('cacheSweepFreed')) $('cacheSweepFreed').textContent = 'Tahmini kazanım: ' + freed + (res.skippedCount ? (' • Atlanan: ' + res.skippedCount) : '');
      liveFlowSteps.push({ ts: Date.now(), message: 'Önbellek temizliği: ' + cleaned + ' uygulama (~' + freed + ')', tone: 'good' });
      showToast(cleaned > 0 ? (cleaned + ' uygulamanın önbelleği temizlendi (~' + freed + ')') : 'Önbellek turu tamamlandı.');
      renderCacheAssistantUi();
      setTimeout(function () { startAppCacheAudit(); }, 600);
    } catch (e) {
      renderCacheAssistantUi();
    }
  };

  window.onNativeUpdateChecked = function (rawJson) {
    updateChecking = false;
    try {
      const res = JSON.parse(rawJson);
      latestUpdateInfo = res;
      if (res && res.cachedApkReady) updateCachedReady = true;
      renderUpdaterCard();
      if (!updateSilentCheck) {
        if (!res || !res.ok) {
          showToast((res && res.error) ? res.error : 'Güncelleme kontrol edilemedi.');
        } else if (res.hasUpdate) {
          showToast('Yeni sürüm hazır: v' + res.latestVersion);
        } else {
          showToast('Uygulama güncel (v' + (res.currentVersion || latestVersionInfo.versionName) + ').');
        }
      }
    } catch (e) {
      renderUpdaterCard();
    }
    updateSilentCheck = false;
  };

  window.onNativeUpdateProgress = function (rawJson) {
    try {
      const ev = JSON.parse(rawJson);
      const wrap = $('updProgressWrap');
      if (wrap) wrap.classList.remove('hidden');
      const pct = Math.max(0, Math.min(100, parseInt(ev.pct, 10) || 0));
      if ($('updProgressText')) $('updProgressText').textContent = ev.status || 'İndiriliyor...';
      if ($('updProgressPct')) $('updProgressPct').textContent = pct + '%';
      if ($('updProgressFill')) $('updProgressFill').style.width = pct + '%';
      if ($('updProgressBytes')) {
        const dl = A.formatBytes(ev.downloadedBytes || 0);
        const tot = ev.totalBytes > 0 ? A.formatBytes(ev.totalBytes) : '—';
        $('updProgressBytes').textContent = dl + ' / ' + tot;
      }
    } catch (e) {}
  };

  window.onNativeUpdateDone = function (rawJson) {
    updateDownloading = false;
    try {
      const res = JSON.parse(rawJson);
      if (res && res.ok) {
        updateCachedReady = true;
        if (res.needsPermission) {
          showToast('APK indirildi! Kurulum için "Yükleme İzni Ver" butonuna dokunun.');
        } else if (res.installedLaunched) {
          showToast('Paket yükleyici açıldı — "Güncelle"ye dokunun.');
        }
      } else {
        showToast((res && res.error) ? res.error : 'İndirme başarısız oldu.');
      }
    } catch (e) {
      showToast('Güncelleme yanıtı işlenemedi.');
    }
    renderUpdaterCard();
  };

  window.handleNativeBack = function () {
    if (currentTab !== 'live') {
      switchTab('live');
      return true;
    }
    return false;
  };

  // =========================================================================
  // TELEMETRİ İŞLEME & EKRAN GÜNCELLEME
  // =========================================================================
  function applyTelemetryPayload(payload) {
    if (!payload || !payload.snapshot) return;
    latestSnap = payload.snapshot;
    latestActiveSession = payload.activeSession || null;
    serviceRunning = !!payload.serviceRunning;
    if (Array.isArray(payload.history)) {
      latestHistory = payload.history;
    } else if (payload.point) {
      latestHistory.push(payload.point);
      if (latestHistory.length > 150) latestHistory.shift();
    }
    if (payload.state) latestState = payload.state;
    overlayActive = !!payload.overlayActive;

    // Benchmark örneği topla
    if (benchRunning && latestSnap) {
      collectBenchmarkSample(latestSnap);
    }

    renderTopBar();
    if (currentTab === 'live') renderLiveTab();
    else if (currentTab === 'health') renderHealthTab();
    else if (currentTab === 'usage') renderUsageSummary();
    else if (currentTab === 'protect') renderAlarmLogs();
  }

  function renderTopBar() {
    const s = latestSnap;
    if (!s) return;
    const pill = $('topLivePill');
    const wTxt = typeof s.powerW === 'number' ? ((s.powerW >= 0 ? '+' : '') + s.powerW.toFixed(1) + 'W') : (Math.round(s.level) + '%');
    const isDeficit = s.isPlugged && !s.isFull && typeof s.currentMa === 'number' && s.currentMa < -30;
    pill.textContent = (isDeficit ? '⚠️ ' : (s.isCharging ? '⚡ ' : (s.isFull ? '✓ ' : '🔋 '))) + Math.round(s.level) + '% • ' + wTxt;
    pill.className = 'status-pill ' + ((s.tempC >= 42 || isDeficit) ? 'danger' : (s.isCharging ? 'good' : (s.level <= 20 ? 'warn' : '')));

    const hudBtn = $('btnQuickHud');
    hudBtn.classList.toggle('active', overlayActive);
    hudBtn.textContent = overlayActive ? 'HUD ●' : 'HUD';

    if (!isNative) {
      $('topSubTitle').textContent = 'Önizleme Modu (Android APK\'da canlı donanım)';
    } else if (latestDevice && latestDevice.system) {
      $('topSubTitle').textContent = [latestDevice.system.manufacturer, latestDevice.system.model].filter(Boolean).join(' ');
    }
  }

  function renderLiveTab() {
    const s = latestSnap;
    if (!s) return;
    const health = A.computeBatteryHealthReport(s, latestState);
    const effCap = health.effectiveCapMah || s.designMah || 4500;
    const chgInfo = A.classifyCharger(s, latestActiveSession);
    const tempInfo = A.temperatureBadge(s.tempC);
    const targetPct = (latestState && latestState.settings && latestState.settings.chargeLimitPct) || 80;

    // Çift Hücreli (2x) uyumsuzluk uyarısı (örn. 10624 mAh > 6600 mAh tasarım)
    const dcWarn = $('dualCellWarnBanner');
    if (dcWarn) {
      if (s.dualCellSuspect) {
        dcWarn.classList.remove('hidden');
        const realMah = typeof s.rawChargeCounterMah === 'number' ? Math.round(s.rawChargeCounterMah) : Math.round((s.chargeCounterMah || 0) / 2);
        if ($('dualCellWarnDesc')) {
          $('dualCellWarnDesc').textContent = 'Anlık kapasite (' + Math.round(s.chargeCounterMah || 0) + ' mAh) fabrika tasarımından (' + Math.round(s.designMah || 0) + ' mAh) büyük! Gerçek değer ~' + realMah + ' mAh — 2× modu kapatın.';
        }
      } else {
        dcWarn.classList.add('hidden');
      }
    }

    // Hero Card görünümü
    const heroCard = $('heroCard');
    heroCard.classList.toggle('discharging', !s.isPlugged || chgInfo.tier === 'deficit');
    heroCard.classList.toggle('hot', s.tempC >= 42);

    // SVG Gauge Arc (çevre = 2 * PI * 58 = 364.42)
    const circ = 364.42;
    const pct = Math.max(0, Math.min(100, s.level || 0));
    const arc = $('gaugeArc');
    arc.style.strokeDashoffset = (circ * (1 - pct / 100)).toFixed(1);
    let arcColor = '#10b981';
    if (s.tempC >= 42 || chgInfo.tier === 'deficit') arcColor = '#ef4444';
    else if (!s.isPlugged && pct <= 20) arcColor = '#f59e0b';
    else if (!s.isPlugged) arcColor = '#38bdf8';
    else if (chgInfo.tier === 'ultra') arcColor = '#a855f7';
    arc.style.stroke = arcColor;

    $('heroPct').textContent = Math.round(pct) + '%';
    $('heroStateShort').textContent = s.isFull ? 'Tam Dolu' : (chgInfo.tier === 'deficit' ? 'Pilden Yiyor' : (s.isCharging ? 'Şarj Oluyor' : 'Deşarj'));

    const badge = $('heroChargerBadge');
    badge.textContent = chgInfo.label;
    badge.className = 'charger-badge ' + chgInfo.badge;

    const w = s.powerW;
    $('heroPowerW').textContent = typeof w === 'number' ? ((w >= 0 ? '+' : '') + w.toFixed(1) + ' W') : '-- W';
    const curStr = typeof s.currentMa === 'number' ? ((s.currentMa >= 0 ? '+' : '') + Math.round(s.currentMa) + ' mA') : '-- mA';
    const vStr = s.voltageMv > 0 ? (s.voltageMv / 1000).toFixed(3) + ' V' : '-- V';
    $('heroCurrentLine').textContent = curStr + ' • ' + vStr;

    const srcParts = [A.pluggedLabel(s.plugged, s.usbType)];
    if (s.isPlugged && typeof s.negotiatedMaxW === 'number' && s.negotiatedMaxW > 0) {
      srcParts.push('Adaptör: ' + s.negotiatedMaxW.toFixed(0) + 'W');
    }
    if (s.isPlugged && latestActiveSession && latestActiveSession.screenOffPeakW > 0) {
      srcParts.push('Kapalı Pik: ' + latestActiveSession.screenOffPeakW + 'W');
    }
    if (s.dualCell) {
      srcParts.push('2× Mod Açık');
    }
    $('heroSourceLine').textContent = srcParts.join(' • ');

    const evEl = $('heroEvidenceLine');
    if (evEl) {
      evEl.textContent = chgInfo.evidence ? ('🔎 ' + chgInfo.evidence) : '';
    }

    const hintEl = $('heroThrottleHint');
    if (hintEl) {
      if (chgInfo.throttledHint) {
        hintEl.textContent = 'ℹ️ ' + chgInfo.throttledHint;
        hintEl.classList.remove('hidden');
      } else if (s.isPlugged && s.polarityCalibrated === false) {
        hintEl.textContent = 'ℹ️ Polarite ilk kez şarja takılıyken tahmin edildi; kabloyu 2 sn çıkarıp taktığınızda cihaz yönü %100 kesin kalibre edilir.';
        hintEl.classList.remove('hidden');
      } else {
        hintEl.classList.add('hidden');
      }
    }

    // ETA şeridi
    if (s.isPlugged && !s.isFull) {
      const eta = A.estimateChargeTimes(s, effCap, targetPct);
      $('etaLabel1').textContent = '%' + eta.targetPct + ' Hedefine';
      $('etaVal1').textContent = pct >= eta.targetPct ? 'Ulaşıldı ✓' : A.formatDuration(eta.toTargetMs);
      $('etaLabel2').textContent = '%100 Tam Doluma';
      $('etaVal2').textContent = A.formatDuration(eta.toFullMs);
      $('etaLabel3').textContent = 'Şarj Hızı';
      $('etaVal3').textContent = eta.pctPerHour > 0 ? ('+' + eta.pctPerHour + '%/sa') : '—';
    } else {
      const dis = A.estimateDischargeTimes(s, latestState, effCap);
      $('etaLabel1').textContent = 'Ekran Açık';
      $('etaVal1').textContent = A.formatDuration(dis.screenOnMs);
      $('etaLabel2').textContent = 'Karma Kullanım';
      $('etaVal2').textContent = A.formatDuration(dis.combinedMs);
      $('etaLabel3').textContent = 'Tüketim Hızı';
      $('etaVal3').textContent = dis.drainPctPerHour > 0 ? ('-' + dis.drainPctPerHour + '%/sa') : '—';
    }

    // 6'lı metrik kartları
    const mCur = $('mCurrent');
    mCur.textContent = curStr;
    mCur.className = 'metric-val tabular ' + (typeof s.currentMa === 'number' ? (s.currentMa >= 0 ? 'good' : 'accent') : '');
    const avgTxt = typeof s.currentAvgMa === 'number' ? Math.round(s.currentAvgMa) + 'mA' : '--';
    const pkMa = latestActiveSession && latestActiveSession.peakMa ? Math.round(latestActiveSession.peakMa) + 'mA' : '--';
    $('mCurrentSub').textContent = 'Ort: ' + avgTxt + ' • Pik: ' + pkMa;

    $('mPower').textContent = typeof w === 'number' ? ((w >= 0 ? '+' : '') + w.toFixed(2) + ' W') : '-- W';
    if (s.isPlugged && typeof s.negotiatedMaxW === 'number' && s.negotiatedMaxW > 0) {
      const nv = s.negotiatedVoltageMv ? ((s.negotiatedVoltageMv / 1000).toFixed(1) + 'V/') : '';
      const na = s.negotiatedCurrentMa ? ((s.negotiatedCurrentMa / 1000).toFixed(2) + 'A') : '';
      $('mPowerSub').textContent = 'Adaptör: ' + s.negotiatedMaxW.toFixed(0) + 'W (' + nv + na + ')';
    } else if (s.usbVoltageMv > 0) {
      const uA = typeof s.usbCurrentMa === 'number' ? (' / ' + (Math.abs(s.usbCurrentMa) / 1000).toFixed(2) + 'A') : '';
      $('mPowerSub').textContent = 'Giriş: ' + (s.usbVoltageMv / 1000).toFixed(2) + 'V' + uA;
    } else if (s.isPlugged && latestActiveSession && latestActiveSession.screenOffPeakW > 0) {
      $('mPowerSub').textContent = 'Ekran kapalı pik: ' + latestActiveSession.screenOffPeakW + ' W';
    } else {
      $('mPowerSub').textContent = s.isPlugged ? 'Bataryaya net giren güç' : 'Batarya beslemesi';
    }

    $('mVoltage').textContent = s.voltageMv > 0 ? (s.voltageMv / 1000).toFixed(3) + ' V' : '-- V';
    const minMv = latestActiveSession && latestActiveSession.minMv > 0 ? latestActiveSession.minMv : s.voltageMv;
    const maxMv = latestActiveSession && latestActiveSession.maxMv > 0 ? latestActiveSession.maxMv : s.voltageMv;
    $('mVoltageSub').textContent = s.voltageMv + ' mV (' + minMv + '–' + maxMv + ')';

    const mTmp = $('mTemp');
    mTmp.textContent = typeof s.tempC === 'number' ? s.tempC.toFixed(1) + ' °C' : '-- °C';
    mTmp.className = 'metric-val tabular ' + (tempInfo.tone === 'danger' ? 'danger' : (tempInfo.tone === 'warn' ? 'warn' : 'good'));
    $('mTempSub').textContent = tempInfo.text + ' • ' + A.thermalStatusLabel(s.thermalStatus).text;

    const nowMah = typeof s.chargeCounterMah === 'number' ? Math.round(s.chargeCounterMah) : Math.round(effCap * pct / 100);
    $('mCapNow').textContent = nowMah + ' mAh';
    $('mCapNowSub').textContent = 'Tasarım: ' + (s.designMah ? s.designMah + ' mAh' : 'Bilinmiyor');

    if (latestActiveSession && latestActiveSession.active) {
      const sign = latestActiveSession.charging ? '+' : '-';
      $('mSession').textContent = sign + Math.round(latestActiveSession.coulombMah || 0) + ' mAh';
      $('mSessionSub').textContent = A.formatDuration(latestActiveSession.durationMs) + ' • Pik ' + (latestActiveSession.peakW || 0) + 'W';
    } else {
      $('mSession').textContent = '0 mAh';
      $('mSessionSub').textContent = 'Oturum izleniyor';
    }

    drawLiveChart();
    renderBenchmarksList();
  }

  // =========================================================================
  // HİDPİ CANLI OSİLOSKOP GRAFİĞİ
  // =========================================================================
  function drawLiveChart() {
    const canvas = $('liveChart');
    if (!canvas) return;
    const rect = canvas.getBoundingClientRect();
    if (rect.width < 20 || rect.height < 20) return;

    const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    const w = Math.round(rect.width);
    const h = Math.round(rect.height);
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    const chMeta = {
      ma: { unit: 'mA', color: '#10b981', fill: 'rgba(16,185,129,0.22)' },
      w: { unit: 'W', color: '#38bdf8', fill: 'rgba(56,189,248,0.22)' },
      mv: { unit: 'mV', color: '#a855f7', fill: 'rgba(168,85,247,0.22)' },
      tempC: { unit: '°C', color: '#f59e0b', fill: 'rgba(245,158,11,0.22)' },
      level: { unit: '%', color: '#22c55e', fill: 'rgba(34,197,94,0.22)' }
    }[currentChartCh];

    const pts = [];
    for (let i = 0; i < latestHistory.length; i++) {
      const val = latestHistory[i][currentChartCh];
      if (typeof val === 'number' && Number.isFinite(val)) {
        pts.push(val);
      }
    }

    if (pts.length < 2) {
      ctx.fillStyle = '#64748b';
      ctx.font = '12px sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('Canlı dalga formu toplanıyor...', w / 2, h / 2);
      $('chartStats').textContent = 'Veri bekleniyor';
      return;
    }

    let min = Infinity, max = -Infinity, sum = 0;
    for (let i = 0; i < pts.length; i++) {
      if (pts[i] < min) min = pts[i];
      if (pts[i] > max) max = pts[i];
      sum += pts[i];
    }
    const avg = sum / pts.length;
    const fmt = function (v) { return (currentChartCh === 'w' || currentChartCh === 'tempC') ? v.toFixed(1) : Math.round(v); };
    $('chartStats').textContent = 'Min ' + fmt(min) + ' • Ort ' + fmt(avg) + ' • Maks ' + fmt(max) + ' ' + chMeta.unit;
    $('chartMeta').textContent = 'Son ' + pts.length + ' ölçüm noktası (canlı akış)';

    const padL = 44, padR = 10, padT = 14, padB = 18;
    const gw = w - padL - padR;
    const gh = h - padT - padB;
    const range = Math.max(max - min, currentChartCh === 'tempC' ? 2 : (currentChartCh === 'w' ? 2 : 10));
    const yMin = min - range * 0.12;
    const yMax = max + range * 0.12;

    // Yatay kılavuz çizgileri
    ctx.strokeStyle = 'rgba(148, 163, 184, 0.12)';
    ctx.lineWidth = 1;
    ctx.fillStyle = '#64748b';
    ctx.font = '10px ui-monospace, monospace';
    ctx.textAlign = 'right';
    for (let g = 0; g <= 3; g++) {
      const frac = g / 3;
      const y = padT + gh * frac;
      const val = yMax - (yMax - yMin) * frac;
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(w - padR, y);
      ctx.stroke();
      ctx.fillText(fmt(val), padL - 5, y + 3);
    }

    // 0 çizgisi (akım veya güç negatif/pozitif geçiyorsa)
    if (yMin < 0 && yMax > 0) {
      const zeroY = padT + gh * ((yMax - 0) / (yMax - yMin));
      ctx.strokeStyle = 'rgba(248, 250, 252, 0.25)';
      ctx.setLineDash([4, 4]);
      ctx.beginPath();
      ctx.moveTo(padL, zeroY);
      ctx.lineTo(w - padR, zeroY);
      ctx.stroke();
      ctx.setLineDash([]);
    }

    // Alan dolgusu + çizgi
    ctx.beginPath();
    for (let i = 0; i < pts.length; i++) {
      const x = padL + (gw * i) / (pts.length - 1);
      const y = padT + gh * ((yMax - pts[i]) / (yMax - yMin));
      if (i === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    }
    ctx.strokeStyle = chMeta.color;
    ctx.lineWidth = 2.2;
    ctx.lineJoin = 'round';
    ctx.stroke();

    ctx.lineTo(padL + gw, padT + gh);
    ctx.lineTo(padL, padT + gh);
    ctx.closePath();
    const grad = ctx.createLinearGradient(0, padT, 0, padT + gh);
    grad.addColorStop(0, chMeta.fill);
    grad.addColorStop(1, 'rgba(8, 18, 34, 0)');
    ctx.fillStyle = grad;
    ctx.fill();

    // Son nokta vurgu halkası
    const lastX = padL + gw;
    const lastY = padT + gh * ((yMax - pts[pts.length - 1]) / (yMax - yMin));
    ctx.beginPath();
    ctx.arc(lastX, lastY, 4, 0, Math.PI * 2);
    ctx.fillStyle = chMeta.color;
    ctx.fill();
    ctx.strokeStyle = '#ffffff';
    ctx.lineWidth = 1.5;
    ctx.stroke();
  }

  // =========================================================================
  // KABLO & ADAPTÖR 30 SN HIZ TESTİ
  // =========================================================================
  function toggleBenchmark() {
    haptic();
    if (benchRunning) {
      finishBenchmark(true);
      return;
    }
    if (latestSnap && !latestSnap.isPlugged) {
      showToast('Önce şarj adaptörünü / kablosunu telefona takın.');
      return;
    }
    benchRunning = true;
    benchStartTs = Date.now();
    benchSamples = [];
    $('btnBenchToggle').textContent = 'Durdur';
    $('btnBenchToggle').className = 'btn btn-danger-ghost';
    $('benchLiveBox').classList.remove('hidden');
    if (latestSnap) collectBenchmarkSample(latestSnap);

    clearInterval(benchTimer);
    benchTimer = setInterval(function () {
      const elapsed = Date.now() - benchStartTs;
      const remain = Math.max(0, benchDurationMs - elapsed);
      const pct = Math.min(100, (elapsed / benchDurationMs) * 100);
      $('benchProgressFill').style.width = pct.toFixed(1) + '%';
      $('benchCountdown').textContent = Math.ceil(remain / 1000) + ' sn';
      if (elapsed >= benchDurationMs) {
        finishBenchmark(false);
      }
    }, 250);
  }

  function collectBenchmarkSample(snap) {
    if (typeof snap.powerW !== 'number' || typeof snap.currentMa !== 'number') return;
    benchSamples.push({
      w: Math.max(0, snap.powerW),
      ma: Math.max(0, snap.currentMa),
      mv: snap.voltageMv || 0,
      tempC: snap.tempC || 0
    });
    const res = A.scoreChargerBenchmark(benchSamples, '');
    if (res.valid) {
      $('benchLiveStats').textContent = 'Ort: ' + res.avgW + ' W • Pik: ' + res.peakW + ' W • Dalgalanma: ' + res.voltRippleMv + ' mV • Isı: ' + (res.tempRiseC >= 0 ? '+' : '') + res.tempRiseC + '°C';
    }
  }

  function finishBenchmark(manual) {
    clearInterval(benchTimer);
    benchRunning = false;
    $('btnBenchToggle').textContent = 'Testi Başlat';
    $('btnBenchToggle').className = 'btn btn-primary';
    $('benchLiveBox').classList.add('hidden');

    if (benchSamples.length < 3) {
      showToast(manual ? 'Test iptal edildi.' : 'Yeterli şarj verisi alınamadı.');
      return;
    }
    const label = $('benchLabelInput').value;
    const result = A.scoreChargerBenchmark(benchSamples, label);
    if (!result.valid) {
      showToast(result.verdict);
      return;
    }
    const list = (latestState && Array.isArray(latestState.benchmarks)) ? latestState.benchmarks.slice() : [];
    list.unshift(result);
    if (list.length > 25) list.length = 25;
    if (latestState) latestState.benchmarks = list;
    if (isNative) {
      window.PilNative.saveBenchmarks(JSON.stringify(list));
    } else {
      demoState.benchmarks = list;
    }
    $('benchLabelInput').value = '';
    renderBenchmarksList();
    showToast('Test tamamlandı: ' + result.grade + ' (' + result.score + '/100)');
  }

  function renderBenchmarksList() {
    const el = $('benchList');
    const list = (latestState && Array.isArray(latestState.benchmarks)) ? latestState.benchmarks : [];
    if (list.length === 0) {
      el.innerHTML = '<div class="empty-box">Henüz kayıtlı kablo/adaptör testi yok. Şarja takıp "Testi Başlat" butonuna dokunun.</div>';
      return;
    }
    el.innerHTML = list.map(function (b) {
      const cls = b.score >= 76 ? '' : (b.score >= 50 ? 'warn' : 'danger');
      return '<div class="bench-item">' +
        '<div>' +
          '<div class="bench-item-title">' + escapeHtml(b.label) + '</div>' +
          '<div class="bench-item-meta tabular">Ort ' + b.avgW + 'W • Pik ' + b.peakW + 'W • ' + b.avgMa + 'mA • ΔV ' + b.voltRippleMv + 'mV • ΔT ' + (b.tempRiseC >= 0 ? '+' : '') + b.tempRiseC + '°C</div>' +
        '</div>' +
        '<div class="score-pill ' + cls + '">' + escapeHtml(b.grade) + '<div style="font-size:10px;opacity:0.85">' + b.score + '/100</div></div>' +
      '</div>';
    }).join('');
  }

  // =========================================================================
  // SEKME 2: SAĞLIK, ÖMÜR SİMÜLATÖRÜ & OTURUM GEÇMİŞİ
  // =========================================================================
  function renderHealthTab() {
    if (!latestSnap) return;
    const h = A.computeBatteryHealthReport(latestSnap, latestState);

    $('healthPctBig').textContent = h.healthPct > 0 ? ('%' + h.healthPct.toFixed(1)) : 'Kalibre Ediliyor';
    $('healthGradeLabel').textContent = h.gradeLabel;
    $('healthSourceBadge').textContent = 'Kaynak: ' + h.source;

    const gc = $('healthGradeCircle');
    gc.textContent = h.grade;
    gc.className = 'grade-badge ' + h.gradeTone;

    const bar = $('healthBarFill');
    bar.style.width = (h.healthPct > 0 ? Math.min(100, h.healthPct) : 12) + '%';
    bar.className = 'progress-fill ' + (h.healthPct >= 85 ? '' : (h.healthPct >= 72 ? 'warn' : 'danger'));

    $('healthEffCap').textContent = h.effectiveCapMah > 0 ? (h.effectiveCapMah + ' mAh') : '-- mAh';
    $('healthDesignCap').textContent = h.designMah > 0 ? (h.designMah + ' mAh') : '-- mAh';
    $('healthLostCap').textContent = h.lostMah > 0 ? ('-' + h.lostMah + ' mAh') : '0 mAh';

    const rEl = $('hResistance');
    rEl.textContent = h.internalResistanceMohm > 0 ? (h.internalResistanceMohm + ' mΩ') : 'Bekleniyor';
    rEl.className = 'metric-val tabular ' + (h.resistanceStatus.tone === 'danger' ? 'danger' : (h.resistanceStatus.tone === 'warn' ? 'warn' : 'good'));
    $('hResistanceSub').textContent = h.resistanceStatus.label + (h.resistanceSamplesCount > 0 ? (' (' + h.resistanceSamplesCount + ' ölçüm)') : '');

    $('hCycles').textContent = h.hardwareCycleCount !== null ? (h.hardwareCycleCount + ' döngü') : (h.trackedWearCycles + ' takip');
    $('hCyclesSub').textContent = 'Uygulama aşınma: ' + h.trackedWearCycles + ' döngü';

    const hwCode = A.healthCodeLabel(latestSnap.health);
    const hwEl = $('hHwStatus');
    hwEl.textContent = hwCode.text;
    hwEl.className = 'metric-val ' + hwCode.tone;
    $('hTechSub').textContent = 'Kimya: ' + (latestSnap.technology || 'Li-Ion/Li-Poly');

    $('hConfidence').textContent = h.confidence;
    $('hSessionsSub').textContent = h.sessionCount + ' kapasite oturumu' + (h.kernelFullMah > 0 ? (' • Kernel: ' + h.kernelFullMah + 'mAh') : '');

    drawChargeCurveChart();
    renderStandbyReports();

    // Öneriler
    $('healthAdviceList').innerHTML = h.advice.map(function (a) {
      return '<div class="advice-item ' + escapeHtml(a.tone) + '">' +
        '<div class="advice-title">' + escapeHtml(a.title) + '</div>' +
        '<div class="advice-text">' + escapeHtml(a.text) + '</div>' +
      '</div>';
    }).join('');

    renderSessionHistory();
  }

  function drawChargeCurveChart() {
    const canvas = $('chargeCurveChart');
    if (!canvas) return;
    // Önce aktif şarj oturumunun eğrisini, yoksa son kaydedilen şarj oturumunun eğrisini göster
    let curve = [];
    let sourceLabel = 'Canlı Şarj Oturumu';
    if (latestActiveSession && latestActiveSession.charging && Array.isArray(latestActiveSession.curve) && latestActiveSession.curve.length >= 2) {
      curve = latestActiveSession.curve;
    } else if (latestState && Array.isArray(latestState.chargeSessions)) {
      for (let i = 0; i < latestState.chargeSessions.length; i++) {
        const s = latestState.chargeSessions[i];
        if (s && Array.isArray(s.curve) && s.curve.length >= 2) {
          curve = s.curve;
          sourceLabel = 'Son Şarj (' + new Date(s.startTs).toLocaleDateString('tr-TR', { day: '2-digit', month: '2-digit' }) + ')';
          break;
        }
      }
    }

    const analysis = A.analyzeChargingCurve(curve);
    $('curvePeakBadge').textContent = analysis.hasData ? ('Pik ' + analysis.peakW + 'W') : '-- W';
    $('curvePeakBadge').className = 'status-pill ' + (analysis.throttled ? 'warn' : (analysis.hasData ? 'good' : 'accent'));
    $('curveMetaSub').textContent = analysis.hasData
      ? (sourceLabel + ' • Ort ' + analysis.avgW + 'W • Maks ' + analysis.peakTempC + '°C')
      : 'Her %5 adımda ortalama Watt ve sıcaklık profili';
    $('curveNoteBox').textContent = analysis.note;

    const rect = canvas.getBoundingClientRect();
    if (rect.width < 20 || rect.height < 20) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    const w = Math.round(rect.width), h = Math.round(rect.height);
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
    }
    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    if (!analysis.hasData || analysis.points.length < 2) {
      ctx.fillStyle = '#64748b';
      ctx.font = '12px sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('Şarj eğrisi için en az %10 şarj ilerlemesi bekleniyor...', w / 2, h / 2);
      return;
    }

    const pts = analysis.points;
    const padL = 36, padR = 34, padT = 14, padB = 22;
    const gw = w - padL - padR, gh = h - padT - padB;
    const maxW = Math.max(10, analysis.peakW * 1.15);

    ctx.strokeStyle = 'rgba(148,163,184,0.12)';
    ctx.lineWidth = 1;
    ctx.font = '10px ui-monospace, monospace';
    for (let g = 0; g <= 3; g++) {
      const y = padT + (gh * g) / 3;
      ctx.beginPath(); ctx.moveTo(padL, y); ctx.lineTo(w - padR, y); ctx.stroke();
      ctx.fillStyle = '#10b981'; ctx.textAlign = 'right';
      ctx.fillText(Math.round(maxW * (1 - g / 3)) + 'W', padL - 4, y + 3);
      ctx.fillStyle = '#f59e0b'; ctx.textAlign = 'left';
      ctx.fillText(Math.round(50 - g * 10) + '°', w - padR + 4, y + 3);
    }

    // X ekseni %0 - %100
    ctx.fillStyle = '#64748b'; ctx.textAlign = 'center';
    [0, 25, 50, 75, 100].forEach(function (p) {
      const x = padL + (gw * p) / 100;
      ctx.fillText('%' + p, x, h - 5);
    });

    // Watt eğrisi (yeşil)
    ctx.beginPath();
    pts.forEach(function (p, i) {
      const x = padL + (gw * p.pct) / 100;
      const y = padT + gh * (1 - Math.min(1, p.avgW / maxW));
      if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
    });
    ctx.strokeStyle = '#10b981';
    ctx.lineWidth = 2.4;
    ctx.stroke();

    // Sıcaklık eğrisi (amber kesikli, 20..50°C ölçeği)
    ctx.beginPath();
    pts.forEach(function (p, i) {
      const x = padL + (gw * p.pct) / 100;
      const tNorm = Math.max(0, Math.min(1, ((p.tempC || 30) - 20) / 30));
      const y = padT + gh * (1 - tNorm);
      if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
    });
    ctx.strokeStyle = '#f59e0b';
    ctx.setLineDash([4, 3]);
    ctx.lineWidth = 1.8;
    ctx.stroke();
    ctx.setLineDash([]);
  }

  function renderStandbyReports() {
    const el = $('standbyReportList');
    if (!el) return;
    const list = (latestState && Array.isArray(latestState.standbyReports)) ? latestState.standbyReports : [];
    if (list.length === 0) {
      el.innerHTML = '<div class="empty-box">Henüz kayıtlı Gece Bekleme raporu yok. Telefon prizsiz ve ekran kapalı 90 dk+ kaldığında (örn. gece uykusu) otomatik oluşur.</div>';
      return;
    }
    el.innerHTML = list.slice(0, 10).map(function (r) {
      const ev = A.evaluateStandbyDrain(r);
      const dt = new Date(r.startTs).toLocaleString('tr-TR', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
      const wakes = Array.isArray(r.topWakeApps) && r.topWakeApps.length > 0
        ? ('<div class="metric-sub" style="margin-top:4px;">Uyandıranlar: ' + r.topWakeApps.map(function (w) { return escapeHtml(w.name) + ' (' + w.wakes + ')'; }).join(', ') + '</div>')
        : '';
      return '<div class="session-item">' +
        '<div class="session-top tabular">' +
          '<span>🌙 %' + Math.round(r.startLevel) + ' → %' + Math.round(r.endLevel) + ' (-%' + r.dropPct + ' • ' + r.pctPerHour + '%/sa)</span>' +
          '<span class="status-pill ' + ev.tone + '" style="font-size:10.5px;padding:3px 7px;">' + escapeHtml(ev.label) + '</span>' +
        '</div>' +
        '<div class="session-meta tabular">' +
          '<span>⏱️ ' + A.formatDuration(r.durationMs) + '</span>' +
          '<span>Derin Uyku: %' + r.deepSleepPct + '</span>' +
          '<span>🌡️ ' + r.avgTempC + '°C</span>' +
          '<span>' + dt + '</span>' +
        '</div>' +
        wakes +
      '</div>';
    }).join('');
  }

  function updateWearSimulator() {
    let from = parseInt($('simFrom').value, 10);
    let to = parseInt($('simTo').value, 10);
    if (to <= from + 5) {
      to = Math.min(100, from + 10);
      $('simTo').value = to;
    }
    $('simFromVal').textContent = '%' + from;
    $('simToVal').textContent = '%' + to;
    const wear = A.computeLiIonWearCycles(from, to);
    const fullWear = A.computeLiIonWearCycles(0, 100) || 1;
    const mult = wear > 0.01 ? (fullWear / wear) : 10;
    $('simSelectedWear').textContent = wear.toFixed(2) + ' döngü';
    $('wearGainBadge').textContent = mult.toFixed(1) + '× Ömür';
    $('wearGainBadge').className = 'status-pill ' + (mult >= 2.5 ? 'good' : (mult >= 1.5 ? 'warn' : 'danger'));
  }

  function renderSessionHistory() {
    const el = $('sessionHistoryList');
    const key = currentSessionFilter === 'charge' ? 'chargeSessions' : 'dischargeSessions';
    const list = (latestState && Array.isArray(latestState[key])) ? latestState[key] : [];
    if (list.length === 0) {
      el.innerHTML = '<div class="empty-box">Henüz kaydedilmiş ' + (currentSessionFilter === 'charge' ? 'şarj' : 'deşarj') + ' oturumu yok. 7/24 izleme aktifken her oturum otomatik kaydedilir.</div>';
      return;
    }
    el.innerHTML = list.slice(0, 30).map(function (s) {
      const dt = new Date(s.startTs).toLocaleString('tr-TR', { day: '2-digit', month: '2-digit', hour: '2-digit', minute: '2-digit' });
      const sign = s.type === 'charge' ? '+' : '-';
      const estTag = s.estCapacityMah ? ('<span>🎯 Tahmini: <strong>' + s.estCapacityMah + ' mAh</strong></span>') : '';
      const wearTag = s.type === 'charge' ? ('<span>🔄 Aşınma: ' + (s.wearCycles || 0) + '</span>') : '';
      return '<div class="session-item">' +
        '<div class="session-top tabular">' +
          '<span>' + (s.type === 'charge' ? '⚡ ' : '🔋 ') + '%' + Math.round(s.startLevel) + ' → %' + Math.round(s.endLevel) + ' (' + sign + Math.round(s.mah) + ' mAh)</span>' +
          '<span style="font-size:11.5px;color:var(--muted)">' + dt + '</span>' +
        '</div>' +
        '<div class="session-meta tabular">' +
          '<span>⏱️ ' + A.formatDuration(s.durationMs) + '</span>' +
          '<span>Ort ' + s.avgW + 'W / Pik ' + s.peakW + 'W</span>' +
          '<span>🌡️ Maks ' + s.peakTempC + '°C</span>' +
          estTag + wearTag +
        '</div>' +
      '</div>';
    }).join('');
  }

  // =========================================================================
  // SEKME 3: GENEL YÖNETİM ODASI (MERKEZ, UYGULAMALAR, CANLI AKIŞ, ÖNBELLEK)
  // =========================================================================
  function getWhitelistSet() {
    const arr = (latestState && Array.isArray(latestState.whitelistPackages)) ? latestState.whitelistPackages : [];
    return new Set(arr);
  }

  function toggleWhitelistPkg(pkg, appName) {
    const set = getWhitelistSet();
    let added = false;
    if (set.has(pkg)) {
      if (pkg === 'com.erhan.pildoktoru') { showToast('Pil Doktoru Pro her zaman korumalıdır.'); return; }
      set.delete(pkg);
    } else {
      set.add(pkg);
      added = true;
    }
    const nextArr = Array.from(set);
    if (latestState) latestState.whitelistPackages = nextArr;
    if (isNative) window.PilNative.saveWhitelist(JSON.stringify(nextArr));
    else demoState.whitelistPackages = nextArr;
    renderAppUsage();
    renderCommandCenter();
    showToast(added ? ('🛡️ ' + appName + ' korumalı listeye eklendi') : (appName + ' korumalı listeden çıkarıldı'));
  }

  function fetchQuickControls() {
    try {
      if (isNative) {
        latestControls = JSON.parse(window.PilNative.getQuickControlStates());
      } else {
        latestControls = { brightnessPct: 68, brightnessAuto: true, bluetoothOn: true, locationOn: true, wifiOn: true, powerSave: false, ramUsedPct: 78, ramAvailMb: 2640, ramTotalMb: 12000 };
      }
      renderCommandCenter();
    } catch (e) {}
  }

  function renderCommandCenter() {
    if (!latestSnap) return;
    const opt = A.computeOptimizationScore(latestSnap, latestDevice, latestControls);
    $('optScoreBig').textContent = opt.score + ' / 100';
    $('optScoreLabel').textContent = opt.label;
    const og = $('optGradeCircle');
    og.textContent = opt.grade;
    og.className = 'grade-badge ' + opt.tone;
    const ob = $('optBarFill');
    ob.style.width = opt.score + '%';
    ob.className = 'progress-fill ' + (opt.score >= 82 ? '' : (opt.score >= 65 ? 'warn' : 'danger'));

    // Korumalı liste sayısı & Otomatik RAM ayarı
    const wlCount = getWhitelistSet().size;
    $('wlCountBadge').textContent = '🛡️ ' + wlCount + ' Korumalı';
    const st = (latestState && latestState.settings) ? latestState.settings : {};
    $('setAutoRamGuard').checked = !!st.autoRamGuardEnabled;
    $('setAutoRamThreshold').value = st.autoRamThresholdPct || 85;
    $('lblAutoRamPct').textContent = '%' + (st.autoRamThresholdPct || 85);

    // Müdahale kartları
    const actEl = $('optActionsList');
    if (opt.actions.length === 0) {
      actEl.innerHTML = '<div class="advice-item good"><div class="advice-title">✅ Tüm Pil Etkenleri İdeal</div><div class="advice-text">Parlaklık, sıcaklık, RAM ve bağlantı ayarları şu an dengeli görünüyor.</div></div>';
    } else {
      actEl.innerHTML = '';
      opt.actions.forEach(function (a) {
        const row = document.createElement('div');
        row.className = 'opt-action-row ' + a.tone;
        row.innerHTML = '<div class="opt-action-info"><div class="advice-title">' + escapeHtml(a.title) + '</div><div class="advice-text">' + escapeHtml(a.desc) + '</div></div>';
        const btn = document.createElement('button');
        btn.className = 'btn btn-xs btn-primary';
        btn.textContent = a.btnText;
        btn.onclick = function () {
          haptic();
          if (a.action === 'ram_cleanup') triggerSmartRamCleanup();
          else if (a.action === 'goto_flow') switchCmdPane('flow');
          else if (a.action === 'goto_apps') switchCmdPane('apps');
          else if (a.setting && isNative) window.PilNative.openSystemSetting(a.setting);
          else showToast(a.btnText + ' (Android cihazda sistem ayarını açar)');
        };
        row.appendChild(btn);
        actEl.appendChild(row);
      });
    }

    renderFlowConsole();
  }

  function renderFlowConsole() {
    const el = $('flowStepsConsole');
    if (!el) return;
    const lines = [];
    // Önce canlı akış adımları
    for (let i = liveFlowSteps.length - 1; i >= 0; i--) {
      lines.push(liveFlowSteps[i]);
    }
    // Sonra kalıcı işlem geçmişi
    const hist = (latestState && Array.isArray(latestState.actionLogs)) ? latestState.actionLogs : [];
    for (let i = 0; i < hist.length && lines.length < 15; i++) {
      const h = hist[i];
      lines.push({ ts: h.ts, message: h.title + ' — ' + h.detail, tone: 'good' });
    }
    if (lines.length === 0) {
      el.innerHTML = '<div class="flow-line"><span class="flow-msg" style="color:var(--muted)">Henüz işlem akışı yok. "Akıllı RAM Temizle" veya uygulama müdahalelerini başlattığınızda her adım burada canlı akar.</span></div>';
      return;
    }
    el.innerHTML = lines.map(function (l) {
      const t = new Date(l.ts || Date.now()).toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
      return '<div class="flow-line"><span class="flow-msg ' + escapeHtml(l.tone || '') + '">' + escapeHtml(l.message) + '</span><span class="flow-ts tabular">' + t + '</span></div>';
    }).join('');
  }

  function triggerSmartRamCleanup() {
    if (ramOptRunning) return;
    haptic();
    ramOptRunning = true;
    liveFlowSteps = [];
    $('btnRunRamOpt').disabled = true;
    $('btnRunRamOpt').textContent = '⏳ Çalışıyor...';
    $('flowLiveBadge').textContent = 'Akış Aktif';
    $('flowLiveBadge').className = 'status-pill warn';
    $('flowLiveProgressWrap').classList.remove('hidden');
    $('flowProgressFill').style.width = '12%';
    renderFlowConsole();

    if (isNative) {
      window.PilNative.runSmartRamCleanup();
    } else {
      const demoSteps = [
        { step: 1, total: 5, message: 'Bellek durumu okundu: %78 kullanımda (Boş: 2640 MB)', tone: 'accent' },
        { step: 2, total: 5, message: 'Korumalı liste uygulandı (3 kullanıcı + sistem uygulaması hariç)', tone: 'good' },
        { step: 3, total: 5, message: '16 arka plan paketi analiz ediliyor ve önbellek süreçleri serbest bırakılıyor...', tone: 'accent' },
        { step: 4, total: 5, message: '16 paketin arka plan süreci kırpıldı • Boş RAM: 3120 MB (+480 MB)', tone: 'good' },
        { step: 5, total: 5, message: 'Tamamlandı! Manuel RAM optimizasyonu: +480 MB serbest (%78 → %74)', tone: 'good' }
      ];
      demoSteps.forEach(function (st, idx) {
        setTimeout(function () {
          window.onNativeFlowStep(JSON.stringify(Object.assign({ ts: Date.now() }, st)));
          if (idx === demoSteps.length - 1) {
            window.onNativeRamCleanupDone(JSON.stringify({ ok: true, freedMb: 480, killedPackages: 16 }));
          }
        }, (idx + 1) * 320);
      });
    }
  }

  window.onNativeFlowStep = function (rawJson) {
    try {
      const ev = JSON.parse(rawJson);
      liveFlowSteps.push({
        ts: ev.ts || Date.now(),
        message: '[' + ev.step + '/' + ev.total + '] ' + ev.message,
        tone: ev.tone || 'accent'
      });
      const pct = ev.total > 0 ? Math.round((ev.step / ev.total) * 100) : 50;
      $('flowProgressFill').style.width = pct + '%';
      renderFlowConsole();
    } catch (e) {}
  };

  window.onNativeRamCleanupDone = function (rawJson) {
    ramOptRunning = false;
    $('btnRunRamOpt').disabled = false;
    $('btnRunRamOpt').textContent = '🧹 Akıllı RAM Temizle';
    $('flowLiveBadge').textContent = 'Tamamlandı';
    $('flowLiveBadge').className = 'status-pill good';
    setTimeout(function () { $('flowLiveProgressWrap').classList.add('hidden'); }, 1500);
    try {
      const res = JSON.parse(rawJson);
      if (res.ok) {
        showToast('+' + res.freedMb + ' MB RAM serbest bırakıldı (' + res.killedPackages + ' paket)');
      }
    } catch (e) {}
    fetchLiveTelemetry();
    fetchQuickControls();
    fetchDeviceDiagnostics();
  };

  function switchCmdPane(pane) {
    haptic();
    currentCmdPane = pane;
    $('cmdSubtabs').querySelectorAll('.subtab-btn').forEach(function (b) {
      b.classList.toggle('active', b.dataset.cmd === pane);
    });
    document.querySelectorAll('.cmd-pane').forEach(function (p) {
      p.classList.toggle('active', p.id === 'cmd-' + pane);
    });
    if (pane === 'center') {
      fetchQuickControls();
      renderUsageSummary();
    } else if (pane === 'apps') {
      fetchAppUsage();
    } else if (pane === 'flow') {
      fetchLiveProcessFlow();
    } else if (pane === 'cache') {
      startAppCacheAudit();
    }
  }

  function renderUsageSummary() {
    if (!latestSnap) return;
    const s = latestSnap;
    const deepPct = Math.max(0, Math.min(100, s.deepSleepPct || 0));
    $('deepSleepBadge').textContent = '%' + deepPct.toFixed(1) + ' Uyku';
    $('deepSleepBadge').className = 'status-pill ' + (deepPct >= 50 ? 'good' : (deepPct >= 30 ? 'warn' : 'danger'));
    $('sleepBarDeep').style.width = deepPct.toFixed(1) + '%';
    $('sleepBarAwake').style.width = (100 - deepPct).toFixed(1) + '%';
    $('uDeepSleepDur').textContent = A.formatDuration(s.deepSleepMs);
    $('uAwakeDur').textContent = A.formatDuration(s.uptimeMs);

    const effCap = (A.computeBatteryHealthReport(s, latestState).effectiveCapMah) || s.designMah || 4500;
    const dis = A.estimateDischargeTimes(s, latestState, effCap);
    $('uScreenOnRate').textContent = dis.screenOnMa + ' mA';
    $('uScreenOnSub').textContent = 'Kalan ekran açık: ' + A.formatDuration(dis.screenOnMs);
    $('uScreenOffRate').textContent = dis.screenOffMa + ' mA';
    $('uScreenOffSub').textContent = 'Kalan bekleme: ' + A.formatDuration(dis.screenOffMs);

    renderDrainFactors();
    renderCommandCenter();
  }

  function renderDrainFactors() {
    const el = $('drainFactorsGrid');
    if (!el) return;
    const chips = [];
    if (latestDevice && latestDevice.display) {
      const b = latestDevice.display.brightnessPct;
      if (b >= 0) chips.push({ t: '☀️ Parlaklık: %' + b + (latestDevice.display.brightnessAuto ? ' (Oto)' : ''), c: b >= 75 ? 'warn' : 'good' });
      const hz = latestDevice.display.refreshHz;
      if (hz > 0) chips.push({ t: '🎞️ Ekran: ' + Math.round(hz) + ' Hz', c: hz >= 90 ? 'warn' : 'good' });
    }
    if (latestDevice && latestDevice.network) {
      const n = latestDevice.network;
      if (n.transport === 'Wi-Fi') {
        const wInfo = n.wifiRssi !== undefined ? (n.wifiRssi + ' dBm' + (n.wifiBand ? (' • ' + n.wifiBand) : '')) : 'Bağlı';
        chips.push({ t: '📶 Wi-Fi: ' + wInfo, c: (n.wifiRssi !== undefined && n.wifiRssi < -75) ? 'warn' : 'good' });
      } else if (n.transport === 'Mobil Veri') {
        const cInfo = [n.cellType || 'Mobil', n.cellDbm !== undefined ? (n.cellDbm + ' dBm') : ''].filter(Boolean).join(' • ');
        chips.push({ t: '📡 ' + cInfo, c: (n.cellDbm !== undefined && n.cellDbm < -105) ? 'warn' : 'good' });
      } else {
        chips.push({ t: '📡 ' + (n.transport || 'Ağ Yok'), c: '' });
      }
      if (n.cellDbm !== undefined && n.transport === 'Wi-Fi') {
        chips.push({ t: '📶 Hat: ' + (n.cellType || 'Hücresel') + ' (' + n.cellDbm + ' dBm)', c: n.cellDbm < -108 ? 'warn' : '' });
      }
    }
    if (latestSnap) {
      chips.push({ t: latestSnap.powerSave ? '🔋 Güç Tasarrufu: Açık' : '⚡ Güç Tasarrufu: Kapalı', c: latestSnap.powerSave ? 'good' : '' });
      chips.push({ t: '🌡️ Termal: ' + A.thermalStatusLabel(latestSnap.thermalStatus).text, c: latestSnap.thermalStatus >= 2 ? 'warn' : 'good' });
      chips.push({ t: latestSnap.ignoringOpt ? '🛡️ Arka Plan: Kısıtsız' : '⚠️ Pil Kısıtlı', c: latestSnap.ignoringOpt ? 'good' : 'warn' });
    }
    el.innerHTML = chips.map(function (ch) {
      return '<span class="factor-chip ' + ch.c + '">' + escapeHtml(ch.t) + '</span>';
    }).join('');
  }

  function renderAppUsage() {
    const el = $('appUsageContainer');
    if (!latestUsage || !latestUsage.permissionGranted) {
      el.innerHTML = '<div class="empty-box">' +
        '<div style="font-weight:700;color:var(--text);margin-bottom:6px;">🔐 Kullanım Erişimi İzni Gerekli</div>' +
        '<div style="margin-bottom:10px;">Pili sömüren uygulamaları görmek ve doğrudan müdahale etmek için Android Kullanım Erişimi iznini verin.</div>' +
        '<button id="btnGrantUsageInline" class="btn btn-sm btn-primary">Kullanım Erişimini Aç</button>' +
      '</div>';
      const btn = $('btnGrantUsageInline');
      if (btn) btn.onclick = function () { if (isNative) window.PilNative.openUsageAccessSettings(); };
      return;
    }

    const showSys = $('chkShowSysApps').checked;
    const apps = (latestUsage.apps || []).filter(function (a) { return showSys || !a.isSystem; });
    const wl = getWhitelistSet();
    $('appUsageSub').textContent = 'Ekran açık referans: ~' + (latestUsage.usedDrainRateMa || 420) + ' mA • 🛡️ ' + wl.size + ' korumalı';

    if (apps.length === 0) {
      el.innerHTML = '<div class="empty-box">Seçilen zaman aralığında uygulama kullanım kaydı bulunamadı.</div>';
      return;
    }

    el.innerHTML = '';
    apps.forEach(function (a) {
      const isProtected = wl.has(a.pkg);
      const wrap = document.createElement('div');
      wrap.className = 'usage-item';
      wrap.innerHTML =
        '<div class="usage-row">' +
          '<span class="usage-name">' + (isProtected ? '🛡️ ' : '') + escapeHtml(a.name) + (a.isSystem ? ' <span style="font-size:10px;color:var(--muted)">(Sistem)</span>' : '') + '</span>' +
          '<span class="usage-val tabular">~' + a.estMah + ' mAh (~%' + a.estBattPct + ')</span>' +
        '</div>' +
        '<div class="usage-sub tabular">Ön Plan: ' + A.formatDuration(a.fgMs) + ' • Pay: %' + a.sharePct + '</div>' +
        '<div class="progress-bar"><div class="progress-fill accent" style="width:' + Math.min(100, Math.max(3, a.sharePct)) + '%"></div></div>';

      const bar = document.createElement('div');
      bar.className = 'app-action-bar';

      const btnSleep = document.createElement('button');
      btnSleep.className = 'act-pill sleep';
      btnSleep.textContent = '🌙 Uykuya Al / Kısıtla';
      btnSleep.onclick = function () {
        haptic();
        if (isNative) window.PilNative.openAppSettings(a.pkg);
        else showToast(a.name + ' pil kısıtlama ayarları');
      };
      bar.appendChild(btnSleep);

      if (a.pkg !== 'com.erhan.pildoktoru') {
        const btnStop = document.createElement('button');
        btnStop.className = 'act-pill stop';
        btnStop.textContent = '⏹ Durdur';
        btnStop.onclick = function () {
          haptic();
          if (isNative) {
            try {
              const r = JSON.parse(window.PilNative.killAppBackground(a.pkg));
              liveFlowSteps.push({ ts: Date.now(), message: a.name + ' arka plan süreci durduruldu' + (r.freedMb > 0 ? (' (+' + r.freedMb + ' MB)') : ''), tone: 'good' });
              showToast(a.name + ' arka planı durduruldu' + (r.freedMb > 0 ? (' (+' + r.freedMb + ' MB)') : ''));
              fetchQuickControls();
            } catch (e) {}
          } else {
            showToast(a.name + ' arka planı durduruldu');
          }
        };
        bar.appendChild(btnStop);
      }

      const btnProt = document.createElement('button');
      btnProt.className = 'act-pill protect' + (isProtected ? ' on' : '');
      btnProt.textContent = isProtected ? '🛡️ Korumalı' : '🛡️ Koru';
      btnProt.onclick = function () { haptic(); toggleWhitelistPkg(a.pkg, a.name); };
      bar.appendChild(btnProt);

      if (!a.isSystem && a.pkg !== 'com.erhan.pildoktoru') {
        const btnDel = document.createElement('button');
        btnDel.className = 'act-pill del';
        btnDel.textContent = '🗑️ Kaldır';
        btnDel.onclick = function () {
          haptic();
          if (isNative) window.PilNative.uninstallApp(a.pkg);
          else showToast(a.name + ' kaldırma penceresi');
        };
        bar.appendChild(btnDel);
      }

      wrap.appendChild(bar);
      el.appendChild(wrap);
    });
  }

  function fetchLiveProcessFlow() {
    try {
      if (isNative) {
        latestFlowData = JSON.parse(window.PilNative.getLiveProcessFlow(currentFlowMinutes));
      } else {
        const now = Date.now();
        latestFlowData = {
          permissionGranted: true,
          minutesBack: currentFlowMinutes,
          totalEvents: 4,
          topWakeApps: [{ pkg: 'com.whatsapp', name: 'WhatsApp', events: 5, fgsStarts: 2 }, { pkg: 'com.google.android.youtube', name: 'YouTube', events: 3, fgsStarts: 1 }],
          events: [
            { ts: now - 45000, pkg: 'com.whatsapp', name: 'WhatsApp', label: '🛰️ Arka Plan Servisi Başladı', tone: 'warn', isService: true },
            { ts: now - 120000, pkg: 'com.google.android.youtube', name: 'YouTube', label: '▶ Ön Planda Açıldı', tone: 'good', isService: false },
            { ts: now - 240000, pkg: 'com.android.chrome', name: 'Chrome', label: '⏸ Arka Plana Geçti', tone: 'muted', isService: false }
          ]
        };
      }
      renderLiveProcessFlow();
    } catch (e) {}
  }

  function renderLiveProcessFlow() {
    const wakeEl = $('topWakeAppsBox');
    const listEl = $('liveFlowEventsList');
    if (!latestFlowData || !latestFlowData.permissionGranted) {
      wakeEl.innerHTML = '';
      listEl.innerHTML = '<div class="empty-box">Canlı arka plan servis ve işlem akışını izlemek için Kullanım Erişimi izni gereklidir.<br><br><button id="btnGrantFlowPerm" class="btn btn-sm btn-primary">İzni Aç</button></div>';
      const b = $('btnGrantFlowPerm');
      if (b) b.onclick = function () { if (isNative) window.PilNative.openUsageAccessSettings(); };
      return;
    }

    $('liveFlowSub').textContent = 'Son ' + latestFlowData.minutesBack + ' dk içinde ' + (latestFlowData.totalEvents || 0) + ' gerçek sistem olayı';
    const wakes = latestFlowData.topWakeApps || [];
    wakeEl.innerHTML = wakes.map(function (w) {
      return '<span class="factor-chip ' + (w.fgsStarts > 0 ? 'warn' : '') + '">' + escapeHtml(w.name) + ' • ' + w.events + (w.fgsStarts > 0 ? (' (' + w.fgsStarts + ' servis)') : '') + '</span>';
    }).join('');

    const evs = latestFlowData.events || [];
    if (evs.length === 0) {
      listEl.innerHTML = '<div class="empty-box">Bu aralıkta kaydedilmiş işlem olayı yok.</div>';
      return;
    }
    listEl.innerHTML = '';
    evs.forEach(function (ev) {
      const row = document.createElement('div');
      row.className = 'flow-event-item';
      const t = new Date(ev.ts).toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
      row.innerHTML = '<div><div class="sensor-name">' + escapeHtml(ev.name) + ' <span style="font-size:10.5px;color:var(--muted)">' + t + '</span></div>' +
        '<div class="flow-msg ' + escapeHtml(ev.tone || '') + '" style="font-size:11.5px;margin-top:2px;">' + escapeHtml(ev.label) + '</div></div>';
      if (ev.pkg !== 'com.erhan.pildoktoru') {
        const btn = document.createElement('button');
        btn.className = 'act-pill sleep';
        btn.textContent = '🌙 Kısıtla';
        btn.onclick = function () { haptic(); if (isNative) window.PilNative.openAppSettings(ev.pkg); };
        row.appendChild(btn);
      }
      listEl.appendChild(row);
    });
  }

  function startAppCacheAudit() {
    $('cacheAuditList').innerHTML = '<div class="empty-box">⏳ Paket önbellekleri güvenli (salt-okunur) olarak taranıyor...</div>';
    if (isNative) {
      window.PilNative.startAppCacheAudit();
    } else {
      setTimeout(function () {
        window.onNativeCacheAuditDone(JSON.stringify({
          supported: true, permissionGranted: true, ownCacheBytes: 245000,
          totalCacheBytes: 1.42 * 1024 ** 3, totalDataBytes: 6.8 * 1024 ** 3, scannedApps: 94,
          apps: [
            { pkg: 'com.google.android.youtube', name: 'YouTube', isSystem: false, cacheBytes: 512 * 1024 ** 2, dataBytes: 140 * 1024 ** 2 },
            { pkg: 'com.android.chrome', name: 'Chrome', isSystem: false, cacheBytes: 380 * 1024 ** 2, dataBytes: 290 * 1024 ** 2 },
            { pkg: 'com.whatsapp', name: 'WhatsApp', isSystem: false, cacheBytes: 124 * 1024 ** 2, dataBytes: 1850 * 1024 ** 2 }
          ]
        }));
      }, 250);
    }
  }

  window.onNativeCacheAuditDone = function (rawJson) {
    try {
      latestCacheAudit = JSON.parse(rawJson);
      renderCacheAudit();
    } catch (e) {}
  };

  function renderCacheAudit() {
    renderCacheAssistantUi();
    const d = latestCacheAudit;
    const listEl = $('cacheAuditList');
    if (!d) return;
    if (!d.permissionGranted) {
      $('cTotalCache').textContent = '--';
      $('cTotalData').textContent = '--';
      listEl.innerHTML = '<div class="empty-box">Uygulama önbellek boyutlarını güvenle okumak için Android Kullanım Erişimi izni gerekir.<br><br><button id="btnGrantCachePerm" class="btn btn-sm btn-primary">İzni Aç</button></div>';
      const b = $('btnGrantCachePerm');
      if (b) b.onclick = function () { if (isNative) window.PilNative.openUsageAccessSettings(); };
      return;
    }

    $('cTotalCache').textContent = A.formatBytes(d.totalCacheBytes || 0);
    $('cTotalData').textContent = A.formatBytes(d.totalDataBytes || 0);
    $('cacheAuditSub').textContent = (d.scannedApps || 0) + ' paket incelendi • Kendi geçici: ' + A.formatBytes(d.ownCacheBytes || 0);

    const apps = d.apps || [];
    if (apps.length === 0) {
      listEl.innerHTML = '<div class="empty-box">1 MB üstü önbellek biriktiren uygulama bulunamadı — sistem tertemiz!</div>';
      return;
    }

    const wl = new Set((latestState && latestState.whitelistPackages) || []);
    listEl.innerHTML = '';
    apps.forEach(function (a) {
      const isProt = wl.has(a.pkg);
      const row = document.createElement('div');
      row.className = 'cache-item';
      row.innerHTML = '<div><div class="sensor-name">' + (isProt ? '🛡️ ' : '') + escapeHtml(a.name) + '</div>' +
        '<div class="sensor-vendor tabular">Önbellek: <strong style="color:var(--warn)">' + A.formatBytes(a.cacheBytes) + '</strong> • Veri (Korumalı): ' + A.formatBytes(a.dataBytes) + '</div></div>';
      const btn = document.createElement('button');
      btn.className = 'act-pill stop';
      btn.textContent = '🧹 Önbellek';
      btn.onclick = function () {
        haptic();
        showToast(a.name + ' → Depolama → Önbelleği Temizle seçin (Veriyi Sil\'e basmayın!)');
        if (isNative) window.PilNative.openAppSettings(a.pkg);
      };
      row.appendChild(btn);
      listEl.appendChild(row);
    });
  }

  function getFilteredCacheTargets() {
    const apps = (latestCacheAudit && Array.isArray(latestCacheAudit.apps)) ? latestCacheAudit.apps : [];
    const s = (latestState && latestState.settings) ? latestState.settings : {};
    const skipWl = s.cacheSkipWhitelist !== false;
    const includeSys = !!s.cacheIncludeSystem;
    const wl = new Set((latestState && latestState.whitelistPackages) || []);
    return apps.filter(function (a) {
      if (!a || !a.pkg || a.pkg === 'com.erhan.pildoktoru') return false;
      if ((a.cacheBytes || 0) < 1024 * 1024) return false;
      if (skipWl && wl.has(a.pkg)) return false;
      if (!includeSys && a.isSystem) return false;
      return true;
    });
  }

  function renderCacheAssistantUi() {
    const accOn = latestPerms ? !!latestPerms.accessibilityCache : (isNative && window.PilNative.isCacheAssistantEnabled ? window.PilNative.isCacheAssistantEnabled() : false);
    const sdkInt = latestPerms ? (latestPerms.sdkInt || 0) : 0;
    const targets = getFilteredCacheTargets();
    const totalTargetBytes = targets.reduce(function (acc, x) { return acc + (x.cacheBytes || 0); }, 0);

    const pill = $('cacheAssistPill');
    const sub = $('cacheAssistSub');
    const btnClean = $('btnCleanAllCaches');
    const btnStop = $('btnStopCacheClean');
    const btnAcc = $('btnOpenAccSettings');
    const hint = $('accRestrictedHint');

    if (pill) {
      if (cacheSweepRunning) {
        pill.textContent = 'Temizleniyor...';
        pill.className = 'status-pill accent';
      } else if (accOn) {
        pill.textContent = '✓ Asistan Aktif';
        pill.className = 'status-pill good';
      } else {
        pill.textContent = 'Asistan Kapalı';
        pill.className = 'status-pill';
      }
    }
    if (sub) {
      if (accOn) {
        sub.textContent = targets.length > 0
          ? (targets.length + ' uygulama seçili (~' + A.formatBytes(totalTargetBytes) + ') — tek tıkla güvenle temizlemeye hazır')
          : 'Asistan aktif — temizlenecek 1 MB+ önbellek bulunmuyor';
      } else {
        sub.textContent = 'Tek-tık temizleme için Asistanı açabilir veya izinsiz "Sıralı Manuel" kullanabilirsiniz';
      }
    }
    if (btnClean) {
      btnClean.disabled = cacheSweepRunning;
      btnClean.textContent = cacheSweepRunning
        ? '⏳ Temizleniyor...'
        : ('🧹 Tüm Önbellekleri Temizle' + (targets.length > 0 ? (' (' + targets.length + ')') : ''));
    }
    if (btnStop) btnStop.classList.toggle('hidden', !cacheSweepRunning);
    if (btnAcc) btnAcc.classList.toggle('hidden', accOn);
    if (hint) hint.classList.toggle('hidden', accOn || sdkInt < 33);

    const mBar = $('manualCacheQueueBar');
    if (mBar) {
      if (manualCacheQueue.length > 0 && manualCacheIdx < manualCacheQueue.length) {
        const cur = manualCacheQueue[manualCacheIdx];
        mBar.classList.remove('hidden');
        if ($('manualCacheQueueText')) {
          $('manualCacheQueueText').textContent = 'Sıralı Tur (' + (manualCacheIdx + 1) + '/' + manualCacheQueue.length + '): ' + cur.name + ' (' + A.formatBytes(cur.cacheBytes) + ')';
        }
      } else {
        mBar.classList.add('hidden');
      }
    }
  }

  function triggerBulkCacheClean() {
    if (cacheSweepRunning) return;
    if (!latestCacheAudit || !latestCacheAudit.permissionGranted) {
      showToast('Önce önbellek taraması için Kullanım Erişimi iznini açın.');
      if (isNative) window.PilNative.openUsageAccessSettings();
      return;
    }
    const targets = getFilteredCacheTargets();
    if (targets.length === 0) {
      showToast('Seçili filtrelerde 1 MB üstü temizlenecek önbellek bulunamadı.');
      return;
    }
    const accOn = latestPerms ? !!latestPerms.accessibilityCache : false;
    if (isNative && !accOn) {
      showToast('Tek-tık otomatik tıklama için Erişilebilirlik → "Pil Doktoru Pro — Güvenli Önbellek Asistanı"nı açın.');
      if (window.PilNative.openAccessibilitySettings) window.PilNative.openAccessibilitySettings();
      return;
    }

    const totalMb = A.formatBytes(targets.reduce(function (a, b) { return a + (b.cacheBytes || 0); }, 0));
    if (!confirm(targets.length + ' uygulamanın toplam ~' + totalMb + ' önbelleği Android\'in resmi "Önbelleği Temizle" butonuyla temizlenecek.\n\nKişisel verileriniz ve dosyalarınız kesinlikle korunur. Başlatılsın mı?')) {
      return;
    }

    cacheSweepRunning = true;
    manualCacheQueue = [];
    if ($('cacheSweepProgressBox')) $('cacheSweepProgressBox').classList.remove('hidden');
    if ($('cacheSweepText')) $('cacheSweepText').textContent = 'Güvenli önbellek turu başlatılıyor...';
    if ($('cacheSweepCount')) $('cacheSweepCount').textContent = '0/' + targets.length;
    if ($('cacheSweepFill')) $('cacheSweepFill').style.width = '5%';
    renderCacheAssistantUi();

    if (isNative && window.PilNative.startBulkCacheClean) {
      try {
        const res = JSON.parse(window.PilNative.startBulkCacheClean(JSON.stringify(targets)));
        if (!res || !res.ok) {
          cacheSweepRunning = false;
          renderCacheAssistantUi();
          showToast((res && res.error) ? res.error : 'Önbellek asistanı başlatılamadı.');
          if (res && res.needsAccessibility && window.PilNative.openAccessibilitySettings) {
            window.PilNative.openAccessibilitySettings();
          }
        }
      } catch (e) {
        cacheSweepRunning = false;
        renderCacheAssistantUi();
      }
    } else {
      let i = 0;
      let freed = 0;
      const t = setInterval(function () {
        if (!cacheSweepRunning || i >= targets.length) {
          clearInterval(t);
          window.onNativeCacheSweepDone(JSON.stringify({ ok: true, aborted: false, total: targets.length, cleanedCount: i, skippedCount: 0, freedBytesEst: freed }));
          return;
        }
        freed += targets[i].cacheBytes;
        i++;
        window.onNativeCacheSweepProgress(JSON.stringify({ index: i, total: targets.length, appName: targets[i - 1].name, cleanedCount: i, skippedCount: 0, freedBytesEst: freed, message: 'Temizlendi: ' + targets[i - 1].name }));
      }, 450);
    }
  }

  function startManualCacheTour() {
    const targets = getFilteredCacheTargets();
    if (targets.length === 0) {
      showToast('Temizlenecek 1 MB üstü uygulama bulunamadı.');
      return;
    }
    manualCacheQueue = targets;
    manualCacheIdx = 0;
    renderCacheAssistantUi();
    advanceManualCacheTour();
  }

  function advanceManualCacheTour() {
    if (manualCacheIdx >= manualCacheQueue.length) {
      manualCacheQueue = [];
      manualCacheIdx = 0;
      renderCacheAssistantUi();
      showToast('Sıralı manuel önbellek turu tamamlandı!');
      startAppCacheAudit();
      return;
    }
    const cur = manualCacheQueue[manualCacheIdx];
    manualCacheIdx++;
    renderCacheAssistantUi();
    showToast(cur.name + ' → Depolama → Önbelleği Temizle (Geri dönünce Sonrakini Aç\'a basın)');
    if (isNative) window.PilNative.openAppSettings(cur.pkg);
  }

  // =========================================================================
  // SEKME 4: DONANIM, CPU, TERMAL, SENSÖRLER & SYSFS
  // =========================================================================
  function renderHardware() {
    const d = latestDevice;
    if (!d) return;

    // CPU Çekirdekleri
    const sys = d.system || {};
    $('cpuMetaSub').textContent = (sys.socModel || sys.hardware || 'SoC') + ' • ' + (d.coreCount || 0) + ' Çekirdek • ' + (sys.abi || '');
    const cores = d.cpuCores || [];
    $('cpuCoresGrid').innerHTML = cores.map(function (c) {
      const pct = (c.curMhz > 0 && c.maxMhz > 0) ? Math.min(100, Math.round((c.curMhz / c.maxMhz) * 100)) : 0;
      const hzTxt = c.curMhz > 0 ? (c.curMhz + ' MHz') : 'Uyku / Kısıtlı';
      return '<div class="cpu-core">' +
        '<div class="cpu-core-top tabular"><span>CPU ' + c.index + '</span><span class="cpu-core-hz">' + hzTxt + '</span></div>' +
        '<div class="progress-bar"><div class="progress-fill ' + (pct > 80 ? 'warn' : 'accent') + '" style="width:' + pct + '%"></div></div>' +
        '<div class="metric-sub tabular">' + (c.maxMhz > 0 ? ('Maks ' + c.maxMhz + ' MHz') : '') + (c.governor ? (' • ' + c.governor) : '') + '</div>' +
      '</div>';
    }).join('');

    // RAM & Depolama
    const mem = d.memory || {};
    if (mem.ramTotal > 0) {
      const rPct = Math.round((mem.ramUsed / mem.ramTotal) * 100);
      $('ramStatTxt').textContent = A.formatBytes(mem.ramUsed) + ' / ' + A.formatBytes(mem.ramTotal) + ' (%' + rPct + ')';
      $('ramBarFill').style.width = rPct + '%';
    }
    if (mem.diskTotal > 0) {
      const dPct = Math.round((mem.diskUsed / mem.diskTotal) * 100);
      $('diskStatTxt').textContent = A.formatBytes(mem.diskUsed) + ' / ' + A.formatBytes(mem.diskTotal) + ' (%' + dPct + ')';
      $('diskBarFill').style.width = dPct + '%';
    }

    // Ağ, Wi-Fi, Hücresel ve Canlı Trafik Tablosu
    const net = d.network || {};
    const wifiStatusTxt = net.wifiConnected
      ? ('Bağlı' + (net.wifiSsid ? (' (' + net.wifiSsid + ')') : ''))
      : (net.wifiEnabled ? 'Açık (Bağlı değil)' : 'Kapalı');
    const wifiSignalTxt = net.wifiRssi !== undefined
      ? (net.wifiRssi + ' dBm' + (net.wifiQualityPct !== undefined ? (' (%' + net.wifiQualityPct + ')') : ''))
      : '—';
    const wifiLinkParts = [];
    if (net.wifiLinkMbps) wifiLinkParts.push(net.wifiLinkMbps + ' Mbps');
    else if (net.wifiRxMbps || net.wifiTxMbps) wifiLinkParts.push('↓' + (net.wifiRxMbps || '—') + ' / ↑' + (net.wifiTxMbps || '—') + ' Mbps');
    if (net.wifiBand) wifiLinkParts.push(net.wifiBand + (net.wifiFreqMhz ? (' (' + net.wifiFreqMhz + ' MHz)') : ''));
    else if (net.wifiFreqMhz) wifiLinkParts.push((net.wifiFreqMhz / 1000).toFixed(2) + ' GHz');

    const cellMainParts = [];
    if (net.carrier) cellMainParts.push(net.carrier);
    if (net.cellType) cellMainParts.push(net.cellType);
    if (net.mobileDataEnabled === true) cellMainParts.push('Veri Açık');
    else if (net.mobileDataEnabled === false) cellMainParts.push('Veri Kapalı');
    if (net.roaming) cellMainParts.push('Dolaşım');

    const cellSigParts = [];
    if (net.cellDbm !== undefined) cellSigParts.push(net.cellDbm + ' dBm');
    if (net.cellLevel !== undefined && net.cellLevel >= 0) cellSigParts.push(net.cellLevel + '/4 Çubuk');
    if (net.cellAsu !== undefined) cellSigParts.push('ASU ' + net.cellAsu);

    const speedTxt = (net.rxSpeedBps !== undefined || net.txSpeedBps !== undefined)
      ? ('↓ ' + A.formatSpeed(net.rxSpeedBps || 0) + ' • ↑ ' + A.formatSpeed(net.txSpeedBps || 0))
      : 'Ölçülüyor...';
    const dataTotalTxt = (net.wifiBytes !== undefined || net.mobileBytes !== undefined)
      ? ('Wi-Fi: ' + A.formatBytes(net.wifiBytes || 0) + ' • Mobil: ' + A.formatBytes(net.mobileBytes || 0))
      : '—';

    const netRows = [
      ['Aktif Bağlantı', (net.transport || 'Bilinmiyor') + (net.vpn ? ' + VPN' : '') + (net.metered ? ' (Kotalı)' : '')],
      ['Anlık Ağ Hızı', speedTxt],
      ['Wi-Fi Durumu', wifiStatusTxt],
      ['Wi-Fi Sinyal (RSSI)', wifiSignalTxt],
      ['Wi-Fi Hız / Bant', wifiLinkParts.join(' • ') || '—'],
      ['Wi-Fi Standardı', net.wifiStandard || '—'],
      ['Operatör / Mobil Ağ', cellMainParts.join(' • ') || '—'],
      ['Hücresel Sinyal', cellSigParts.join(' • ') || '—'],
      ['Veri Trafiği (Açılıştan)', dataTotalTxt],
      ['Yerel IPv4', (net.localIp || '—') + (net.iface ? (' (' + net.iface + ')') : '')]
    ];
    $('netInfoTable').innerHTML = netRows.map(renderKvRow).join('');

    // Sistem & Ekran Tablosu
    const disp = d.display || {};
    const sysRows = [
      ['Model / Üretici', [sys.manufacturer, sys.model].filter(Boolean).join(' ')],
      ['Android / SDK', 'Android ' + (sys.android || '—') + ' (API ' + (sys.sdk || '—') + ')'],
      ['Güvenlik Yaması', sys.patch || '—'],
      ['Çekirdek (Kernel)', sys.kernel || '—'],
      ['Ekran', (disp.realWidth || disp.width) + '×' + (disp.realHeight || disp.height) + ' • ' + (disp.dpi || '—') + ' dpi • ' + (disp.refreshHz || 60) + ' Hz' + (disp.inches ? (' • ' + disp.inches + '"') : '')],
      ['Çalışma / Derin Uyku', A.formatDuration(sys.elapsedMs) + ' / ' + A.formatDuration(sys.deepSleepMs)],
      ['Root (su) Durumu', sys.rooted ? 'Tespit Edildi' : 'Standart (Root Yok)']
    ];
    $('sysInfoTable').innerHTML = sysRows.map(renderKvRow).join('');

    // Termal Bölgeler
    const tStatus = latestSnap ? A.thermalStatusLabel(latestSnap.thermalStatus) : { text: 'Normal', tone: 'good' };
    $('thermalStatePill').textContent = tStatus.text;
    $('thermalStatePill').className = 'status-pill ' + tStatus.tone;
    const thermals = d.thermals || [];
    if (thermals.length === 0) {
      $('thermalZonesList').innerHTML = '<div class="empty-box">Bu cihaz kernel termal bölgelerini (/sys/class/thermal) kullanıcı alanına kapalı tutuyor. Ana batarya sıcaklığı ve Android Thermal API canlı izlenmeye devam ediyor.</div>';
    } else {
      $('thermalZonesList').innerHTML = thermals.map(function (t) {
        const pct = Math.max(5, Math.min(100, Math.round((t.tempC / 80) * 100)));
        const cls = t.tempC >= 55 ? 'danger' : (t.tempC >= 42 ? 'warn' : '');
        return '<div class="thermal-item">' +
          '<div class="thermal-top"><span>' + escapeHtml(t.type) + ' <span style="color:var(--muted);font-size:11px">(' + escapeHtml(t.zone) + ')</span></span><span class="thermal-val tabular">' + t.tempC.toFixed(1) + ' °C</span></div>' +
          '<div class="progress-bar"><div class="progress-fill ' + cls + '" style="width:' + pct + '%"></div></div>' +
        '</div>';
      }).join('');
    }

    // Sensörler
    renderSensorsList();
  }

  function renderKvRow(pair) {
    return '<div class="kv-row"><span class="kv-k">' + escapeHtml(pair[0]) + '</span><span class="kv-v tabular">' + escapeHtml(pair[1]) + '</span></div>';
  }

  function renderSensorsList() {
    const all = (latestDevice && Array.isArray(latestDevice.sensors)) ? latestDevice.sensors : [];
    const q = ($('sensorSearchInput').value || '').trim().toLowerCase();
    const list = q ? all.filter(function (s) {
      return (s.name || '').toLowerCase().includes(q) || (s.vendor || '').toLowerCase().includes(q);
    }) : all;
    $('sensorCountSub').textContent = all.length + ' donanım sensörü (güç tüketimine göre sıralı)';
    if (list.length === 0) {
      $('sensorsList').innerHTML = '<div class="empty-box">Eşleşen sensör bulunamadı.</div>';
      return;
    }
    $('sensorsList').innerHTML = list.map(function (s) {
      return '<div class="sensor-item">' +
        '<div><div class="sensor-name">' + escapeHtml(s.name) + '</div><div class="sensor-vendor">' + escapeHtml(s.vendor || '') + '</div></div>' +
        '<div class="sensor-ma tabular">' + s.powerMa + ' mA</div>' +
      '</div>';
    }).join('');
  }

  function renderSysfs() {
    const q = ($('sysfsSearchInput').value || '').trim().toLowerCase();
    const groups = latestSysfs || [];
    const html = [];
    for (let i = 0; i < groups.length; i++) {
      const g = groups[i];
      const props = (g.props || []).filter(function (p) {
        return !q || p.k.toLowerCase().includes(q) || String(p.v).toLowerCase().includes(q) || g.name.toLowerCase().includes(q);
      });
      if (props.length === 0) continue;
      html.push('<div class="sysfs-group"><div class="sysfs-group-title">/sys/class/power_supply/' + escapeHtml(g.name) + '</div>' +
        props.map(function (p) {
          return '<div class="sysfs-kv"><span style="color:var(--muted)">' + escapeHtml(p.k) + '</span><span>' + escapeHtml(p.v) + '</span></div>';
        }).join('') +
      '</div>');
    }
    $('sysfsDumpContainer').innerHTML = html.length > 0
      ? html.join('')
      : '<div class="empty-box">Bu cihazda SELinux nedeniyle okunabilir kernel sysfs alanı bulunamadı veya aramanız eşleşmedi.</div>';
  }

  // =========================================================================
  // SEKME 5: TAM YETKİ MERKEZİ, ALARMLAR & KALİBRASYON
  // =========================================================================
  function renderPermissions() {
    const p = latestPerms;
    if (!p) return;

    const items = [
      { key: 'notifications', name: 'Bildirim & Alarm İzni', desc: 'Canlı bildirim HUD ve pil koruma alarmları için', ok: p.notifications, action: function () { if (isNative) window.PilNative.requestCorePermissions(); } },
      { key: 'batteryIgnored', name: 'Kısıtsız Arka Plan (Pil Optimizasyonu)', desc: '7/24 şarj oturumu, sağlık ve alarm takibi kesilmez', ok: p.batteryIgnored, action: function () { if (isNative) window.PilNative.openBatteryOptSettings(); } },
      { key: 'usageStats', name: 'Kullanım Erişimi (Uygulama Analizi)', desc: 'Hangi uygulamanın pil tükettiğini ölçmek için', ok: p.usageStats, action: function () { if (isNative) window.PilNative.openUsageAccessSettings(); } },
      { key: 'overlay', name: 'Üstte Göster (Yüzen Mini HUD)', desc: 'Diğer uygulamalar üzerinde canlı W/mA/°C göstergesi', ok: p.overlay, action: function () { if (isNative) window.PilNative.openOverlaySettings(); } },
      { key: 'installPackages', name: 'Uygulama İçi Güncelleme (Bilinmeyen Kaynak)', desc: 'Tarayıcı açmadan yeni sürümleri tek tıkla yüklemek için', ok: p.installPackages !== false, optional: true, action: function () { if (isNative && window.PilNative.openInstallUnknownAppsSettings) window.PilNative.openInstallUnknownAppsSettings(); } },
      { key: 'accessibilityCache', name: 'Güvenli Önbellek Asistanı (Opsiyonel)', desc: 'Tek tuşla tüm uygulama önbelleklerini temizlemek için (yalnızca siz başlatınca çalışır)', ok: !!p.accessibilityCache, optional: true, action: function () { if (isNative && window.PilNative.openAccessibilitySettings) window.PilNative.openAccessibilitySettings(); } },
      { key: 'phoneState', name: 'Hücresel Ağ & 5G/LTE Teşhisi', desc: 'Mobil veri durumu, 5G/LTE ağ tipi ve operatör bilgisi için', ok: p.phoneState, action: function () { if (isNative) window.PilNative.requestCorePermissions(); } },
      { key: 'location', name: 'Konum (Opsiyonel — Wi-Fi Adı / SSID)', desc: 'Sadece bağlı Wi-Fi ağ adını göstermek için (sinyal/hız izinsiz çalışır)', ok: p.location, optional: true, action: function () { if (isNative) window.PilNative.requestCorePermissions(); } }
    ];

    const missing = items.filter(function (i) { return !i.ok && !i.optional; });
    const banner = $('permAlertBanner');
    if (missing.length > 0) {
      banner.classList.remove('hidden');
      $('permAlertDesc').textContent = missing.length + ' yetki eksik (' + missing.slice(0, 2).map(function (x) { return x.name; }).join(', ') + ').';
    } else {
      banner.classList.add('hidden');
    }

    const listEl = $('permChecklist');
    listEl.innerHTML = '';
    items.forEach(function (item) {
      const row = document.createElement('div');
      row.className = 'perm-row';
      row.innerHTML = '<div class="perm-info"><div class="perm-name">' + escapeHtml(item.name) + '</div><div class="perm-desc">' + escapeHtml(item.desc) + '</div></div>';
      if (item.ok) {
        const okSpan = document.createElement('span');
        okSpan.className = 'perm-ok';
        okSpan.textContent = '✓ Aktif';
        row.appendChild(okSpan);
      } else {
        const btn = document.createElement('button');
        btn.className = 'btn btn-xs btn-primary';
        btn.textContent = 'İzin Ver';
        btn.onclick = function () { haptic(); item.action(); };
        row.appendChild(btn);
      }
      listEl.appendChild(row);
    });
  }

  // =========================================================================
  // TARAYICISIZ UYGULAMA İÇİ GÜNCELLEYİCİ (v1.3.0)
  // =========================================================================
  function renderUpdaterCard() {
    const curVer = (latestVersionInfo && latestVersionInfo.versionName) ? latestVersionInfo.versionName : '1.3.0';
    const curCode = (latestVersionInfo && latestVersionInfo.versionCode) ? latestVersionInfo.versionCode : 0;
    const canInstall = latestPerms
      ? (latestPerms.installPackages !== false)
      : (latestVersionInfo ? latestVersionInfo.canInstall !== false : true);

    if ($('updCurrentVal')) {
      $('updCurrentVal').textContent = 'v' + curVer + (curCode > 0 ? (' (#' + curCode + ')') : '');
    }

    const pill = $('updStatusPill');
    const latestVal = $('updLatestVal');
    const notesBox = $('updNotesBox');
    const btnCheck = $('btnCheckUpdate');
    const btnDl = $('btnDownloadUpdate');
    const btnPerm = $('btnGrantInstallPerm');
    const banner = $('updateBanner');

    if (btnCheck) {
      btnCheck.disabled = updateChecking || updateDownloading;
      btnCheck.textContent = updateChecking ? '⏳ Kontrol Ediliyor...' : '🔍 Güncelleme Kontrol Et';
    }

    let hasUpdate = false;
    if (!latestUpdateInfo) {
      if (latestVal) latestVal.textContent = updateChecking ? 'Kontrol ediliyor...' : 'Kontrol edilmedi';
      if (pill) { pill.textContent = 'v' + curVer; pill.className = 'status-pill good'; }
      if (notesBox) notesBox.classList.add('hidden');
      if (banner) banner.classList.add('hidden');
    } else if (!latestUpdateInfo.ok) {
      if (latestVal) latestVal.textContent = 'Bağlantı hatası';
      if (pill) { pill.textContent = 'Hata'; pill.className = 'status-pill warn'; }
      if (notesBox) {
        notesBox.textContent = latestUpdateInfo.error || 'GitHub sunucusuna ulaşılamadı.';
        notesBox.classList.remove('hidden');
      }
      if (banner) banner.classList.add('hidden');
    } else {
      const latVer = latestUpdateInfo.latestVersion || curVer;
      hasUpdate = !!latestUpdateInfo.hasUpdate || A.compareSemver(latVer, curVer) > 0;
      const sizeTxt = latestUpdateInfo.sizeBytes > 0 ? (' (' + A.formatBytes(latestUpdateInfo.sizeBytes) + ')') : '';
      if (latestVal) latestVal.textContent = 'v' + latVer + sizeTxt;

      if (hasUpdate) {
        if (pill) { pill.textContent = 'Yeni: v' + latVer; pill.className = 'status-pill accent'; }
        if (banner) {
          banner.classList.remove('hidden');
          if ($('updateBannerTitle')) $('updateBannerTitle').textContent = '🚀 Yeni Sürüm Hazır: v' + latVer;
          if ($('updateBannerDesc')) $('updateBannerDesc').textContent = 'Tarayıcısız tek tıkla mevcut verileri koruyarak güncelleyin' + sizeTxt;
        }
      } else {
        if (pill) { pill.textContent = '✓ Güncel'; pill.className = 'status-pill good'; }
        if (banner) banner.classList.add('hidden');
      }

      if (notesBox) {
        const notes = (latestUpdateInfo.notes || '').trim();
        if (notes) {
          notesBox.textContent = notes;
          notesBox.classList.remove('hidden');
        } else {
          notesBox.classList.add('hidden');
        }
      }
    }

    if (btnDl) {
      if (updateDownloading) {
        btnDl.classList.remove('hidden');
        btnDl.disabled = true;
        btnDl.textContent = '⏳ İndiriliyor...';
      } else if (updateCachedReady && canInstall) {
        btnDl.classList.remove('hidden');
        btnDl.disabled = false;
        btnDl.textContent = '📦 Hazır APK\'yı Kur';
      } else if (hasUpdate && latestUpdateInfo && latestUpdateInfo.downloadUrl) {
        btnDl.classList.remove('hidden');
        btnDl.disabled = false;
        btnDl.textContent = '⬇️ v' + latestUpdateInfo.latestVersion + ' İndir & Güncelle';
      } else {
        btnDl.classList.add('hidden');
      }
    }

    if (btnPerm) {
      if (!canInstall && (hasUpdate || updateCachedReady)) {
        btnPerm.classList.remove('hidden');
      } else {
        btnPerm.classList.add('hidden');
      }
    }

    if ($('updProgressWrap') && !updateDownloading && !updateCachedReady) {
      $('updProgressWrap').classList.add('hidden');
    }
  }

  function triggerUpdateCheck(silent) {
    if (updateChecking || updateDownloading) return;
    updateChecking = true;
    updateSilentCheck = !!silent;
    renderUpdaterCard();
    if (isNative && window.PilNative.checkAppUpdate) {
      window.PilNative.checkAppUpdate();
    } else {
      setTimeout(function () {
        window.onNativeUpdateChecked(JSON.stringify({
          ok: true,
          currentVersion: latestVersionInfo.versionName || '1.3.0',
          latestVersion: latestVersionInfo.versionName || '1.3.0',
          hasUpdate: false,
          assetName: 'pil-doktoru-v1.3.0.apk',
          sizeBytes: 2950000,
          notes: 'Tarayıcısız Uygulama İçi Tek-Tık Güncelleyici aktif. Tüm modüller güncel.'
        }));
      }, 450);
    }
  }

  function triggerUpdateDownload() {
    if (updateDownloading) return;
    const canInstall = latestPerms
      ? (latestPerms.installPackages !== false)
      : (latestVersionInfo ? latestVersionInfo.canInstall !== false : true);

    if (updateCachedReady && canInstall && isNative && window.PilNative.installCachedUpdate) {
      try {
        const res = JSON.parse(window.PilNative.installCachedUpdate());
        if (res && res.ok) {
          showToast('Paket yükleyici açıldı — "Güncelle"ye dokunun.');
          return;
        }
        updateCachedReady = false;
      } catch (e) {
        updateCachedReady = false;
      }
    }

    if (!latestUpdateInfo || !latestUpdateInfo.downloadUrl) {
      triggerUpdateCheck(false);
      return;
    }

    updateDownloading = true;
    updateCachedReady = false;
    if ($('updProgressWrap')) $('updProgressWrap').classList.remove('hidden');
    if ($('updProgressText')) $('updProgressText').textContent = 'Bağlanılıyor...';
    if ($('updProgressPct')) $('updProgressPct').textContent = '0%';
    if ($('updProgressFill')) $('updProgressFill').style.width = '0%';
    renderUpdaterCard();

    if (isNative && window.PilNative.downloadAndInstallUpdate) {
      window.PilNative.downloadAndInstallUpdate(
        latestUpdateInfo.downloadUrl,
        latestUpdateInfo.assetName || 'pil-doktoru-update.apk'
      );
    } else {
      let p = 0;
      const t = setInterval(function () {
        p += 25;
        window.onNativeUpdateProgress(JSON.stringify({ pct: p, downloadedBytes: p * 29000, totalBytes: 2900000, status: 'İndiriliyor...' }));
        if (p >= 100) {
          clearInterval(t);
          window.onNativeUpdateDone(JSON.stringify({ ok: true, needsPermission: false, installedLaunched: true }));
        }
      }, 200);
    }
  }

  function syncSettingsControls() {
    const s = (latestState && latestState.settings) ? latestState.settings : null;
    if (!s) return;

    $('setMonitorEnabled').checked = !!s.monitorEnabled;
    $('setOverlayEnabled').checked = !!s.overlayEnabled;
    $('setAutoStart').checked = !!s.autoStartOnBoot;

    $('setChargeLimitEnabled').checked = !!s.chargeLimitEnabled;
    $('setChargeLimitPct').value = s.chargeLimitPct || 80;
    $('lblChargeLimit').textContent = '%' + (s.chargeLimitPct || 80);

    $('setFullAlarmEnabled').checked = !!s.fullAlarmEnabled;
    $('setLowAlarmEnabled').checked = !!s.lowAlarmEnabled;
    $('setLowAlarmPct').value = s.lowAlarmPct || 20;
    $('lblLowAlarm').textContent = '%' + (s.lowAlarmPct || 20);

    $('setHighTempEnabled').checked = !!s.highTempEnabled;
    $('setHighTempC').value = s.highTempC || 42;
    $('lblHighTemp').textContent = (s.highTempC || 42) + '°C';

    $('setLowTempEnabled').checked = !!s.lowTempEnabled;
    $('setLowTempC').value = s.lowTempC != null ? s.lowTempC : 5;
    $('lblLowTemp').textContent = (s.lowTempC != null ? s.lowTempC : 5) + '°C';

    $('setHighVoltEnabled').checked = !!s.highVoltEnabled;
    $('setHighVoltMv').value = s.highVoltMv || 4480;
    $('lblHighVolt').textContent = (s.highVoltMv || 4480) + ' mV (' + ((s.highVoltMv || 4480) / 1000).toFixed(2) + ' V)';

    $('setUnplugAlarmEnabled').checked = !!s.unplugAlarmEnabled;
    $('setAlarmSound').checked = s.alarmSound !== false;
    $('setAlarmVibrate').checked = s.alarmVibrate !== false;

    $('setPolarityMode').value = s.polarityMode || 'auto';
    $('setDualCell').checked = !!s.dualCell;
    $('setCustomDesign').value = s.customDesignMah > 0 ? s.customDesignMah : '';
    if ($('setPowerMode')) $('setPowerMode').value = s.powerMode || 'eco';
    $('setSampleInterval').value = String(s.sampleIntervalMs || 2000);

    // Seçmeli önbellek temizleyici ayarları (v1.4.0)
    if ($('setCacheSkipWhitelist')) $('setCacheSkipWhitelist').checked = s.cacheSkipWhitelist !== false;
    if ($('setCacheIncludeSystem')) $('setCacheIncludeSystem').checked = !!s.cacheIncludeSystem;
    if ($('setAutoCacheAlert')) $('setAutoCacheAlert').checked = !!s.autoCacheAlertEnabled;
    const cThr = s.autoCacheThresholdMb || 500;
    if ($('setAutoCacheThresholdMb')) $('setAutoCacheThresholdMb').value = String(cThr);
    if ($('lblAutoCacheMb')) $('lblAutoCacheMb').textContent = cThr + ' MB';

    if (latestSnap && latestSnap.detectedDesignMah) {
      $('calibAutoHint').textContent = 'Otomatik algılanan: ' + latestSnap.detectedDesignMah + ' mAh' +
        (latestSnap.polarityInverted ? ' • Ters polarite' : ' • Normal polarite') +
        (latestSnap.polarityCalibrated ? ' (prizsiz doğrulandı)' : ' (kalibrasyon için 1 kez prizden çekin)');
    }
    renderAlarmLogs();
  }

  function renderAlarmLogs() {
    const el = $('alarmLogList');
    const logs = (latestState && Array.isArray(latestState.alarmLogs)) ? latestState.alarmLogs : [];
    if (logs.length === 0) {
      el.innerHTML = '<div class="empty-box">Henüz tetiklenen alarm kaydı yok.</div>';
      return;
    }
    el.innerHTML = logs.slice(0, 15).map(function (l) {
      return '<div class="kv-row"><span class="kv-k">🔔 ' + escapeHtml(l.type) + ' — ' + escapeHtml(l.detail) + '</span>' +
        '<span class="kv-v tabular" style="font-size:11px;color:var(--muted)">' + new Date(l.ts).toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit' }) + '</span></div>';
    }).join('');
  }

  // =========================================================================
  // SEKME & OLAY BAĞLANTILARI
  // =========================================================================
  function switchTab(tab) {
    haptic();
    currentTab = tab;
    document.querySelectorAll('.tab-panel').forEach(function (p) {
      p.classList.toggle('active', p.id === 'tab-' + tab);
    });
    document.querySelectorAll('.nav-btn').forEach(function (b) {
      b.classList.toggle('active', b.dataset.tab === tab);
    });
    window.scrollTo({ top: 0, behavior: 'instant' });

    if (tab === 'live') {
      drawLiveChart();
    } else if (tab === 'health') {
      renderHealthTab();
    } else if (tab === 'usage') {
      fetchQuickControls();
      renderUsageSummary();
      if (currentCmdPane === 'apps') fetchAppUsage();
      else if (currentCmdPane === 'flow') fetchLiveProcessFlow();
      else if (currentCmdPane === 'cache') startAppCacheAudit();
    } else if (tab === 'hardware') {
      fetchDeviceDiagnostics();
      if (currentHwPane === 'sysfs') fetchSysfs();
    } else if (tab === 'protect') {
      fetchPermissions();
      fetchAppVersion();
      syncSettingsControls();
    }
  }

  function bindEvents() {
    // Alt menü
    document.querySelectorAll('.nav-btn').forEach(function (btn) {
      btn.addEventListener('click', function () { switchTab(btn.dataset.tab); });
    });

    // Üst HUD hızlı tuşu
    $('btnQuickHud').addEventListener('click', function () {
      haptic();
      if (isNative && latestPerms && !latestPerms.overlay) {
        showToast('Önce "Üstte Göster" iznini açın.');
        window.PilNative.openOverlaySettings();
        return;
      }
      const next = !((latestState && latestState.settings && latestState.settings.overlayEnabled) || false);
      persistSettingsPatch({ overlayEnabled: next, monitorEnabled: next ? true : (latestState && latestState.settings ? latestState.settings.monitorEnabled : true) });
      overlayActive = next;
      renderTopBar();
      syncSettingsControls();
      showToast(next ? 'Yüzen Mini HUD açıldı.' : 'Yüzen Mini HUD kapatıldı.');
    });

    $('btnGoPermHub').addEventListener('click', function () { switchTab('protect'); });
    if ($('btnGoUpdater')) {
      $('btnGoUpdater').addEventListener('click', function () { switchTab('protect'); });
    }
    if ($('btnDisableDualCell')) {
      $('btnDisableDualCell').addEventListener('click', function () {
        haptic();
        persistSettingsPatch({ dualCell: false });
        if ($('setDualCell')) $('setDualCell').checked = false;
        showToast('Çift Hücreli Mod (2×) kapatıldı — gerçek tek hücreli değerler gösteriliyor.');
        setTimeout(fetchLiveTelemetry, 250);
      });
    }
    if ($('btnCheckUpdate')) {
      $('btnCheckUpdate').addEventListener('click', function () { haptic(); triggerUpdateCheck(false); });
    }
    if ($('btnDownloadUpdate')) {
      $('btnDownloadUpdate').addEventListener('click', function () { haptic(); triggerUpdateDownload(); });
    }
    if ($('btnGrantInstallPerm')) {
      $('btnGrantInstallPerm').addEventListener('click', function () {
        haptic();
        if (isNative && window.PilNative.openInstallUnknownAppsSettings) {
          window.PilNative.openInstallUnknownAppsSettings();
        } else {
          showToast('Android yükleme izni ekranını açar.');
        }
      });
    }

    // Grafik kanalı
    $('chartChannelRow').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.pill-btn');
      if (!btn) return;
      haptic();
      currentChartCh = btn.dataset.ch;
      $('chartChannelRow').querySelectorAll('.pill-btn').forEach(function (b) { b.classList.toggle('active', b === btn); });
      drawLiveChart();
    });

    // Benchmark
    $('btnBenchToggle').addEventListener('click', toggleBenchmark);

    // Aşınma simülatörü
    $('simFrom').addEventListener('input', updateWearSimulator);
    $('simTo').addEventListener('input', updateWearSimulator);
    updateWearSimulator();

    // Oturum filtresi
    $('sessionFilterRow').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.pill-btn');
      if (!btn) return;
      haptic();
      currentSessionFilter = btn.dataset.sf;
      $('sessionFilterRow').querySelectorAll('.pill-btn').forEach(function (b) { b.classList.toggle('active', b === btn); });
      renderSessionHistory();
    });

    // Yönetim Odası alt sekmeleri ve aksiyonları (v1.2.0)
    $('cmdSubtabs').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.subtab-btn');
      if (!btn) return;
      switchCmdPane(btn.dataset.cmd);
    });
    $('btnRunRamOpt').addEventListener('click', triggerSmartRamCleanup);
    $('btnRefreshCmd').addEventListener('click', function () {
      haptic();
      fetchQuickControls();
      fetchDeviceDiagnostics();
      showToast('Yönetim Odası verileri güncellendi');
    });
    $('setAutoRamGuard').addEventListener('change', function () {
      haptic();
      persistSettingsPatch({ autoRamGuardEnabled: this.checked });
      showToast(this.checked ? 'Otomatik Akıllı RAM Koruma açıldı' : 'Otomatik RAM Koruma kapatıldı');
    });
    $('setAutoRamThreshold').addEventListener('input', function () {
      $('lblAutoRamPct').textContent = '%' + this.value;
    });
    $('setAutoRamThreshold').addEventListener('change', function () {
      persistSettingsPatch({ autoRamThresholdPct: parseInt(this.value, 10) });
      showToast('RAM tetik eşiği: %' + this.value);
    });
    $('flowRangeRow').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.pill-btn');
      if (!btn) return;
      haptic();
      currentFlowMinutes = parseInt(btn.dataset.mins, 10) || 15;
      $('flowRangeRow').querySelectorAll('.pill-btn').forEach(function (b) { b.classList.toggle('active', b === btn); });
      fetchLiveProcessFlow();
    });
    $('btnRefreshFlow').addEventListener('click', function () { haptic(); fetchLiveProcessFlow(); showToast('Canlı işlem akışı yenilendi'); });
    $('btnScanCache').addEventListener('click', function () { haptic(); startAppCacheAudit(); });
    $('btnClearOwnCache').addEventListener('click', function () {
      haptic();
      const cleared = isNative ? window.PilNative.clearOwnAppCache() : 245000;
      liveFlowSteps.push({ ts: Date.now(), message: 'Pil Doktoru geçici önbelleği temizlendi (' + A.formatBytes(cleared) + ')', tone: 'good' });
      showToast('Geçici önbellek temizlendi (' + A.formatBytes(cleared) + ')');
      startAppCacheAudit();
    });
    $('btnOpenAndroidStorage').addEventListener('click', function () {
      haptic();
      if (isNative) window.PilNative.openSystemSetting('storage');
      else showToast('Android Depolama ayarlarını açar');
    });

    // Seçmeli Tek-Tık Önbellek Asistanı bağlantıları (v1.4.0)
    if ($('btnCleanAllCaches')) {
      $('btnCleanAllCaches').addEventListener('click', function () { haptic(); triggerBulkCacheClean(); });
    }
    if ($('btnStopCacheClean')) {
      $('btnStopCacheClean').addEventListener('click', function () {
        haptic();
        cacheSweepRunning = false;
        if (isNative && window.PilNative.stopBulkCacheClean) window.PilNative.stopBulkCacheClean();
        renderCacheAssistantUi();
        showToast('Önbellek temizleme turu durduruldu.');
      });
    }
    if ($('btnOpenAccSettings')) {
      $('btnOpenAccSettings').addEventListener('click', function () {
        haptic();
        showToast('Erişilebilirlik → "Pil Doktoru Pro — Güvenli Önbellek Asistanı"nı açın.');
        if (isNative && window.PilNative.openAccessibilitySettings) window.PilNative.openAccessibilitySettings();
      });
    }
    if ($('btnOpenAppDetailsFromCache')) {
      $('btnOpenAppDetailsFromCache').addEventListener('click', function () {
        haptic();
        if (isNative) window.PilNative.openAppDetailsSettings();
      });
    }
    if ($('btnManualCacheTour')) {
      $('btnManualCacheTour').addEventListener('click', function () { haptic(); startManualCacheTour(); });
    }
    if ($('btnManualCacheNext')) {
      $('btnManualCacheNext').addEventListener('click', function () { haptic(); advanceManualCacheTour(); });
    }
    if ($('btnManualCacheStop')) {
      $('btnManualCacheStop').addEventListener('click', function () {
        haptic();
        manualCacheQueue = [];
        manualCacheIdx = 0;
        renderCacheAssistantUi();
        startAppCacheAudit();
      });
    }
    if ($('setCacheSkipWhitelist')) {
      $('setCacheSkipWhitelist').addEventListener('change', function () {
        haptic();
        persistSettingsPatch({ cacheSkipWhitelist: this.checked });
        renderCacheAssistantUi();
      });
    }
    if ($('setCacheIncludeSystem')) {
      $('setCacheIncludeSystem').addEventListener('change', function () {
        haptic();
        persistSettingsPatch({ cacheIncludeSystem: this.checked });
        renderCacheAssistantUi();
      });
    }
    if ($('setAutoCacheAlert')) {
      $('setAutoCacheAlert').addEventListener('change', function () {
        haptic();
        persistSettingsPatch({ autoCacheAlertEnabled: this.checked });
        showToast(this.checked ? 'Günlük önbellek eşiği bildirimi açıldı' : 'Önbellek eşiği bildirimi kapatıldı');
      });
    }
    if ($('setAutoCacheThresholdMb')) {
      $('setAutoCacheThresholdMb').addEventListener('input', function () {
        if ($('lblAutoCacheMb')) $('lblAutoCacheMb').textContent = this.value + ' MB';
      });
      $('setAutoCacheThresholdMb').addEventListener('change', function () {
        persistSettingsPatch({ autoCacheThresholdMb: parseInt(this.value, 10) || 500 });
        showToast('Önbellek uyarı eşiği: ' + this.value + ' MB');
      });
    }

    // Uygulama kullanım filtresi
    $('usageRangeRow').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.pill-btn');
      if (!btn) return;
      haptic();
      currentUsageHours = parseInt(btn.dataset.hrs, 10) || 24;
      $('usageRangeRow').querySelectorAll('.pill-btn').forEach(function (b) { b.classList.toggle('active', b === btn); });
      fetchAppUsage();
    });
    $('chkShowSysApps').addEventListener('change', renderAppUsage);
    $('btnRefreshUsage').addEventListener('click', function () { haptic(); fetchAppUsage(); showToast('Kullanım verileri yenilendi'); });

    // Donanım alt sekmeleri
    $('hwSubtabs').addEventListener('click', function (ev) {
      const btn = ev.target.closest('.subtab-btn');
      if (!btn) return;
      haptic();
      currentHwPane = btn.dataset.hw;
      $('hwSubtabs').querySelectorAll('.subtab-btn').forEach(function (b) { b.classList.toggle('active', b === btn); });
      document.querySelectorAll('.hw-pane').forEach(function (p) { p.classList.toggle('active', p.id === 'hw-' + currentHwPane); });
      if (currentHwPane === 'sysfs') fetchSysfs();
      else fetchDeviceDiagnostics();
    });
    $('btnRefreshHw').addEventListener('click', function () { haptic(); fetchDeviceDiagnostics(); showToast('Donanım verileri yenilendi'); });
    $('btnRefreshSysfs').addEventListener('click', function () { haptic(); fetchSysfs(); showToast('Kernel sysfs okundu'); });
    $('sensorSearchInput').addEventListener('input', renderSensorsList);
    $('sysfsSearchInput').addEventListener('input', renderSysfs);

    // İzinler & Sistem kısayolları
    $('btnReqCorePerms').addEventListener('click', function () { haptic(); if (isNative) window.PilNative.requestCorePermissions(); });
    $('btnOpenSysBattery').addEventListener('click', function () { haptic(); if (isNative) window.PilNative.openSystemBatterySettings(); });
    $('btnOpenAppDetails').addEventListener('click', function () { haptic(); if (isNative) window.PilNative.openAppDetailsSettings(); });
    $('btnTestAlarm').addEventListener('click', function () {
      haptic();
      if (isNative) window.PilNative.testAlarm();
      showToast('Test alarmı gönderildi!');
    });

    // Ayar toggle'ları
    function bindSwitch(id, key, extraCheck) {
      $(id).addEventListener('change', function () {
        haptic();
        const val = $(id).checked;
        if (extraCheck && extraCheck(val) === false) {
          $(id).checked = !val;
          return;
        }
        const p = {};
        p[key] = val;
        persistSettingsPatch(p);
        showToast('Ayar kaydedildi');
      });
    }

    bindSwitch('setMonitorEnabled', 'monitorEnabled');
    bindSwitch('setOverlayEnabled', 'overlayEnabled', function (val) {
      if (val && isNative && latestPerms && !latestPerms.overlay) {
        showToast('Önce "Üstte Göster" iznini verin.');
        window.PilNative.openOverlaySettings();
        return false;
      }
      if (val) persistSettingsPatch({ monitorEnabled: true });
      overlayActive = val;
      renderTopBar();
      return true;
    });
    bindSwitch('setAutoStart', 'autoStartOnBoot');
    bindSwitch('setChargeLimitEnabled', 'chargeLimitEnabled');
    bindSwitch('setFullAlarmEnabled', 'fullAlarmEnabled');
    bindSwitch('setLowAlarmEnabled', 'lowAlarmEnabled');
    bindSwitch('setHighTempEnabled', 'highTempEnabled');
    bindSwitch('setLowTempEnabled', 'lowTempEnabled');
    bindSwitch('setHighVoltEnabled', 'highVoltEnabled');
    bindSwitch('setUnplugAlarmEnabled', 'unplugAlarmEnabled');
    bindSwitch('setAlarmSound', 'alarmSound');
    bindSwitch('setAlarmVibrate', 'alarmVibrate');
    bindSwitch('setDualCell', 'dualCell');

    $('setChargeLimitPct').addEventListener('input', function () { $('lblChargeLimit').textContent = '%' + this.value; });
    $('setChargeLimitPct').addEventListener('change', function () { persistSettingsPatch({ chargeLimitPct: parseInt(this.value, 10) }); });

    $('setLowAlarmPct').addEventListener('input', function () { $('lblLowAlarm').textContent = '%' + this.value; });
    $('setLowAlarmPct').addEventListener('change', function () { persistSettingsPatch({ lowAlarmPct: parseInt(this.value, 10) }); });

    $('setHighTempC').addEventListener('input', function () { $('lblHighTemp').textContent = this.value + '°C'; });
    $('setHighTempC').addEventListener('change', function () { persistSettingsPatch({ highTempC: parseFloat(this.value) }); });

    $('setLowTempC').addEventListener('input', function () { $('lblLowTemp').textContent = this.value + '°C'; });
    $('setLowTempC').addEventListener('change', function () { persistSettingsPatch({ lowTempC: parseFloat(this.value) }); });

    $('setHighVoltMv').addEventListener('input', function () { $('lblHighVolt').textContent = this.value + ' mV (' + (this.value / 1000).toFixed(2) + ' V)'; });
    $('setHighVoltMv').addEventListener('change', function () { persistSettingsPatch({ highVoltMv: parseInt(this.value, 10) }); });

    $('setPolarityMode').addEventListener('change', function () {
      persistSettingsPatch({ polarityMode: this.value });
      fetchLiveTelemetry();
      showToast('Akım yönü kalibrasyonu güncellendi');
    });
    if ($('setPowerMode')) {
      $('setPowerMode').addEventListener('change', function () {
        const mode = this.value;
        const intervalMap = { eco: 2000, balanced: 1500, lab: 1000 };
        const recInterval = intervalMap[mode] || 2000;
        $('setSampleInterval').value = String(recInterval);
        persistSettingsPatch({ powerMode: mode, sampleIntervalMs: recInterval });
        showToast(mode === 'eco' ? 'Ultra Tasarruf (Eco) modu aktif!' : (mode === 'balanced' ? 'Dengeli mod aktif' : 'Laboratuvar modu aktif'));
      });
    }
    $('setSampleInterval').addEventListener('change', function () {
      persistSettingsPatch({ sampleIntervalMs: parseInt(this.value, 10) });
      showToast('Örnekleme hızı kaydedildi');
    });
    $('btnSaveCalib').addEventListener('click', function () {
      haptic();
      const val = parseFloat($('setCustomDesign').value) || 0;
      persistSettingsPatch({ customDesignMah: val > 200 ? Math.round(val) : 0 });
      fetchLiveTelemetry();
      showToast(val > 200 ? ('Özel tasarım kapasitesi: ' + Math.round(val) + ' mAh') : 'Otomatik tasarım kapasitesine dönüldü');
    });

    // Dışa aktarma butonları
    $('btnShareReport').addEventListener('click', function () {
      haptic();
      const h = A.computeBatteryHealthReport(latestSnap, latestState);
      const txt = A.buildDiagnosticReportText(latestSnap, latestState, latestDevice, h);
      const fname = 'pil_doktoru_rapor_' + new Date().toISOString().slice(0, 10) + '.txt';
      if (isNative) {
        window.PilNative.shareTextReport(fname, txt, 'text/plain');
      } else {
        downloadBrowserFile(fname, txt, 'text/plain');
      }
    });

    $('btnExportCsv').addEventListener('click', function () {
      haptic();
      const csv = A.buildSessionsCsv(latestState);
      const fname = 'pil_doktoru_oturumlar_' + new Date().toISOString().slice(0, 10) + '.csv';
      if (isNative) {
        window.PilNative.shareTextReport(fname, csv, 'text/csv');
      } else {
        downloadBrowserFile(fname, csv, 'text/csv');
      }
    });

    $('btnCopySummary').addEventListener('click', function () {
      haptic();
      const h = A.computeBatteryHealthReport(latestSnap, latestState);
      const txt = A.buildDiagnosticReportText(latestSnap, latestState, latestDevice, h);
      if (isNative) {
        window.PilNative.copyToClipboard(txt);
      } else if (navigator.clipboard) {
        navigator.clipboard.writeText(txt).catch(function () {});
      }
      showToast('Teşhis raporu panoya kopyalandı!');
    });

    $('btnClearHistory').addEventListener('click', function () {
      haptic();
      if (!confirm('Kayıtlı tüm şarj/deşarj oturumları, kapasite ölçümleri ve iç direnç geçmişi silinsin mi?')) return;
      if (isNative) {
        window.PilNative.clearHistory();
      } else {
        demoState.chargeSessions = [];
        demoState.dischargeSessions = [];
        demoState.capacityEstimates = [];
        demoState.resistanceSamples = [];
        demoState.alarmLogs = [];
        demoState.totalWearCycles = 0;
      }
      fetchLiveTelemetry();
      renderHealthTab();
      renderAlarmLogs();
      showToast('Geçmiş veriler temizlendi.');
    });

    window.addEventListener('resize', function () {
      drawLiveChart();
      drawChargeCurveChart();
    });
  }

  function downloadBrowserFile(filename, content, mime) {
    const blob = new Blob([content], { type: mime + ';charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    a.click();
    setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
  }

  // =========================================================================
  // BAŞLATMA
  // =========================================================================
  function init() {
    bindEvents();
    fetchAppVersion();
    fetchPermissions();
    fetchLiveTelemetry();
    fetchDeviceDiagnostics();
    fetchQuickControls();
    syncSettingsControls();
    manageUiPolling();

    // Açılıştan 2.5 sn sonra yalnızca 1 kez sessiz sürüm kontrolü yap (pil dostu)
    setTimeout(function () {
      if (appVisible && !updateChecking && !updateDownloading) {
        triggerUpdateCheck(true);
      }
    }, 2500);

    document.addEventListener('visibilitychange', function () {
      appVisible = !document.hidden;
      if (appVisible) {
        fetchLiveTelemetry();
        if (currentTab === 'hardware') fetchDeviceDiagnostics();
      }
      manageUiPolling();
    });
  }

  document.addEventListener('DOMContentLoaded', init);
})();
