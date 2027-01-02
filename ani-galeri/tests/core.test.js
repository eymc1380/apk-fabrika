'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const Filter = require('../www/filtering.js');
const Exporters = require('../www/exporters.js');

const samplePeople = [
  { id: 'p1', name: 'Ahmet', updatedAt: 100 },
  { id: 'p2', name: 'Ayşe', updatedAt: 100 },
  { id: 'p3', name: 'Zeynep', updatedAt: 100 },
];

const samplePhotos = [
  {
    id: 'ph1',
    title: 'Sahil Yürüyüşü',
    note: 'Yaz tatili',
    dateTaken: '2026-07-12',
    favorite: true,
    personIds: ['p1'],
    pins: [{ personId: 'p1', x: 0.5, y: 0.4 }],
    createdAt: 1000,
    updatedAt: 1000,
  },
  {
    id: 'ph2',
    title: 'Aile Akşam Yemeği',
    note: 'İstanbul boğazı',
    dateTaken: '2026-08-05',
    favorite: false,
    personIds: ['p1', 'p2'],
    pins: [
      { personId: 'p1', x: 0.3, y: 0.4 },
      { personId: 'p2', x: 0.7, y: 0.4 },
    ],
    createdAt: 2000,
    updatedAt: 2000,
  },
  {
    id: 'ph3',
    title: 'Doğum Günü Pastası',
    note: 'Üçümüz birlikte',
    dateTaken: '2026-09-20',
    favorite: true,
    personIds: ['p1', 'p2', 'p3'],
    pins: [],
    createdAt: 3000,
    updatedAt: 3000,
  },
  {
    id: 'ph4',
    title: 'Manzara',
    note: 'Kapadokya balonları',
    dateTaken: '2026-06-01',
    favorite: false,
    personIds: [],
    pins: [],
    createdAt: 500,
    updatedAt: 500,
  },
];

test('filterPhotos handles solo, group, untagged, favorites, and sorting', () => {
  const solo = Filter.filterPhotos(samplePhotos, samplePeople, { mode: 'solo' });
  assert.deepEqual(solo.map((p) => p.id), ['ph1']);

  const group = Filter.filterPhotos(samplePhotos, samplePeople, { mode: 'group' });
  assert.deepEqual(group.map((p) => p.id), ['ph3', 'ph2']);

  const untagged = Filter.filterPhotos(samplePhotos, samplePeople, { mode: 'untagged' });
  assert.deepEqual(untagged.map((p) => p.id), ['ph4']);

  const favs = Filter.filterPhotos(samplePhotos, samplePeople, { mode: 'favorites', sortBy: 'oldest' });
  assert.deepEqual(favs.map((p) => p.id), ['ph1', 'ph3']);
});

test('filterPhotos handles AND/OR person intersection and Turkish search', () => {
  const both = Filter.filterPhotos(samplePhotos, samplePeople, {
    selectedPersonIds: ['p1', 'p2'],
    personMatchMode: 'AND',
  });
  assert.deepEqual(both.map((p) => p.id), ['ph3', 'ph2']);

  const allThree = Filter.filterPhotos(samplePhotos, samplePeople, {
    selectedPersonIds: ['p1', 'p2', 'p3'],
    personMatchMode: 'AND',
  });
  assert.deepEqual(allThree.map((p) => p.id), ['ph3']);

  const either = Filter.filterPhotos(samplePhotos, samplePeople, {
    selectedPersonIds: ['p2', 'p3'],
    personMatchMode: 'OR',
  });
  assert.deepEqual(either.map((p) => p.id), ['ph3', 'ph2']);

  const turkishQuery = Filter.filterPhotos(samplePhotos, samplePeople, { query: 'ayşe' });
  assert.deepEqual(turkishQuery.map((p) => p.id), ['ph3', 'ph2']);
});

test('computePeopleStats computes solo/group counts and co-stars accurately', () => {
  const stats = Filter.computePeopleStats(samplePhotos, samplePeople);
  const ahmet = stats.find((s) => s.person.id === 'p1');
  assert.equal(ahmet.totalCount, 3);
  assert.equal(ahmet.soloCount, 1);
  assert.equal(ahmet.groupCount, 2);
  assert.equal(ahmet.coStars[0].personId, 'p2');
  assert.equal(ahmet.coStars[0].count, 2);
});

test('mergeGalleryIndices preserves newer metadata and retains driveFileId', () => {
  const local = {
    people: [{ id: 'p1', name: 'Ahmet Yılmaz', updatedAt: 500 }],
    photos: [{ id: 'ph1', title: 'Yeni Başlık', driveFileId: '', updatedAt: 600 }],
    music: [],
  };
  const remote = {
    people: [{ id: 'p1', name: 'Ahmet', updatedAt: 200 }, { id: 'p2', name: 'Ayşe', updatedAt: 300 }],
    photos: [{ id: 'ph1', title: 'Eski Başlık', driveFileId: 'DRV_123', updatedAt: 300 }],
    music: [],
  };
  const merged = Filter.mergeGalleryIndices(local, remote);
  assert.equal(merged.people.length, 2);
  assert.equal(merged.people.find((p) => p.id === 'p1').name, 'Ahmet Yılmaz');
  const ph1 = merged.photos.find((p) => p.id === 'ph1');
  assert.equal(ph1.title, 'Yeni Başlık');
  assert.equal(ph1.driveFileId, 'DRV_123');
});

test('encodeMultiPageTiff produces valid 2-page Little-Endian TIFF 6.0 IFD chain', () => {
  const page1 = { width: 4, height: 3, rgb: new Uint8Array(4 * 3 * 3).fill(180), description: 'Sayfa 1 | Ahmet' };
  const page2 = { width: 2, height: 2, rgb: new Uint8Array(2 * 2 * 3).fill(90), description: 'Sayfa 2 | Ayse' };
  const bytes = Exporters.encodeMultiPageTiff([page1, page2]);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  // Header "II" + 42 + first IFD offset 8
  assert.equal(bytes[0], 0x49);
  assert.equal(bytes[1], 0x49);
  assert.equal(view.getUint16(2, true), 42);
  const firstIfd = view.getUint32(4, true);
  assert.equal(firstIfd, 8);

  // Walk IFD chain and verify strictly ascending tags + 2 pages
  let offset = firstIfd;
  let pageCount = 0;
  while (offset !== 0) {
    const count = view.getUint16(offset, true);
    assert.ok(count >= 11, 'IFD must contain core baseline tags');
    let prevTag = -1;
    for (let i = 0; i < count; i++) {
      const tag = view.getUint16(offset + 2 + i * 12, true);
      assert.ok(tag > prevTag, 'TIFF tags must be in strictly ascending order');
      prevTag = tag;
    }
    offset = view.getUint32(offset + 2 + count * 12, true);
    pageCount++;
  }
  assert.equal(pageCount, 2);
});

test('encodePdfFromJpegPages produces valid PDF 1.4 with DCTDecode pages and xref', () => {
  const fakeJpeg = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0xff, 0xd9]);
  const pdfBytes = Exporters.encodePdfFromJpegPages([
    { widthPt: 595.28, heightPt: 841.89, imgWidth: 100, imgHeight: 140, jpegBytes: fakeJpeg },
    { widthPt: 595.28, heightPt: 841.89, imgWidth: 100, imgHeight: 140, jpegBytes: fakeJpeg },
  ]);
  const text = Buffer.from(pdfBytes).toString('latin1');
  assert.ok(text.startsWith('%PDF-1.4\n'));
  assert.ok(text.includes('/Count 2'));
  assert.ok(text.includes('/Filter /DCTDecode'));
  assert.ok(text.includes('xref\n0 9\n'));
  assert.ok(text.trim().endsWith('%%EOF'));
});

test('buildStandaloneHtmlAlbum embeds photos safely and escapes closing script tags', () => {
  const html = Exporters.buildStandaloneHtmlAlbum(
    [{ id: '1', title: 'Test </script> <b>Başlık</b>', dateTaken: '2026-08-01', personIds: ['p2'], dataUrl: 'data:image/jpeg;base64,AA==' }],
    samplePeople,
    { albumTitle: 'Ayşe Albümü' }
  );
  assert.ok(html.startsWith('<!DOCTYPE html>'));
  assert.ok(html.includes('Ayşe Albümü'));
  assert.ok(!html.includes('Test </script>'));
  assert.ok(html.includes('Test <\\/script>'));
});

test('encodeFamilyInvite and decodeFamilyInvite round-trip Turkish labels and extract from WhatsApp text', () => {
  const code = Filter.encodeFamilyInvite({
    driveUrl: 'https://script.google.com/macros/s/AKfycbTest12345/exec',
    drivePin: 'Erh_2027_Güçlü!',
    role: 'contributor',
    label: 'Yamaç Ailesi Anıları',
  });
  assert.ok(code.startsWith('ANIGALERI-1:'));

  const whatsappText = 'Merhaba! Aile galerimize katıl:\n\n' + code + '\n\nİyi seyirler!';
  const decoded = Filter.decodeFamilyInvite(whatsappText);
  assert.equal(decoded.ok, true);
  assert.equal(decoded.driveUrl, 'https://script.google.com/macros/s/AKfycbTest12345/exec');
  assert.equal(decoded.drivePin, 'Erh_2027_Güçlü!');
  assert.equal(decoded.role, 'contributor');
  assert.equal(decoded.label, 'Yamaç Ailesi Anıları');

  const bad = Filter.decodeFamilyInvite('rastgele metin');
  assert.equal(bad.ok, false);
});

test('getRoleCapabilities enforces admin, contributor, and viewer permissions accurately', () => {
  const admin = Filter.getRoleCapabilities('admin');
  assert.equal(admin.canAdd, true);
  assert.equal(admin.canEdit, true);
  assert.equal(admin.canDelete, true);
  assert.equal(admin.canManageInvite, true);

  const contrib = Filter.getRoleCapabilities('contributor');
  assert.equal(contrib.canAdd, true);
  assert.equal(contrib.canEdit, true);
  assert.equal(contrib.canDelete, false);
  assert.equal(contrib.canPushDrive, true);
  assert.equal(contrib.canManageInvite, false);

  const viewer = Filter.getRoleCapabilities('viewer');
  assert.equal(viewer.canAdd, false);
  assert.equal(viewer.canEdit, false);
  assert.equal(viewer.canDelete, false);
  assert.equal(viewer.canPushDrive, false);
  assert.equal(viewer.canManageInvite, false);
});

