(function (global) {
  'use strict';

  function validatePin(pin) {
    var clean = String(pin || '').trim();
    if (!/^\d{4,8}$/.test(clean)) {
      return { ok: false, error: 'PIN yalnızca 4 ile 8 rakam arasında olmalıdır.' };
    }
    return { ok: true, value: clean };
  }

  function validatePattern(patternCsv) {
    var raw = String(patternCsv || '').trim();
    if (!raw) return { ok: false, error: 'En az 4 noktayı birleştiren bir desen çizin.' };
    var parts = raw.split('-').filter(Boolean);
    if (parts.length < 4) {
      return { ok: false, error: 'Desen en az 4 noktadan oluşmalıdır.' };
    }
    var seen = {};
    for (var i = 0; i < parts.length; i++) {
      var n = Number(parts[i]);
      if (!Number.isInteger(n) || n < 0 || n > 8 || seen[n]) {
        return { ok: false, error: 'Geçersiz desen noktası.' };
      }
      seen[n] = true;
    }
    return { ok: true, value: parts.join('-') };
  }

  function isTimeInRange(nowMin, startMin, endMin) {
    if (startMin === endMin) return true;
    if (startMin < endMin) {
      return nowMin >= startMin && nowMin < endMin;
    }
    return nowMin >= startMin || nowMin < endMin;
  }

  function isScheduleActive(settings, nowDate) {
    if (!settings || !settings.scheduleEnabled) return true;
    var d = nowDate instanceof Date ? nowDate : new Date();
    var dow = d.getDay(); // 0 = Pazar, 6 = Cumartesi
    var isWeekend = (dow === 0 || dow === 6);
    var nowMin = d.getHours() * 60 + d.getMinutes();

    if (isWeekend) {
      if (settings.weekendScheduleEnabled === false) return false;
      var weStart = parseHhMm(settings.weekendStart || settings.scheduleStart, 10 * 60);
      var weEnd = parseHhMm(settings.weekendEnd || settings.scheduleEnd, 22 * 60);
      return isTimeInRange(nowMin, weStart, weEnd);
    }

    if (settings.weekdayScheduleEnabled === false) return false;
    var wdStart = parseHhMm(settings.weekdayStart || settings.scheduleStart, 9 * 60);
    var wdEnd = parseHhMm(settings.weekdayEnd || settings.scheduleEnd, 18 * 60);
    return isTimeInRange(nowMin, wdStart, wdEnd);
  }

  function parseHhMm(str, fallback) {
    if (!str || typeof str !== 'string') return fallback;
    var parts = str.split(':');
    if (parts.length !== 2) return fallback;
    var h = parseInt(parts[0], 10);
    var m = parseInt(parts[1], 10);
    if (isNaN(h) || isNaN(m) || h < 0 || h > 23 || m < 0 || m > 59) return fallback;
    return h * 60 + m;
  }

  function filterApps(apps, opts) {
    var list = Array.isArray(apps) ? apps : [];
    var o = opts || {};
    var query = String(o.query || '').trim().toLocaleLowerCase('tr-TR');
    var tab = o.tab || 'all';
    var includeHiddenSystem = !!o.includeHiddenSystem;

    return list.filter(function (app) {
      if (!app || !app.pkg) return false;

      // Tab filtresi
      if (tab === 'locked') {
        if (!app.locked) return false;
      } else if (tab === 'installer') {
        var isInstTab = app.isInstaller || app.isSettings || app.category === 'installer'
          || app.pkg === 'com.android.vending' || app.pkg === 'com.sec.android.app.samsungapps';
        if (!isInstTab) return false;
      } else if (tab === 'user') {
        if (!app.isUserApp) return false;
      } else if (tab === 'system') {
        if (!app.isSystem) return false;
        if (!includeHiddenSystem && !app.hasLauncher && !app.isImportantSystem && !app.isInstaller && !app.locked) {
          return false;
        }
      } else if (tab === 'finance' || tab === 'social' || tab === 'media') {
        if (app.category !== tab) return false;
      } else {
        // 'all': Tüm kullanıcı uygulamaları + başlatılabilir sistem uygulamaları + yükleyiciler + ayarlar + kilitliler
        if (!includeHiddenSystem && app.isSystem && !app.hasLauncher && !app.isImportantSystem && !app.isInstaller && !app.locked) {
          return false;
        }
      }

      if (query) {
        var nameLower = String(app.name || '').toLocaleLowerCase('tr-TR');
        var pkgLower = String(app.pkg || '').toLowerCase();
        if (nameLower.indexOf(query) === -1 && pkgLower.indexOf(query) === -1) {
          return false;
        }
      }
      return true;
    });
  }

  function buildPresetPackages(apps, presetId) {
    var list = Array.isArray(apps) ? apps : [];
    var out = [];
    for (var i = 0; i < list.length; i++) {
      var a = list[i];
      if (!a || !a.pkg) continue;
      if (presetId === 'guest') {
        if (a.isInstaller || a.isSettings || a.category === 'installer'
          || a.category === 'finance' || a.category === 'social' || a.category === 'media') {
          out.push(a.pkg);
        }
      } else if (presetId === 'installer_shield') {
        if (a.isInstaller || a.isSettings || a.category === 'installer') {
          out.push(a.pkg);
        }
      } else if (presetId === 'office') {
        if (a.category === 'social' || a.category === 'media' || a.category === 'finance') {
          out.push(a.pkg);
        }
      } else if (presetId === 'recommended') {
        if (a.isInstaller || a.isSettings || a.category === 'finance' || a.category === 'social' || a.category === 'media') {
          out.push(a.pkg);
        }
      }
    }
    return out;
  }

  function computeSecurityScore(status) {
    if (!status) return { score: 0, label: 'Kurulum Bekleniyor', tone: 'warn' };
    var pts = 0;
    if (status.setupComplete) pts += 20;
    if (status.biometricAvailable && status.settings && status.settings.biometricEnabled) pts += 15;
    if (status.overlayGranted) pts += 15;
    if (status.accessibilityActive) pts += 20;
    else if (status.usageStatsGranted) pts += 15;
    if (status.installersLocked) pts += 10;
    if (status.settingsLocked) pts += 10;
    if (status.lockedCount > 0) pts += 10;
    if (pts > 100) pts = 100;

    var label = 'Güçlü Koruma';
    var tone = 'good';
    if (!status.settings || !status.settings.protectionEnabled) {
      label = 'Koruma Duraklatıldı';
      tone = 'danger';
    } else if (pts < 50) {
      label = 'İzinler Eksik';
      tone = 'danger';
    } else if (pts < 80) {
      label = 'Temel Koruma';
      tone = 'warn';
    }
    return { score: pts, label: label, tone: tone };
  }

  function formatRelativeTime(ts, nowMs) {
    var now = typeof nowMs === 'number' ? nowMs : Date.now();
    var diff = Math.max(0, Math.floor((now - Number(ts || 0)) / 1000));
    if (diff < 60) return 'Az önce';
    if (diff < 3600) return Math.floor(diff / 60) + ' dk önce';
    if (diff < 86400) return Math.floor(diff / 3600) + ' sa önce';
    var d = new Date(ts);
    var dd = String(d.getDate()).padStart(2, '0');
    var mm = String(d.getMonth() + 1).padStart(2, '0');
    var hh = String(d.getHours()).padStart(2, '0');
    var mi = String(d.getMinutes()).padStart(2, '0');
    return dd + '.' + mm + ' ' + hh + ':' + mi;
  }

  var api = {
    validatePin: validatePin,
    validatePattern: validatePattern,
    isScheduleActive: isScheduleActive,
    parseHhMm: parseHhMm,
    filterApps: filterApps,
    buildPresetPackages: buildPresetPackages,
    computeSecurityScore: computeSecurityScore,
    formatRelativeTime: formatRelativeTime
  };

  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  } else {
    global.LockLogic = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
