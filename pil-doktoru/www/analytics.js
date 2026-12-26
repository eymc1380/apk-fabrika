(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.PilAnalytics = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  function clamp(v, min, max) {
    return Math.max(min, Math.min(max, v));
  }

  function isFiniteNum(v) {
    return typeof v === 'number' && Number.isFinite(v);
  }

  function pluggedLabel(plugged, usbType) {
    if (usbType && typeof usbType === 'string' && usbType.trim() && usbType !== 'Unknown') {
      const cleaned = usbType.replace(/[\[\]]/g, '').trim();
      if (plugged === 4) return 'Kablosuz (' + cleaned + ')';
      if (plugged === 2) return 'USB Port (' + cleaned + ')';
      if (plugged === 1) return 'AC Adaptör (' + cleaned + ')';
    }
    switch (plugged) {
      case 1: return 'AC Adaptör (Priz)';
      case 2: return 'USB Portu (PC)';
      case 4: return 'Kablosuz Şarj (Qi)';
      case 8: return 'Dock İstasyonu';
      default: return 'Batarya (Prizsiz)';
    }
  }

  function healthCodeLabel(code) {
    switch (code) {
      case 2: return { text: 'İyi (Donanım Onaylı)', tone: 'good' };
      case 3: return { text: 'Aşırı Sıcak!', tone: 'danger' };
      case 4: return { text: 'Ölü / Arızalı Hücre', tone: 'danger' };
      case 5: return { text: 'Aşırı Voltaj!', tone: 'danger' };
      case 6: return { text: 'Belirsiz Arıza', tone: 'danger' };
      case 7: return { text: 'Çok Soğuk', tone: 'warn' };
      default: return { text: 'Bilinmiyor', tone: 'muted' };
    }
  }

  function thermalStatusLabel(code) {
    switch (code) {
      case 0: return { text: 'Serin / Normal', tone: 'good' };
      case 1: return { text: 'Hafif Ilık', tone: 'good' };
      case 2: return { text: 'Orta Sıcaklık', tone: 'warn' };
      case 3: return { text: 'Sıcak (Kısma Başladı)', tone: 'warn' };
      case 4: return { text: 'Kritik Sıcaklık!', tone: 'danger' };
      case 5: return { text: 'Acil Termal Koruma!', tone: 'danger' };
      case 6: return { text: 'Kapanma Eşiği!', tone: 'danger' };
      default: return { text: 'Normal', tone: 'good' };
    }
  }

  function temperatureBadge(tempC) {
    if (!isFiniteNum(tempC) || tempC <= 0) return { text: 'Ölçülüyor', tone: 'muted' };
    if (tempC < 10) return { text: 'Soğuk (Riskli)', tone: 'warn' };
    if (tempC < 28) return { text: 'Serin (İdeal)', tone: 'good' };
    if (tempC < 36) return { text: 'Normal', tone: 'good' };
    if (tempC < 41) return { text: 'Ilık', tone: 'warn' };
    if (tempC < 45) return { text: 'Sıcak!', tone: 'danger' };
    return { text: 'Aşırı Sıcak!', tone: 'danger' };
  }

  /**
   * Şarj hızını ve protokol sınıfını %100 gerçek sensör ve protokol kanıtlarıyla belirler:
   * - Asla tek anlık peakW sıçramasını hızlı şarj sanmaz.
   * - Donanım protokolü (hv_charger, USB >= 7.5V, negotiatedMaxW >= 15W, Samsung online)
   *   raporlanmadıkça "(AFC/QC/PD)" etiketi basmaz.
   * - Prizdeyken net akım negatifse (ekran tüketimi adaptörü aşıyorsa) "Şarj Yetersiz" uyarısı verir.
   */
  function classifyCharger(snap, activeSession) {
    if (!snap) return { label: 'Bekleniyor', badge: 'muted', tier: 'idle', throttledHint: '', evidence: '' };
    if (snap.isFull) return { label: 'Tam Dolu', badge: 'good', tier: 'full', throttledHint: '', evidence: 'Pil %100 dolu' };
    if (!snap.isPlugged && !snap.isCharging) {
      const ma = isFiniteNum(snap.currentMa) ? Math.abs(snap.currentMa) : 0;
      if (ma > 1400) return { label: 'Yüksek Deşarj', badge: 'danger', tier: 'heavy_drain', throttledHint: '', evidence: 'Anlık tüketim: ' + Math.round(ma) + ' mA' };
      if (ma > 650) return { label: 'Aktif Kullanım', badge: 'warn', tier: 'active_drain', throttledHint: '', evidence: 'Anlık tüketim: ' + Math.round(ma) + ' mA' };
      return { label: 'Pil Kullanımda', badge: 'accent', tier: 'drain', throttledHint: '', evidence: 'Prizsiz çalışma' };
    }

    const signedMa = isFiniteNum(snap.currentMa) ? snap.currentMa : null;
    const rawW = isFiniteNum(snap.powerW) ? snap.powerW : 0;
    const liveW = Math.max(0, rawW);
    const negW = isFiniteNum(snap.negotiatedMaxW) ? snap.negotiatedMaxW : 0;
    const offPeakW = (activeSession && isFiniteNum(activeSession.screenOffPeakW)) ? activeSession.screenOffPeakW : 0;
    const usbMv = isFiniteNum(snap.usbVoltageMv) ? snap.usbVoltageMv : 0;
    const negMv = isFiniteNum(snap.negotiatedVoltageMv) ? snap.negotiatedVoltageMv : 0;
    const samOnline = isFiniteNum(snap.samsungOnline) ? snap.samsungOnline : -1;
    const samFastType = snap.samsungChargeType === 1;
    const hv = !!snap.hvCharger || usbMv >= 7500 || negMv >= 7500;
    const plugged = snap.plugged || 0;
    const level = isFiniteNum(snap.level) ? snap.level : 0;

    // Prizde olmasına rağmen net akım negatifse (tüketim adaptörü aşıyor!)
    if (signedMa !== null && signedMa < -30) {
      return {
        label: 'Şarj Yetersiz (Pilden Yiyor)',
        badge: 'danger',
        tier: 'deficit',
        evidence: 'Net akım ' + Math.round(signedMa) + ' mA (' + rawW.toFixed(1) + 'W) — Tüketim adaptörü aşıyor',
        throttledHint: 'Priz takılı olmasına rağmen cihaz şu an şarj almak yerine pilden tüketiyor. Kablo/adaptör zayıf olabilir veya ekran tüketimi adaptör gücünü aşıyor.'
      };
    }

    // Protokol kanıtı: Yalnızca donanımın açıkça bildirdiği hızlı şarj bayrakları
    const hasProtocolFast = hv || negW >= 15 || samOnline === 24 || samOnline === 25 || samOnline === 26 || samOnline === 27 || samFastType;
    const sustainedW = Math.max(liveW, offPeakW);
    const refW = Math.max(sustainedW, negW);

    const evParts = [];
    if (negW > 0) evParts.push('Adaptör Anlaşması: ' + negW.toFixed(0) + 'W' + (negMv > 0 ? ('/' + (negMv / 1000).toFixed(0) + 'V') : ''));
    if (usbMv >= 7500) evParts.push('USB ' + (usbMv / 1000).toFixed(1) + 'V');
    if (snap.hvCharger || samOnline >= 24 || samFastType) evParts.push('Samsung HV Protokolü');
    if (evParts.length === 0) {
      evParts.push('Anlık Ölçüm: +' + liveW.toFixed(1) + 'W' + (offPeakW > liveW + 0.5 ? (' • Kapalı: ' + offPeakW.toFixed(1) + 'W') : '') + ' (Hızlı protokol bayrağı yok)');
    }
    const evidence = evParts.join(' • ');

    let throttledHint = '';
    if (snap.screenOn && hasProtocolFast && liveW > 0.5 && liveW < Math.max(10.5, refW * 0.65)) {
      throttledHint = level >= 80
        ? 'Pil %80 üstünde (CV koruma aşaması): batarya ömrü için akım kademeli azaltılıyor.'
        : 'Ekran açıkken cihaz ~2–4W tükettiği ve ısı koruması devrede olduğu için net güç düşük görünür; ekran kapalıyken tam hızda şarj eder.';
    }

    if (plugged === 4) {
      if (samOnline === 12 || samOnline === 100 || hv || sustainedW >= 11) {
        return { label: 'Hızlı Kablosuz Şarj', badge: 'good', tier: 'wireless_fast', throttledHint: throttledHint, evidence: evidence };
      }
      return { label: 'Kablosuz Şarj (Qi)', badge: 'accent', tier: 'wireless', throttledHint: throttledHint, evidence: evidence };
    }
    if (liveW < 0.4 && level >= 95) {
      return { label: 'Damlama / Tamamlama', badge: 'good', tier: 'trickle', throttledHint: '', evidence: evidence };
    }
    if (negW >= 42 || samOnline === 27 || (hasProtocolFast && sustainedW >= 42)) {
      return { label: 'Süper Hızlı 2.0 (45W+)', badge: 'purple', tier: 'ultra', throttledHint: throttledHint, evidence: evidence };
    }
    if (negW >= 22 || samOnline === 25 || samOnline === 26 || (hasProtocolFast && sustainedW >= 22)) {
      return { label: 'Süper Hızlı Şarj (PD/PPS)', badge: 'good', tier: 'super_fast', throttledHint: throttledHint, evidence: evidence };
    }
    if (hasProtocolFast) {
      return { label: 'Hızlı Şarj (AFC/QC/PD)', badge: 'good', tier: 'fast', throttledHint: throttledHint, evidence: evidence };
    }
    if (sustainedW >= 16) {
      return { label: 'Yüksek Güçlü Şarj (~' + Math.round(sustainedW) + 'W)', badge: 'good', tier: 'high_watt', throttledHint: '', evidence: evidence };
    }
    if (sustainedW >= 6.5) {
      return { label: 'Standart Şarj (5V)', badge: 'accent', tier: 'standard', throttledHint: '', evidence: evidence };
    }
    if (level >= 85 && liveW >= 1.5) {
      return { label: 'CV Koruma Şarjı', badge: 'accent', tier: 'cv_taper', throttledHint: '', evidence: evidence };
    }
    if (plugged === 2) {
      return { label: 'Yavaş USB Şarjı', badge: 'warn', tier: 'slow_usb', throttledHint: '', evidence: evidence };
    }
    return { label: 'Yavaş Şarj (5V)', badge: 'warn', tier: 'slow', throttledHint: '', evidence: evidence };
  }

  /**
   * CC-CV (Sabit Akım - Sabit Voltaj) Li-Ion şarj eğrisiyle %hedef ve %100 kalan süre tahmini.
   */
  function estimateChargeTimes(snap, effectiveCapMah, targetPct) {
    const target = clamp(isFiniteNum(targetPct) ? targetPct : 80, 50, 100);
    if (!snap || !snap.isPlugged || snap.isFull || snap.level >= 100) {
      return { toTargetMs: 0, toFullMs: 0, targetPct: target, pctPerHour: 0 };
    }
    const level = clamp(snap.level || 0, 0, 100);
    const cap = isFiniteNum(effectiveCapMah) && effectiveCapMah > 500 ? effectiveCapMah : 4500;
    const curMa = isFiniteNum(snap.currentMa) && snap.currentMa > 40
      ? snap.currentMa
      : (isFiniteNum(snap.currentAvgMa) && snap.currentAvgMa > 40 ? snap.currentAvgMa : 0);

    // Android native tahmini varsa referans al
    const sysRemainMs = isFiniteNum(snap.chargeRemainMs) && snap.chargeRemainMs > 0 ? snap.chargeRemainMs : -1;

    if (curMa <= 40) {
      return {
        toTargetMs: level >= target ? 0 : (sysRemainMs > 0 ? Math.round(sysRemainMs * ((target - level) / Math.max(1, 100 - level))) : -1),
        toFullMs: sysRemainMs,
        targetPct: target,
        pctPerHour: 0
      };
    }

    // %80 altı lineer CC, %80 üstü 1.55x yavaşlayan CV aşaması
    function calcSegmentMs(fromPct, toPct) {
      if (toPct <= fromPct) return 0;
      const ccFrom = fromPct;
      const ccTo = Math.min(toPct, 80);
      const ccPct = Math.max(0, ccTo - ccFrom);
      const cvFrom = Math.max(fromPct, 80);
      const cvTo = toPct;
      const cvPct = Math.max(0, cvTo - cvFrom);

      const ccHours = ((ccPct / 100) * cap) / curMa;
      // Şu an zaten %80 üstündeysek mevcut akım zaten düşmüş olduğundan daha küçük çarpan uygula
      const cvFactor = fromPct >= 82 ? 1.18 : 1.55;
      const cvHours = (((cvPct / 100) * cap) / curMa) * cvFactor;
      return Math.round((ccHours + cvHours) * 3600000);
    }

    let toFullMs = calcSegmentMs(level, 100);
    if (sysRemainMs > 0 && toFullMs > 0) {
      // Android sistem tahmini + kendi gerçek akım modelimizi harmanla
      toFullMs = Math.round(toFullMs * 0.65 + sysRemainMs * 0.35);
    }
    const toTargetMs = level >= target ? 0 : calcSegmentMs(level, target);
    const pctPerHour = Math.round(((curMa / cap) * 100) * 10) / 10;

    return {
      toTargetMs: toTargetMs,
      toFullMs: toFullMs,
      targetPct: target,
      pctPerHour: pctPerHour
    };
  }

  /**
   * Ekran açık, ekran kapalı ve kombine kalan kullanım süresi tahmini.
   */
  function estimateDischargeTimes(snap, state, effectiveCapMah) {
    if (!snap) return { screenOnMs: -1, screenOffMs: -1, combinedMs: -1, drainPctPerHour: 0 };
    const level = clamp(snap.level || 0, 0, 100);
    const cap = isFiniteNum(effectiveCapMah) && effectiveCapMah > 500 ? effectiveCapMah : 4500;
    const remainMah = isFiniteNum(snap.chargeCounterMah) && snap.chargeCounterMah > 20
      ? snap.chargeCounterMah
      : (cap * (level / 100));

    const liveDrainMa = (!snap.isPlugged && isFiniteNum(snap.currentMa) && snap.currentMa < -15)
      ? Math.abs(snap.currentMa)
      : 0;

    const trackedOn = state && isFiniteNum(state.screenOnDrainMa) && state.screenOnDrainMa > 50 ? state.screenOnDrainMa : 0;
    const trackedOff = state && isFiniteNum(state.screenOffDrainMa) && state.screenOffDrainMa > 5 ? state.screenOffDrainMa : 0;

    const onMa = trackedOn > 0
      ? (liveDrainMa > 80 && snap.screenOn ? (trackedOn * 0.7 + liveDrainMa * 0.3) : trackedOn)
      : (liveDrainMa > 80 ? liveDrainMa : Math.round(cap * 0.11)); // ~9 saatlik varsayılan

    const offMa = trackedOff > 0
      ? trackedOff
      : Math.max(18, Math.round(cap * 0.008)); // ~%0.8/saat derin uyku varsayılanı

    // Kombine: %28 ekran açık + %72 ekran kapalı karma profil
    const combinedMa = onMa * 0.28 + offMa * 0.72;

    const screenOnMs = onMa > 10 ? Math.round((remainMah / onMa) * 3600000) : -1;
    const screenOffMs = offMa > 5 ? Math.round((remainMah / offMa) * 3600000) : -1;
    const combinedMs = combinedMa > 10 ? Math.round((remainMah / combinedMa) * 3600000) : -1;
    const activeMa = liveDrainMa > 10 ? liveDrainMa : onMa;
    const drainPctPerHour = Math.round(((activeMa / cap) * 100) * 10) / 10;

    return {
      remainMah: Math.round(remainMah),
      screenOnMa: Math.round(onMa),
      screenOffMa: Math.round(offMa),
      screenOnMs: screenOnMs,
      screenOffMs: screenOffMs,
      combinedMs: combinedMs,
      drainPctPerHour: drainPctPerHour
    };
  }

  /**
   * Li-Ion elektrokimyasal aşınma eğrisi simülatörü (fromPct -> toPct tek şarj aşınma katsayısı).
   */
  function computeLiIonWearCycles(fromPct, toPct) {
    const a = clamp(Math.round(fromPct), 0, 100);
    const b = clamp(Math.round(toPct), 0, 100);
    if (b <= a) return 0;
    let total = 0;
    for (let p = a + 1; p <= b; p++) {
      let factor = 0.25;
      if (p > 92) factor = 5.55;
      else if (p > 85) factor = 2.80;
      else if (p > 75) factor = 1.35;
      else if (p > 60) factor = 0.50;
      total += 0.01 * factor;
    }
    return Math.round(total * 1000) / 1000;
  }

  /**
   * Çok kaynaklı bilimsel Pil Sağlık Raporu:
   * - Donanım/Kernel SOH & charge_full
   * - Coulomb + charge_counter şarj oturumları ağırlıklı ortalaması
   * - İç direnç (mΩ) analizi
   * - Döngü / aşınma & kişisel öneriler
   */
  function computeBatteryHealthReport(snap, state) {
    const s = state || {};
    const designMah = (snap && isFiniteNum(snap.designMah) && snap.designMah > 200) ? snap.designMah : 0;
    const kernelFullMah = (snap && isFiniteNum(snap.kernelFullMah) && snap.kernelFullMah > 200) ? snap.kernelFullMah : 0;
    const hardwareSoh = (snap && isFiniteNum(snap.hardwareSoh) && snap.hardwareSoh > 10) ? snap.hardwareSoh : 0;

    // Ağırlıklı oturum kapasite tahmini
    const capList = Array.isArray(s.capacityEstimates) ? s.capacityEstimates : [];
    let wSum = 0;
    let valSum = 0;
    for (let i = 0; i < capList.length; i++) {
      const item = capList[i];
      if (!item || !isFiniteNum(item.estMah) || item.estMah < 800) continue;
      // Son oturumlar biraz daha ağır + yüksek deltaPct daha güvenilir
      const recency = Math.pow(0.92, i);
      const w = (isFiniteNum(item.weight) ? item.weight : 0.5) * recency;
      wSum += w;
      valSum += item.estMah * w;
    }
    const sessionEstMah = wSum > 0 ? Math.round(valSum / wSum) : 0;

    // İç direnç (mΩ) ortalaması (aykırı değerleri kırparak median benzeri)
    const resList = Array.isArray(s.resistanceSamples) ? s.resistanceSamples : [];
    const rVals = resList
      .map(function (x) { return x && isFiniteNum(x.mohm) ? x.mohm : NaN; })
      .filter(function (v) { return isFiniteNum(v) && v >= 15 && v <= 600; })
      .sort(function (a, b) { return a - b; });
    let internalResistanceMohm = 0;
    if (rVals.length > 0) {
      internalResistanceMohm = Math.round(rVals[Math.floor(rVals.length / 2)]);
    } else if (snap && isFiniteNum(snap.kernelResistanceMohm) && snap.kernelResistanceMohm > 0) {
      internalResistanceMohm = Math.round(snap.kernelResistanceMohm);
    }

    let resistanceStatus = { label: 'Ölçüm Bekleniyor', tone: 'muted' };
    if (internalResistanceMohm > 0) {
      if (internalResistanceMohm <= 110) resistanceStatus = { label: 'Mükemmel (Düşük Direnç)', tone: 'good' };
      else if (internalResistanceMohm <= 185) resistanceStatus = { label: 'İyi / Normal', tone: 'good' };
      else if (internalResistanceMohm <= 270) resistanceStatus = { label: 'Orta (Yaşlanma Belirtisi)', tone: 'warn' };
      else resistanceStatus = { label: 'Yüksek Direnç (Yıpranmış)', tone: 'danger' };
    }

    // Birleşik etkin kapasite & sağlık yüzdesi
    let effectiveCapMah = 0;
    let healthPct = 0;
    let source = 'Kalibrasyon Bekleniyor';
    let confidence = 'Düşük';

    if (kernelFullMah > 200 && sessionEstMah > 200) {
      effectiveCapMah = Math.round(kernelFullMah * 0.55 + sessionEstMah * 0.45);
      source = 'Kernel Donanım + Oturum Ölçümü';
      confidence = 'Çok Yüksek';
    } else if (kernelFullMah > 200) {
      effectiveCapMah = Math.round(kernelFullMah);
      source = 'Kernel / Fuel-Gauge Donanım';
      confidence = 'Yüksek';
    } else if (sessionEstMah > 200) {
      effectiveCapMah = sessionEstMah;
      source = capList.length >= 3 ? 'Çoklu Şarj Oturumu Ölçümü' : 'İlk Şarj Oturumu Tahmini';
      confidence = capList.length >= 3 ? 'Yüksek' : 'Orta';
    } else if (hardwareSoh > 0 && designMah > 200) {
      effectiveCapMah = Math.round(designMah * (hardwareSoh / 100));
      source = 'Android / Kernel SOH';
      confidence = 'Yüksek';
    } else if (designMah > 200) {
      effectiveCapMah = designMah;
    }

    if (hardwareSoh > 0 && sessionEstMah > 200 && designMah > 200) {
      const sessPct = clamp((sessionEstMah / designMah) * 100, 20, 105);
      healthPct = Math.round((hardwareSoh * 0.55 + sessPct * 0.45) * 10) / 10;
    } else if (designMah > 200 && effectiveCapMah > 200 && source !== 'Kalibrasyon Bekleniyor') {
      healthPct = Math.round(clamp((effectiveCapMah / designMah) * 100, 20, 105) * 10) / 10;
    } else if (hardwareSoh > 0) {
      healthPct = hardwareSoh;
    }

    const cappedHealth = healthPct > 0 ? Math.min(100, healthPct) : 0;
    const lostMah = (designMah > 200 && effectiveCapMah > 200 && effectiveCapMah < designMah)
      ? Math.round(designMah - effectiveCapMah)
      : 0;

    let grade = '—';
    let gradeLabel = 'İlk %15+ şarj oturumu bekleniyor';
    let gradeTone = 'muted';
    if (cappedHealth >= 94) { grade = 'A+'; gradeLabel = 'Mükemmel — Fabrika Performansı'; gradeTone = 'good'; }
    else if (cappedHealth >= 88) { grade = 'A'; gradeLabel = 'Çok İyi — Sağlıklı Batarya'; gradeTone = 'good'; }
    else if (cappedHealth >= 82) { grade = 'B+'; gradeLabel = 'İyi — Normal Kullanım Aşınması'; gradeTone = 'accent'; }
    else if (cappedHealth >= 75) { grade = 'B'; gradeLabel = 'Orta — Kapasite Kaybı Hissedilebilir'; gradeTone = 'warn'; }
    else if (cappedHealth >= 65) { grade = 'C'; gradeLabel = 'Zayıf — Pil Değişimi Düşünülebilir'; gradeTone = 'warn'; }
    else if (cappedHealth > 0) { grade = 'D'; gradeLabel = 'Yıpranmış — Pil Değişimi Önerilir'; gradeTone = 'danger'; }

    // Akıllı öneriler
    const advice = [];
    if (snap && isFiniteNum(snap.tempC) && snap.tempC >= 40) {
      advice.push({ tone: 'danger', title: 'Sıcaklık Yüksek (' + snap.tempC.toFixed(1) + '°C)', text: '40°C üstü ısı Li-Ion hücre yaşlanmasını hızlandırır. Kılıfı çıkarın ve şarjda ağır oyun oynamayın.' });
    }
    if (snap && snap.health && snap.health !== 2 && snap.health !== 1) {
      const hInfo = healthCodeLabel(snap.health);
      advice.push({ tone: 'danger', title: 'Donanım Sağlık Uyarısı: ' + hInfo.text, text: 'Android pil denetleyicisi anormal durum bildiriyor. Adaptör ve kabloyu kontrol edin.' });
    }
    if (internalResistanceMohm >= 250) {
      advice.push({ tone: 'warn', title: 'İç Direnç Yüksek (' + internalResistanceMohm + ' mΩ)', text: 'Yüksek iç direnç ani yüzde düşüşlerine ve yük altında ısınmaya neden olabilir.' });
    }
    if (!s.settings || !s.settings.chargeLimitEnabled) {
      advice.push({ tone: 'accent', title: '%80 Şarj Limiti Alarmını Açın', text: 'Pili %20–%80 aralığında kullanmak 0–%100 şarj etmeye göre pil ömrünü yaklaşık 3 kat uzatır.' });
    }
    if (capList.length === 0 && kernelFullMah <= 0) {
      advice.push({ tone: 'accent', title: 'Gerçek Kapasite Kalibrasyonu', text: 'Telefonu en az %15 aralıktan fazla (örn. %25 → %85) tek seferde şarj ettiğinizde Coulomb ölçümü devreye girer.' });
    }
    if (snap && isFiniteNum(snap.deepSleepPct) && snap.deepSleepPct < 35 && snap.elapsedMs > 3600000) {
      advice.push({ tone: 'warn', title: 'Derin Uyku Oranı Düşük (%' + snap.deepSleepPct.toFixed(0) + ')', text: 'Arka planda cihazı uyandıran (wakelock) uygulamalar olabilir. Tüketim sekmesinden kontrol edin.' });
    }
    if (advice.length === 0) {
      advice.push({ tone: 'good', title: 'Pil Durumu Dengeli', text: 'Sıcaklık, voltaj ve şarj parametreleri sağlıklı sınırlar içinde görünüyor.' });
    }

    return {
      designMah: designMah,
      kernelFullMah: kernelFullMah,
      sessionEstMah: sessionEstMah,
      sessionCount: capList.length,
      effectiveCapMah: effectiveCapMah,
      lostMah: lostMah,
      healthPct: cappedHealth,
      rawHealthPct: healthPct,
      source: source,
      confidence: confidence,
      grade: grade,
      gradeLabel: gradeLabel,
      gradeTone: gradeTone,
      internalResistanceMohm: internalResistanceMohm,
      resistanceSamplesCount: rVals.length,
      resistanceStatus: resistanceStatus,
      hardwareCycleCount: (snap && isFiniteNum(snap.cycleCount) && snap.cycleCount >= 0) ? snap.cycleCount : null,
      trackedWearCycles: isFiniteNum(s.totalWearCycles) ? Math.round(s.totalWearCycles * 100) / 100 : 0,
      advice: advice
    };
  }

  /**
   * 30 saniyelik Şarj Kablosu & Adaptör Hız Testi değerlendiricisi.
   */
  function scoreChargerBenchmark(samples, label) {
    const valid = (samples || []).filter(function (p) {
      return p && isFiniteNum(p.w) && isFiniteNum(p.ma) && p.mv > 0;
    });
    if (valid.length === 0) {
      return {
        valid: false,
        score: 0,
        grade: '—',
        verdict: 'Geçerli şarj ölçümü alınamadı. Şarj kablosunun takılı olduğundan emin olun.'
      };
    }

    let sumW = 0, peakW = 0, sumMa = 0, peakMa = 0, minMv = Infinity, maxMv = 0, sumMv = 0;
    let minW = Infinity;
    for (let i = 0; i < valid.length; i++) {
      const p = valid[i];
      const w = Math.max(0, p.w);
      const ma = Math.max(0, p.ma);
      sumW += w;
      if (w > peakW) peakW = w;
      if (w < minW) minW = w;
      sumMa += ma;
      if (ma > peakMa) peakMa = ma;
      sumMv += p.mv;
      if (p.mv < minMv) minMv = p.mv;
      if (p.mv > maxMv) maxMv = p.mv;
    }

    const n = valid.length;
    const avgW = sumW / n;
    const avgMa = sumMa / n;
    const avgMv = sumMv / n;
    const voltRippleMv = maxMv - minMv;
    const startTempC = valid[0].tempC || 0;
    const endTempC = valid[n - 1].tempC || 0;
    const tempRiseC = Math.round((endTempC - startTempC) * 10) / 10;

    // 1. Güç puanı (0-55): 5W=15, 15W=35, 25W=46, 40W+=55
    let powerPts = 0;
    if (avgW >= 40) powerPts = 55;
    else if (avgW >= 25) powerPts = 45 + ((avgW - 25) / 15) * 10;
    else if (avgW >= 14) powerPts = 32 + ((avgW - 14) / 11) * 13;
    else if (avgW >= 7) powerPts = 18 + ((avgW - 7) / 7) * 14;
    else powerPts = Math.max(2, (avgW / 7) * 18);

    // 2. Kararlılık puanı (0-25): Voltaj dalgalanması & güç düşüşü
    const ripplePenalty = clamp((voltRippleMv - 35) / 8, 0, 15);
    const wSpread = peakW > 0 ? (peakW - minW) / peakW : 0;
    const spreadPenalty = clamp(wSpread * 12, 0, 10);
    const stabilityPts = Math.max(0, 25 - ripplePenalty - spreadPenalty);

    // 3. Termal güvenlik puanı (0-20)
    let thermalPts = 20;
    if (endTempC >= 43) thermalPts -= 14;
    else if (endTempC >= 39) thermalPts -= 7;
    if (tempRiseC >= 3.0) thermalPts -= 6;
    else if (tempRiseC >= 1.8) thermalPts -= 3;
    thermalPts = Math.max(0, thermalPts);

    const score = Math.round(clamp(powerPts + stabilityPts + thermalPts, 0, 100));
    let grade = 'D';
    let verdict = 'Zayıf şarj akımı — kablo yıpranmış veya adaptör düşük güçlü olabilir.';
    if (score >= 88) { grade = 'A+'; verdict = 'Mükemmel! Kararlı, serin ve çok yüksek hızlı şarj performansı.'; }
    else if (score >= 76) { grade = 'A'; verdict = 'Çok iyi şarj kalitesi — hızlı ve stabil güç aktarımı.'; }
    else if (score >= 62) { grade = 'B'; verdict = 'İyi / Standart performans — günlük kullanım için uygun.'; }
    else if (score >= 45) { grade = 'C'; verdict = 'Orta / Yavaş — daha kaliteli bir kablo veya PD adaptörle hız artabilir.'; }

    return {
      valid: true,
      id: Date.now(),
      ts: Date.now(),
      label: (label && label.trim()) ? label.trim() : ('Test ' + new Date().toLocaleTimeString('tr-TR', { hour: '2-digit', minute: '2-digit' })),
      samples: n,
      avgW: Math.round(avgW * 10) / 10,
      peakW: Math.round(peakW * 10) / 10,
      avgMa: Math.round(avgMa),
      peakMa: Math.round(peakMa),
      avgMv: Math.round(avgMv),
      voltRippleMv: Math.round(voltRippleMv),
      startTempC: Math.round(startTempC * 10) / 10,
      endTempC: Math.round(endTempC * 10) / 10,
      tempRiseC: tempRiseC,
      score: score,
      grade: grade,
      verdict: verdict
    };
  }

  function formatDuration(ms) {
    if (!isFiniteNum(ms) || ms < 0) return '—';
    if (ms < 60000) return Math.max(0, Math.round(ms / 1000)) + ' sn';
    const totalMin = Math.round(ms / 60000);
    const d = Math.floor(totalMin / 1440);
    const h = Math.floor((totalMin % 1440) / 60);
    const m = totalMin % 60;
    if (d > 0) return d + 'g ' + h + 's ' + m + 'dk';
    if (h > 0) return h + ' sa ' + m + ' dk';
    return m + ' dk';
  }

  function formatBytes(bytes) {
    if (!isFiniteNum(bytes) || bytes < 0) return '—';
    const gb = bytes / (1024 * 1024 * 1024);
    if (gb >= 1) return gb.toFixed(gb >= 10 ? 1 : 2) + ' GB';
    const mb = bytes / (1024 * 1024);
    if (mb >= 1) return Math.round(mb) + ' MB';
    const kb = bytes / 1024;
    return Math.round(kb) + ' KB';
  }

  function formatSpeed(bps) {
    if (!isFiniteNum(bps) || bps < 0) return '—';
    if (bps >= 1024 * 1024) return (bps / (1024 * 1024)).toFixed(1) + ' MB/s';
    if (bps >= 1024) return Math.round(bps / 1024) + ' KB/s';
    return Math.round(bps) + ' B/s';
  }

  function buildDiagnosticReportText(snap, state, device, health) {
    const lines = [];
    const nowStr = new Date().toLocaleString('tr-TR');
    lines.push('========================================');
    lines.push('   PİL DOKTORU PRO — TAM TEŞHİS RAPORU');
    lines.push('========================================');
    lines.push('Tarih: ' + nowStr);
    if (device && device.system) {
      const sys = device.system;
      lines.push('Cihaz: ' + [sys.manufacturer, sys.model].filter(Boolean).join(' ') + ' (Android ' + sys.android + ' / API ' + sys.sdk + ')');
      if (sys.socModel) lines.push('SoC: ' + sys.socModel + ' | Çekirdek: ' + (device.coreCount || '—'));
    }
    lines.push('');
    lines.push('[1] ANLIK PİL & ŞARJ TELEMETRİSİ');
    if (snap) {
      const chg = classifyCharger(snap);
      lines.push('• Seviye: %' + snap.level + ' (' + chg.label + ')');
      lines.push('• Güç Kaynağı: ' + pluggedLabel(snap.plugged, snap.usbType));
      lines.push('• Anlık Akım: ' + (isFiniteNum(snap.currentMa) ? snap.currentMa + ' mA' : '—'));
      lines.push('• Anlık Güç: ' + (isFiniteNum(snap.powerW) ? snap.powerW + ' W' : '—'));
      lines.push('• Voltaj: ' + (snap.voltageMv ? (snap.voltageMv / 1000).toFixed(3) + ' V (' + snap.voltageMv + ' mV)' : '—'));
      lines.push('• Sıcaklık: ' + (isFiniteNum(snap.tempC) ? snap.tempC.toFixed(1) + ' °C' : '—'));
      lines.push('• Teknoloji: ' + (snap.technology || '—'));
      lines.push('• Derin Uyku: %' + (isFiniteNum(snap.deepSleepPct) ? snap.deepSleepPct.toFixed(1) : '—') + ' (' + formatDuration(snap.deepSleepMs) + ')');
    }
    lines.push('');
    lines.push('[2] PİL SAĞLIĞI & ÖMÜR ANALİZİ');
    if (health) {
      lines.push('• Sağlık Skoru: ' + (health.healthPct > 0 ? '%' + health.healthPct + ' (Not: ' + health.grade + ')' : 'Kalibrasyon Bekleniyor'));
      lines.push('• Ölçüm Kaynağı: ' + health.source);
      lines.push('• Tasarım Kapasitesi: ' + (health.designMah > 0 ? health.designMah + ' mAh' : '—'));
      lines.push('• Etkin Kapasite: ' + (health.effectiveCapMah > 0 ? health.effectiveCapMah + ' mAh' : '—'));
      lines.push('• İç Direnç: ' + (health.internalResistanceMohm > 0 ? health.internalResistanceMohm + ' mΩ (' + health.resistanceStatus.label + ')' : 'Ölçüm Bekleniyor'));
      lines.push('• Donanım Döngüsü: ' + (health.hardwareCycleCount !== null ? health.hardwareCycleCount : 'Kernel desteklemiyor'));
      lines.push('• Uygulama Takip Aşınması: ' + health.trackedWearCycles + ' döngü');
    }
    if (device && device.memory) {
      lines.push('');
      lines.push('[3] DONANIM & AĞ');
      lines.push('• RAM: ' + formatBytes(device.memory.ramUsed) + ' / ' + formatBytes(device.memory.ramTotal));
      lines.push('• Depolama: ' + formatBytes(device.memory.diskUsed) + ' / ' + formatBytes(device.memory.diskTotal));
      if (device.display) {
        lines.push('• Ekran: ' + (device.display.realWidth || device.display.width) + 'x' + (device.display.realHeight || device.display.height) + ' @' + (device.display.refreshHz || 60) + 'Hz');
      }
      if (device.network) {
        const n = device.network;
        lines.push('• Aktif Ağ: ' + n.transport + (n.wifiRssi !== undefined ? (' | Wi-Fi: ' + n.wifiRssi + ' dBm, ' + (n.wifiLinkMbps || '—') + ' Mbps') : ''));
        if (n.carrier || n.cellType || n.cellDbm !== undefined) {
          lines.push('• Hücresel: ' + [n.carrier, n.cellType, n.cellDbm !== undefined ? (n.cellDbm + ' dBm') : ''].filter(Boolean).join(' • '));
        }
      }
    }
    const sessions = state && Array.isArray(state.chargeSessions) ? state.chargeSessions : [];
    if (sessions.length > 0) {
      lines.push('');
      lines.push('[4] SON ŞARJ OTURUMLARI (Son ' + Math.min(5, sessions.length) + ')');
      for (let i = 0; i < Math.min(5, sessions.length); i++) {
        const x = sessions[i];
        lines.push('• ' + new Date(x.startTs).toLocaleString('tr-TR') + ': %' + x.startLevel + ' -> %' + x.endLevel + ' (+' + x.mah + ' mAh, Ort ' + x.avgW + 'W, Pik ' + x.peakW + 'W, Maks ' + x.peakTempC + '°C)');
      }
    }
    return lines.join('\n');
  }

  function buildSessionsCsv(state) {
    const rows = ['Tip,Baslangic,Bitis,Sure_dk,Baslangic_Yuzde,Bitis_Yuzde,Fark_Yuzde,mAh,Wh,Ort_W,Pik_W,Pik_mA,Ort_C,Pik_C,Min_mV,Max_mV,Tahmini_Kapasite_mAh,Asinma_Dongu'];
    const all = []
      .concat((state && state.chargeSessions) || [])
      .concat((state && state.dischargeSessions) || [])
      .sort(function (a, b) { return (b.startTs || 0) - (a.startTs || 0); });
    for (let i = 0; i < all.length; i++) {
      const s = all[i];
      rows.push([
        s.type || '',
        new Date(s.startTs || 0).toISOString(),
        new Date(s.endTs || 0).toISOString(),
        Math.round((s.durationMs || 0) / 60000),
        s.startLevel || 0,
        s.endLevel || 0,
        s.deltaLevel || 0,
        s.mah || 0,
        s.wh || 0,
        s.avgW || 0,
        s.peakW || 0,
        s.peakMa || 0,
        s.avgTempC || 0,
        s.peakTempC || 0,
        s.minMv || 0,
        s.maxMv || 0,
        s.estCapacityMah || '',
        s.wearCycles || 0
      ].join(','));
    }
    return rows.join('\n');
  }

  /**
   * Yönetim Odası: Canlı Pil & Performans Optimizasyon Puanı (0-100) + Tek-Tık Müdahale Kartları.
   */
  function computeOptimizationScore(snap, device, controls) {
    let score = 100;
    const actions = [];
    const c = controls || {};
    const disp = (device && device.display) || {};
    const net = (device && device.network) || {};

    const bright = isFiniteNum(c.brightnessPct) ? c.brightnessPct : (isFiniteNum(disp.brightnessPct) ? disp.brightnessPct : -1);
    if (bright >= 75) {
      score -= 14;
      actions.push({
        id: 'brightness', tone: 'warn', title: 'Ekran Parlaklığı Yüksek (%' + bright + ')',
        desc: 'Parlaklığı %50 civarına düşürmek ekran pil tüketimini %25–35 azaltır.',
        btnText: 'Ekran Ayarları', setting: 'display'
      });
    } else if (bright >= 60) {
      score -= 5;
    }

    if (isFiniteNum(disp.refreshHz) && disp.refreshHz >= 90) {
      score -= 8;
      actions.push({
        id: 'refresh', tone: 'accent', title: Math.round(disp.refreshHz) + ' Hz Yüksek Yenileme Hızı',
        desc: 'Pil öncelikli günlerde 60 Hz seçmek ekran süresini %15–20 uzatır.',
        btnText: 'Ekran Ayarları', setting: 'display'
      });
    }

    if (isFiniteNum(c.ramUsedPct) && c.ramUsedPct >= 82) {
      score -= 14;
      actions.push({
        id: 'ram', tone: 'warn', title: 'RAM Doluluğu Yüksek (%' + c.ramUsedPct + ')',
        desc: 'Korumalı liste dışındaki önbellek süreçlerini serbest bırakarak akıcılığı artırın.',
        btnText: 'RAM Temizle', action: 'ram_cleanup'
      });
    } else if (isFiniteNum(c.ramUsedPct) && c.ramUsedPct >= 72) {
      score -= 5;
    }

    if (snap && isFiniteNum(snap.tempC) && snap.tempC >= 40) {
      score -= 18;
      actions.push({
        id: 'temp', tone: 'danger', title: 'Batarya Sıcak (' + snap.tempC.toFixed(1) + '°C)',
        desc: 'Arka plandaki aktif servisleri durdurup telefonu birkaç dakika dinlendirin.',
        btnText: 'Canlı Akışı Gör', action: 'goto_flow'
      });
    } else if (snap && isFiniteNum(snap.tempC) && snap.tempC >= 37.5) {
      score -= 6;
    }

    if (snap && !snap.isPlugged && isFiniteNum(snap.level) && snap.level <= 30 && !snap.powerSave) {
      score -= 12;
      actions.push({
        id: 'powersave', tone: 'warn', title: 'Pil %' + Math.round(snap.level) + ' — Güç Tasarrufu Kapalı',
        desc: 'Android Güç Tasarrufu modunu açmak kalan kullanım süresini belirgin uzatır.',
        btnText: 'Güç Tasarrufu', setting: 'battery_saver'
      });
    }

    if (isFiniteNum(net.cellDbm) && net.cellDbm < -108) {
      score -= 10;
      actions.push({
        id: 'signal', tone: 'warn', title: 'Zayıf Hücresel Sinyal (' + net.cellDbm + ' dBm)',
        desc: 'Zayıf sinyal modemin verici gücünü artırarak gizli pil tüketimine yol açar. Mümkünse Wi-Fi kullanın.',
        btnText: 'Wi-Fi Ayarları', setting: 'wifi'
      });
    }

    if (c.wifiOn && net.wifiConnected === false) {
      score -= 5;
      actions.push({
        id: 'wifi_idle', tone: 'accent', title: 'Wi-Fi Açık Ama Ağ Bağlı Değil',
        desc: 'Bağlı değilken sürekli ağ taraması yapmak gereksiz pil harcar.',
        btnText: 'Wi-Fi', setting: 'wifi'
      });
    }

    if (c.bluetoothOn) {
      score -= 4;
      actions.push({
        id: 'bt', tone: 'accent', title: 'Bluetooth Aktif',
        desc: 'Kulaklık/saat bağlı değilse Bluetooth kapatmak bekleme tüketimini düşürür.',
        btnText: 'Bluetooth', setting: 'bluetooth'
      });
    }

    if (snap && isFiniteNum(snap.deepSleepPct) && snap.deepSleepPct < 35 && snap.elapsedMs > 3600000) {
      score -= 12;
      actions.push({
        id: 'deepsleep', tone: 'warn', title: 'Derin Uyku Düşük (%' + snap.deepSleepPct.toFixed(0) + ')',
        desc: 'Arka planda cihazı uyandıran uygulamaları Uykuya Al (Kısıtla) ile dizginleyin.',
        btnText: 'Uygulamaları Gör', action: 'goto_apps'
      });
    }

    score = Math.round(clamp(score, 15, 100));
    let grade = 'A+';
    let tone = 'good';
    let label = 'Harika — Pil ve sistem verimliliği çok iyi';
    if (score < 55) { grade = 'D'; tone = 'danger'; label = 'Yüksek tüketim etkenleri tespit edildi'; }
    else if (score < 70) { grade = 'C'; tone = 'warn'; label = 'İyileştirilebilir pil etkenleri var'; }
    else if (score < 84) { grade = 'B'; tone = 'accent'; label = 'İyi — birkaç ufak ayar daha kazandırır'; }
    else if (score < 93) { grade = 'A'; tone = 'good'; label = 'Çok iyi verimlilik'; }

    return { score: score, grade: grade, tone: tone, label: label, actions: actions };
  }

  /**
   * 0->100% Şarj Eğrisi (Watt & Sıcaklık) ve Termal Kısma (Throttling) analizi.
   */
  function analyzeChargingCurve(curve) {
    const pts = Array.isArray(curve) ? curve.filter(function (p) {
      return p && isFiniteNum(p.pct) && isFiniteNum(p.avgW);
    }).sort(function (a, b) { return a.pct - b.pct; }) : [];

    if (pts.length === 0) {
      return { hasData: false, points: [], peakW: 0, avgW: 0, peakTempC: 0, throttled: false, note: 'Şarj eğrisi henüz oluşmadı.' };
    }

    let peakW = 0, sumW = 0, peakTempC = 0, peakIdx = 0;
    for (let i = 0; i < pts.length; i++) {
      sumW += pts[i].avgW;
      if (pts[i].avgW > peakW) { peakW = pts[i].avgW; peakIdx = i; }
      if (isFiniteNum(pts[i].tempC) && pts[i].tempC > peakTempC) peakTempC = pts[i].tempC;
    }
    const avgW = Math.round((sumW / pts.length) * 10) / 10;

    // Termal kısma: %78 altındayken sıcaklık >= 38.5°C olup güç pik değerinin %70'inin altına indiyse
    let throttled = false;
    let throttlePct = -1;
    let throttleTemp = 0;
    for (let i = peakIdx + 1; i < pts.length; i++) {
      const p = pts[i];
      if (p.pct <= 78 && peakW >= 12 && p.avgW <= peakW * 0.70 && isFiniteNum(p.tempC) && p.tempC >= 38.5) {
        throttled = true;
        throttlePct = p.pct;
        throttleTemp = p.tempC;
        break;
      }
    }

    const note = throttled
      ? ('🔥 Termal hız kısma tespit edildi: %' + throttlePct + ' civarında ' + throttleTemp.toFixed(1) + '°C ısıda şarj gücü düştü.')
      : (peakTempC >= 40 ? 'Sıcaklık 40°C üstüne çıktı; serin ortamda şarj daha hızlı ve sağlıklı olur.' : '✅ Şarj eğrisi dengeli — erken termal hız kısma görülmedi.');

    return {
      hasData: true,
      points: pts,
      peakW: Math.round(peakW * 10) / 10,
      avgW: avgW,
      peakTempC: Math.round(peakTempC * 10) / 10,
      throttled: throttled,
      throttlePct: throttlePct,
      note: note
    };
  }

  /**
   * Gece Bekleme (Overnight / Uzun Bekleme) raporu değerlendirmesi.
   */
  function evaluateStandbyDrain(report) {
    if (!report || !isFiniteNum(report.pctPerHour)) {
      return { label: 'Bilinmiyor', tone: 'muted' };
    }
    const r = report.pctPerHour;
    if (r <= 0.55) return { label: 'Mükemmel Derin Uyku', tone: 'good' };
    if (r <= 1.1) return { label: 'İyi / Normal Bekleme', tone: 'good' };
    if (r <= 2.0) return { label: 'Orta (Arka Plan Aktivitesi)', tone: 'warn' };
    return { label: 'Yüksek Gece Tüketimi (Wakelock!)', tone: 'danger' };
  }

  /**
   * Semver sürüm karşılaştırıcı ("v1.3.0", "pil-doktoru-v1.3.1.apk" vb. destekler).
   * a > b => 1, a < b => -1, eşit => 0.
   */
  function compareSemver(a, b) {
    function parse(raw) {
      const m = String(raw || '').match(/(\d+)\.(\d+)\.(\d+)/);
      if (!m) return [0, 0, 0];
      return [parseInt(m[1], 10) || 0, parseInt(m[2], 10) || 0, parseInt(m[3], 10) || 0];
    }
    const pa = parse(a);
    const pb = parse(b);
    for (let i = 0; i < 3; i++) {
      if (pa[i] !== pb[i]) return pa[i] > pb[i] ? 1 : -1;
    }
    return 0;
  }

  return {
    pluggedLabel: pluggedLabel,
    healthCodeLabel: healthCodeLabel,
    thermalStatusLabel: thermalStatusLabel,
    temperatureBadge: temperatureBadge,
    classifyCharger: classifyCharger,
    estimateChargeTimes: estimateChargeTimes,
    estimateDischargeTimes: estimateDischargeTimes,
    computeLiIonWearCycles: computeLiIonWearCycles,
    computeBatteryHealthReport: computeBatteryHealthReport,
    scoreChargerBenchmark: scoreChargerBenchmark,
    computeOptimizationScore: computeOptimizationScore,
    analyzeChargingCurve: analyzeChargingCurve,
    evaluateStandbyDrain: evaluateStandbyDrain,
    compareSemver: compareSemver,
    formatDuration: formatDuration,
    formatBytes: formatBytes,
    formatSpeed: formatSpeed,
    buildDiagnosticReportText: buildDiagnosticReportText,
    buildSessionsCsv: buildSessionsCsv
  };
});
