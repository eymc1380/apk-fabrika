const assert = require('assert');
const A = require('../www/analytics.js');

console.log('Running Adım Sayar Pro analytics tests...');

// 1. Adım uzunluğu hesaplama ve kalibrasyon
assert.strictEqual(A.computeStrideCm({ heightCm: 175, gender: 'male', strideMode: 'auto' }), 72.6);
assert.strictEqual(A.computeStrideCm({ heightCm: 165, gender: 'female', strideMode: 'auto' }), 68.1);
assert.strictEqual(A.computeStrideCm({ strideMode: 'custom', customStrideCm: 78.5 }), 78.5);
assert.strictEqual(A.calibrateStrideCm(100, 74.5), 74.5);
assert.strictEqual(A.calibrateStrideCm(2, 10), null);

// 2. Adım <-> KM dönüşümü
assert.strictEqual(A.stepsToKm(10000, 75), 7.5);
assert.strictEqual(A.stepsToKm(1333, 75), 1);
assert.strictEqual(A.kmToSteps(7.5, 75), 10000);

// 3. Rekor takibi ve rekora kalan adım / KM hesabı
const progBefore = A.computeRecordProgress(8000, 12000, 9.0, 75, 12000, 9.0);
assert.strictEqual(progBefore.hasPriorRecord, true);
assert.strictEqual(progBefore.broken, false);
assert.strictEqual(progBefore.remainingSteps, 4001); // 12.000 rekorunu kırmak için 12.001 gerekli
assert.strictEqual(progBefore.remainingKm, 3.001);
assert.strictEqual(progBefore.bestSteps, 12000);
assert.strictEqual(progBefore.bestKm, 9.0);

const progBroken = A.computeRecordProgress(12450, 12000, 9.0, 75, 12450, 9.338);
assert.strictEqual(progBroken.broken, true);
assert.strictEqual(progBroken.remainingSteps, 0);
assert.strictEqual(progBroken.marginSteps, 450);
assert.strictEqual(progBroken.bestSteps, 12450);
assert.strictEqual(progBroken.bestKm, 9.338);

const progFirstDay = A.computeRecordProgress(3200, 0, 0, 75, 3200, 2.4);
assert.strictEqual(progFirstDay.hasPriorRecord, false);
assert.strictEqual(progFirstDay.remainingSteps, 0);
assert.strictEqual(progFirstDay.bestSteps, 3200);

// 4. Süre & Tempo biçimlendirme
assert.strictEqual(A.formatDuration(3661500, true), '01:01:01.5');
assert.strictEqual(A.formatDuration(65000, false), '00:01:05');
assert.strictEqual(A.formatPace(10.5), '10:30');
assert.strictEqual(A.formatPace(0), '--:--');

// 5. Kalori, Yağ yakımı ve Su önerisi
const cal = A.estimateCalories(10000, 7.5, 80);
assert.ok(cal > 400 && cal < 500, 'Expected realistic walking calories, got ' + cal);
assert.ok(A.estimateFatBurnGrams(cal) > 25);
assert.strictEqual(A.recommendedWaterGlasses(8, 7.6), 11);

// 6. Dönem istatistikleri, Rozetler, Mesafe Efsaneleri ve CSV
const todayKey = new Date().toISOString().slice(0, 10);
const stats = A.computePeriodStats(
  { date: todayKey, steps: 10500, distanceKm: 7.8, activeMs: 4800000 },
  [],
  7,
  10000
);
assert.strictEqual(stats.series.length, 7);
assert.ok(stats.totalSteps >= 10500);

const badges = A.computeBadges({
  today: { steps: 11200, distanceKm: 8.4, firstStepTime: 0 },
  records: { bestDaySteps: 11200, bestDayKm: 8.4, bestStreakDays: 3, bestHourSteps: 2100 },
  lifetimeSteps: 50000,
  lifetimeKm: 37.5,
  sessions: [{}, {}, {}]
});
assert.strictEqual(badges.length, 12);
assert.strictEqual(badges.find(b => b.id === 'b3').unlocked, true);
assert.strictEqual(badges.find(b => b.id === 'b8').unlocked, true);
assert.strictEqual(badges.find(b => b.id === 'b5').unlocked, false);

const lms = A.computeLandmarks(50);
assert.strictEqual(lms.find(l => l.id === 'marathon').completed, true);
assert.strictEqual(lms.find(l => l.id === 'ankara').completed, false);

const csv = A.buildCsvReport({ date: '2026-12-25', steps: 10000, distanceKm: 7.5, activeMs: 3600000, goal: 10000 }, []);
assert.ok(csv.includes('2026-12-25,10000,7.50,60,10000,Tamamlandi'));

console.log('ALL TESTS PASSED!');
