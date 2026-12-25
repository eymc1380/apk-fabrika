/* Adım Sayar Pro — Saf Analitik, Rekor, Kalibrasyon, Rozet ve Mesafe Hesaplama Motoru */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.StepAnalytics = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  function clamp(n, min, max) {
    var v = Number(n);
    if (!Number.isFinite(v)) return min;
    return Math.min(max, Math.max(min, v));
  }

  function computeStrideCm(settings) {
    var s = settings || {};
    if (s.strideMode === 'custom') {
      return Math.round(clamp(s.customStrideCm || 73, 35, 140) * 10) / 10;
    }
    var height = clamp(s.heightCm || 175, 120, 230);
    var factor = s.gender === 'female' ? 0.413 : 0.415;
    return Math.round(height * factor * 10) / 10;
  }

  function calibrateStrideCm(stepsWalked, distanceMeters) {
    var steps = Number(stepsWalked);
    var meters = Number(distanceMeters);
    if (!Number.isFinite(steps) || !Number.isFinite(meters) || steps < 5 || meters <= 0) {
      return null;
    }
    var cm = (meters * 100) / steps;
    if (cm < 35 || cm > 140) return null;
    return Math.round(cm * 10) / 10;
  }

  function stepsToKm(steps, strideCm) {
    var st = Math.max(0, Number(steps) || 0);
    var sc = clamp(strideCm || 73, 35, 140);
    return Math.round(((st * sc) / 100000) * 1000) / 1000;
  }

  function kmToSteps(km, strideCm) {
    var k = Math.max(0, Number(km) || 0);
    var sc = clamp(strideCm || 73, 35, 140);
    return Math.round((k * 100000) / sc);
  }

  function estimateCalories(steps, distanceKm, weightKg) {
    var st = Math.max(0, Number(steps) || 0);
    if (st === 0) return 0;
    var km = Math.max(0, Number(distanceKm) || 0);
    var w = clamp(weightKg || 75, 35, 200);
    var distCal = km * w * 0.72;
    var stepCal = st * (w * 0.00055);
    return Math.round(Math.max(distCal, stepCal) * 10) / 10;
  }

  function estimateFatBurnGrams(calories) {
    var cal = Math.max(0, Number(calories) || 0);
    // ~7.7 kcal ≈ 1 gram vücut yağı (orta tempo yürüyüşte ~%55 yağ oksidasyonu payı)
    return Math.round(((cal * 0.55) / 7.7) * 10) / 10;
  }

  function recommendedWaterGlasses(baseGoal, distanceKm) {
    var base = Math.round(clamp(baseGoal || 8, 4, 20));
    var extra = Math.floor(Math.max(0, Number(distanceKm) || 0) / 2.5);
    return Math.min(24, base + extra);
  }

  function computeRecordProgress(todaySteps, prevRecordSteps, prevRecordKm, strideCm, bestSteps, bestKm) {
    var steps = Math.max(0, Math.round(Number(todaySteps) || 0));
    var prev = Math.max(0, Math.round(Number(prevRecordSteps) || 0));
    var sc = clamp(strideCm || 73, 35, 140);
    var todayKm = stepsToKm(steps, sc);
    var curBestSteps = Math.max(steps, prev, Math.round(Number(bestSteps) || 0));
    var curBestKm = Math.max(todayKm, Number(prevRecordKm) || 0, Number(bestKm) || 0);

    if (prev <= 0) {
      return {
        hasPriorRecord: false,
        broken: false,
        remainingSteps: 0,
        remainingKm: 0,
        marginSteps: 0,
        marginKm: 0,
        percent: steps > 0 ? 100 : 0,
        bestSteps: curBestSteps,
        bestKm: Math.round(curBestKm * 1000) / 1000
      };
    }

    var broken = steps > prev;
    var targetToBreak = prev + 1;
    var remainingSteps = broken ? 0 : Math.max(0, targetToBreak - steps);
    var remainingKm = broken ? 0 : stepsToKm(remainingSteps, sc);
    var marginSteps = broken ? (steps - prev) : 0;
    var marginKm = broken ? Math.max(0, Math.round((todayKm - (Number(prevRecordKm) || stepsToKm(prev, sc))) * 1000) / 1000) : 0;
    var percent = Math.min(100, Math.round((steps / prev) * 1000) / 10);

    return {
      hasPriorRecord: true,
      broken: broken,
      remainingSteps: remainingSteps,
      remainingKm: remainingKm,
      marginSteps: marginSteps,
      marginKm: marginKm,
      percent: percent,
      bestSteps: curBestSteps,
      bestKm: Math.round(curBestKm * 1000) / 1000
    };
  }

  function formatDuration(ms, showTenths) {
    var total = Math.max(0, Number(ms) || 0);
    var tenths = Math.floor((total % 1000) / 100);
    var sec = Math.floor(total / 1000);
    var h = Math.floor(sec / 3600);
    var m = Math.floor((sec % 3600) / 60);
    var s = sec % 60;
    var pad = function (x) { return x < 10 ? '0' + x : String(x); };
    var base = pad(h) + ':' + pad(m) + ':' + pad(s);
    return showTenths ? (base + '.' + tenths) : base;
  }

  function formatPace(minPerKm) {
    var v = Number(minPerKm);
    if (!Number.isFinite(v) || v <= 0 || v > 60) return '--:--';
    var mins = Math.floor(v);
    var secs = Math.round((v - mins) * 60);
    if (secs === 60) {
      mins += 1;
      secs = 0;
    }
    return mins + ':' + (secs < 10 ? '0' + secs : String(secs));
  }

  function formatClockTime(epochMs) {
    var ts = Number(epochMs);
    if (!Number.isFinite(ts) || ts <= 0) return '--:--';
    var d = new Date(ts);
    var hh = d.getHours();
    var mm = d.getMinutes();
    return (hh < 10 ? '0' + hh : String(hh)) + ':' + (mm < 10 ? '0' + mm : String(mm));
  }

  function computePeriodStats(today, history, daysCount, goal) {
    var days = Math.max(1, Number(daysCount) || 7);
    var g = Math.max(500, Number(goal) || 10000);
    var histMap = {};
    var arr = Array.isArray(history) ? history : [];
    for (var i = 0; i < arr.length; i++) {
      var item = arr[i];
      if (item && item.date) histMap[item.date] = item;
    }
    if (today && today.date) {
      histMap[today.date] = {
        date: today.date,
        steps: today.steps || 0,
        km: today.distanceKm || 0,
        activeMs: today.activeMs || 0,
        goal: g,
        goalMet: (today.steps || 0) >= g,
        isToday: true
      };
    }

    var series = [];
    var now = new Date();
    var totalSteps = 0;
    var totalKm = 0;
    var totalActiveMs = 0;
    var goalMetDays = 0;
    var maxSteps = 0;
    var activeDays = 0;

    for (var offset = days - 1; offset >= 0; offset--) {
      var dt = new Date(now.getFullYear(), now.getMonth(), now.getDate() - offset);
      var key = dt.getFullYear() + '-'
        + String(dt.getMonth() + 1).padStart(2, '0') + '-'
        + String(dt.getDate()).padStart(2, '0');
      var entry = histMap[key] || { date: key, steps: 0, km: 0, activeMs: 0, goal: g, goalMet: false };
      var st = Math.max(0, Number(entry.steps) || 0);
      var km = Math.max(0, Number(entry.km) || 0);
      var ams = Math.max(0, Number(entry.activeMs) || 0);
      var met = st >= (entry.goal || g);
      if (st > 0) activeDays++;
      if (met) goalMetDays++;
      if (st > maxSteps) maxSteps = st;
      totalSteps += st;
      totalKm += km;
      totalActiveMs += ams;
      series.push({
        date: key,
        dayNum: dt.getDate(),
        weekday: ['Paz', 'Pzt', 'Sal', 'Çar', 'Per', 'Cum', 'Cmt'][dt.getDay()],
        steps: st,
        km: Math.round(km * 100) / 100,
        activeMin: Math.round(ams / 60000),
        goalMet: met,
        isToday: offset === 0
      });
    }

    var avgDiv = activeDays > 0 ? activeDays : 1;
    return {
      days: days,
      series: series,
      totalSteps: totalSteps,
      totalKm: Math.round(totalKm * 100) / 100,
      avgSteps: Math.round(totalSteps / avgDiv),
      avgKm: Math.round((totalKm / avgDiv) * 100) / 100,
      maxSteps: maxSteps,
      goalMetDays: goalMetDays,
      goalRatePct: Math.round((goalMetDays / days) * 100),
      totalActiveMinutes: Math.round(totalActiveMs / 60000),
      whoWeeklyPct: Math.min(100, Math.round((totalActiveMs / 60000 / 150) * 100))
    };
  }

  var LANDMARKS = [
    { id: 'bosphorus', name: '15 Temmuz Şehitler Köprüsü', km: 1.56, icon: '🌉' },
    { id: 'cadde', name: 'Bağdat Caddesi Baştan Sona', km: 14, icon: '🏙️' },
    { id: 'marathon', name: 'Olimpik Maraton Parkuru', km: 42.195, icon: '🏅' },
    { id: 'bursa', name: 'İstanbul – Bursa Yolu', km: 154, icon: '⛰️' },
    { id: 'ankara', name: 'İstanbul – Ankara Yolu', km: 450, icon: '🏛️' },
    { id: 'turkey', name: 'Edirne – Kars (Türkiye)', km: 1650, icon: '🇹🇷' },
    { id: 'earth', name: 'Dünya Çevresi (Ekvator)', km: 40075, icon: '🌍' }
  ];

  function computeLandmarks(lifetimeKm) {
    var km = Math.max(0, Number(lifetimeKm) || 0);
    return LANDMARKS.map(function (lm) {
      var pct = Math.min(100, Math.round((km / lm.km) * 1000) / 10);
      var completed = km >= lm.km;
      return {
        id: lm.id,
        name: lm.name,
        icon: lm.icon,
        targetKm: lm.km,
        completed: completed,
        remainingKm: completed ? 0 : Math.round((lm.km - km) * 100) / 100,
        percent: pct
      };
    });
  }

  function computeBadges(state) {
    var st = state || {};
    var today = st.today || {};
    var rec = st.records || {};
    var lifeSteps = Number(st.lifetimeSteps) || 0;
    var lifeKm = Number(st.lifetimeKm) || 0;
    var bestDay = Math.max(Number(rec.bestDaySteps) || 0, Number(today.steps) || 0);
    var bestKm = Math.max(Number(rec.bestDayKm) || 0, Number(today.distanceKm) || 0);
    var bestStreak = Math.max(Number(rec.bestStreakDays) || 0, Number(rec.currentStreakDays) || 0);
    var sessions = Array.isArray(st.sessions) ? st.sessions.length : 0;
    var bestHour = Number(rec.bestHourSteps) || 0;
    var firstStepMs = Number(today.firstStepTime) || 0;
    var earlyBird = firstStepMs > 0 && (new Date(firstStepMs).getHours() < 8);

    var defs = [
      { id: 'b1', icon: '👟', title: 'İlk Adım', desc: '1.000 adım barajını aş', cur: bestDay, target: 1000, unit: 'adım' },
      { id: 'b2', icon: '🚶', title: '5K Yürüyüşçüsü', desc: 'Tek günde 5.000 adım', cur: bestDay, target: 5000, unit: 'adım' },
      { id: 'b3', icon: '🎯', title: '10K Ustası', desc: 'Tek günde 10.000 adım', cur: bestDay, target: 10000, unit: 'adım' },
      { id: 'b4', icon: '🔥', title: '15K Şampiyonu', desc: 'Tek günde 15.000 adım', cur: bestDay, target: 15000, unit: 'adım' },
      { id: 'b5', icon: '🏆', title: '20K Efsanesi', desc: 'Tek günde 20.000 adım', cur: bestDay, target: 20000, unit: 'adım' },
      { id: 'b6', icon: '📍', title: '10 KM Kulübü', desc: 'Tek günde 10 km mesafe', cur: bestKm, target: 10, unit: 'km' },
      { id: 'b7', icon: '⚡', title: 'Saatlik Fırtına', desc: '1 saatte 3.500 adım', cur: bestHour, target: 3500, unit: 'adım' },
      { id: 'b8', icon: '⏱️', title: 'Kronometre Kaşifi', desc: 'En az 3 yürüyüş seansı kaydet', cur: sessions, target: 3, unit: 'seans' },
      { id: 'b9', icon: '🗓️', title: '7 Günlük Seri', desc: '7 gün üst üste hedef tuttur', cur: bestStreak, target: 7, unit: 'gün' },
      { id: 'b10', icon: '🌟', title: '100K Toplam', desc: 'Toplam 100.000 adım', cur: lifeSteps, target: 100000, unit: 'adım' },
      { id: 'b11', icon: '🌍', title: '100 KM Gezgini', desc: 'Toplam 100 km yürü', cur: lifeKm, target: 100, unit: 'km' },
      { id: 'b12', icon: '🌅', title: 'Erken Kuş', desc: 'Saat 08:00 öncesi yürüyüşe başla', cur: earlyBird ? 1 : 0, target: 1, unit: 'gün' }
    ];

    return defs.map(function (b) {
      var unlocked = b.cur >= b.target;
      var pct = Math.min(100, Math.round((b.cur / b.target) * 100));
      return {
        id: b.id,
        icon: b.icon,
        title: b.title,
        desc: b.desc,
        unlocked: unlocked,
        percent: pct,
        current: Math.round(b.cur * 100) / 100,
        target: b.target,
        unit: b.unit
      };
    });
  }

  function buildCsvReport(today, history) {
    var rows = ['Tarih,Adim,Mesafe_KM,Aktif_Dakika,Hedef,Hedef_Durumu'];
    var list = [];
    if (today && today.date) {
      list.push({
        date: today.date,
        steps: today.steps || 0,
        km: today.distanceKm || 0,
        activeMs: today.activeMs || 0,
        goal: today.goal || 10000
      });
    }
    if (Array.isArray(history)) {
      for (var i = 0; i < history.length; i++) list.push(history[i]);
    }
    for (var j = 0; j < list.length; j++) {
      var r = list[j];
      if (!r || !r.date) continue;
      var met = (r.steps || 0) >= (r.goal || 10000) ? 'Tamamlandi' : 'Devam';
      rows.push([
        r.date,
        Math.round(r.steps || 0),
        (Number(r.km) || 0).toFixed(2),
        Math.round((Number(r.activeMs) || 0) / 60000),
        Math.round(r.goal || 10000),
        met
      ].join(','));
    }
    return rows.join('\n');
  }

  return {
    computeStrideCm: computeStrideCm,
    calibrateStrideCm: calibrateStrideCm,
    stepsToKm: stepsToKm,
    kmToSteps: kmToSteps,
    estimateCalories: estimateCalories,
    estimateFatBurnGrams: estimateFatBurnGrams,
    recommendedWaterGlasses: recommendedWaterGlasses,
    computeRecordProgress: computeRecordProgress,
    formatDuration: formatDuration,
    formatPace: formatPace,
    formatClockTime: formatClockTime,
    computePeriodStats: computePeriodStats,
    computeLandmarks: computeLandmarks,
    computeBadges: computeBadges,
    buildCsvReport: buildCsvReport
  };
});
