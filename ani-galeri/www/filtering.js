/**
 * Anı Galeri — Saf Filtreleme, Kişi Kesişim, İstatistik ve Senkron Birleştirme Motoru
 * Hem tarayıcıda (window.AniFilter) hem Node.js birim testlerinde (module.exports) çalışır.
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AniFilter = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  function normalizeText(str) {
    return String(str || '')
      .toLocaleLowerCase('tr-TR')
      .trim();
  }

  function getPhotoPersonIds(photo) {
    if (!photo) return [];
    const set = new Set();
    if (Array.isArray(photo.personIds)) {
      photo.personIds.forEach((id) => { if (id) set.add(String(id)); });
    }
    if (Array.isArray(photo.pins)) {
      photo.pins.forEach((pin) => { if (pin && pin.personId) set.add(String(pin.personId)); });
    }
    return Array.from(set);
  }

  /**
   * Fotoğrafları kapsamlı kriterlere göre filtreler ve sıralar.
   * @param {Array} photos
   * @param {Array} people
   * @param {Object} opts
   *   - mode: 'all' | 'solo' | 'group' | 'untagged' | 'favorites'
   *   - selectedPersonIds: string[]
   *   - personMatchMode: 'AND' | 'OR' (varsayılan 'AND' — kesişim filtresi)
   *   - query: string (başlık, not, tarih, kişi adı araması)
   *   - sortBy: 'newest' | 'oldest' | 'mostTagged' | 'title'
   */
  function filterPhotos(photos, people, opts) {
    const list = Array.isArray(photos) ? photos : [];
    const peopleMap = new Map();
    (Array.isArray(people) ? people : []).forEach((p) => {
      if (p && p.id) peopleMap.set(String(p.id), p);
    });

    const cfg = opts || {};
    const mode = cfg.mode || 'all';
    const selectedIds = Array.isArray(cfg.selectedPersonIds)
      ? cfg.selectedPersonIds.filter(Boolean).map(String)
      : [];
    const matchMode = cfg.personMatchMode === 'OR' ? 'OR' : 'AND';
    const q = normalizeText(cfg.query);
    const sortBy = cfg.sortBy || 'newest';

    const filtered = list.filter((photo) => {
      if (!photo || photo.deleted) return false;
      const pIds = getPhotoPersonIds(photo);

      if (mode === 'solo' && pIds.length !== 1) return false;
      if (mode === 'group' && pIds.length < 2) return false;
      if (mode === 'untagged' && pIds.length !== 0) return false;
      if (mode === 'favorites' && !photo.favorite) return false;

      if (selectedIds.length > 0) {
        if (matchMode === 'AND') {
          for (let i = 0; i < selectedIds.length; i++) {
            if (!pIds.includes(selectedIds[i])) return false;
          }
        } else {
          let any = false;
          for (let i = 0; i < selectedIds.length; i++) {
            if (pIds.includes(selectedIds[i])) {
              any = true;
              break;
            }
          }
          if (!any) return false;
        }
      }

      if (q) {
        const names = pIds
          .map((id) => {
            const p = peopleMap.get(id);
            return p ? p.name : '';
          })
          .join(' ');
        const haystack = normalizeText(
          [photo.title, photo.note, photo.dateTaken, photo.location, names].join(' ')
        );
        if (!haystack.includes(q)) return false;
      }

      return true;
    });

    filtered.sort((a, b) => {
      if (sortBy === 'oldest') {
        return getSortTimestamp(a) - getSortTimestamp(b);
      }
      if (sortBy === 'mostTagged') {
        const diff = getPhotoPersonIds(b).length - getPhotoPersonIds(a).length;
        if (diff !== 0) return diff;
        return getSortTimestamp(b) - getSortTimestamp(a);
      }
      if (sortBy === 'title') {
        return String(a.title || '').localeCompare(String(b.title || ''), 'tr-TR');
      }
      return getSortTimestamp(b) - getSortTimestamp(a);
    });

    return filtered;
  }

  function getSortTimestamp(photo) {
    if (!photo) return 0;
    if (photo.dateTaken) {
      const parsed = Date.parse(photo.dateTaken);
      if (!Number.isNaN(parsed)) return parsed;
    }
    return Number(photo.createdAt || 0);
  }

  /**
   * Her kişi için fotoğraf sayısı, tekil/toplu dağılımı ve en sık birlikte olduğu kişileri hesaplar.
   */
  function computePeopleStats(photos, people) {
    const activePhotos = (Array.isArray(photos) ? photos : []).filter((p) => p && !p.deleted);
    const statsMap = new Map();

    (Array.isArray(people) ? people : []).forEach((person) => {
      if (!person || !person.id) return;
      statsMap.set(String(person.id), {
        person,
        totalCount: 0,
        soloCount: 0,
        groupCount: 0,
        latestPhoto: null,
        coverPin: null,
        coStars: new Map(),
      });
    });

    activePhotos.forEach((photo) => {
      const pIds = getPhotoPersonIds(photo);
      const ts = getSortTimestamp(photo);
      pIds.forEach((pid) => {
        const entry = statsMap.get(pid);
        if (!entry) return;
        entry.totalCount += 1;
        if (pIds.length === 1) entry.soloCount += 1;
        else entry.groupCount += 1;

        if (!entry.latestPhoto || ts > getSortTimestamp(entry.latestPhoto)) {
          entry.latestPhoto = photo;
        }
        if (!entry.coverPin && Array.isArray(photo.pins)) {
          const pin = photo.pins.find((item) => item && String(item.personId) === pid);
          if (pin) {
            entry.coverPin = { photo, pin };
          }
        }

        pIds.forEach((otherId) => {
          if (otherId !== pid) {
            entry.coStars.set(otherId, (entry.coStars.get(otherId) || 0) + 1);
          }
        });
      });
    });

    return Array.from(statsMap.values())
      .map((entry) => {
        const coStarList = Array.from(entry.coStars.entries())
          .map(([otherId, count]) => ({
            personId: otherId,
            name: statsMap.has(otherId) ? statsMap.get(otherId).person.name : '',
            count,
          }))
          .filter((c) => c.name)
          .sort((a, b) => b.count - a.count)
          .slice(0, 6);

        return {
          person: entry.person,
          totalCount: entry.totalCount,
          soloCount: entry.soloCount,
          groupCount: entry.groupCount,
          latestPhoto: entry.latestPhoto,
          coverPin: entry.coverPin,
          coStars: coStarList,
        };
      })
      .sort((a, b) => {
        if (b.totalCount !== a.totalCount) return b.totalCount - a.totalCount;
        return String(a.person.name || '').localeCompare(String(b.person.name || ''), 'tr-TR');
      });
  }

  /**
   * Drive dosya açıklaması için okunabilir meta metin üretir.
   */
  function buildDrivePhotoDescription(photo, people) {
    const peopleMap = new Map();
    (Array.isArray(people) ? people : []).forEach((p) => {
      if (p && p.id) peopleMap.set(String(p.id), p.name);
    });
    const names = getPhotoPersonIds(photo)
      .map((id) => peopleMap.get(id))
      .filter(Boolean);
    const parts = [];
    if (names.length > 0) parts.push('Kişiler: ' + names.join(', '));
    if (photo.dateTaken) parts.push('Tarih: ' + photo.dateTaken);
    if (photo.title) parts.push('Başlık: ' + photo.title);
    if (photo.note) parts.push('Not: ' + photo.note);
    return parts.join(' | ') || 'Anı Galeri fotoğrafı';
  }

  /**
   * Yerel ve uzak (Drive) katalog indeksini son güncelleme zamanına göre birleştirir.
   */
  function mergeGalleryIndices(localIdx, remoteIdx) {
    const loc = localIdx || { people: [], photos: [], music: [] };
    const rem = remoteIdx || { people: [], photos: [], music: [] };

    const mergedPeople = mergeByUpdatedAt(loc.people || [], rem.people || []);
    const mergedPhotos = mergeByUpdatedAt(loc.photos || [], rem.photos || []);
    const mergedMusic = mergeByUpdatedAt(loc.music || [], rem.music || []);

    return {
      version: 1,
      people: mergedPeople,
      photos: mergedPhotos,
      music: mergedMusic,
      updatedAt: Math.max(Number(loc.updatedAt || 0), Number(rem.updatedAt || 0), Date.now()),
    };
  }

  function mergeByUpdatedAt(localArr, remoteArr) {
    const map = new Map();
    (Array.isArray(remoteArr) ? remoteArr : []).forEach((item) => {
      if (item && item.id) map.set(String(item.id), Object.assign({}, item));
    });
    (Array.isArray(localArr) ? localArr : []).forEach((item) => {
      if (!item || !item.id) return;
      const key = String(item.id);
      const existing = map.get(key);
      if (!existing) {
        map.set(key, Object.assign({}, item));
      } else {
        const locTs = Number(item.updatedAt || item.createdAt || 0);
        const remTs = Number(existing.updatedAt || existing.createdAt || 0);
        if (locTs >= remTs) {
          // Yerel daha yeniyse yerel üstün, fakat uzak driveFileId bilgisini koru
          const merged = Object.assign({}, existing, item);
          if (!merged.driveFileId && existing.driveFileId) {
            merged.driveFileId = existing.driveFileId;
          }
          map.set(key, merged);
        } else {
          // Uzak daha yeniyse uzak üstün, yerel driveFileId varsa koru
          const merged = Object.assign({}, item, existing);
          if (!merged.driveFileId && item.driveFileId) {
            merged.driveFileId = item.driveFileId;
          }
          map.set(key, merged);
        }
      }
    });
    return Array.from(map.values());
  }

  const INVITE_PREFIX = 'ANIGALERI-1:';
  const VALID_ROLES = ['admin', 'contributor', 'viewer'];

  function normalizeRole(role) {
    return VALID_ROLES.includes(role) ? role : 'admin';
  }

  function getRoleCapabilities(role) {
    const r = normalizeRole(role);
    return {
      role: r,
      canAdd: r === 'admin' || r === 'contributor',
      canEdit: r === 'admin' || r === 'contributor',
      canDelete: r === 'admin',
      canPushDrive: r === 'admin' || r === 'contributor',
      canManageInvite: r === 'admin',
      label: r === 'viewer' ? 'İzleyici (Salt Okunur)'
        : r === 'contributor' ? 'Aile Katılımcısı (Silemez)'
        : 'Yönetici (Tam Yetki)',
    };
  }

  function toBase64UrlUtf8(str) {
    const utf8 = unescape(encodeURIComponent(String(str || '')));
    let b64;
    if (typeof Buffer !== 'undefined') {
      b64 = Buffer.from(utf8, 'binary').toString('base64');
    } else {
      b64 = btoa(utf8);
    }
    return b64.replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '');
  }

  function fromBase64UrlUtf8(b64url) {
    let b64 = String(b64url || '').replace(/-/g, '+').replace(/_/g, '/');
    while (b64.length % 4 !== 0) b64 += '=';
    let bin;
    if (typeof Buffer !== 'undefined') {
      bin = Buffer.from(b64, 'base64').toString('binary');
    } else {
      bin = atob(b64);
    }
    return decodeURIComponent(escape(bin));
  }

  /**
   * Aile bireyleriyle tek tıkla paylaşılacak kompakt davet kodu üretir.
   * Code.gs değişikliği gerektirmez.
   */
  function encodeFamilyInvite(opts) {
    const cfg = opts || {};
    const url = String(cfg.driveUrl || '').trim();
    const pin = String(cfg.drivePin || '').trim();
    if (!url || !url.startsWith('https://script.google.com/')) {
      throw new Error('Geçerli bir Google Apps Script Web App URL girin.');
    }
    if (!pin) {
      throw new Error('Güvenlik anahtarı (PIN) boş olamaz.');
    }
    const payload = {
      v: 1,
      u: url,
      p: pin,
      r: normalizeRole(cfg.role || 'viewer'),
      l: String(cfg.label || 'Aile Galerisi').trim().slice(0, 40),
    };
    return INVITE_PREFIX + toBase64UrlUtf8(JSON.stringify(payload));
  }

  /**
   * Doğrudan davet kodunu veya WhatsApp mesajı içindeki ANIGALERI-1:... kodunu ayıklar ve çözer.
   */
  function decodeFamilyInvite(rawText) {
    const text = String(rawText || '').trim();
    const match = text.match(/ANIGALERI-1:([A-Za-z0-9\-_]+)/);
    if (!match) {
      return { ok: false, error: 'Geçerli bir Anı Galeri davet kodu bulunamadı.' };
    }
    try {
      const jsonStr = fromBase64UrlUtf8(match[1]);
      const data = JSON.parse(jsonStr);
      if (!data || typeof data.u !== 'string' || !data.u.startsWith('https://script.google.com/')) {
        return { ok: false, error: 'Davet kodundaki Drive bağlantısı geçersiz.' };
      }
      if (!data.p) {
        return { ok: false, error: 'Davet kodunda güvenlik anahtarı eksik.' };
      }
      return {
        ok: true,
        driveUrl: data.u.trim(),
        drivePin: String(data.p),
        role: normalizeRole(data.r || 'viewer'),
        label: String(data.l || 'Aile Galerisi').trim(),
      };
    } catch (err) {
      return { ok: false, error: 'Davet kodu bozuk veya eksik kopyalanmış.' };
    }
  }

  return {
    normalizeText,
    getPhotoPersonIds,
    filterPhotos,
    computePeopleStats,
    buildDrivePhotoDescription,
    mergeGalleryIndices,
    getSortTimestamp,
    normalizeRole,
    getRoleCapabilities,
    encodeFamilyInvite,
    decodeFamilyInvite,
  };
});
