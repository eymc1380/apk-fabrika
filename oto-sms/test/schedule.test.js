const assert = require('assert');
const S = require('../www/schedule.js');

// 1. Telefon numarası normalizasyon ve tekilleştirme
assert.strictEqual(S.normalizePhone('0 (555) 123-45 67'), '05551234567');
assert.strictEqual(S.normalizePhone('+90 555 123 45 67'), '+905551234567');
assert.strictEqual(S.normalizePhone('0090 555 123 45 67'), '+905551234567');
assert.strictEqual(S.phoneKey('05551234567'), '5551234567');
assert.strictEqual(S.phoneKey('+905551234567'), '5551234567');

// 2. Toplu manuel numara ayrıştırma ve tekrar temizleme
const parsed = S.parseManualPhones('Ahmet: 0555 111 22 33\n+905551112233, Ayşe: 0532 999 88 77');
assert.strictEqual(parsed.length, 2);
assert.strictEqual(parsed[0].name, 'Ahmet');
assert.strictEqual(parsed[1].name, 'Ayşe');

// 3. Grup + direkt alıcı birleştirme ve tekilleştirme
const state = {
  groups: [
    {
      id: 'g1',
      name: 'Ekip',
      members: [
        { name: 'Ali', phone: '+905551112233' },
        { name: 'Veli', phone: '05442223344' }
      ]
    }
  ]
};
const taskRec = {
  recipients: [{ name: 'Ali Direct', phone: '0555 111 22 33' }],
  groupIds: ['g1']
};
const resolved = S.resolveTaskRecipients(state, taskRec);
assert.strictEqual(resolved.length, 2);

// 4. Tek seferlik zamanlama
const refNow = new Date(2026, 11, 24, 10, 0, 0, 0).getTime(); // 24 Ara 2026 10:00
const onceTs = S.computeNextTriggerAt(
  { scheduleType: 'once', startDate: '2026-12-25', time: '08:30' },
  refNow
);
assert.strictEqual(onceTs, new Date(2026, 11, 25, 8, 30, 0, 0).getTime());

// 5. Günlük zamanlama (bugün geçmişse yarına atar)
const dailyPassed = S.computeNextTriggerAt(
  { scheduleType: 'daily', time: '09:00' },
  refNow
);
assert.strictEqual(dailyPassed, new Date(2026, 11, 25, 9, 0, 0, 0).getTime());

const dailyLater = S.computeNextTriggerAt(
  { scheduleType: 'daily', time: '14:15' },
  refNow
);
assert.strictEqual(dailyLater, new Date(2026, 11, 24, 14, 15, 0, 0).getTime());

// 6. Haftalık zamanlama (24 Ara 2026 = Perşembe -> ISO 4; Cuma=5 ve Pazartesi=1 seçiliyse Cuma 25 Ara)
const weeklyTs = S.computeNextTriggerAt(
  { scheduleType: 'weekly', weekDays: [1, 5], time: '09:00' },
  refNow
);
assert.strictEqual(weeklyTs, new Date(2026, 11, 25, 9, 0, 0, 0).getTime());

// 7. Aylık zamanlama (31. gün seçili -> Şubat 2027'de 28'e uyarlanmalı!)
const febRef = new Date(2027, 1, 1, 10, 0, 0, 0).getTime(); // 1 Şub 2027
const monthlyFeb = S.computeNextTriggerAt(
  { scheduleType: 'monthly', monthDay: 31, time: '12:00' },
  febRef
);
assert.strictEqual(monthlyFeb, new Date(2027, 1, 28, 12, 0, 0, 0).getTime());

// 8. Yıllık zamanlama (29 Şubat -> artık olmayan 2027'de 28 Şubat'a uyarlanmalı)
const yearlyLeap = S.computeNextTriggerAt(
  { scheduleType: 'yearly', yearMonth: 2, yearDay: 29, time: '09:00' },
  new Date(2026, 11, 24, 10, 0, 0, 0).getTime()
);
assert.strictEqual(yearlyLeap, new Date(2027, 1, 28, 9, 0, 0, 0).getTime());

// 9. Geri sayım formatı
const cd = S.formatCountdown(refNow + (2 * 86400 + 3 * 3600 + 4 * 60 + 5) * 1000, refNow);
assert.strictEqual(cd, '2g 03s 04dk 05sn');

// 10. SMS parça hesaplama (Türkçe karakterli UCS-2 vs ASCII)
assert.strictEqual(S.countSmsParts('Merhaba dunya').parts, 1);
assert.strictEqual(S.countSmsParts('Merhaba dunya').unicode, false);
assert.strictEqual(S.countSmsParts('Günaydın, toplantı 10:00\'da başlıyor!').unicode, true);
assert.strictEqual(S.countSmsParts('ğ'.repeat(71)).parts, 2);

console.log('ALL SCHEDULE TESTS PASSED (10/10)');
