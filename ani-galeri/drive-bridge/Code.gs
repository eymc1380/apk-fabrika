/**
 * Anı Galeri — Google Drive Köprü Betiği (Google Apps Script)
 *
 * Kurulum (1 Dakika):
 * 1) https://script.google.com adresine girin ve "Yeni Proje" oluşturun.
 * 2) Bu dosyanın tamamını kopyalayıp Code.gs içine yapıştırın.
 * 3) Aşağıdaki SECRET_PIN değerini kendi belirlediğiniz bir parola yapın.
 * 4) Sağ üstten "Dağıt (Deploy)" -> "Yeni dağıtım" -> Tür: "Web uygulaması"
 *    - Çalıştır: "Ben (kendi Google hesabınız)"
 *    - Erişimi olanlar: "Herkes (Anyone)"
 * 5) Çıkan "Web uygulaması URL'sini" ve PIN kodunu Anı Galeri > Drive sekmesine yapıştırın.
 */

var SECRET_PIN = "1234"; // <-- İstediğiniz güvenlik anahtarıyla değiştirin
var ROOT_FOLDER_NAME = "Anı Galeri";
var PHOTOS_FOLDER_NAME = "Fotoğraflar";
var MUSIC_FOLDER_NAME = "Müzikler";
var INDEX_FILE_NAME = "ani_galeri_index.json";

function doGet(e) {
  return jsonOut({
    ok: true,
    app: "Anı Galeri Drive Köprüsü",
    version: "1.0.0",
    hint: "Bu adresi Anı Galeri uygulamasındaki Drive ayarlarına yapıştırın."
  });
}

function doPost(e) {
  try {
    var raw = (e && e.postData && e.postData.contents) ? e.postData.contents : "{}";
    var req = JSON.parse(raw);

    if (String(req.pin || "") !== String(SECRET_PIN)) {
      return jsonOut({ ok: false, error: "Güvenlik anahtarı (PIN) hatalı." });
    }

    var action = String(req.action || "");
    var folders = ensureFolderTree();

    if (action === "ping") {
      var photoCount = countFiles(folders.photos);
      var musicCount = countFiles(folders.music);
      return jsonOut({
        ok: true,
        folderName: folders.root.getName(),
        folderId: folders.root.getId(),
        folderUrl: folders.root.getUrl(),
        photoCount: photoCount,
        musicCount: musicCount,
        serverTime: new Date().toISOString()
      });
    }

    if (action === "get_index") {
      var idxData = readIndexJson(folders.root);
      return jsonOut({ ok: true, index: idxData });
    }

    if (action === "save_index") {
      writeIndexJson(folders.root, req.index || {});
      return jsonOut({ ok: true, savedAt: new Date().toISOString() });
    }

    if (action === "upload_photo") {
      var b64 = String(req.base64 || "");
      var comma = b64.indexOf(",");
      if (comma >= 0) b64 = b64.substring(comma + 1);
      var bytes = Utilities.base64Decode(b64);
      var mimeType = req.mimeType || "image/jpeg";
      var fileName = sanitizeName(req.fileName || ("foto_" + Date.now() + ".jpg"));
      var blob = Utilities.newBlob(bytes, mimeType, fileName);

      var file;
      if (req.driveFileId) {
        try {
          file = DriveApp.getFileById(req.driveFileId);
          file.setName(fileName);
        } catch (err) {
          file = folders.photos.createFile(blob);
        }
      } else {
        file = folders.photos.createFile(blob);
      }
      if (req.description) {
        file.setDescription(String(req.description));
      }
      return jsonOut({
        ok: true,
        driveFileId: file.getId(),
        fileName: file.getName(),
        driveUrl: file.getUrl()
      });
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
      var targetId = String(req.driveFileId || "");
      if (!targetId) return jsonOut({ ok: false, error: "driveFileId eksik." });
      var df = DriveApp.getFileById(targetId);
      var dblob = df.getBlob();
      var db64 = Utilities.base64Encode(dblob.getBytes());
      return jsonOut({
        ok: true,
        driveFileId: targetId,
        fileName: df.getName(),
        mimeType: dblob.getContentType() || "image/jpeg",
        base64: db64
      });
    }

    if (action === "delete_file") {
      var delId = String(req.driveFileId || "");
      if (delId) {
        try {
          DriveApp.getFileById(delId).setTrashed(true);
        } catch (ignore) {}
      }
      return jsonOut({ ok: true });
    }

    if (action === "upload_music") {
      var mb64 = String(req.base64 || "");
      var mcomma = mb64.indexOf(",");
      if (mcomma >= 0) mb64 = mb64.substring(mcomma + 1);
      var mbytes = Utilities.base64Decode(mb64);
      var mMime = req.mimeType || "audio/mpeg";
      var mName = sanitizeName(req.fileName || ("muzik_" + Date.now() + ".mp3"));
      var mBlob = Utilities.newBlob(mbytes, mMime, mName);
      var mFile = folders.music.createFile(mBlob);
      return jsonOut({
        ok: true,
        driveFileId: mFile.getId(),
        fileName: mFile.getName()
      });
    }

    return jsonOut({ ok: false, error: "Bilinmeyen işlem: " + action });
  } catch (err) {
    return jsonOut({ ok: false, error: String(err && err.message ? err.message : err) });
  }
}

function ensureFolderTree() {
  var root = getOrCreateFolder(DriveApp, ROOT_FOLDER_NAME);
  var photos = getOrCreateFolder(root, PHOTOS_FOLDER_NAME);
  var music = getOrCreateFolder(root, MUSIC_FOLDER_NAME);
  return { root: root, photos: photos, music: music };
}

function getOrCreateFolder(parent, name) {
  var it = parent.getFoldersByName(name);
  if (it.hasNext()) return it.next();
  return parent.createFolder(name);
}

function countFiles(folder) {
  var it = folder.getFiles();
  var n = 0;
  while (it.hasNext()) {
    it.next();
    n++;
  }
  return n;
}

function readIndexJson(rootFolder) {
  var it = rootFolder.getFilesByName(INDEX_FILE_NAME);
  if (!it.hasNext()) {
    return { version: 1, people: [], photos: [], music: [], updatedAt: 0 };
  }
  var file = it.next();
  try {
    return JSON.parse(file.getBlob().getDataAsString("UTF-8"));
  } catch (err) {
    return { version: 1, people: [], photos: [], music: [], updatedAt: 0 };
  }
}

function writeIndexJson(rootFolder, data) {
  var text = JSON.stringify(data, null, 2);
  var it = rootFolder.getFilesByName(INDEX_FILE_NAME);
  if (it.hasNext()) {
    it.next().setContent(text);
  } else {
    rootFolder.createFile(INDEX_FILE_NAME, text, MimeType.PLAIN_TEXT);
  }
}

function sanitizeName(name) {
  return String(name).replace(/[\\/:*?"<>|]+/g, "_").substring(0, 120);
}

function jsonOut(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
