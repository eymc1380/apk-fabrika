/**
 * Anı Galeri — IndexedDB Çevrimdışı Depolama, Görsel İşleme ve Akıllı Yüz Avatarı
 */
(function (root) {
  'use strict';

  const DB_NAME = 'AniGaleriDB_v1';
  const DB_VERSION = 1;
  let dbPromise = null;

  function openDb() {
    if (dbPromise) return dbPromise;
    dbPromise = new Promise((resolve, reject) => {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = (ev) => {
        const db = ev.target.result;
        if (!db.objectStoreNames.contains('photos')) {
          db.createObjectStore('photos', { keyPath: 'id' });
        }
        if (!db.objectStoreNames.contains('people')) {
          db.createObjectStore('people', { keyPath: 'id' });
        }
        if (!db.objectStoreNames.contains('music')) {
          db.createObjectStore('music', { keyPath: 'id' });
        }
        if (!db.objectStoreNames.contains('settings')) {
          db.createObjectStore('settings', { keyPath: 'key' });
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
    return dbPromise;
  }

  function txStore(storeName, mode, fn) {
    return openDb().then((db) => new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, mode);
      const store = tx.objectStore(storeName);
      let result;
      try {
        result = fn(store);
      } catch (err) {
        reject(err);
        return;
      }
      if (result && typeof result.onsuccess !== 'undefined') {
        result.onsuccess = () => resolve(result.result);
        result.onerror = () => reject(result.error);
      } else {
        tx.oncomplete = () => resolve(result);
        tx.onerror = () => reject(tx.error);
      }
    }));
  }

  function getAll(storeName) {
    return txStore(storeName, 'readonly', (s) => s.getAll());
  }

  function putItem(storeName, item) {
    return txStore(storeName, 'readwrite', (s) => s.put(item));
  }

  function deleteItem(storeName, id) {
    return txStore(storeName, 'readwrite', (s) => s.delete(id));
  }

  function getSetting(key, fallback) {
    return txStore('settings', 'readonly', (s) => s.get(key))
      .then((row) => (row && row.value !== undefined ? row.value : fallback))
      .catch(() => fallback);
  }

  function setSetting(key, value) {
    return txStore('settings', 'readwrite', (s) => s.put({ key, value }));
  }

  function genId(prefix) {
    const rnd = Math.random().toString(36).slice(2, 8);
    return (prefix || 'id') + '_' + Date.now().toString(36) + '_' + rnd;
  }

  /**
   * Seçilen fotoğraf dosyasını optimize edilmiş ana JPEG + hızlı küçük önizlemeye dönüştürür.
   */
  function processImageFile(file, maxSide) {
    const limit = Number(maxSide || 1600);
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onerror = () => reject(new Error('Fotoğraf okunamadı.'));
      reader.onload = () => {
        const img = new Image();
        img.onerror = () => reject(new Error('Görsel biçimi desteklenmiyor.'));
        img.onload = () => {
          try {
            const origW = img.naturalWidth || img.width;
            const origH = img.naturalHeight || img.height;
            const scale = Math.min(1, limit / Math.max(origW, origH));
            const w = Math.max(1, Math.round(origW * scale));
            const h = Math.max(1, Math.round(origH * scale));

            const canvas = document.createElement('canvas');
            canvas.width = w;
            canvas.height = h;
            const ctx = canvas.getContext('2d');
            ctx.drawImage(img, 0, 0, w, h);
            const dataUrl = canvas.toDataURL('image/jpeg', 0.86);

            // Küçük önizleme (420px)
            const tScale = Math.min(1, 420 / Math.max(origW, origH));
            const tw = Math.max(1, Math.round(origW * tScale));
            const th = Math.max(1, Math.round(origH * tScale));
            const tCanvas = document.createElement('canvas');
            tCanvas.width = tw;
            tCanvas.height = th;
            tCanvas.getContext('2d').drawImage(img, 0, 0, tw, th);
            const thumbDataUrl = tCanvas.toDataURL('image/jpeg', 0.78);

            const dateStr = formatDateFromTimestamp(file.lastModified || Date.now());
            const baseTitle = String(file.name || 'Fotoğraf').replace(/\.[^.]+$/, '').replace(/[_-]+/g, ' ').trim();

            resolve({
              dataUrl,
              thumbDataUrl,
              width: w,
              height: h,
              dateTaken: dateStr,
              title: baseTitle || 'Anı Fotoğrafı',
              sizeBytes: Math.round((dataUrl.length * 3) / 4),
            });
          } catch (e) {
            reject(e);
          }
        };
        img.src = reader.result;
      };
      reader.readAsDataURL(file);
    });
  }

  function processDataUrlThumb(dataUrl) {
    return new Promise((resolve) => {
      const img = new Image();
      img.onload = () => {
        const w = img.naturalWidth || img.width;
        const h = img.naturalHeight || img.height;
        const tScale = Math.min(1, 420 / Math.max(w, h));
        const tw = Math.max(1, Math.round(w * tScale));
        const th = Math.max(1, Math.round(h * tScale));
        const c = document.createElement('canvas');
        c.width = tw;
        c.height = th;
        c.getContext('2d').drawImage(img, 0, 0, tw, th);
        resolve({ thumbDataUrl: c.toDataURL('image/jpeg', 0.78), width: w, height: h });
      };
      img.onerror = () => resolve({ thumbDataUrl: dataUrl, width: 0, height: 0 });
      img.src = dataUrl;
    });
  }

  /**
   * Fotoğrafı 90 derece saat yönünde döndürür.
   */
  function rotateDataUrl90(dataUrl) {
    return new Promise((resolve, reject) => {
      const img = new Image();
      img.onerror = () => reject(new Error('Döndürme başarısız.'));
      img.onload = () => {
        const c = document.createElement('canvas');
        c.width = img.naturalHeight;
        c.height = img.naturalWidth;
        const ctx = c.getContext('2d');
        ctx.translate(c.width / 2, c.height / 2);
        ctx.rotate(Math.PI / 2);
        ctx.drawImage(img, -img.naturalWidth / 2, -img.naturalHeight / 2);
        const rotated = c.toDataURL('image/jpeg', 0.88);
        processDataUrlThumb(rotated).then((meta) => {
          resolve({
            dataUrl: rotated,
            thumbDataUrl: meta.thumbDataUrl,
            width: c.width,
            height: c.height,
          });
        });
      };
      img.src = dataUrl;
    });
  }

  /**
   * Kişinin iğnelendiği (x, y) noktasına odaklanan akıllı kare yüz avatarı kırpar.
   */
  function cropFaceAvatar(dataUrl, pin) {
    return new Promise((resolve) => {
      if (!dataUrl) return resolve('');
      const img = new Image();
      img.onload = () => {
        const w = img.naturalWidth || img.width;
        const h = img.naturalHeight || img.height;
        const px = pin && typeof pin.x === 'number' ? pin.x * w : w * 0.5;
        const py = pin && typeof pin.y === 'number' ? pin.y * h : h * 0.4;
        const boxFactor = pin && pin.w ? Math.max(pin.w * w, pin.h * h) * 1.65 : Math.min(w, h) * 0.36;
        const cropSize = Math.max(80, Math.min(Math.min(w, h), Math.round(boxFactor)));

        let sx = Math.round(px - cropSize / 2);
        let sy = Math.round(py - cropSize / 2);
        sx = Math.max(0, Math.min(w - cropSize, sx));
        sy = Math.max(0, Math.min(h - cropSize, sy));

        const out = document.createElement('canvas');
        out.width = 200;
        out.height = 200;
        out.getContext('2d').drawImage(img, sx, sy, cropSize, cropSize, 0, 0, 200, 200);
        resolve(out.toDataURL('image/jpeg', 0.84));
      };
      img.onerror = () => resolve('');
      img.src = dataUrl;
    });
  }

  function readAudioFile(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onerror = () => reject(new Error('Müzik dosyası okunamadı.'));
      reader.onload = () => {
        resolve({
          id: genId('mus'),
          name: String(file.name || 'Müzik').replace(/\.[^.]+$/, ''),
          fileName: file.name || 'muzik.mp3',
          mimeType: file.type || 'audio/mpeg',
          sizeBytes: file.size || 0,
          dataUrl: reader.result,
          driveFileId: '',
          syncStatus: 'pending',
          createdAt: Date.now(),
          updatedAt: Date.now(),
        });
      };
      reader.readAsDataURL(file);
    });
  }

  function formatDateFromTimestamp(ms) {
    const d = new Date(ms || Date.now());
    const yyyy = d.getFullYear();
    const mm = String(d.getMonth() + 1).padStart(2, '0');
    const dd = String(d.getDate()).padStart(2, '0');
    return yyyy + '-' + mm + '-' + dd;
  }

  function formatBytes(bytes) {
    const b = Number(bytes || 0);
    if (b < 1024) return b + ' B';
    if (b < 1024 * 1024) return (b / 1024).toFixed(1) + ' KB';
    return (b / (1024 * 1024)).toFixed(2) + ' MB';
  }

  root.AniStorage = {
    openDb,
    getAll,
    putItem,
    deleteItem,
    getSetting,
    setSetting,
    genId,
    processImageFile,
    processDataUrlThumb,
    rotateDataUrl90,
    cropFaceAvatar,
    readAudioFile,
    formatDateFromTimestamp,
    formatBytes,
  };
})(typeof self !== 'undefined' ? self : this);
