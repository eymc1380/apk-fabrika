const assert = require('assert');
const A = require('../www/analytics.js');

function test(name, fn) {
  try {
    fn();
    console.log('PASS:', name);
  } catch (err) {
    console.error('FAIL:', name);
    throw err;
  }
}

test('classifyCharger identifies protocol fast charging, non-protocol tablets, deficit, wireless, and discharging', () => {
  // Donanım protokolü olan gerçek Süper/Ultra Hızlı şarjlar
  assert.strictEqual(A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, powerW: 32, negotiatedMaxW: 33, level: 40 }).tier, 'super_fast');
  assert.strictEqual(A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, powerW: 65, negotiatedMaxW: 65, level: 30 }).tier, 'ultra');
  // Donanım protokolü olmadan 18W sürekli güç -> AFC/QC/PD uydurmadan "high_watt"
  const highNoProto = A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, powerW: 18, level: 40 });
  assert.strictEqual(highNoProto.tier, 'high_watt');
  assert.ok(!highNoProto.label.includes('AFC/QC/PD'));
  // Casper S20 tablet senaryosu: 9.1W + tek anlık 15.9W peakW ama protokol yok -> Standart (5V) olmalı, Hızlı Şarj DEĞİL!
  const tablet = A.classifyCharger(
    { isPlugged: true, isCharging: true, plugged: 1, powerW: 9.1, currentMa: 2226, hvCharger: false, negotiatedMaxW: null, samsungOnline: -1, level: 83 },
    { peakW: 15.9, screenOffPeakW: 11.4 }
  );
  assert.strictEqual(tablet.tier, 'standard');
  assert.ok(!tablet.label.includes('AFC/QC/PD'));
  assert.ok(tablet.evidence.includes('Hızlı protokol bayrağı yok'));
  // Prizdeyken net deşarj (tüketim adaptörü aşıyorsa) -> Şarj Yetersiz (deficit)
  const deficit = A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, currentMa: -950, powerW: -3.8, level: 82 });
  assert.strictEqual(deficit.tier, 'deficit');
  assert.strictEqual(deficit.badge, 'danger');

  assert.strictEqual(A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 4, powerW: 15, level: 50 }).tier, 'wireless_fast');
  assert.strictEqual(A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 2, powerW: 2.5, level: 50 }).tier, 'slow_usb');
  assert.strictEqual(A.classifyCharger({ isPlugged: false, isCharging: false, plugged: 0, currentMa: -1600, level: 60 }).tier, 'heavy_drain');
  assert.strictEqual(A.classifyCharger({ isPlugged: true, isFull: true, level: 100 }).tier, 'full');
  // Samsung ekran açıkken net güç 8.2W'a düşse bile anlaşmalı 25W/hv_charger Hızlı/Süper Hızlı olarak tanınmalı
  const sam25 = A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, powerW: 8.2, negotiatedMaxW: 25.0, hvCharger: true, screenOn: true, level: 55 });
  assert.strictEqual(sam25.tier, 'super_fast');
  assert.ok(sam25.throttledHint.length > 10);
  const sam15 = A.classifyCharger({ isPlugged: true, isCharging: true, plugged: 1, powerW: 7.4, hvCharger: true, screenOn: true, level: 48 });
  assert.strictEqual(sam15.tier, 'fast');
});

test('estimateChargeTimes accounts for CC-CV taper above 80%', () => {
  const res = A.estimateChargeTimes({
    isPlugged: true,
    isCharging: true,
    isFull: false,
    level: 50,
    currentMa: 2500,
    chargeRemainMs: -1
  }, 5000, 80);

  // 50% -> 80% = 1500 mAh / 2500 mA = 0.6h = 36 min
  assert.strictEqual(Math.round(res.toTargetMs / 60000), 36);
  // 80% -> 100% = 1000 mAh / 2500 mA * 1.55 = 0.62h = 37.2 min -> total ~73 min
  assert.ok(res.toFullMs > res.toTargetMs * 1.8, 'CV phase must slow down final 20%');
  assert.strictEqual(res.pctPerHour, 50);
});

test('estimateDischargeTimes computes realistic screen-on, screen-off, and combined estimates', () => {
  const res = A.estimateDischargeTimes(
    { level: 50, isPlugged: false, currentMa: -500, screenOn: true, chargeCounterMah: 2500 },
    { screenOnDrainMa: 500, screenOffDrainMa: 50 },
    5000
  );
  // 2500 mAh / 500 mA = 5 hours screen on
  assert.strictEqual(Math.round(res.screenOnMs / 3600000), 5);
  // 2500 mAh / 50 mA = 50 hours screen off
  assert.strictEqual(Math.round(res.screenOffMs / 3600000), 50);
  assert.ok(res.combinedMs > res.screenOnMs && res.combinedMs < res.screenOffMs);
});

test('computeLiIonWearCycles proves 20-80% saves ~3x wear compared to 0-100%', () => {
  const wear20to80 = A.computeLiIonWearCycles(20, 80);
  const wear0to100 = A.computeLiIonWearCycles(0, 100);
  assert.ok(wear20to80 > 0.15 && wear20to80 < 0.35, '20-80 wear expected ~0.23, got ' + wear20to80);
  assert.ok(wear0to100 > 0.75 && wear0to100 < 1.15, '0-100 wear expected ~0.86-1.0, got ' + wear0to100);
  assert.ok(wear0to100 / wear20to80 >= 3.0, '0-100 should cause >=3x wear vs 20-80');
});

test('computeBatteryHealthReport fuses kernel + session capacity and internal resistance', () => {
  const report = A.computeBatteryHealthReport(
    { designMah: 5000, kernelFullMah: 4600, hardwareSoh: 92, tempC: 33.2, health: 2, cycleCount: 148, deepSleepPct: 68, elapsedMs: 7200000 },
    {
      capacityEstimates: [
        { estMah: 4550, weight: 0.9 },
        { estMah: 4620, weight: 0.7 }
      ],
      resistanceSamples: [{ mohm: 95 }, { mohm: 105 }, { mohm: 112 }],
      totalWearCycles: 12.4,
      settings: { chargeLimitEnabled: true }
    }
  );
  assert.ok(report.healthPct >= 90 && report.healthPct <= 93, 'Expected ~91.6%, got ' + report.healthPct);
  assert.strictEqual(report.grade, 'A');
  assert.strictEqual(report.internalResistanceMohm, 105);
  assert.strictEqual(report.resistanceStatus.tone, 'good');
  assert.strictEqual(report.hardwareCycleCount, 148);
  assert.strictEqual(report.lostMah, 5000 - report.effectiveCapMah);
});

test('scoreChargerBenchmark rewards high stable power and penalizes ripple/heat', () => {
  const goodSamples = [];
  for (let i = 0; i < 15; i++) {
    goodSamples.push({ w: 32.5, ma: 7500, mv: 4320 + (i % 2) * 5, tempC: 32.0 + i * 0.04 });
  }
  const good = A.scoreChargerBenchmark(goodSamples, '33W Orijinal PD');
  assert.strictEqual(good.valid, true);
  assert.ok(good.score >= 85, 'Expected >=85, got ' + good.score);
  assert.ok(good.grade === 'A+' || good.grade === 'A');

  const badSamples = [];
  for (let i = 0; i < 15; i++) {
    badSamples.push({ w: 3.5 + (i % 2) * 1.5, ma: 800, mv: 3900 + (i % 2) * 220, tempC: 41.0 + i * 0.25 });
  }
  const bad = A.scoreChargerBenchmark(badSamples, 'Yıpranmış Kablo');
  assert.ok(bad.score < 45, 'Expected <45, got ' + bad.score);
});

test('buildDiagnosticReportText and buildSessionsCsv generate structured output', () => {
  const snap = { level: 74, isPlugged: true, isCharging: true, plugged: 1, currentMa: 3400, powerW: 14.5, voltageMv: 4265, tempC: 34.1, technology: 'Li-poly', deepSleepPct: 62, deepSleepMs: 7200000 };
  const state = {
    chargeSessions: [{ type: 'charge', startTs: 1700000000000, endTs: 1700002400000, durationMs: 2400000, startLevel: 30, endLevel: 80, deltaLevel: 50, mah: 2350, wh: 9.8, avgW: 14.7, peakW: 18.2, peakMa: 4200, avgTempC: 34.5, peakTempC: 36.2, minMv: 3820, maxMv: 4320, estCapacityMah: 4700, wearCycles: 0.21 }],
    dischargeSessions: []
  };
  const health = A.computeBatteryHealthReport(snap, state);
  const txt = A.buildDiagnosticReportText(snap, state, { system: { manufacturer: 'Samsung', model: 'Galaxy S24', android: '14', sdk: 34 }, memory: { ramUsed: 4e9, ramTotal: 8e9, diskUsed: 60e9, diskTotal: 256e9 } }, health);
  assert.ok(txt.includes('PİL DOKTORU PRO'));
  assert.ok(txt.includes('Samsung Galaxy S24'));
  const csv = A.buildSessionsCsv(state);
  assert.ok(csv.includes('Tip,Baslangic,Bitis'));
  assert.ok(csv.includes('charge,'));
});

test('computeOptimizationScore flags high brightness, RAM, weak signal, and heat', () => {
  const res = A.computeOptimizationScore(
    { tempC: 41.5, level: 22, isPlugged: false, powerSave: false, deepSleepPct: 28, elapsedMs: 7200000 },
    { display: { brightnessPct: 85, refreshHz: 120 }, network: { cellDbm: -115, wifiConnected: false } },
    { brightnessPct: 85, ramUsedPct: 88, wifiOn: true, bluetoothOn: true }
  );
  assert.ok(res.score < 50, 'Expected low score under multiple drains, got ' + res.score);
  assert.ok(res.actions.length >= 6);
  const clean = A.computeOptimizationScore(
    { tempC: 30, level: 70, isPlugged: false, powerSave: false, deepSleepPct: 72, elapsedMs: 7200000 },
    { display: { brightnessPct: 40, refreshHz: 60 }, network: { cellDbm: -82, wifiConnected: true } },
    { brightnessPct: 40, ramUsedPct: 55, wifiOn: true, bluetoothOn: false }
  );
  assert.ok(clean.score >= 95 && clean.grade === 'A+');
});

test('analyzeChargingCurve detects thermal throttling and evaluateStandbyDrain classifies hourly drop', () => {
  const throttled = A.analyzeChargingCurve([
    { pct: 20, avgW: 32.0, tempC: 33.5 },
    { pct: 35, avgW: 31.0, tempC: 36.8 },
    { pct: 50, avgW: 19.5, tempC: 40.2 },
    { pct: 65, avgW: 18.0, tempC: 39.8 }
  ]);
  assert.strictEqual(throttled.throttled, true);
  assert.strictEqual(throttled.throttlePct, 50);

  const healthy = A.analyzeChargingCurve([
    { pct: 20, avgW: 26.0, tempC: 32.0 },
    { pct: 50, avgW: 25.0, tempC: 34.5 },
    { pct: 85, avgW: 12.0, tempC: 35.0 }
  ]);
  assert.strictEqual(healthy.throttled, false);

  assert.strictEqual(A.evaluateStandbyDrain({ pctPerHour: 0.4 }).tone, 'good');
  assert.strictEqual(A.evaluateStandbyDrain({ pctPerHour: 2.6 }).tone, 'danger');
  assert.strictEqual(A.formatSpeed(2 * 1024 * 1024), '2.0 MB/s');
});

test('compareSemver accurately compares release asset names and version strings', () => {
  assert.strictEqual(A.compareSemver('1.3.0', '1.2.1'), 1);
  assert.strictEqual(A.compareSemver('pil-doktoru-v1.3.1.apk', 'v1.3.0'), 1);
  assert.strictEqual(A.compareSemver('1.3.0', '1.3.0'), 0);
  assert.strictEqual(A.compareSemver('1.2.9', '1.3.0'), -1);
  assert.strictEqual(A.compareSemver('1.10.0', '1.9.9'), 1);
});

console.log('\nAll Pil Doktoru Pro analytics tests passed!');
