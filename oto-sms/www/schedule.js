(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.OtoSchedule = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  var MONTH_NAMES = [
    'Ocak', 'Şubat', 'Mart', 'Nisan', 'Mayıs', 'Haziran',
    'Temmuz', 'Ağustos', 'Eylül', 'Ekim', 'Kasım', 'Aralık'
  ];

  var DAY_SHORT = {
    1: 'Pzt', 2: 'Sal', 3: 'Çar', 4: 'Per', 5: 'Cum', 6: 'Cmt', 7: 'Paz'
  };

  var TYPE_LABELS = {
    once: 'Tek Sefer',
    daily: 'Günlük',
    weekly: 'Haftalık',
    monthly: 'Aylık',
    yearly: 'Yıllık'
  };

  function pad2(n) {
    return n < 10 ? '0' + n : '' + n;
  }

  function daysInMonth(year, month1Based) {
    return new Date(year, month1Based, 0).getDate();
  }

  function normalizePhone(raw) {
    if (!raw) return '';
    var trimmed = String(raw).trim();
    if (!trimmed) return '';
    var out = '';
    for (var i = 0; i < trimmed.length; i++) {
      var ch = trimmed.charAt(i);
      if (ch >= '0' && ch <= '9') {
        out += ch;
      } else if (ch === '+' && out.length === 0) {
        out += ch;
      }
    }
    if (out.indexOf('00') === 0 && out.length > 4) {
      out = '+' + out.slice(2);
    }
    return out;
  }

  function phoneKey(raw) {
    var n = normalizePhone(raw);
    if (!n) return '';
    var digits = n.charAt(0) === '+' ? n.slice(1) : n;
    if (digits.indexOf('90') === 0 && digits.length === 12) {
      return digits.slice(2);
    }
    if (digits.indexOf('0') === 0 && digits.length === 11) {
      return digits.slice(1);
    }
    return digits;
  }

  function parseManualPhones(text) {
    if (!text) return [];
    var parts = String(text).split(/[\n,;]+/);
    var res = [];
    var seen = {};
    for (var i = 0; i < parts.length; i++) {
      var token = parts[i].trim();
      if (!token) continue;
      // "Ad Soyad: 05551234567" veya "0555 123 45 67" destekle
      var name = '';
      var phoneRaw = token;
      var colonIdx = token.indexOf(':');
      if (colonIdx > 0) {
        name = token.slice(0, colonIdx).trim();
        phoneRaw = token.slice(colonIdx + 1).trim();
      }
      var phone = normalizePhone(phoneRaw);
      var key = phoneKey(phone);
      if (phone.length >= 3 && key && !seen[key]) {
        seen[key] = true;
        res.push({ name: name || phone, phone: phone, source: 'manual' });
      }
    }
    return res;
  }

  function resolveTaskRecipients(state, task) {
    var list = [];
    var seen = {};
    if (!task) return list;

    var direct = Array.isArray(task.recipients) ? task.recipients : [];
    for (var i = 0; i < direct.length; i++) {
      var r = direct[i];
      if (!r) continue;
      var phone = normalizePhone(r.phone);
      var key = phoneKey(phone);
      if (phone && key && !seen[key]) {
        seen[key] = true;
        list.push({ name: r.name || phone, phone: phone, source: r.source || 'direct' });
      }
    }

    var groupIds = Array.isArray(task.groupIds) ? task.groupIds : [];
    if (groupIds.length > 0 && state && Array.isArray(state.groups)) {
      var gMap = {};
      for (var g = 0; g < state.groups.length; g++) {
        var grp = state.groups[g];
        if (grp && grp.id) gMap[grp.id] = grp;
      }
      for (var k = 0; k < groupIds.length; k++) {
        var group = gMap[groupIds[k]];
        if (!group || !Array.isArray(group.members)) continue;
        for (var m = 0; m < group.members.length; m++) {
          var mem = group.members[m];
          if (!mem) continue;
          var mp = normalizePhone(mem.phone);
          var mk = phoneKey(mp);
          if (mp && mk && !seen[mk]) {
            seen[mk] = true;
            list.push({ name: mem.name || mp, phone: mp, source: 'group', groupName: group.name });
          }
        }
      }
    }
    return list;
  }

  function parseTime(timeStr) {
    var hour = 9;
    var minute = 0;
    if (typeof timeStr === 'string' && timeStr.indexOf(':') !== -1) {
      var p = timeStr.split(':');
      var h = parseInt(p[0], 10);
      var m = parseInt(p[1], 10);
      if (!isNaN(h)) hour = Math.max(0, Math.min(23, h));
      if (!isNaN(m)) minute = Math.max(0, Math.min(59, m));
    }
    return { hour: hour, minute: minute };
  }

  function parseDate(dateStr, fallbackDate) {
    if (typeof dateStr === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(dateStr)) {
      var p = dateStr.split('-');
      return {
        year: parseInt(p[0], 10),
        month: parseInt(p[1], 10),
        day: parseInt(p[2], 10)
      };
    }
    var d = fallbackDate instanceof Date ? fallbackDate : new Date();
    return { year: d.getFullYear(), month: d.getMonth() + 1, day: d.getDate() };
  }

  function jsDayToIso(jsDay) {
    // JS Date.getDay(): 0=Paz, 1=Pzt..6=Cmt -> ISO: 1=Pzt..7=Paz
    return jsDay === 0 ? 7 : jsDay;
  }

  function computeNextTriggerAt(task, afterMillis) {
    if (!task) return 0;
    var nowMs = typeof afterMillis === 'number' ? afterMillis : Date.now();
    var type = task.scheduleType || 'once';
    var hm = parseTime(task.time || '09:00');
    var baseDate = new Date(nowMs);

    if (type === 'once') {
      var ymd = parseDate(task.startDate, baseDate);
      var maxD = daysInMonth(ymd.year, ymd.month);
      var target = new Date(ymd.year, ymd.month - 1, Math.min(ymd.day, maxD), hm.hour, hm.minute, 0, 0);
      return target.getTime();
    }

    var floorMs = nowMs;
    if (typeof task.startDate === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(task.startDate)) {
      var sd = parseDate(task.startDate, baseDate);
      var startDayMs = new Date(sd.year, sd.month - 1, Math.min(sd.day, daysInMonth(sd.year, sd.month)), 0, 0, 0, 0).getTime();
      if (startDayMs > floorMs) {
        floorMs = startDayMs - 1;
      }
    }

    if (type === 'daily') {
      var d = new Date(floorMs);
      var cand = new Date(d.getFullYear(), d.getMonth(), d.getDate(), hm.hour, hm.minute, 0, 0);
      if (cand.getTime() <= floorMs) {
        cand.setDate(cand.getDate() + 1);
      }
      return cand.getTime();
    }

    if (type === 'weekly') {
      var rawDays = Array.isArray(task.weekDays) ? task.weekDays : [];
      var allowed = {};
      var hasAny = false;
      for (var i = 0; i < rawDays.length; i++) {
        var wd = parseInt(rawDays[i], 10);
        if (wd >= 1 && wd <= 7) {
          allowed[wd] = true;
          hasAny = true;
        }
      }
      if (!hasAny) {
        allowed[jsDayToIso(baseDate.getDay())] = true;
      }
      var fDate = new Date(floorMs);
      for (var offset = 0; offset <= 8; offset++) {
        var check = new Date(fDate.getFullYear(), fDate.getMonth(), fDate.getDate() + offset, hm.hour, hm.minute, 0, 0);
        if (allowed[jsDayToIso(check.getDay())] && check.getTime() > floorMs) {
          return check.getTime();
        }
      }
      return 0;
    }

    if (type === 'monthly') {
      var desiredDay = Math.max(1, Math.min(31, parseInt(task.monthDay, 10) || 1));
      var mRef = new Date(floorMs);
      var startY = mRef.getFullYear();
      var startM = mRef.getMonth();
      for (var mOff = 0; mOff <= 24; mOff++) {
        var tmp = new Date(startY, startM + mOff, 1);
        var y = tmp.getFullYear();
        var m1 = tmp.getMonth() + 1;
        var clamped = Math.min(desiredDay, daysInMonth(y, m1));
        var mc = new Date(y, m1 - 1, clamped, hm.hour, hm.minute, 0, 0);
        if (mc.getTime() > floorMs) {
          return mc.getTime();
        }
      }
      return 0;
    }

    if (type === 'yearly') {
      var desiredMonth = Math.max(1, Math.min(12, parseInt(task.yearMonth, 10) || 1));
      var desiredYearDay = Math.max(1, Math.min(31, parseInt(task.yearDay, 10) || 1));
      var yRef = new Date(floorMs);
      var yStart = yRef.getFullYear();
      for (var yOff = 0; yOff <= 8; yOff++) {
        var yr = yStart + yOff;
        var yd = Math.min(desiredYearDay, daysInMonth(yr, desiredMonth));
        var yc = new Date(yr, desiredMonth - 1, yd, hm.hour, hm.minute, 0, 0);
        if (yc.getTime() > floorMs) {
          return yc.getTime();
        }
      }
      return 0;
    }

    return 0;
  }

  function formatCountdown(targetMs, nowMs) {
    var current = typeof nowMs === 'number' ? nowMs : Date.now();
    var diff = targetMs - current;
    if (!targetMs || targetMs <= 0) return 'Planlanmadı';
    if (diff <= 0) return 'Gönderiliyor...';

    var totalSec = Math.floor(diff / 1000);
    var days = Math.floor(totalSec / 86400);
    var hours = Math.floor((totalSec % 86400) / 3600);
    var mins = Math.floor((totalSec % 3600) / 60);
    var secs = totalSec % 60;

    if (days > 0) {
      return days + 'g ' + pad2(hours) + 's ' + pad2(mins) + 'dk ' + pad2(secs) + 'sn';
    }
    if (hours > 0) {
      return pad2(hours) + 's ' + pad2(mins) + 'dk ' + pad2(secs) + 'sn';
    }
    return pad2(mins) + 'dk ' + pad2(secs) + 'sn';
  }

  function formatDateTime(ms) {
    if (!ms || ms <= 0) return '-';
    var d = new Date(ms);
    return (
      pad2(d.getDate()) + '.' +
      pad2(d.getMonth() + 1) + '.' +
      d.getFullYear() + ' ' +
      pad2(d.getHours()) + ':' +
      pad2(d.getMinutes())
    );
  }

  function describeSchedule(task) {
    if (!task) return '';
    var time = task.time || '09:00';
    var type = task.scheduleType || 'once';
    if (type === 'once') {
      var d = parseDate(task.startDate);
      return pad2(d.day) + '.' + pad2(d.month) + '.' + d.year + ' • ' + time;
    }
    if (type === 'daily') {
      return 'Her gün ' + time;
    }
    if (type === 'weekly') {
      var days = Array.isArray(task.weekDays) ? task.weekDays.slice().sort(function (a, b) { return a - b; }) : [];
      var labels = days.map(function (n) { return DAY_SHORT[n] || ''; }).filter(Boolean);
      return 'Her ' + (labels.length ? labels.join(', ') : 'hafta') + ' • ' + time;
    }
    if (type === 'monthly') {
      return 'Her ayın ' + (task.monthDay || 1) + '. günü • ' + time;
    }
    if (type === 'yearly') {
      var mName = MONTH_NAMES[(parseInt(task.yearMonth, 10) || 1) - 1] || 'Ocak';
      return 'Her yıl ' + (task.yearDay || 1) + ' ' + mName + ' • ' + time;
    }
    return time;
  }

  function countSmsParts(text) {
    var str = String(text || '');
    var len = str.length;
    if (len === 0) return { length: 0, parts: 0, unicode: false, perPart: 160 };
    // Basit GSM-7 kontrolü (Türkçe ş,ğ,ı,İ,ç,ö,ü gibi karakterlerde Android UCS-2 / Unicode kullanır)
    var gsm7 = /^[@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !"#¤%&'()*+,\-./0-9:;<=>?¡A-ZÄÖÑÜ§¿a-zäöñüà]*$/;
    var isUnicode = !gsm7.test(str);
    if (isUnicode) {
      var partsU = len <= 70 ? 1 : Math.ceil(len / 67);
      return { length: len, parts: partsU, unicode: true, perPart: len <= 70 ? 70 : 67 };
    }
    var partsG = len <= 160 ? 1 : Math.ceil(len / 153);
    return { length: len, parts: partsG, unicode: false, perPart: len <= 160 ? 160 : 153 };
  }

  return {
    MONTH_NAMES: MONTH_NAMES,
    DAY_SHORT: DAY_SHORT,
    TYPE_LABELS: TYPE_LABELS,
    pad2: pad2,
    daysInMonth: daysInMonth,
    normalizePhone: normalizePhone,
    phoneKey: phoneKey,
    parseManualPhones: parseManualPhones,
    resolveTaskRecipients: resolveTaskRecipients,
    computeNextTriggerAt: computeNextTriggerAt,
    formatCountdown: formatCountdown,
    formatDateTime: formatDateTime,
    describeSchedule: describeSchedule,
    countSmsParts: countSmsParts
  };
});
