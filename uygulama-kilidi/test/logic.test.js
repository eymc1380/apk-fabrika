const assert = require('assert');
const Logic = require('../www/logic.js');

// 1. PIN validation
assert.strictEqual(Logic.validatePin('1234').ok, true);
assert.strictEqual(Logic.validatePin('12345678').ok, true);
assert.strictEqual(Logic.validatePin('123').ok, false);
assert.strictEqual(Logic.validatePin('123456789').ok, false);
assert.strictEqual(Logic.validatePin('12ab').ok, false);

// 2. Pattern validation
assert.strictEqual(Logic.validatePattern('0-1-2-5').ok, true);
assert.strictEqual(Logic.validatePattern('0-1-2').ok, false);
assert.strictEqual(Logic.validatePattern('0-1-1-2').ok, false);
assert.strictEqual(Logic.validatePattern('0-1-9-2').ok, false);

// 3. Schedule window (weekday + weekend + overnight)
// 2026-01-01 = Thursday (Weekday), 2026-01-03 = Saturday (Weekend), 2026-01-04 = Sunday (Weekend)
assert.strictEqual(
  Logic.isScheduleActive({ scheduleEnabled: false }, new Date(2026, 0, 1, 3, 0)),
  true
);
const dualCfg = {
  scheduleEnabled: true,
  weekdayScheduleEnabled: true,
  weekdayStart: '09:00',
  weekdayEnd: '18:00',
  weekendScheduleEnabled: true,
  weekendStart: '11:00',
  weekendEnd: '23:00'
};
// Weekday inside & outside
assert.strictEqual(Logic.isScheduleActive(dualCfg, new Date(2026, 0, 1, 12, 30)), true);
assert.strictEqual(Logic.isScheduleActive(dualCfg, new Date(2026, 0, 1, 20, 0)), false);
// Weekend inside & outside
assert.strictEqual(Logic.isScheduleActive(dualCfg, new Date(2026, 0, 3, 10, 0)), false);
assert.strictEqual(Logic.isScheduleActive(dualCfg, new Date(2026, 0, 3, 21, 30)), true);
assert.strictEqual(Logic.isScheduleActive(dualCfg, new Date(2026, 0, 4, 22, 0)), true);
// Weekend disabled while weekday enabled
assert.strictEqual(
  Logic.isScheduleActive({ ...dualCfg, weekendScheduleEnabled: false }, new Date(2026, 0, 3, 15, 0)),
  false
);
// Weekday disabled while weekend enabled
assert.strictEqual(
  Logic.isScheduleActive({ ...dualCfg, weekdayScheduleEnabled: false }, new Date(2026, 0, 1, 15, 0)),
  false
);
// Overnight schedule on weekday
assert.strictEqual(
  Logic.isScheduleActive({ scheduleEnabled: true, weekdayScheduleEnabled: true, weekdayStart: '22:00', weekdayEnd: '07:00' }, new Date(2026, 0, 1, 23, 15)),
  true
);
assert.strictEqual(
  Logic.isScheduleActive({ scheduleEnabled: true, weekdayScheduleEnabled: true, weekdayStart: '22:00', weekdayEnd: '07:00' }, new Date(2026, 0, 1, 6, 45)),
  true
);
assert.strictEqual(
  Logic.isScheduleActive({ scheduleEnabled: true, weekdayScheduleEnabled: true, weekdayStart: '22:00', weekdayEnd: '07:00' }, new Date(2026, 0, 1, 14, 0)),
  false
);

// 4. App filtering (installers, user apps, system apps, hidden system packages)
const sampleApps = [
  { pkg: 'com.samsung.android.packageinstaller', name: 'Paket yükleyici', isSystem: true, isUserApp: false, hasLauncher: false, isInstaller: true, isSettings: false, isImportantSystem: true, category: 'installer', locked: true },
  { pkg: 'com.android.settings', name: 'Ayarlar', isSystem: true, isUserApp: false, hasLauncher: true, isInstaller: false, isSettings: true, isImportantSystem: true, category: 'installer', locked: false },
  { pkg: 'com.whatsapp', name: 'WhatsApp', isSystem: false, isUserApp: true, hasLauncher: true, isInstaller: false, isSettings: false, isImportantSystem: false, category: 'social', locked: true },
  { pkg: 'com.garanti.cepsubesi', name: 'Garanti BBVA', isSystem: false, isUserApp: true, hasLauncher: true, isInstaller: false, isSettings: false, isImportantSystem: false, category: 'finance', locked: false },
  { pkg: 'com.samsung.hidden.daemon', name: 'Gizli Sistem Aracı', isSystem: true, isUserApp: false, hasLauncher: false, isInstaller: false, isSettings: false, isImportantSystem: false, category: 'system', locked: false }
];

// 'all' includes Package Installer even though hasLauncher=false, hides non-important hidden daemon unless toggled
const allDefault = Logic.filterApps(sampleApps, { tab: 'all', includeHiddenSystem: false });
assert.strictEqual(allDefault.some(a => a.pkg === 'com.samsung.android.packageinstaller'), true);
assert.strictEqual(allDefault.some(a => a.pkg === 'com.samsung.hidden.daemon'), false);

// 'system' with includeHiddenSystem=true shows hidden system daemon too
const sysAll = Logic.filterApps(sampleApps, { tab: 'system', includeHiddenSystem: true });
assert.strictEqual(sysAll.some(a => a.pkg === 'com.samsung.hidden.daemon'), true);
assert.strictEqual(sysAll.some(a => a.pkg === 'com.whatsapp'), false);

// 'installer' tab shows Package Installer + Settings
const instOnly = Logic.filterApps(sampleApps, { tab: 'installer' });
assert.strictEqual(instOnly.length, 2);

// 'user' tab shows only user-installed apps
const userOnly = Logic.filterApps(sampleApps, { tab: 'user' });
assert.strictEqual(userOnly.length, 2);
assert.strictEqual(userOnly.every(a => a.isUserApp), true);

// 'locked' tab shows only locked apps
const lockedOnly = Logic.filterApps(sampleApps, { tab: 'locked' });
assert.strictEqual(lockedOnly.length, 2);

// 5. Preset builders
const guestPkgs = Logic.buildPresetPackages(sampleApps, 'guest');
assert.strictEqual(guestPkgs.includes('com.samsung.android.packageinstaller'), true);
assert.strictEqual(guestPkgs.includes('com.android.settings'), true);
assert.strictEqual(guestPkgs.includes('com.garanti.cepsubesi'), true);

const instPreset = Logic.buildPresetPackages(sampleApps, 'installer_shield');
assert.deepStrictEqual(instPreset.sort(), ['com.android.settings', 'com.samsung.android.packageinstaller']);

// 6. Security score
const fullScore = Logic.computeSecurityScore({
  setupComplete: true,
  biometricAvailable: true,
  overlayGranted: true,
  accessibilityActive: true,
  installersLocked: true,
  settingsLocked: true,
  lockedCount: 5,
  settings: { protectionEnabled: true, biometricEnabled: true }
});
assert.strictEqual(fullScore.score, 100);
assert.strictEqual(fullScore.tone, 'good');

const pausedScore = Logic.computeSecurityScore({
  setupComplete: true,
  biometricAvailable: true,
  overlayGranted: true,
  accessibilityActive: true,
  installersLocked: true,
  settingsLocked: true,
  lockedCount: 5,
  settings: { protectionEnabled: false, biometricEnabled: true }
});
assert.strictEqual(pausedScore.tone, 'danger');

console.log('ALL UYGULAMA KILIDI PRO LOGIC TESTS PASSED!');
