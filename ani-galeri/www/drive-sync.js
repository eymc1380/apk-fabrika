/**
 * Anı Galeri — Google Drive Köprü İstemcisi (Apps Script) & Çift Yönlü Senkronizasyon
 */
(function (root) {
  'use strict';

  const pendingDriveReqs = new Map();

  // Native MainActivity callback handler
  root.__onNativeDriveResponse = function (reqId, jsonStr) {
    const entry = pendingDriveReqs.get(reqId);
    if (!entry) return;
    pendingDriveReqs.delete(reqId);
    try {
      const parsed = JSON.parse(jsonStr);
      entry.resolve(parsed);
    } catch (e) {
      entry.resolve({ ok: false, error: 'Drive yanıtı çözümlenemedi.' });
    }
  };

  function hasNativeProxy() {
    return typeof root.AndroidBridge !== 'undefined'
      && typeof root.AndroidBridge.driveRequestAsync === 'function';
  }

  /**
   * Google Apps Script Web App'e JSON payload gönderir.
   * APK içinde native HttpURLConnection (chunked buffer destekli) kullanır; tarayıcıda text/plain fetch fallback.
   */
  async function callBridge(scriptUrl, payload) {
    const url = String(scriptUrl || '').trim();
    if (!url || !url.startsWith('https://script.google.com/')) {
      return { ok: false, error: 'Geçerli bir https://script.google.com/... Web App URL girin.' };
    }
    const bodyStr = JSON.stringify(payload || {});

    if (hasNativeProxy()) {
      const reqId = 'drv_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
      const rawRes = await new Promise((resolve) => {
        pendingDriveReqs.set(reqId, { resolve });
        setTimeout(() => {
          if (pendingDriveReqs.has(reqId)) {
            pendingDriveReqs.delete(reqId);
            resolve({ ok: false, error: 'Drive isteği zaman aşımına uğradı.' });
          }
        }, 65000);

        // Büyük yüklemelerde (fotoğraf/müzik) binder limitini aşmamak için 200KB parçalarla gönder
        if (bodyStr.length > 180000 && typeof root.AndroidBridge.beginTextBuffer === 'function') {
          const token = root.AndroidBridge.beginTextBuffer();
          const CHUNK = 180000;
          for (let i = 0; i < bodyStr.length; i += CHUNK) {
            root.AndroidBridge.appendTextBuffer(token, bodyStr.slice(i, i + CHUNK));
          }
          root.AndroidBridge.driveRequestFromBufferAsync(reqId, url, 'POST', token);
        } else {
          root.AndroidBridge.driveRequestAsync(reqId, url, 'POST', bodyStr);
        }
      });

      if (!rawRes || !rawRes.ok) {
        return { ok: false, error: (rawRes && rawRes.error) || 'Drive isteği başarısız.' };
      }
      try {
        return JSON.parse(rawRes.body || '{}');
      } catch (e) {
        return { ok: false, error: 'Drive köprüsü geçerli JSON döndürmedi.' };
      }
    }

    // Tarayıcı fallback (text/plain CORS preflight tetiklemez)
    try {
      const resp = await fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'text/plain;charset=utf-8' },
        body: bodyStr,
        redirect: 'follow',
      });
      const text = await resp.text();
      if (text.trim().startsWith('<')) {
        return { ok: false, error: 'Apps Script yetki hatası: Dağıtım erişimini "Herkes" olarak ayarlayın.' };
      }
      return JSON.parse(text);
    } catch (err) {
      return { ok: false, error: 'Ağ hatası: ' + (err && err.message ? err.message : String(err)) };
    }
  }

  async function pingDrive(config) {
    return callBridge(config.scriptUrl, {
      pin: config.pin || '',
      action: 'ping',
    });
  }

  /**
   * Tam rol destekli Google Drive senkronizasyonu (Code.gs değişikliği gerektirmez):
   * - viewer (İzleyici): Yalnızca Drive'dan fotoğraf, kişi ve müzikleri çeker; Drive'a yazmaz/silmez.
   * - contributor (Katılımcı): Yeni fotoğraf/etiket/müzik yükler ve indirir; silme göndermez.
   * - admin (Yönetici): Tam çift yönlü senkronizasyon.
   */
  async function syncAll(config, state, storage, onProgress) {
    const report = (msg, pct) => {
      if (typeof onProgress === 'function') onProgress(msg, pct);
    };
    const caps = root.AniFilter.getRoleCapabilities(config.role || 'admin');

    report('Google Drive bağlantısı doğrulanıyor...', 5);
    const ping = await pingDrive(config);
    if (!ping.ok) return { ok: false, error: ping.error || 'Drive bağlantısı kurulamadı.' };

    let uploadedPhotos = 0;
    let downloadedPhotos = 0;
    let uploadedMusic = 0;
    let downloadedMusic = 0;

    // 1. Yalnızca yazma yetkisi olan roller (admin / contributor) yerel değişiklikleri yükler
    if (caps.canPushDrive) {
      const pendingPhotos = state.photos.filter((p) => !p.deleted && (p.syncStatus !== 'synced' || !p.driveFileId));
      for (let i = 0; i < pendingPhotos.length; i++) {
        const photo = pendingPhotos[i];
        const pct = 10 + Math.round(((i + 1) / Math.max(1, pendingPhotos.length)) * 35);
        report('Fotoğraf Drive\'a yükleniyor (' + (i + 1) + '/' + pendingPhotos.length + ')...', pct);

        const desc = root.AniFilter.buildDrivePhotoDescription(photo, state.people);
        const safeTitle = String(photo.title || 'ani').replace(/[^a-zA-Z0-9ğüşıöçĞÜŞİÖÇ _-]+/g, '_').slice(0, 48);
        const fileName = (photo.dateTaken || 'foto') + '_' + safeTitle + '.jpg';

        if (!photo.driveFileId && photo.dataUrl) {
          const up = await callBridge(config.scriptUrl, {
            pin: config.pin || '',
            action: 'upload_photo',
            fileName,
            mimeType: 'image/jpeg',
            description: desc,
            base64: photo.dataUrl,
          });
          if (!up.ok) return { ok: false, error: 'Fotoğraf yüklenemedi: ' + (up.error || '') };
          photo.driveFileId = up.driveFileId;
          photo.driveUrl = up.driveUrl || '';
          photo.syncStatus = 'synced';
          photo.updatedAt = Date.now();
          await storage.putItem('photos', photo);
          uploadedPhotos++;
        } else if (photo.driveFileId) {
          await callBridge(config.scriptUrl, {
            pin: config.pin || '',
            action: 'update_photo_meta',
            driveFileId: photo.driveFileId,
            fileName,
            description: desc,
          });
          photo.syncStatus = 'synced';
          await storage.putItem('photos', photo);
        }
      }

      // 1b. Silme yetkisi yalnızca admin rolünde Drive'a yansıtılır
      if (caps.canDelete) {
        const deletedWithDrive = state.photos.filter((p) => p.deleted && p.driveFileId && p.syncStatus !== 'synced');
        for (let i = 0; i < deletedWithDrive.length; i++) {
          const dp = deletedWithDrive[i];
          await callBridge(config.scriptUrl, {
            pin: config.pin || '',
            action: 'delete_file',
            driveFileId: dp.driveFileId,
          });
          dp.syncStatus = 'synced';
          await storage.putItem('photos', dp);
        }
      }

      // 1c. Bekleyen müzik dosyalarını Drive'a yükle
      const pendingMusic = state.music.filter((m) => !m.deleted && !m.driveFileId && m.dataUrl);
      for (let i = 0; i < pendingMusic.length; i++) {
        const mus = pendingMusic[i];
        report('Müzik yedekleniyor: ' + mus.name, 50);
        const up = await callBridge(config.scriptUrl, {
          pin: config.pin || '',
          action: 'upload_music',
          fileName: mus.fileName || (mus.name + '.mp3'),
          mimeType: mus.mimeType || 'audio/mpeg',
          base64: mus.dataUrl,
        });
        if (up.ok) {
          mus.driveFileId = up.driveFileId;
          mus.syncStatus = 'synced';
          await storage.putItem('music', mus);
          uploadedMusic++;
        }
      }
    }

    // 2. Uzak kataloğu çek
    report('Google Drive kataloğu kontrol ediliyor...', 58);
    const remoteRes = await callBridge(config.scriptUrl, {
      pin: config.pin || '',
      action: 'get_index',
    });
    if (!remoteRes.ok) {
      return { ok: false, error: 'Uzak katalog okunamadı: ' + (remoteRes.error || '') };
    }

    const remoteIndex = remoteRes.index || { version: 1, people: [], photos: [], music: [], updatedAt: 0 };

    // Viewer modunda uzak katalog esas alınır; admin/contributor modunda yerel + uzak birleştirilir
    let merged;
    if (!caps.canPushDrive) {
      merged = {
        version: 1,
        people: Array.isArray(remoteIndex.people) ? remoteIndex.people : [],
        photos: Array.isArray(remoteIndex.photos) ? remoteIndex.photos : [],
        music: Array.isArray(remoteIndex.music) ? remoteIndex.music : [],
        updatedAt: Number(remoteIndex.updatedAt || Date.now()),
      };
    } else {
      const localMetaIndex = {
        version: 1,
        updatedAt: Date.now(),
        people: state.people.map((p) => Object.assign({}, p)),
        photos: state.photos.map((p) => ({
          id: p.id,
          title: p.title,
          note: p.note,
          dateTaken: p.dateTaken,
          favorite: Boolean(p.favorite),
          personIds: p.personIds || [],
          pins: p.pins || [],
          width: p.width || 0,
          height: p.height || 0,
          driveFileId: p.driveFileId || '',
          driveUrl: p.driveUrl || '',
          deleted: caps.canDelete ? Boolean(p.deleted) : false,
          createdAt: p.createdAt || 0,
          updatedAt: p.updatedAt || 0,
        })),
        music: state.music.map((m) => ({
          id: m.id,
          name: m.name,
          fileName: m.fileName,
          mimeType: m.mimeType,
          sizeBytes: m.sizeBytes,
          driveFileId: m.driveFileId || '',
          deleted: caps.canDelete ? Boolean(m.deleted) : false,
          createdAt: m.createdAt || 0,
          updatedAt: m.updatedAt || 0,
        })),
      };
      merged = root.AniFilter.mergeGalleryIndices(localMetaIndex, remoteIndex);
    }

    // Kişileri kaydet
    for (let i = 0; i < merged.people.length; i++) {
      await storage.putItem('people', merged.people[i]);
    }

    // Yerelde görseli eksik uzak fotoğrafları indir
    const localPhotoMap = new Map(state.photos.map((p) => [p.id, p]));
    const toDownload = merged.photos.filter((mp) => {
      if (mp.deleted || !mp.driveFileId) return false;
      const loc = localPhotoMap.get(mp.id);
      return !loc || !loc.dataUrl;
    });

    for (let i = 0; i < toDownload.length; i++) {
      const mp = toDownload[i];
      const pct = 64 + Math.round(((i + 1) / Math.max(1, toDownload.length)) * 20);
      report('Drive\'dan yeni fotoğraf indiriliyor (' + (i + 1) + '/' + toDownload.length + ')...', pct);
      const dl = await callBridge(config.scriptUrl, {
        pin: config.pin || '',
        action: 'download_file',
        driveFileId: mp.driveFileId,
      });
      if (dl.ok && dl.base64) {
        const dataUrl = 'data:' + (dl.mimeType || 'image/jpeg') + ';base64,' + dl.base64;
        const thumbMeta = await storage.processDataUrlThumb(dataUrl);
        const fullPhoto = Object.assign({}, mp, {
          dataUrl,
          thumbDataUrl: thumbMeta.thumbDataUrl,
          width: mp.width || thumbMeta.width,
          height: mp.height || thumbMeta.height,
          syncStatus: 'synced',
        });
        await storage.putItem('photos', fullPhoto);
        localPhotoMap.set(fullPhoto.id, fullPhoto);
        downloadedPhotos++;
      }
    }

    // Meta verisi güncellenmiş fotoğrafları kaydet
    for (let i = 0; i < merged.photos.length; i++) {
      const mp = merged.photos[i];
      const loc = localPhotoMap.get(mp.id);
      if (loc) {
        const updated = Object.assign({}, loc, mp, {
          dataUrl: loc.dataUrl,
          thumbDataUrl: loc.thumbDataUrl,
          syncStatus: 'synced',
        });
        await storage.putItem('photos', updated);
      }
    }

    // Yerelde eksik olan ortak aile müziklerini de Drive'dan indir (mevcut download_file ile)
    const localMusicMap = new Map(state.music.map((m) => [m.id, m]));
    const musicToDownload = (merged.music || []).filter((mm) => {
      if (mm.deleted || !mm.driveFileId) return false;
      const loc = localMusicMap.get(mm.id);
      return !loc || !loc.dataUrl;
    });
    for (let i = 0; i < musicToDownload.length; i++) {
      const mm = musicToDownload[i];
      report('Ortak aile müziği indiriliyor: ' + (mm.name || 'Müzik'), 88);
      const mdl = await callBridge(config.scriptUrl, {
        pin: config.pin || '',
        action: 'download_file',
        driveFileId: mm.driveFileId,
      });
      if (mdl.ok && mdl.base64) {
        const fullMusic = Object.assign({}, mm, {
          dataUrl: 'data:' + (mdl.mimeType || mm.mimeType || 'audio/mpeg') + ';base64,' + mdl.base64,
          syncStatus: 'synced',
        });
        await storage.putItem('music', fullMusic);
        downloadedMusic++;
      }
    }

    // 3. Yalnızca yazma yetkisi olan roller birleşik kataloğu Drive'a kaydeder
    if (caps.canPushDrive) {
      report('Güncel galeri kataloğu Drive\'a kaydediliyor...', 94);
      const saveRes = await callBridge(config.scriptUrl, {
        pin: config.pin || '',
        action: 'save_index',
        index: merged,
      });
      if (!saveRes.ok) {
        return { ok: false, error: 'Katalog Drive\'a yazılamadı: ' + (saveRes.error || '') };
      }
    }

    report('Senkronizasyon tamamlandı!', 100);
    return {
      ok: true,
      uploadedPhotos,
      downloadedPhotos,
      uploadedMusic,
      downloadedMusic,
      folderUrl: ping.folderUrl || '',
      syncedAt: Date.now(),
    };
  }

  const APPS_SCRIPT_CODE = `// Anı Galeri — Google Drive Köprü Betiği (Code.gs)
var SECRET_PIN = "1234"; // İstediğiniz PIN ile değiştirin
var ROOT_FOLDER_NAME = "Anı Galeri";
var PHOTOS_FOLDER_NAME = "Fotoğraflar";
var MUSIC_FOLDER_NAME = "Müzikler";
var INDEX_FILE_NAME = "ani_galeri_index.json";

function doGet() {
  return jsonOut({ ok: true, app: "Anı Galeri Drive Köprüsü", version: "1.0.0" });
}

function doPost(e) {
  try {
    var req = JSON.parse((e && e.postData && e.postData.contents) ? e.postData.contents : "{}");
    if (String(req.pin || "") !== String(SECRET_PIN)) {
      return jsonOut({ ok: false, error: "Güvenlik anahtarı (PIN) hatalı." });
    }
    var action = String(req.action || "");
    var folders = ensureFolderTree();

    if (action === "ping") {
      return jsonOut({
        ok: true,
        folderName: folders.root.getName(),
        folderId: folders.root.getId(),
        folderUrl: folders.root.getUrl(),
        photoCount: countFiles(folders.photos),
        musicCount: countFiles(folders.music),
        serverTime: new Date().toISOString()
      });
    }
    if (action === "get_index") return jsonOut({ ok: true, index: readIndexJson(folders.root) });
    if (action === "save_index") { writeIndexJson(folders.root, req.index || {}); return jsonOut({ ok: true }); }
    if (action === "upload_photo") {
      var b64 = String(req.base64 || "");
      var c = b64.indexOf(","); if (c >= 0) b64 = b64.substring(c + 1);
      var blob = Utilities.newBlob(Utilities.base64Decode(b64), req.mimeType || "image/jpeg", sanitizeName(req.fileName || "foto.jpg"));
      var file = folders.photos.createFile(blob);
      if (req.description) file.setDescription(String(req.description));
      return jsonOut({ ok: true, driveFileId: file.getId(), fileName: file.getName(), driveUrl: file.getUrl() });
    }
    if (action === "update_photo_meta") {
      if (req.driveFileId) {
        var f = DriveApp.getFileById(req.driveFileId);
        if (req.description !== undefined) f.setDescription(String(req.description));
        if (req.fileName) f.setName(sanitizeName(req.fileName));
      }
      return jsonOut({ ok: true });
    }
    if (action === "download_file") {
      var df = DriveApp.getFileById(String(req.driveFileId || ""));
      var dblob = df.getBlob();
      return jsonOut({ ok: true, driveFileId: df.getId(), fileName: df.getName(), mimeType: dblob.getContentType() || "image/jpeg", base64: Utilities.base64Encode(dblob.getBytes()) });
    }
    if (action === "delete_file") {
      try { DriveApp.getFileById(String(req.driveFileId || "")).setTrashed(true); } catch (err) {}
      return jsonOut({ ok: true });
    }
    if (action === "upload_music") {
      var mb64 = String(req.base64 || "");
      var mc = mb64.indexOf(","); if (mc >= 0) mb64 = mb64.substring(mc + 1);
      var mFile = folders.music.createFile(Utilities.newBlob(Utilities.base64Decode(mb64), req.mimeType || "audio/mpeg", sanitizeName(req.fileName || "muzik.mp3")));
      return jsonOut({ ok: true, driveFileId: mFile.getId(), fileName: mFile.getName() });
    }
    return jsonOut({ ok: false, error: "Bilinmeyen işlem: " + action });
  } catch (err) {
    return jsonOut({ ok: false, error: String(err && err.message ? err.message : err) });
  }
}

function ensureFolderTree() {
  var root = getOrCreateFolder(DriveApp, ROOT_FOLDER_NAME);
  return { root: root, photos: getOrCreateFolder(root, PHOTOS_FOLDER_NAME), music: getOrCreateFolder(root, MUSIC_FOLDER_NAME) };
}
function getOrCreateFolder(parent, name) {
  var it = parent.getFoldersByName(name);
  return it.hasNext() ? it.next() : parent.createFolder(name);
}
function countFiles(folder) { var it = folder.getFiles(), n = 0; while (it.hasNext()) { it.next(); n++; } return n; }
function readIndexJson(rootFolder) {
  var it = rootFolder.getFilesByName(INDEX_FILE_NAME);
  if (!it.hasNext()) return { version: 1, people: [], photos: [], music: [], updatedAt: 0 };
  try { return JSON.parse(it.next().getBlob().getDataAsString("UTF-8")); } catch (e) { return { version: 1, people: [], photos: [], music: [], updatedAt: 0 }; }
}
function writeIndexJson(rootFolder, data) {
  var text = JSON.stringify(data, null, 2);
  var it = rootFolder.getFilesByName(INDEX_FILE_NAME);
  if (it.hasNext()) it.next().setContent(text); else rootFolder.createFile(INDEX_FILE_NAME, text, MimeType.PLAIN_TEXT);
}
function sanitizeName(name) { return String(name).replace(/[\\\\/:*?"<>|]+/g, "_").substring(0, 120); }
function jsonOut(obj) { return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON); }`;

  root.AniDrive = {
    callBridge,
    pingDrive,
    syncAll,
    APPS_SCRIPT_CODE,
  };
})(typeof self !== 'undefined' ? self : this);
