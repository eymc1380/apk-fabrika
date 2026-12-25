/* Adım Sayar Pro — Ana Uygulama Denetleyicisi */
(function () {
  'use strict';

  var A = window.StepAnalytics;
  var RING_CIRC = 2 * Math.PI * 102; // 640.8849

  var appVisible = true;
  var activeTab = 'tab-home';
  var statsDays = 7;
  var bigModeOpen = false;
  var settingsHydrated = false;
  var latestPayload = null;
  var lastPayloadAt = 0;
  var swTickTimer = null;
  var toastTimer = null;
  var updateInfo = null;
  var silentUpdateChecked = false;

  var fmtInt = new Intl.NumberFormat('tr-TR', { maximumFractionDigits: 0 });
  var fmtDec2 = new Intl.NumberFormat('tr-TR', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
  var fmtDec1 = new Intl.NumberFormat('tr-TR', { minimumFractionDigits: 1, maximumFractionDigits: 1 });

  function $(id) {
    return document.getElementById(id);
  }

  function hasNative() {
    return typeof window.StepNative === 'object' && window.StepNative !== null;
  }

  function haptic() {
    try {
      if (hasNative() && window.StepNative.hapticTick) window.StepNative.hapticTick();
    } catch (_) {}
  }

  function showToast(msg) {
    var el = $('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.remove('hidden');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () {
      el.classList.add('hidden');
    }, 2800);
  }

  function escapeHtml(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatDateTR(iso) {
    if (!iso || iso.length < 10) return iso || '--';
    var parts = iso.slice(0, 10).split('-');
    var months = ['Oca', 'Şub', 'Mar', 'Nis', 'May', 'Haz', 'Tem', 'Ağu', 'Eyl', 'Eki', 'Kas', 'Ara'];
    var mIdx = parseInt(parts[1], 10) - 1;
    var rest = iso.length > 10 ? iso.slice(10) : '';
    return parseInt(parts[2], 10) + ' ' + (months[mIdx] || parts[1]) + ' ' + parts[0] + rest;
  }

  // === WEB ÖNİZLEME YEDEK DEPOSU (Tarayıcıda test için) ===
  function loadWebFallbackPayload() {
    var raw = null;
    try { raw = localStorage.getItem('adim_sayar_web_mock'); } catch (_) {}
    var st = raw ? JSON.parse(raw) : {
      settings: {
        dailyGoal: 10000, heightCm: 175, weightKg: 75, gender: 'male',
        strideMode: 'auto', customStrideCm: 73, sensitivity: 'medium',
        serviceEnabled: true, autoStartStopwatch: true, autoPauseStopwatchSec: 20,
        kmMilestoneAlert: true, goalAlert: true, recordAlert: true,
        inactivityAlert: false, waterGoalGlasses: 8, keepScreenOnBigMode: true
      },
      today: {
        date: new Date().toISOString().slice(0, 10),
        steps: 0, distanceKm: 0, activeMs: 0, firstStepTime: 0, lastStepTime: 0,
        waterGlasses: 0, dayStartRecordSteps: 0, dayStartRecordKm: 0, dayStartRecordDate: '',
        hourly: new Array(24).fill(0)
      },
      records: {
        bestDaySteps: 0, bestDayDate: '', bestDayKm: 0, bestKmDate: '',
        bestHourSteps: 0, bestHourDate: '', bestSessionSteps: 0, bestSessionKm: 0,
        bestSessionDurationMs: 0, bestStreakDays: 0, currentStreakDays: 0
      },
      stopwatch: {
        running: false, pausedByAuto: false, autoStarted: false, startEpochMs: 0,
        sessionStartedAt: 0, accumulatedMs: 0, steps: 0, distanceKm: 0, laps: []
      },
      history: [],
      sessions: [],
      lifetimeSteps: 0,
      lifetimeKm: 0
    };
    var stride = A.computeStrideCm(st.settings);
    var steps = st.today.steps || 0;
    var km = A.stepsToKm(steps, stride);
    st.today.distanceKm = km;
    var recProg = A.computeRecordProgress(
      steps, st.today.dayStartRecordSteps || 0, st.today.dayStartRecordKm || 0,
      stride, st.records.bestDaySteps || 0, st.records.bestDayKm || 0
    );
    var swElapsed = (st.stopwatch.accumulatedMs || 0)
      + (st.stopwatch.running ? Math.max(0, Date.now() - (st.stopwatch.startEpochMs || Date.now())) : 0);
    return {
      live: {
        nowMs: Date.now(),
        serviceRunning: true,
        sensorType: 'WEB_PREVIEW',
        sensorName: 'Tarayıcı Önizleme Modu',
        hasActivityPermission: true,
        strideCm: stride,
        todaySteps: steps,
        todayKm: km,
        todayCalories: A.estimateCalories(steps, km, st.settings.weightKg),
        dailyGoal: st.settings.dailyGoal,
        goalRemaining: Math.max(0, st.settings.dailyGoal - steps),
        goalPercent: Math.min(100, Math.round((steps * 1000) / st.settings.dailyGoal) / 10),
        bestDaySteps: recProg.bestSteps,
        bestDayKm: recProg.bestKm,
        bestDayDate: st.records.bestDayDate || st.today.date,
        prevRecordSteps: st.today.dayStartRecordSteps || 0,
        prevRecordKm: st.today.dayStartRecordKm || 0,
        hasPriorRecord: recProg.hasPriorRecord,
        recordBrokenToday: recProg.broken,
        remainingToRecord: recProg.remainingSteps,
        remainingKmToRecord: recProg.remainingKm,
        recordMarginSteps: recProg.marginSteps,
        liveCadence: 0,
        liveSpeedKmh: 0,
        isWalkingNow: false,
        swRunning: !!st.stopwatch.running,
        swPausedByAuto: !!st.stopwatch.pausedByAuto,
        swAutoStarted: !!st.stopwatch.autoStarted,
        swElapsedMs: swElapsed,
        swSteps: st.stopwatch.steps || 0,
        swKm: st.stopwatch.distanceKm || 0,
        swSpeedKmh: 0,
        swPaceMinPerKm: 0
      },
      state: st
    };
  }

  function saveWebMock(state) {
    try { localStorage.setItem('adim_sayar_web_mock', JSON.stringify(state)); } catch (_) {}
  }

  function pullPayload() {
    try {
      if (hasNative()) {
        var raw = window.StepNative.getLivePayload();
        if (raw) {
          applyPayload(JSON.parse(raw));
          return;
        }
      }
    } catch (_) {}
    applyPayload(loadWebFallbackPayload());
  }

  function applyPayload(payload) {
    if (!payload || !payload.live || !payload.state) return;
    latestPayload = payload;
    lastPayloadAt = Date.now();
    renderAll();
    syncStopwatchTicker();
  }

  // === CANLI KRONOMETRE AKICI SAAT ZAMANLAYICISI ===
  function currentStopwatchElapsedMs() {
    if (!latestPayload || !latestPayload.live) return 0;
    var base = Number(latestPayload.live.swElapsedMs) || 0;
    if (latestPayload.live.swRunning) {
      return base + Math.max(0, Date.now() - lastPayloadAt);
    }
    return base;
  }

  function syncStopwatchTicker() {
    var shouldRun = appVisible && !document.hidden && latestPayload && latestPayload.live && latestPayload.live.swRunning;
    if (shouldRun && !swTickTimer) {
      swTickTimer = setInterval(renderStopwatchClocksOnly, 120);
    } else if (!shouldRun && swTickTimer) {
      clearInterval(swTickTimer);
      swTickTimer = null;
    }
  }

  function renderStopwatchClocksOnly() {
    var ms = currentStopwatchElapsedMs();
    if ($('swMiniClock')) $('swMiniClock').textContent = A.formatDuration(ms, false);
    if ($('swBigClock')) $('swBigClock').textContent = A.formatDuration(ms, true);
    if (bigModeOpen && $('bigSwClock')) $('bigSwClock').textContent = A.formatDuration(ms, false);
  }

  // === RENDER FONKSİYONLARI ===
  function renderAll() {
    if (!latestPayload) return;
    var live = latestPayload.live;
    var st = latestPayload.state;
    var today = st.today || {};
    var settings = st.settings || {};
    var records = st.records || {};

    // Üst başlık sensör bilgisi
    var sensorLabel = 'Donanım Adım Sayacı Aktif';
    if (live.sensorType === 'STEP_COUNTER') sensorLabel = '⚡ Donanım Adım Sensörü • Eco 7/24';
    else if (live.sensorType === 'STEP_DETECTOR') sensorLabel = '⚡ Donanım Adım Algılayıcı Aktif';
    else if (live.sensorType === 'ACCELEROMETER_FALLBACK') sensorLabel = '⚠️ Aktivite İzni Bekleniyor (Yedek Mod)';
    else if (live.sensorType === 'ACCELEROMETER') sensorLabel = '📱 İvmeölçer Motoru Aktif';
    else if (live.sensorType === 'WEB_PREVIEW') sensorLabel = 'Tarayıcı Önizleme Modu';
    $('sensorStatusSub').textContent = sensorLabel;
    if ($('diagSensorDetail')) {
      $('diagSensorDetail').textContent = 'Aktif sensör: ' + (live.sensorName || live.sensorType || '--');
    }

    // 1. HERO SAYAÇ
    var steps = Number(live.todaySteps) || 0;
    var km = Number(live.todayKm) || 0;
    var meters = Math.round(km * 1000);
    var goal = Math.max(500, Number(live.dailyGoal) || 10000);
    var goalPct = Math.min(100, Number(live.goalPercent) || 0);
    var goalRem = Math.max(0, Number(live.goalRemaining) || 0);

    $('todayDateLabel').textContent = formatDateTR(today.date || new Date().toISOString().slice(0, 10));
    $('heroSteps').textContent = fmtInt.format(steps);
    $('heroKm').textContent = fmtDec2.format(km) + ' km';
    $('heroMeters').textContent = fmtInt.format(meters) + ' m';
    $('heroGoalSub').textContent = 'Hedef: ' + fmtInt.format(goal) + ' • %' + Math.round(goalPct);

    var ringOffset = RING_CIRC * (1 - goalPct / 100);
    $('ringFill').style.strokeDashoffset = ringOffset.toFixed(2);
    $('goalBarFill').style.width = goalPct.toFixed(1) + '%';
    $('goalPctText').textContent = '%' + Math.round(goalPct);
    $('goalLeftText').textContent = goalRem > 0
      ? ('🎯 Hedefe ' + fmtInt.format(goalRem) + ' adım (' + fmtDec2.format(A.stepsToKm(goalRem, live.strideCm)) + ' km) kaldı')
      : ('🎉 Günlük hedef tamamlandı! (+' + fmtInt.format(steps - goal) + ' adım)');

    var walkPill = $('liveWalkPill');
    if (live.isWalkingNow) {
      walkPill.classList.add('walking');
      walkPill.classList.remove('idle');
      $('liveWalkText').textContent = 'Yürüyorsunuz • ' + live.liveCadence + ' ad/dk • ' + fmtDec1.format(live.liveSpeedKmh) + ' km/sa';
    } else {
      walkPill.classList.remove('walking');
      walkPill.classList.add('idle');
      $('liveWalkText').textContent = live.swRunning ? 'Kronometre Aktif • Adım Bekleniyor' : 'Hazır • 7/24 Canlı Sayaç';
    }

    // 2. KİŞİSEL REKOR & REKORA KALAN ADIM / KM
    var recProg = A.computeRecordProgress(
      steps, live.prevRecordSteps, live.prevRecordKm, live.strideCm, live.bestDaySteps, live.bestDayKm
    );
    var heroCard = $('heroCard');
    var recBox = $('recordBannerBox');

    if (recProg.broken) {
      heroCard.classList.add('record-broken-glow');
      recBox.classList.add('broken');
      $('recRemainingLabel').textContent = '🔥 KİŞİSEL REKOR KIRILDI!';
      $('recRemainingSteps').textContent = '+' + fmtInt.format(recProg.marginSteps) + ' adım üstünde';
      $('recRemainingKm').textContent = 'Yeni Rekor: ' + fmtInt.format(steps) + ' adım • ' + fmtDec2.format(km) + ' km';
      $('recordBarFill').style.width = '100%';
    } else if (recProg.hasPriorRecord) {
      heroCard.classList.remove('record-broken-glow');
      recBox.classList.remove('broken');
      $('recRemainingLabel').textContent = 'REKORUNU KIRMAYA KALAN';
      $('recRemainingSteps').textContent = fmtInt.format(recProg.remainingSteps) + ' adım';
      $('recRemainingKm').textContent = fmtDec2.format(recProg.remainingKm) + ' km kaldı • %' + Math.round(recProg.percent) + ' tamamlandı';
      $('recordBarFill').style.width = recProg.percent.toFixed(1) + '%';
    } else {
      heroCard.classList.remove('record-broken-glow');
      recBox.classList.remove('broken');
      $('recRemainingLabel').textContent = 'İLK REKORUNUZ OLUŞUYOR';
      $('recRemainingSteps').textContent = fmtInt.format(steps) + ' adım';
      $('recRemainingKm').textContent = 'Eski rekorunuz varsa "Rekor Gir" ile hemen yarışın!';
      $('recordBarFill').style.width = Math.min(100, goalPct).toFixed(1) + '%';
    }

    $('recBestSteps').textContent = fmtInt.format(recProg.bestSteps) + ' adım';
    $('recBestDate').textContent = live.bestDayDate ? formatDateTR(live.bestDayDate) : 'Bugün';
    $('recBestKm').textContent = fmtDec2.format(recProg.bestKm) + ' km';
    $('recBestKmSub').textContent = records.bestKmDate ? formatDateTR(records.bestKmDate) : 'Rekor mesafe';

    // 3. KRONOMETRE (MİNİ + TAM EKRAN)
    var swMs = currentStopwatchElapsedMs();
    var swRunning = !!live.swRunning;
    var swPausedAuto = !!live.swPausedByAuto;
    var swSteps = Number(live.swSteps) || 0;
    var swKm = Number(live.swKm) || 0;
    var swSpeed = Number(live.swSpeedKmh) || 0;
    var swPace = Number(live.swPaceMinPerKm) || 0;
    var swCadence = swMs > 3000 ? Math.round(swSteps / (swMs / 60000)) : 0;
    var swCal = A.estimateCalories(swSteps, swKm, settings.weightKg || 75);

    $('swMiniClock').textContent = A.formatDuration(swMs, false);
    $('swMiniSteps').textContent = fmtInt.format(swSteps) + ' adım';
    $('swMiniKm').textContent = fmtDec2.format(swKm) + ' km';
    $('swMiniSpeed').textContent = fmtDec1.format(swSpeed) + ' km/sa';

    var autoOn = settings.autoStartStopwatch !== false;
    $('swAutoBadge').textContent = autoOn ? 'OTO AÇIK' : 'MANUEL';
    $('swAutoBadge').className = 'chip ' + (autoOn ? 'chip-emerald' : 'chip-muted');
    $('swAutoHintChip').textContent = autoOn
      ? ('⚡ Oto-Başlat' + (settings.autoPauseStopwatchSec > 0 ? (' • ' + settings.autoPauseStopwatchSec + 'sn Oto-Duraklat') : ''))
      : '✋ Manuel Kronometre';

    if (swRunning) {
      $('swMiniStatus').textContent = live.swAutoStarted ? 'Adımınızla otomatik başladı • Aktif' : 'Yürüyüş kronometresi çalışıyor';
      $('btnMiniSwToggle').textContent = '⏸ Duraklat';
      $('btnMiniSwToggle').className = 'btn btn-gold flex-2';
      $('btnSwToggle').textContent = '⏸ Duraklat';
      $('btnSwToggle').className = 'btn btn-gold btn-lg flex-2';
      $('swStateChip').textContent = '● ÇALIŞIYOR';
      $('swStateChip').className = 'chip chip-emerald';
    } else if (swPausedAuto) {
      $('swMiniStatus').textContent = 'Durduğunuz için duraklatıldı • Yürüyünce devam eder';
      $('btnMiniSwToggle').textContent = '▶ Devam Et';
      $('btnMiniSwToggle').className = 'btn btn-emerald flex-2';
      $('btnSwToggle').textContent = '▶ Devam Et';
      $('btnSwToggle').className = 'btn btn-emerald btn-lg flex-2';
      $('swStateChip').textContent = '⏸ OTO-DURAKLAT';
      $('swStateChip').className = 'chip chip-gold';
    } else {
      $('swMiniStatus').textContent = swMs > 0 ? 'Duraklatıldı • Devam etmek için basın' : (autoOn ? 'Yürümeye başlayınca otomatik başlar' : 'Başlamak için ▶ Başlat butonuna basın');
      $('btnMiniSwToggle').textContent = swMs > 0 ? '▶ Devam Et' : '▶ Başlat';
      $('btnMiniSwToggle').className = 'btn btn-emerald flex-2';
      $('btnSwToggle').textContent = swMs > 0 ? '▶ Devam Et' : '▶ Başlat';
      $('btnSwToggle').className = 'btn btn-emerald btn-lg flex-2';
      $('swStateChip').textContent = swMs > 0 ? 'DURAKLATILDI' : 'BEKLEMEDE';
      $('swStateChip').className = 'chip chip-muted';
    }

    $('swBigClock').textContent = A.formatDuration(swMs, true);
    var swStartedAt = (st.stopwatch && st.stopwatch.sessionStartedAt) || 0;
    $('swStartTimeLine').textContent = swStartedAt > 0
      ? ('Başlangıç saati: ' + A.formatClockTime(swStartedAt) + (live.swAutoStarted ? ' (Adımla otomatik)' : ' (Manuel)'))
      : 'İlk adım veya Başlat butonu bekleniyor';
    $('swStatSteps').textContent = fmtInt.format(swSteps);
    $('swStatKm').textContent = fmtDec2.format(swKm) + ' km';
    $('swStatSpeed').textContent = fmtDec1.format(swSpeed) + ' km/sa';
    $('swStatPace').textContent = A.formatPace(swPace) + ' /km';
    $('swStatCadence').textContent = swCadence + ' ad/dk';
    $('swStatCal').textContent = Math.round(swCal) + ' kcal';

    // 4. METRİK IZGARASI & SU
    var cals = Number(live.todayCalories) || 0;
    $('tileCalories').textContent = fmtInt.format(Math.round(cals));
    $('tileFat').textContent = fmtDec1.format(A.estimateFatBurnGrams(cals)) + ' g yağ';

    var activeMin = Math.round((Number(today.activeMs) || 0) / 60000);
    $('tileActiveMin').textContent = activeMin + ' dk';
    $('tileFirstStep').textContent = 'İlk: ' + A.formatClockTime(today.firstStepTime);

    $('tileSpeed').textContent = fmtDec1.format(live.liveSpeedKmh || 0);
    $('tileCadence').textContent = (live.liveCadence || 0) + ' ad/dk';

    $('tileStride').textContent = fmtDec1.format(live.strideCm || 73) + ' cm';
    $('tileStreak').textContent = '🔥 ' + (records.currentStreakDays || 0) + ' gün seri';

    var recWater = A.recommendedWaterGlasses(settings.waterGoalGlasses || 8, km);
    var curWater = Number(today.waterGlasses) || 0;
    $('waterCount').textContent = curWater + ' / ' + recWater;
    $('waterSub').textContent = 'Yürüyüşünüze göre önerilen: ' + recWater + ' bardak (' + fmtDec1.format(recWater * 0.25) + ' L)';
    $('waterBarFill').style.width = Math.min(100, Math.round((curWater / recWater) * 100)) + '%';

    // 5. SAATLİK GRAFİK
    renderHourlyChart(today.hourly || []);

    // 6. TURLAR & SEANSLAR
    renderLaps((st.stopwatch && st.stopwatch.laps) || []);
    renderSessions(st.sessions || []);

    // 7. REKORLAR, MESAFE EFSANELERİ & ROZETLER
    renderRecordsTab(st, recProg);

    // 8. İSTATİSTİKLER & GEÇMİŞ
    renderStatsTab(st);

    // 9. AYARLAR (kullanıcı düzenlemiyorsa doldur)
    if (!settingsHydrated) {
      hydrateSettingsForm(settings, records);
      settingsHydrated = true;
    }

    // 10. DEV EKRAN MODU
    if (bigModeOpen) {
      renderBigMode(live, recProg, swMs, swSteps, swKm, swRunning);
    }
  }

  function renderHourlyChart(hourly) {
    var container = $('hourlyChart');
    if (!container) return;
    var arr = Array.isArray(hourly) && hourly.length === 24 ? hourly : new Array(24).fill(0);
    var maxV = 0;
    var peakHr = -1;
    for (var i = 0; i < 24; i++) {
      var v = Number(arr[i]) || 0;
      if (v > maxV) {
        maxV = v;
        peakHr = i;
      }
    }
    $('hourlyPeakSub').textContent = maxV > 0
      ? ('En aktif saat: ' + String(peakHr).padStart(2, '0') + ':00 (' + fmtInt.format(maxV) + ' adım)')
      : 'Saatlik adım dağılımı yürüyüşle dolar';

    var html = '';
    var curHr = new Date().getHours();
    for (var h = 0; h < 24; h++) {
      var val = Number(arr[h]) || 0;
      var pct = maxV > 0 ? Math.max(5, Math.round((val / maxV) * 100)) : 5;
      var cls = 'h-bar';
      if (val > 0 && h === peakHr) cls += ' peak';
      else if (val > 0 || h === curHr) cls += ' active';
      html += '<div class="' + cls + '" style="height:' + pct + '%;" title="' + String(h).padStart(2, '0') + ':00 — ' + val + ' adım"></div>';
    }
    container.innerHTML = html;
  }

  function renderLaps(laps) {
    var box = $('lapsList');
    if (!box) return;
    if (!Array.isArray(laps) || laps.length === 0) {
      box.innerHTML = '<div class="empty-msg">Henüz tur kaydı yok. Kronometre çalışırken "Tur" butonuna basın.</div>';
      return;
    }
    var html = '';
    for (var i = 0; i < laps.length; i++) {
      var l = laps[i];
      html += '<div class="list-item">'
        + '<div class="li-main">'
        + '<div class="li-title">🏁 ' + escapeHtml(l.label || ('Tur ' + l.index)) + '</div>'
        + '<div class="li-sub">' + fmtInt.format(l.steps || 0) + ' adım • ' + fmtDec2.format(l.km || 0) + ' km • Tempo ' + A.formatPace(l.paceMinPerKm) + '/km</div>'
        + '</div>'
        + '<div class="li-right">'
        + '<div class="li-title cyan-txt">' + A.formatDuration(l.splitMs || 0, true) + '</div>'
        + '<div class="li-sub">Top: ' + A.formatDuration(l.totalMs || 0, false) + '</div>'
        + '</div>'
        + '</div>';
    }
    box.innerHTML = html;
  }

  function renderSessions(sessions) {
    var box = $('sessionsList');
    if (!box) return;
    if (!Array.isArray(sessions) || sessions.length === 0) {
      box.innerHTML = '<div class="empty-msg">Henüz kaydedilmiş yürüyüş seansı yok. Yürüyüş bitiminde "Seansı Kaydet" butonuna basın.</div>';
      return;
    }
    var html = '';
    for (var i = 0; i < Math.min(25, sessions.length); i++) {
      var s = sessions[i];
      var dtStr = s.startedAt ? (formatDateTR(new Date(s.startedAt).toISOString().slice(0, 10)) + ' ' + A.formatClockTime(s.startedAt)) : '--';
      html += '<div class="list-item">'
        + '<div class="li-main">'
        + '<div class="li-title">🚶 ' + fmtInt.format(s.steps || 0) + ' adım • ' + fmtDec2.format(s.km || 0) + ' km</div>'
        + '<div class="li-sub">' + escapeHtml(dtStr) + ' • ' + fmtDec1.format(s.avgSpeedKmh || 0) + ' km/sa • ' + Math.round(s.calories || 0) + ' kcal</div>'
        + '</div>'
        + '<div class="li-right">'
        + '<div class="li-title emerald-txt">' + A.formatDuration(s.durationMs || 0, false) + '</div>'
        + '<div class="li-sub">' + A.formatPace(s.paceMinPerKm) + ' /km</div>'
        + '</div>'
        + '</div>';
    }
    box.innerHTML = html;
  }

  function renderRecordsTab(st, recProg) {
    var rec = st.records || {};
    $('recTabBestSteps').textContent = fmtInt.format(recProg.bestSteps) + ' adım';
    $('recTabBestStepsDate').textContent = rec.bestDayDate ? formatDateTR(rec.bestDayDate) : 'Bugün';
    $('recTabBestKm').textContent = fmtDec2.format(recProg.bestKm) + ' km';
    $('recTabBestKmDate').textContent = rec.bestKmDate ? formatDateTR(rec.bestKmDate) : 'Bugün';

    $('recTabBestSess').textContent = fmtInt.format(rec.bestSessionSteps || 0) + ' adım';
    $('recTabBestSessMeta').textContent = fmtDec2.format(rec.bestSessionKm || 0) + ' km • ' + A.formatDuration(rec.bestSessionDurationMs || 0, false);

    $('recTabBestHour').textContent = fmtInt.format(rec.bestHourSteps || 0) + ' adım';
    $('recTabBestHourDate').textContent = rec.bestHourDate ? formatDateTR(rec.bestHourDate) : '--';

    $('recTabBestStreak').textContent = (rec.bestStreakDays || 0) + ' gün';
    $('recTabCurStreak').textContent = 'Mevcut seri: ' + (rec.currentStreakDays || 0) + ' gün';

    $('recTabLifeKm').textContent = fmtDec1.format(st.lifetimeKm || 0) + ' km';
    $('recTabLifeSteps').textContent = fmtInt.format(st.lifetimeSteps || 0) + ' toplam adım';

    // Mesafe yolculukları
    var lms = A.computeLandmarks(st.lifetimeKm || 0);
    var lmHtml = '';
    for (var i = 0; i < lms.length; i++) {
      var l = lms[i];
      lmHtml += '<div class="list-item list-item-col">'
        + '<div class="goal-strip-head" style="margin-bottom:4px;">'
        + '<span>' + l.icon + ' <strong>' + escapeHtml(l.name) + '</strong> (' + fmtDec1.format(l.targetKm) + ' km)</span>'
        + '<strong class="' + (l.completed ? 'gold-txt' : 'cyan-txt') + '">' + (l.completed ? '✓ Geçildi' : ('%' + l.percent)) + '</strong>'
        + '</div>'
        + '<div class="bar-track"><div class="bar-fill ' + (l.completed ? 'bar-gold' : 'bar-sky') + '" style="width:' + l.percent + '%;"></div></div>'
        + '</div>';
    }
    $('landmarksList').innerHTML = lmHtml;

    // Rozetler
    var badges = A.computeBadges(st);
    var unlockedCount = 0;
    var bHtml = '';
    for (var j = 0; j < badges.length; j++) {
      var b = badges[j];
      if (b.unlocked) unlockedCount++;
      bHtml += '<div class="badge-card ' + (b.unlocked ? 'unlocked' : '') + '">'
        + '<div class="badge-top">'
        + '<span class="badge-ic">' + b.icon + '</span>'
        + '<span class="chip ' + (b.unlocked ? 'chip-gold' : 'chip-muted') + '">' + (b.unlocked ? 'AÇIK' : ('%' + b.percent)) + '</span>'
        + '</div>'
        + '<div class="badge-title">' + escapeHtml(b.title) + '</div>'
        + '<div class="badge-desc">' + escapeHtml(b.desc) + '</div>'
        + '<div class="bar-track"><div class="bar-fill ' + (b.unlocked ? 'bar-gold' : 'bar-emerald') + '" style="width:' + b.percent + '%;"></div></div>'
        + '</div>';
    }
    $('badgesSummary').textContent = unlockedCount + ' / ' + badges.length + ' rozet açıldı';
    $('badgesGrid').innerHTML = bHtml;
  }

  function renderStatsTab(st) {
    var settings = st.settings || {};
    var goal = settings.dailyGoal || 10000;
    var ps = A.computePeriodStats(st.today, st.history, statsDays, goal);
    var weekly = statsDays === 7 ? ps : A.computePeriodStats(st.today, st.history, 7, goal);

    $('statsRangeSub').textContent = 'Son ' + statsDays + ' günlük yürüyüş performansı';
    $('statTotalSteps').textContent = fmtInt.format(ps.totalSteps);
    $('statTotalKm').textContent = fmtDec2.format(ps.totalKm) + ' km';
    $('statAvgSteps').textContent = fmtInt.format(ps.avgSteps) + ' ad';
    $('statGoalRate').textContent = '%' + ps.goalRatePct + ' (' + ps.goalMetDays + '/' + statsDays + ')';

    $('whoPct').textContent = '%' + weekly.whoWeeklyPct;
    $('whoBarFill').style.width = weekly.whoWeeklyPct + '%';
    $('whoSub').textContent = 'Son 7 gün: ' + weekly.totalActiveMinutes + ' / 150 aktif dakika';

    var chart = $('periodChart');
    var maxVal = Math.max(goal, ps.maxSteps, 100);
    var cHtml = '';
    for (var i = 0; i < ps.series.length; i++) {
      var d = ps.series[i];
      var hPct = Math.max(4, Math.round((d.steps / maxVal) * 100));
      var cls = 'p-bar';
      if (d.steps > 0 && d.steps === ps.maxSteps) cls += ' peak';
      else if (d.goalMet) cls += ' met';
      var showLbl = statsDays <= 7 || i % 5 === 0 || i === ps.series.length - 1;
      var valTxt = statsDays <= 7 && d.steps > 0
        ? (d.steps >= 1000 ? (d.steps / 1000).toFixed(1) + 'k' : String(d.steps))
        : '';
      cHtml += '<div class="p-col">'
        + '<span class="p-val-lbl">' + valTxt + '</span>'
        + '<div class="' + cls + '" style="height:' + hPct + '%;"></div>'
        + '<span class="p-day-lbl">' + (showLbl ? (statsDays <= 7 ? d.weekday : d.dayNum) : '') + '</span>'
        + '</div>';
    }
    chart.innerHTML = cHtml;

    // Günlük geçmiş listesi (bugün + geçmiş)
    var rows = [];
    if (st.today) {
      rows.push({
        date: st.today.date,
        steps: st.today.steps || 0,
        km: st.today.distanceKm || 0,
        activeMs: st.today.activeMs || 0,
        goal: goal,
        isToday: true
      });
    }
    if (Array.isArray(st.history)) {
      for (var k = 0; k < Math.min(45, st.history.length); k++) rows.push(st.history[k]);
    }

    var bestDaySteps = (st.records && st.records.bestDaySteps) || 0;
    var hBox = $('historyList');
    if (rows.length === 0) {
      hBox.innerHTML = '<div class="empty-msg">Henüz kayıtlı gün yok.</div>';
    } else {
      var lHtml = '';
      for (var r = 0; r < rows.length; r++) {
        var it = rows[r];
        var isRec = bestDaySteps > 0 && (it.steps || 0) >= bestDaySteps;
        var met = (it.steps || 0) >= (it.goal || goal);
        lHtml += '<div class="list-item">'
          + '<div class="li-main">'
          + '<div class="li-title">' + (it.isToday ? '📍 Bugün (' + formatDateTR(it.date) + ')' : formatDateTR(it.date)) + (isRec ? ' 🏆' : '') + '</div>'
          + '<div class="li-sub">' + fmtDec2.format(it.km || 0) + ' km • ' + Math.round((it.activeMs || 0) / 60000) + ' dk aktif</div>'
          + '</div>'
          + '<div class="li-right">'
          + '<div class="li-title ' + (isRec ? 'gold-txt' : (met ? 'emerald-txt' : '')) + '">' + fmtInt.format(it.steps || 0) + '</div>'
          + '<div class="li-sub">' + (met ? '✓ Hedef tamam' : ('%' + Math.min(100, Math.round(((it.steps || 0) * 100) / (it.goal || goal))))) + '</div>'
          + '</div>'
          + '</div>';
      }
      hBox.innerHTML = lHtml;
    }
  }

  function renderBigMode(live, recProg, swMs, swSteps, swKm, swRunning) {
    $('bigSteps').textContent = fmtInt.format(live.todaySteps || 0);
    $('bigKm').textContent = fmtDec2.format(live.todayKm || 0) + ' km';
    $('bigGoalLine').textContent = 'Hedef %' + Math.round(live.goalPercent || 0)
      + (live.goalRemaining > 0 ? (' • ' + fmtInt.format(live.goalRemaining) + ' adım kaldı') : ' • Hedef Tamam!');

    if (recProg.broken) {
      $('bigRecTitle').textContent = '🔥 YENİ REKOR!';
      $('bigRecVal').textContent = '+' + fmtInt.format(recProg.marginSteps) + ' adım';
      $('bigRecMeta').textContent = 'Yeni Rekor: ' + fmtInt.format(live.todaySteps) + ' (' + fmtDec2.format(live.todayKm) + ' km)';
    } else if (recProg.hasPriorRecord) {
      $('bigRecTitle').textContent = '🏆 REKORA KALAN';
      $('bigRecVal').textContent = fmtInt.format(recProg.remainingSteps) + ' adım';
      $('bigRecMeta').textContent = fmtDec2.format(recProg.remainingKm) + ' km kaldı • Rekor: ' + fmtInt.format(recProg.bestSteps) + ' (' + fmtDec2.format(recProg.bestKm) + ' km)';
    } else {
      $('bigRecTitle').textContent = '🏆 KİŞİSEL REKOR';
      $('bigRecVal').textContent = fmtInt.format(recProg.bestSteps) + ' adım';
      $('bigRecMeta').textContent = 'Rekor KM: ' + fmtDec2.format(recProg.bestKm) + ' km';
    }

    $('bigSwClock').textContent = A.formatDuration(swMs, false);
    $('bigSwMeta').textContent = fmtInt.format(swSteps) + ' adım • ' + fmtDec2.format(swKm) + ' km';
    $('btnBigSwToggle').textContent = swRunning ? '⏸ Duraklat' : (swMs > 0 ? '▶ Devam Et' : '▶ Başlat');
    $('btnBigSwToggle').className = 'btn btn-lg flex-2 ' + (swRunning ? 'btn-gold' : 'btn-emerald');
  }

  function hydrateSettingsForm(s, rec) {
    $('setDailyGoal').value = s.dailyGoal || 10000;
    $('setGender').value = s.gender || 'male';
    $('setHeight').value = s.heightCm || 175;
    $('setWeight').value = s.weightKg || 75;
    $('setStrideMode').value = s.strideMode || 'auto';
    $('setCustomStride').value = s.strideMode === 'custom' ? (s.customStrideCm || 73) : A.computeStrideCm(s);
    $('setCustomStride').disabled = (s.strideMode || 'auto') === 'auto';

    $('togAutoStartSw').checked = s.autoStartStopwatch !== false;
    $('setAutoPauseSec').value = String(s.autoPauseStopwatchSec != null ? s.autoPauseStopwatchSec : 20);
    $('togRecordAlert').checked = s.recordAlert !== false;
    $('togGoalAlert').checked = s.goalAlert !== false;
    $('togKmAlert').checked = s.kmMilestoneAlert !== false;
    $('togInactivity').checked = !!s.inactivityAlert;
    $('togKeepScreen').checked = s.keepScreenOnBigMode !== false;
    $('togServiceEnabled').checked = s.serviceEnabled !== false;
    $('setSensitivity').value = s.sensitivity || 'medium';

    if (rec && rec.manualBaselineSteps > 0) {
      $('inpManualRecSteps').value = rec.manualBaselineSteps;
      $('inpManualRecKm').value = rec.manualBaselineKm || '';
      $('inpManualRecDate').value = rec.manualBaselineDate || '';
    }

    updateGoalPresetHighlight(s.dailyGoal || 10000);
  }

  function updateGoalPresetHighlight(goalVal) {
    var btns = document.querySelectorAll('.preset-chip');
    for (var i = 0; i < btns.length; i++) {
      var g = parseInt(btns[i].getAttribute('data-goal'), 10);
      btns[i].classList.toggle('active', g === Number(goalVal));
    }
  }

  function saveSettingsPatch(patch, toastMsg) {
    if (hasNative()) {
      window.StepNative.saveSettings(JSON.stringify(patch));
      pullPayload();
    } else if (latestPayload && latestPayload.state) {
      Object.assign(latestPayload.state.settings, patch);
      saveWebMock(latestPayload.state);
      pullPayload();
    }
    if (toastMsg) showToast(toastMsg);
  }

  // === İZİNLER ===
  function renderPermissions(perms) {
    if (!perms) return;
    setPermChip('pBadgeActivity', perms.activityRecognition, 'Açık', 'Eksik');
    setPermChip('pBadgeNotif', perms.notifications, 'Açık', 'Eksik');
    setPermChip('pBadgeBattery', perms.batteryIgnored, 'Muaf', 'Kısıtlı');

    var banner = $('permBanner');
    if (!perms.activityRecognition) {
      $('permBannerTitle').textContent = 'Donanım Adım Sensörü İzni Gerekli';
      $('permBannerDesc').textContent = '7/24 kesintisiz ve pil dostu adım sayımı için Fiziksel Aktivite iznini açın.';
      banner.classList.remove('hidden');
    } else if (!perms.notifications) {
      $('permBannerTitle').textContent = 'Canlı Bildirim İzni Kapalı';
      $('permBannerDesc').textContent = 'Durum çubuğunda canlı sayaç ve rekor kutlamaları için bildirim iznini açın.';
      banner.classList.remove('hidden');
    } else {
      banner.classList.add('hidden');
    }
  }

  function setPermChip(id, ok, okText, badText) {
    var el = $(id);
    if (!el) return;
    el.textContent = ok ? ('✓ ' + okText) : ('! ' + badText);
    el.className = 'chip ' + (ok ? 'chip-emerald' : 'chip-danger');
  }

  function refreshPermissions() {
    if (!hasNative()) {
      renderPermissions({ activityRecognition: true, notifications: true, batteryIgnored: true });
      return;
    }
    try {
      var p = JSON.parse(window.StepNative.getPermissionsStatus());
      renderPermissions(p);
    } catch (_) {}
  }

  // === SÜRÜM & TARAYICISIZ GÜNCELLEYİCİ ===
  function hydrateVersion() {
    var ver = '1.0.0';
    var code = 0;
    if (hasNative() && window.StepNative.getAppVersionJson) {
      try {
        var info = JSON.parse(window.StepNative.getAppVersionJson());
        if (info.versionName) ver = info.versionName;
        if (info.versionCode) code = info.versionCode;
        if (info.cachedApkReady) {
          $('updaterActionRow').classList.remove('hidden');
          $('btnDownloadInstall').textContent = '📦 Hazır Paketi Kur';
        }
      } catch (_) {}
    }
    $('appVersionBadge').textContent = 'v' + ver;
    $('updaterVersionLine').textContent = 'Yüklü sürüm: v' + ver + (code ? (' (build ' + code + ')') : '');
  }

  function checkUpdate(silent) {
    if (!hasNative() || !window.StepNative.checkAppUpdate) {
      if (!silent) showToast('Güncelleyici yalnızca Android uygulamasında çalışır.');
      return;
    }
    if (!silent) {
      $('updaterStatusBox').textContent = 'GitHub üzerinden son sürüm kontrol ediliyor...';
    }
    window.StepNative.checkAppUpdate();
  }

  window.onNativeUpdateChecked = function (rawJson) {
    try {
      var res = JSON.parse(rawJson);
      if (!res.ok) {
        $('updaterStatusBox').textContent = 'Kontrol hatası: ' + (res.error || 'Bağlantı kurulamadı.');
        return;
      }
      updateInfo = res;
      if (res.hasUpdate) {
        var mb = res.sizeBytes ? (' (' + (res.sizeBytes / 1048576).toFixed(1) + ' MB)') : '';
        $('updaterStatusBox').textContent = '🎉 Yeni sürüm bulundu: v' + res.latestVersion + mb + ' — ' + (res.notes || 'Güncellemeye hazır.');
        $('updaterActionRow').classList.remove('hidden');
        $('btnDownloadInstall').textContent = '⬇️ v' + res.latestVersion + ' İndir & Kur';
        $('updateBannerTitle').textContent = 'Adım Sayar Pro v' + res.latestVersion + ' Hazır!';
        $('updateBannerDesc').textContent = 'Tarayıcı açmadan tek dokunuşla güncelleyin.';
        $('updateBanner').classList.remove('hidden');
      } else {
        $('updaterStatusBox').textContent = '✅ Uygulamanız güncel! (v' + res.currentVersion + ')';
        $('updaterActionRow').classList.add('hidden');
        $('updateBanner').classList.add('hidden');
      }
    } catch (_) {}
  };

  window.onNativeUpdateProgress = function (rawJson) {
    try {
      var ev = JSON.parse(rawJson);
      $('updaterProgressWrap').classList.remove('hidden');
      $('updaterProgLabel').textContent = ev.status || 'İndiriliyor...';
      $('updaterProgPct').textContent = '%' + (ev.pct || 0);
      $('updaterProgFill').style.width = (ev.pct || 0) + '%';
    } catch (_) {}
  };

  window.onNativeUpdateDone = function (rawJson) {
    try {
      var res = JSON.parse(rawJson);
      if (res.needsPermission) {
        $('updaterStatusBox').textContent = res.message || 'Kurulum izni gerekli.';
        $('btnOpenInstallPerm').classList.remove('hidden');
        $('btnDownloadInstall').textContent = '📦 İndirilen Paketi Kur';
        showToast('Bilinmeyen uygulama kurulum iznini açın');
      } else if (res.ok) {
        $('updaterStatusBox').textContent = res.message || 'Paket yükleyici açıldı.';
        $('btnOpenInstallPerm').classList.add('hidden');
      } else {
        $('updaterStatusBox').textContent = '❌ ' + (res.error || 'Güncelleme başarısız.');
        showToast(res.error || 'İndirme başarısız');
      }
    } catch (_) {}
  };

  // === NATIVE CALLBACK'LER ===
  window.onNativeStepTick = function (rawJson) {
    try {
      applyPayload(JSON.parse(rawJson));
    } catch (_) {}
  };

  window.onNativePermissionsUpdated = function (rawJson) {
    try {
      renderPermissions(JSON.parse(rawJson));
      pullPayload();
    } catch (_) {}
  };

  window.onNativeAppVisibility = function (flag) {
    appVisible = (flag === true || flag === 'true');
    if (appVisible) {
      pullPayload();
      refreshPermissions();
    }
    syncStopwatchTicker();
  };

  window.handleNativeBack = function () {
    if (bigModeOpen) {
      closeBigMode();
      return 'true';
    }
    if (activeTab !== 'tab-home') {
      switchTab('tab-home');
      return 'true';
    }
    return 'false';
  };

  // === NAVİGASYON & DEV MOD ===
  function switchTab(tabId) {
    activeTab = tabId;
    var panels = document.querySelectorAll('.tab-panel');
    for (var i = 0; i < panels.length; i++) {
      panels[i].classList.toggle('active', panels[i].id === tabId);
    }
    var navs = document.querySelectorAll('.nav-item');
    for (var j = 0; j < navs.length; j++) {
      navs[j].classList.toggle('active', navs[j].getAttribute('data-tab') === tabId);
    }
    window.scrollTo({ top: 0, behavior: 'auto' });
  }

  function openBigMode() {
    bigModeOpen = true;
    $('bigModeOverlay').classList.remove('hidden');
    var keepOn = !(latestPayload && latestPayload.state && latestPayload.state.settings && latestPayload.state.settings.keepScreenOnBigMode === false);
    if (keepOn && hasNative() && window.StepNative.setKeepScreenOn) {
      window.StepNative.setKeepScreenOn(true);
    }
    renderAll();
    haptic();
  }

  function closeBigMode() {
    bigModeOpen = false;
    $('bigModeOverlay').classList.add('hidden');
    if (hasNative() && window.StepNative.setKeepScreenOn) {
      window.StepNative.setKeepScreenOn(false);
    }
  }

  // === KRONOMETRE EYLEMLERİ ===
  function doSwToggle() {
    haptic();
    if (hasNative()) {
      applyPayload(JSON.parse(window.StepNative.toggleStopwatch()));
      return;
    }
    var st = latestPayload.state;
    var sw = st.stopwatch;
    if (sw.running) {
      sw.accumulatedMs = (sw.accumulatedMs || 0) + Math.max(0, Date.now() - (sw.startEpochMs || Date.now()));
      sw.running = false;
    } else {
      sw.running = true;
      sw.startEpochMs = Date.now();
      if (!sw.sessionStartedAt) sw.sessionStartedAt = Date.now();
    }
    saveWebMock(st);
    pullPayload();
  }

  function doSwLap() {
    haptic();
    if (currentStopwatchElapsedMs() <= 0) {
      showToast('Tur kaydetmek için önce kronometreyi başlatın.');
      return;
    }
    if (hasNative()) {
      applyPayload(JSON.parse(window.StepNative.addLap('')));
      showToast('🏁 Tur kaydedildi!');
      return;
    }
    showToast('🏁 Tur kaydedildi!');
  }

  function doSwReset(saveSession) {
    haptic();
    var ms = currentStopwatchElapsedMs();
    if (saveSession && ms < 5000 && (!latestPayload || latestPayload.live.swSteps < 10)) {
      showToast('Kaydetmek için en az birkaç saniye yürüyüş gerekir.');
      return;
    }
    if (hasNative()) {
      applyPayload(JSON.parse(window.StepNative.resetStopwatch(!!saveSession, '')));
      showToast(saveSession ? '💾 Yürüyüş seansı kaydedildi!' : '↺ Kronometre sıfırlandı');
      return;
    }
    latestPayload.state.stopwatch = { running: false, accumulatedMs: 0, steps: 0, distanceKm: 0, laps: [] };
    saveWebMock(latestPayload.state);
    pullPayload();
  }

  // === ETKİNLİK BAĞLAMA ===
  function bindEvents() {
    // Alt navigasyon
    var navs = document.querySelectorAll('.nav-item');
    for (var i = 0; i < navs.length; i++) {
      navs[i].addEventListener('click', function () {
        haptic();
        switchTab(this.getAttribute('data-tab'));
      });
    }

    // Dev Mod
    $('btnBigMode').addEventListener('click', openBigMode);
    $('btnCloseBigMode').addEventListener('click', closeBigMode);

    // İzinler
    $('btnBannerGrant').addEventListener('click', function () {
      if (hasNative()) window.StepNative.requestCorePermissions();
    });
    $('btnRequestPerms').addEventListener('click', function () {
      if (hasNative()) window.StepNative.requestCorePermissions();
      else showToast('Android cihazda izin penceresi açılır.');
    });
    $('btnBatteryOpt').addEventListener('click', function () {
      if (hasNative()) window.StepNative.openBatteryOptSettings();
      else showToast('Android cihazda pil muafiyeti ekranı açılır.');
    });

    // Güncelleme banner kısayolu
    $('btnBannerUpdate').addEventListener('click', function () {
      switchTab('tab-settings');
      setTimeout(function () {
        var el = $('btnDownloadInstall');
        if (el) el.scrollIntoView({ behavior: 'smooth', block: 'center' });
      }, 150);
    });

    // Hızlı rekor tanımlama kısayolu
    $('btnQuickSetRecord').addEventListener('click', function () {
      switchTab('tab-records');
      setTimeout(function () {
        var inp = $('inpManualRecSteps');
        if (inp) {
          inp.scrollIntoView({ behavior: 'smooth', block: 'center' });
          inp.focus();
        }
      }, 160);
    });

    // Kronometre butonları
    $('btnMiniSwToggle').addEventListener('click', doSwToggle);
    $('btnMiniSwLap').addEventListener('click', doSwLap);
    $('btnMiniSwOpen').addEventListener('click', function () { switchTab('tab-stopwatch'); });
    $('btnSwToggle').addEventListener('click', doSwToggle);
    $('btnSwLap').addEventListener('click', doSwLap);
    $('btnSwSaveReset').addEventListener('click', function () { doSwReset(true); });
    $('btnSwResetOnly').addEventListener('click', function () { doSwReset(false); });
    $('btnBigSwToggle').addEventListener('click', doSwToggle);
    $('btnBigSwLap').addEventListener('click', doSwLap);

    $('btnClearSessions').addEventListener('click', function () {
      if (!confirm('Kaydedilen tüm yürüyüş seansları silinsin mi?')) return;
      if (hasNative()) window.StepNative.clearSessions();
      else if (latestPayload) { latestPayload.state.sessions = []; saveWebMock(latestPayload.state); }
      pullPayload();
      showToast('Seans geçmişi temizlendi');
    });

    // Su takibi
    $('btnWaterPlus').addEventListener('click', function () {
      haptic();
      var cur = (latestPayload && latestPayload.state && latestPayload.state.today.waterGlasses) || 0;
      if (hasNative()) applyPayload(JSON.parse(window.StepNative.setWaterGlasses(cur + 1)));
      else { latestPayload.state.today.waterGlasses = cur + 1; saveWebMock(latestPayload.state); pullPayload(); }
    });
    $('btnWaterMinus').addEventListener('click', function () {
      haptic();
      var cur = (latestPayload && latestPayload.state && latestPayload.state.today.waterGlasses) || 0;
      var next = Math.max(0, cur - 1);
      if (hasNative()) applyPayload(JSON.parse(window.StepNative.setWaterGlasses(next)));
      else { latestPayload.state.today.waterGlasses = next; saveWebMock(latestPayload.state); pullPayload(); }
    });

    // Manuel rekor kaydet
    $('btnSaveManualRecord').addEventListener('click', function () {
      haptic();
      var sVal = parseInt($('inpManualRecSteps').value, 10) || 0;
      var kmVal = parseFloat($('inpManualRecKm').value) || 0;
      var dVal = ($('inpManualRecDate').value || '').trim();
      if (sVal < 0) return;
      if (hasNative()) {
        applyPayload(JSON.parse(window.StepNative.setManualRecord(sVal, kmVal, dVal)));
      } else if (latestPayload) {
        var st = latestPayload.state;
        var stride = A.computeStrideCm(st.settings);
        st.records.manualBaselineSteps = sVal;
        st.records.manualBaselineKm = kmVal > 0 ? kmVal : A.stepsToKm(sVal, stride);
        st.records.manualBaselineDate = dVal || 'Önceki Rekor';
        st.today.dayStartRecordSteps = sVal;
        st.today.dayStartRecordKm = st.records.manualBaselineKm;
        st.records.bestDaySteps = Math.max(sVal, st.today.steps || 0);
        st.records.bestDayKm = Math.max(st.records.manualBaselineKm, st.today.distanceKm || 0);
        saveWebMock(st);
        pullPayload();
      }
      showToast('🏆 Kişisel rekor güncellendi!');
    });

    // İstatistik aralık seçimi
    $('btnRange7').addEventListener('click', function () {
      statsDays = 7;
      $('btnRange7').classList.add('active');
      $('btnRange30').classList.remove('active');
      if (latestPayload) renderStatsTab(latestPayload.state);
    });
    $('btnRange30').addEventListener('click', function () {
      statsDays = 30;
      $('btnRange30').classList.add('active');
      $('btnRange7').classList.remove('active');
      if (latestPayload) renderStatsTab(latestPayload.state);
    });

    // Paylaş & CSV
    $('btnShareSummary').addEventListener('click', function () {
      if (!latestPayload) return;
      var l = latestPayload.live;
      var msg = '👟 Adım Sayar Pro Günlük Özeti (' + (latestPayload.state.today.date || '') + ')\n'
        + '• Adım: ' + fmtInt.format(l.todaySteps) + ' adım\n'
        + '• Mesafe: ' + fmtDec2.format(l.todayKm) + ' km\n'
        + '• Kalori: ' + Math.round(l.todayCalories) + ' kcal\n'
        + '• Kişisel Rekor: ' + fmtInt.format(l.bestDaySteps) + ' adım (' + fmtDec2.format(l.bestDayKm) + ' km)\n'
        + (l.recordBrokenToday ? '🔥 BUGÜN YENİ REKOR KIRILDI!' : (l.hasPriorRecord ? ('🏆 Rekora Kalan: ' + fmtInt.format(l.remainingToRecord) + ' adım') : ''));
      if (hasNative()) {
        window.StepNative.shareTextReport('adim_sayar_ozet.txt', msg, 'text/plain');
      } else {
        showToast('Özet raporu hazırlandı');
      }
    });

    $('btnExportCsv').addEventListener('click', function () {
      if (!latestPayload) return;
      var csv = A.buildCsvReport(latestPayload.state.today, latestPayload.state.history);
      if (hasNative()) {
        window.StepNative.shareTextReport('adim_sayar_gecmis.csv', csv, 'text/csv');
      } else {
        showToast('CSV hazır (' + csv.split('\n').length + ' satır)');
      }
    });

    // Widget ekleme butonları
    $('btnPinWidgetPro').addEventListener('click', function () {
      haptic();
      if (hasNative()) {
        var ok = window.StepNative.requestPinWidget('pro');
        showToast(ok ? '4×2 Pro Widget ekleme penceresi açıldı' : 'Ana ekrana uzun basıp Widget\'lar → Adım Sayar Pro seçin');
      } else {
        showToast('Android cihazda ana ekrana widget eklenir');
      }
    });
    $('btnPinWidgetCompact').addEventListener('click', function () {
      haptic();
      if (hasNative()) {
        var ok = window.StepNative.requestPinWidget('compact');
        showToast(ok ? '4×1 Kompakt Widget ekleme penceresi açıldı' : 'Ana ekrana uzun basıp Widget\'lar → Adım Sayar Pro seçin');
      } else {
        showToast('Android cihazda ana ekrana widget eklenir');
      }
    });

    // Hedef hazır düğmeleri
    var presets = document.querySelectorAll('.preset-chip');
    for (var p = 0; p < presets.length; p++) {
      presets[p].addEventListener('click', function () {
        var g = parseInt(this.getAttribute('data-goal'), 10);
        $('setDailyGoal').value = g;
        updateGoalPresetHighlight(g);
      });
    }

    $('setStrideMode').addEventListener('change', function () {
      $('setCustomStride').disabled = this.value === 'auto';
      if (this.value === 'auto') {
        $('setCustomStride').value = A.computeStrideCm({
          heightCm: parseInt($('setHeight').value, 10) || 175,
          gender: $('setGender').value,
          strideMode: 'auto'
        });
      }
    });

    $('btnSaveProfile').addEventListener('click', function () {
      haptic();
      var goal = Math.max(500, parseInt($('setDailyGoal').value, 10) || 10000);
      var heightCm = Math.max(120, Math.min(230, parseInt($('setHeight').value, 10) || 175));
      var weightKg = Math.max(35, Math.min(200, parseInt($('setWeight').value, 10) || 75));
      var gender = $('setGender').value || 'male';
      var strideMode = $('setStrideMode').value || 'auto';
      var customStrideCm = Math.max(35, Math.min(140, parseFloat($('setCustomStride').value) || 73));
      updateGoalPresetHighlight(goal);
      saveSettingsPatch({
        dailyGoal: goal,
        heightCm: heightCm,
        weightKg: weightKg,
        gender: gender,
        strideMode: strideMode,
        customStrideCm: customStrideCm
      }, '✅ Profil ve adım boyu kaydedildi!');
    });

    $('btnRunCalibrate').addEventListener('click', function () {
      var stVal = parseFloat($('calSteps').value);
      var mVal = parseFloat($('calMeters').value);
      var cm = A.calibrateStrideCm(stVal, mVal);
      if (cm == null) {
        showToast('Geçerli adım (≥5) ve mesafe (metre) girin.');
        return;
      }
      $('setStrideMode').value = 'custom';
      $('setCustomStride').disabled = false;
      $('setCustomStride').value = cm;
      saveSettingsPatch({ strideMode: 'custom', customStrideCm: cm }, '📏 Kalibre edildi: ' + cm + ' cm / adım');
    });

    // Toggle ayarları
    var bindToggle = function (id, key) {
      $(id).addEventListener('change', function () {
        var patch = {};
        patch[key] = !!this.checked;
        saveSettingsPatch(patch, 'Ayar güncellendi');
      });
    };
    bindToggle('togAutoStartSw', 'autoStartStopwatch');
    bindToggle('togRecordAlert', 'recordAlert');
    bindToggle('togGoalAlert', 'goalAlert');
    bindToggle('togKmAlert', 'kmMilestoneAlert');
    bindToggle('togInactivity', 'inactivityAlert');
    bindToggle('togKeepScreen', 'keepScreenOnBigMode');
    bindToggle('togServiceEnabled', 'serviceEnabled');

    $('setAutoPauseSec').addEventListener('change', function () {
      saveSettingsPatch({ autoPauseStopwatchSec: parseInt(this.value, 10) || 0 }, 'Oto-duraklatma güncellendi');
    });
    $('setSensitivity').addEventListener('change', function () {
      saveSettingsPatch({ sensitivity: this.value }, 'Sensör hassasiyeti güncellendi');
    });

    // Yedekleme & Düzeltme
    $('btnExportJson').addEventListener('click', function () {
      var json = hasNative() ? window.StepNative.exportFullBackupJson() : JSON.stringify(latestPayload.state, null, 2);
      if (hasNative()) window.StepNative.shareTextReport('adim_sayar_yedek.json', json, 'application/json');
      else showToast('JSON yedeği hazırlandı');
    });
    $('btnCopyJson').addEventListener('click', function () {
      var json = hasNative() ? window.StepNative.exportFullBackupJson() : JSON.stringify(latestPayload.state);
      if (hasNative()) window.StepNative.copyToClipboard(json);
      else if (navigator.clipboard) navigator.clipboard.writeText(json).catch(function () {});
      showToast('📋 Yedek panoya kopyalandı');
    });
    $('btnImportJson').addEventListener('click', function () {
      var txt = ($('inpRestoreJson').value || '').trim();
      if (!txt) {
        showToast('Önce JSON yedek metnini yapıştırın.');
        return;
      }
      var ok = false;
      if (hasNative()) ok = window.StepNative.importBackupJson(txt);
      else {
        try {
          var p = JSON.parse(txt);
          if (p && p.today) { saveWebMock(p); ok = true; }
        } catch (_) {}
      }
      if (ok) {
        $('inpRestoreJson').value = '';
        settingsHydrated = false;
        pullPayload();
        showToast('✅ Yedek başarıyla geri yüklendi!');
      } else {
        showToast('❌ Geçersiz yedek dosyası');
      }
    });

    var adjBtns = document.querySelectorAll('[data-adj]');
    for (var a = 0; a < adjBtns.length; a++) {
      adjBtns[a].addEventListener('click', function () {
        haptic();
        var d = parseInt(this.getAttribute('data-adj'), 10);
        if (hasNative()) {
          applyPayload(JSON.parse(window.StepNative.adjustTodaySteps(d)));
        } else if (latestPayload) {
          latestPayload.state.today.steps = Math.max(0, (latestPayload.state.today.steps || 0) + d);
          latestPayload.state.lifetimeSteps = Math.max(0, (latestPayload.state.lifetimeSteps || 0) + d);
          saveWebMock(latestPayload.state);
          pullPayload();
        }
        showToast((d > 0 ? '+' : '') + d + ' adım uygulandı');
      });
    }

    // Uygulama içi güncelleyici
    $('btnCheckUpdate').addEventListener('click', function () { checkUpdate(false); });
    $('btnDownloadInstall').addEventListener('click', function () {
      if (!hasNative()) return;
      if (updateInfo && updateInfo.downloadUrl) {
        window.StepNative.downloadAndInstallUpdate(updateInfo.downloadUrl, updateInfo.assetName || 'adim-sayar-update.apk');
      } else {
        var r = JSON.parse(window.StepNative.installCachedUpdate());
        if (!r.ok) showToast(r.error || 'Önce güncelleme kontrolü yapın.');
      }
    });
    $('btnOpenInstallPerm').addEventListener('click', function () {
      if (hasNative()) window.StepNative.openInstallUnknownAppsSettings();
    });

    document.addEventListener('visibilitychange', function () {
      appVisible = !document.hidden;
      if (appVisible) pullPayload();
      syncStopwatchTicker();
    });
  }

  // === BAŞLAT ===
  function init() {
    bindEvents();
    hydrateVersion();
    refreshPermissions();
    pullPayload();

    // Açılışta yalnızca 1 kez sessiz sürüm kontrolü
    if (!silentUpdateChecked && hasNative()) {
      silentUpdateChecked = true;
      setTimeout(function () { checkUpdate(true); }, 2500);
    }
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
