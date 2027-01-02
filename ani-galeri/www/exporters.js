/**
 * Anı Galeri — Birleşik Çıktı Stüdyosu (Sıfır Harici Bağımlılık)
 * 1) Gerçek Çok Sayfalı TIFF 6.0 (Multi-Page TIFF, IFD zincirli + meta verili)
 * 2) Şablonlu PDF 1.4 Albüm (Kapak + 1'li / 2'li / 4'lü A4 / 16:9 Sunum, Türkçe tam destekli)
 * 3) Müzikli Video (Ken Burns + Crossfade + Web Audio müzik miksli WebM/MP4)
 * 4) Tek Dosya Etkileşimli HTML Albüm (Çevrimdışı kişi filtreli + müzikli slayt hediye dosyası)
 * 5) Yüksek Çözünürlüklü Kolaj Poster (PNG)
 *
 * Hem tarayıcıda (window.AniExporters) hem Node.js birim testlerinde (module.exports) çalışır.
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) {
    module.exports = factory();
  } else {
    root.AniExporters = factory();
  }
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  function encodeAsciiBytes(str) {
    const clean = String(str || '').replace(/[^\x20-\x7E]/g, (ch) => {
      const map = {
        'ğ': 'g', 'Ğ': 'G', 'ü': 'u', 'Ü': 'U', 'ş': 's', 'Ş': 'S',
        'ı': 'i', 'İ': 'I', 'ö': 'o', 'Ö': 'O', 'ç': 'c', 'Ç': 'C',
      };
      return map[ch] || ' ';
    });
    const out = new Uint8Array(clean.length + 1);
    for (let i = 0; i < clean.length; i++) out[i] = clean.charCodeAt(i) & 0x7f;
    out[clean.length] = 0; // null terminator
    return out;
  }

  function encodeUtf8Bytes(str) {
    if (typeof TextEncoder !== 'undefined') {
      return new TextEncoder().encode(String(str || ''));
    }
    const s = unescape(encodeURIComponent(String(str || '')));
    const out = new Uint8Array(s.length);
    for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
    return out;
  }

  function uint8ToBase64(bytes) {
    const chunkSize = 0x8000;
    const parts = [];
    for (let i = 0; i < bytes.length; i += chunkSize) {
      const sub = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
      parts.push(String.fromCharCode.apply(null, sub));
    }
    return btoa(parts.join(''));
  }

  function dataUrlToUint8(dataUrl) {
    const str = String(dataUrl || '');
    const comma = str.indexOf(',');
    const b64 = comma >= 0 ? str.slice(comma + 1) : str;
    const bin = atob(b64);
    const arr = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
    return arr;
  }

  function escapeHtml(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  // ===========================================================================
  // 1. GERÇEK ÇOK SAYFALI TIFF 6.0 ENCODER (Little-Endian, Uncompressed RGB)
  // ===========================================================================
  /**
   * @param {Array<{width:number, height:number, rgb:Uint8Array, description?:string}>} pages
   * @returns {Uint8Array}
   */
  function encodeMultiPageTiff(pages) {
    if (!Array.isArray(pages) || pages.length === 0) {
      throw new Error('TIFF için en az 1 sayfa gereklidir.');
    }

    const totalPages = pages.length;
    const pageLayouts = [];
    let cursor = 8; // 8-byte TIFF header

    for (let i = 0; i < totalPages; i++) {
      const p = pages[i];
      const w = p.width | 0;
      const h = p.height | 0;
      const expectedLen = w * h * 3;
      if (w <= 0 || h <= 0 || !p.rgb || p.rgb.length < expectedLen) {
        throw new Error('Geçersiz TIFF sayfa verisi (sayfa ' + (i + 1) + ').');
      }

      const descBytes = p.description ? encodeAsciiBytes(p.description) : null;
      const hasDesc = Boolean(descBytes && descBytes.length > 1);
      const numEntries = hasDesc ? 12 : 11;
      const ifdOffset = cursor;
      const ifdSize = 2 + numEntries * 12 + 4;
      cursor += ifdSize;

      // BitsPerSample (3 x uint16 = 6 bytes)
      const bpsOffset = cursor;
      cursor += 6;

      // ImageDescription (>4 bytes için ayrı alan)
      let descOffset = 0;
      if (hasDesc && descBytes.length > 4) {
        descOffset = cursor;
        cursor += descBytes.length;
        if (cursor % 2 !== 0) cursor += 1;
      }

      const stripOffset = cursor;
      cursor += expectedLen;
      if (cursor % 2 !== 0) cursor += 1;

      pageLayouts.push({
        w,
        h,
        rgb: p.rgb,
        stripByteCount: expectedLen,
        descBytes,
        hasDesc,
        numEntries,
        ifdOffset,
        bpsOffset,
        descOffset,
        stripOffset,
        nextIfdOffset: i < totalPages - 1 ? cursor : 0,
      });
    }

    const buffer = new ArrayBuffer(cursor);
    const bytes = new Uint8Array(buffer);
    const view = new DataView(buffer);

    // TIFF Header: "II", 42, first IFD offset = 8
    bytes[0] = 0x49;
    bytes[1] = 0x49;
    view.setUint16(2, 42, true);
    view.setUint32(4, 8, true);

    for (let i = 0; i < totalPages; i++) {
      const L = pageLayouts[i];
      let pos = L.ifdOffset;
      view.setUint16(pos, L.numEntries, true);
      pos += 2;

      const writeEntry = (tag, type, count, valueOrOffset) => {
        view.setUint16(pos, tag, true);
        view.setUint16(pos + 2, type, true);
        view.setUint32(pos + 4, count, true);
        view.setUint32(pos + 8, valueOrOffset >>> 0, true);
        pos += 12;
      };

      // Tag'ler kesinlikle artan sırayla yazılır (TIFF 6.0 kuralı)
      writeEntry(256, 4, 1, L.w);                         // ImageWidth
      writeEntry(257, 4, 1, L.h);                         // ImageLength
      writeEntry(258, 3, 3, L.bpsOffset);                 // BitsPerSample -> [8,8,8]
      writeEntry(259, 3, 1, 1);                           // Compression = Uncompressed
      writeEntry(262, 3, 1, 2);                           // Photometric = RGB
      if (L.hasDesc) {
        if (L.descBytes.length <= 4) {
          let packed = 0;
          for (let k = 0; k < L.descBytes.length; k++) {
            packed |= (L.descBytes[k] << (k * 8));
          }
          writeEntry(270, 2, L.descBytes.length, packed);
        } else {
          writeEntry(270, 2, L.descBytes.length, L.descOffset);
        }
      }
      writeEntry(273, 4, 1, L.stripOffset);               // StripOffsets
      writeEntry(277, 3, 1, 3);                           // SamplesPerPixel = 3
      writeEntry(278, 4, 1, L.h);                         // RowsPerStrip = height
      writeEntry(279, 4, 1, L.stripByteCount);            // StripByteCounts
      writeEntry(284, 3, 1, 1);                           // PlanarConfiguration = Chunky
      // PageNumber: 2 SHORT (pageIndex, totalPages) doğrudan 4 byte içine
      const pageNumPacked = (i & 0xffff) | ((totalPages & 0xffff) << 16);
      writeEntry(297, 3, 2, pageNumPacked);               // PageNumber

      // Next IFD Offset (son sayfada 0)
      view.setUint32(pos, L.nextIfdOffset, true);

      // BitsPerSample [8, 8, 8]
      view.setUint16(L.bpsOffset, 8, true);
      view.setUint16(L.bpsOffset + 2, 8, true);
      view.setUint16(L.bpsOffset + 4, 8, true);

      // ImageDescription
      if (L.hasDesc && L.descBytes.length > 4) {
        bytes.set(L.descBytes, L.descOffset);
      }

      // RGB piksel verisi
      bytes.set(L.rgb.subarray(0, L.stripByteCount), L.stripOffset);
    }

    return bytes;
  }

  // ===========================================================================
  // 2. GERÇEK PDF 1.4 ALBÜM ENCODER (DCTDecode JPEG Sayfa Akışları)
  // ===========================================================================
  /**
   * @param {Array<{widthPt:number, heightPt:number, imgWidth:number, imgHeight:number, jpegBytes:Uint8Array}>} pages
   * @returns {Uint8Array}
   */
  function encodePdfFromJpegPages(pages) {
    if (!Array.isArray(pages) || pages.length === 0) {
      throw new Error('PDF için en az 1 sayfa gereklidir.');
    }

    const chunks = [];
    let offset = 0;
    const pushBytes = (u8) => {
      chunks.push(u8);
      offset += u8.length;
    };
    const pushStr = (s) => pushBytes(encodeUtf8Bytes(s));

    // PDF Header + binary marker
    pushStr('%PDF-1.4\n');
    pushBytes(new Uint8Array([0x25, 0xE2, 0xE3, 0xCF, 0xD3, 0x0A]));

    const totalObjs = 2 + pages.length * 3;
    const xrefOffsets = new Array(totalObjs + 1).fill(0);

    // Obj 1: Catalog
    xrefOffsets[1] = offset;
    pushStr('1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n');

    // Obj 2: Pages
    const kids = [];
    for (let i = 0; i < pages.length; i++) {
      kids.push((3 + i * 3) + ' 0 R');
    }
    xrefOffsets[2] = offset;
    pushStr('2 0 obj\n<< /Type /Pages /Count ' + pages.length + ' /Kids [ ' + kids.join(' ') + ' ] >>\nendobj\n');

    for (let i = 0; i < pages.length; i++) {
      const p = pages[i];
      const pageObj = 3 + i * 3;
      const contentObj = pageObj + 1;
      const imgObj = pageObj + 2;

      const wPt = Number(p.widthPt || 595.28).toFixed(2);
      const hPt = Number(p.heightPt || 841.89).toFixed(2);

      // Page obj
      xrefOffsets[pageObj] = offset;
      pushStr(
        pageObj + ' 0 obj\n' +
        '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ' + wPt + ' ' + hPt + '] ' +
        '/Resources << /XObject << /Im0 ' + imgObj + ' 0 R >> >> ' +
        '/Contents ' + contentObj + ' 0 R >>\nendobj\n'
      );

      // Content stream
      const streamCmd = 'q\n' + wPt + ' 0 0 ' + hPt + ' 0 0 cm\n/Im0 Do\nQ\n';
      xrefOffsets[contentObj] = offset;
      pushStr(
        contentObj + ' 0 obj\n<< /Length ' + streamCmd.length + ' >>\nstream\n' +
        streamCmd + 'endstream\nendobj\n'
      );

      // Image XObject
      xrefOffsets[imgObj] = offset;
      pushStr(
        imgObj + ' 0 obj\n' +
        '<< /Type /XObject /Subtype /Image /Width ' + (p.imgWidth | 0) +
        ' /Height ' + (p.imgHeight | 0) +
        ' /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ' + p.jpegBytes.length + ' >>\n' +
        'stream\n'
      );
      pushBytes(p.jpegBytes);
      pushStr('\nendstream\nendobj\n');
    }

    const xrefStart = offset;
    pushStr('xref\n0 ' + (totalObjs + 1) + '\n');
    pushStr('0000000000 65535 f \n');
    for (let id = 1; id <= totalObjs; id++) {
      pushStr(String(xrefOffsets[id]).padStart(10, '0') + ' 00000 n \n');
    }
    pushStr(
      'trailer\n<< /Size ' + (totalObjs + 1) + ' /Root 1 0 R >>\n' +
      'startxref\n' + xrefStart + '\n%%EOF\n'
    );

    const finalBytes = new Uint8Array(offset);
    let pos = 0;
    for (let i = 0; i < chunks.length; i++) {
      finalBytes.set(chunks[i], pos);
      pos += chunks[i].length;
    }
    return finalBytes;
  }

  // ===========================================================================
  // YARDIMCI CANVAS ÇİZİMLERİ (Tarayıcı / Android WebView)
  // ===========================================================================
  function loadImage(src) {
    return new Promise((resolve, reject) => {
      const img = new Image();
      img.onload = () => resolve(img);
      img.onerror = () => reject(new Error('Görsel yüklenemedi.'));
      img.src = src;
    });
  }

  function drawImageContain(ctx, img, x, y, w, h, radius) {
    const iw = img.naturalWidth || img.width;
    const ih = img.naturalHeight || img.height;
    const scale = Math.min(w / iw, h / ih);
    const dw = iw * scale;
    const dh = ih * scale;
    const dx = x + (w - dw) / 2;
    const dy = y + (h - dh) / 2;

    ctx.save();
    if (radius > 0) {
      roundRectPath(ctx, dx, dy, dw, dh, radius);
      ctx.clip();
    }
    ctx.drawImage(img, dx, dy, dw, dh);
    ctx.restore();
    return { dx, dy, dw, dh };
  }

  function drawImageCover(ctx, img, x, y, w, h, radius) {
    const iw = img.naturalWidth || img.width;
    const ih = img.naturalHeight || img.height;
    const scale = Math.max(w / iw, h / ih);
    const sw = w / scale;
    const sh = h / scale;
    const sx = (iw - sw) / 2;
    const sy = (ih - sh) / 2;

    ctx.save();
    if (radius > 0) {
      roundRectPath(ctx, x, y, w, h, radius);
      ctx.clip();
    }
    ctx.drawImage(img, sx, sy, sw, sh, x, y, w, h);
    ctx.restore();
  }

  function roundRectPath(ctx, x, y, w, h, r) {
    const rad = Math.min(r, w / 2, h / 2);
    ctx.beginPath();
    ctx.moveTo(x + rad, y);
    ctx.arcTo(x + w, y, x + w, y + h, rad);
    ctx.arcTo(x + w, y + h, x, y + h, rad);
    ctx.arcTo(x, y + h, x, y, rad);
    ctx.arcTo(x, y, x + w, y, rad);
    ctx.closePath();
  }

  function getPeopleNamesForPhoto(photo, peopleMap) {
    const ids = new Set(photo.personIds || []);
    (photo.pins || []).forEach((pin) => { if (pin && pin.personId) ids.add(pin.personId); });
    return Array.from(ids).map((id) => peopleMap.get(id)).filter(Boolean);
  }

  // ===========================================================================
  // YÜKSEK SEVİYE ÇIKTI FONKSİYONLARI
  // ===========================================================================

  /**
   * Fotoğraflardan gerçek Çok Sayfalı TIFF (.tiff) üretir.
   */
  async function generateMultiPageTiff(photos, people, opts, onProgress) {
    const maxDim = Number((opts && opts.maxDim) || 1000);
    const stampCaption = Boolean(opts && opts.includeCaptions);
    const peopleMap = new Map((people || []).map((p) => [p.id, p.name]));
    const tiffPages = [];

    for (let i = 0; i < photos.length; i++) {
      if (onProgress) onProgress('TIFF sayfası işleniyor (' + (i + 1) + '/' + photos.length + ')...', Math.round(((i + 1) / photos.length) * 85));
      const photo = photos[i];
      const img = await loadImage(photo.dataUrl || photo.thumbDataUrl);
      const iw = img.naturalWidth || img.width;
      const ih = img.naturalHeight || img.height;
      const scale = Math.min(1, maxDim / Math.max(iw, ih));
      const w = Math.max(2, Math.round(iw * scale));
      const captionH = stampCaption ? 56 : 0;
      const h = Math.max(2, Math.round(ih * scale)) + captionH;

      const canvas = document.createElement('canvas');
      canvas.width = w;
      canvas.height = h;
      const ctx = canvas.getContext('2d');
      ctx.fillStyle = '#0f131d';
      ctx.fillRect(0, 0, w, h);
      ctx.drawImage(img, 0, 0, w, h - captionH);

      const names = getPeopleNamesForPhoto(photo, peopleMap);
      if (stampCaption) {
        ctx.fillStyle = '#111827';
        ctx.fillRect(0, h - captionH, w, captionH);
        ctx.fillStyle = '#fbbf24';
        ctx.font = 'bold 20px sans-serif';
        const line1 = (photo.title || 'Anı') + (photo.dateTaken ? ' • ' + photo.dateTaken : '');
        ctx.fillText(line1.slice(0, 64), 16, h - 30);
        if (names.length > 0) {
          ctx.fillStyle = '#e5e7eb';
          ctx.font = '16px sans-serif';
          ctx.fillText('Kişiler: ' + names.join(', ').slice(0, 72), 16, h - 10);
        }
      }

      const rgba = ctx.getImageData(0, 0, w, h).data;
      const rgb = new Uint8Array(w * h * 3);
      for (let p = 0, q = 0; p < rgba.length; p += 4, q += 3) {
        rgb[q] = rgba[p];
        rgb[q + 1] = rgba[p + 1];
        rgb[q + 2] = rgba[p + 2];
      }

      const desc = [
        photo.title || 'Ani Galeri',
        names.length ? 'Kisiler: ' + names.join(', ') : '',
        photo.dateTaken ? 'Tarih: ' + photo.dateTaken : '',
      ].filter(Boolean).join(' | ');

      tiffPages.push({ width: w, height: h, rgb, description: desc });
    }

    if (onProgress) onProgress('Çok sayfalı TIFF paketi birleştiriliyor...', 94);
    return encodeMultiPageTiff(tiffPages);
  }

  /**
   * Şablonlu PDF Albüm (.pdf) üretir.
   * template: 'single' | 'grid2' | 'grid4' | 'slide169'
   */
  async function generatePdfAlbum(photos, people, opts, onProgress) {
    const cfg = opts || {};
    const template = cfg.template || 'single';
    const albumTitle = cfg.albumTitle || 'Anı Galeri Albümü';
    const includeCover = cfg.includeCover !== false;
    const peopleMap = new Map((people || []).map((p) => [p.id, p.name]));

    const isWide = template === 'slide169';
    const pageW = isWide ? 1600 : 1240;
    const pageH = isWide ? 900 : 1754;
    const widthPt = isWide ? 841.89 : 595.28;
    const heightPt = isWide ? 473.56 : 841.89;

    const pdfPages = [];

    // Kapak sayfası
    if (includeCover) {
      if (onProgress) onProgress('PDF kapak sayfası hazırlanıyor...', 8);
      const canvas = document.createElement('canvas');
      canvas.width = pageW;
      canvas.height = pageH;
      const ctx = canvas.getContext('2d');

      const grad = ctx.createLinearGradient(0, 0, pageW, pageH);
      grad.addColorStop(0, '#090d16');
      grad.addColorStop(1, '#1a2235');
      ctx.fillStyle = grad;
      ctx.fillRect(0, 0, pageW, pageH);

      // Altın çerçeve çizgisi
      ctx.strokeStyle = 'rgba(245, 158, 11, 0.45)';
      ctx.lineWidth = 4;
      ctx.strokeRect(48, 48, pageW - 96, pageH - 96);

      ctx.fillStyle = '#f59e0b';
      ctx.font = 'bold 28px sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('ANI GALERİ — ÖZEL FOTOĞRAF ALBÜMÜ', pageW / 2, isWide ? 120 : 180);

      ctx.fillStyle = '#ffffff';
      ctx.font = 'bold ' + (isWide ? 56 : 68) + 'px sans-serif';
      ctx.fillText(albumTitle.slice(0, 34), pageW / 2, isWide ? 200 : 275);

      const dates = photos.map((p) => p.dateTaken).filter(Boolean).sort();
      const dateRange = dates.length >= 2
        ? dates[0] + ' — ' + dates[dates.length - 1]
        : (dates[0] || new Date().toISOString().slice(0, 10));

      ctx.fillStyle = '#94a3b8';
      ctx.font = '28px sans-serif';
      ctx.fillText(photos.length + ' Fotoğraf  •  ' + dateRange, pageW / 2, isWide ? 255 : 340);

      // Kapak kolajı (en fazla 4 fotoğraf)
      const previewList = photos.slice(0, 4);
      const loaded = [];
      for (let k = 0; k < previewList.length; k++) {
        try {
          loaded.push(await loadImage(previewList[k].dataUrl || previewList[k].thumbDataUrl));
        } catch (_) {}
      }

      if (loaded.length > 0) {
        const boxX = isWide ? 220 : 130;
        const boxY = isWide ? 310 : 440;
        const boxW = pageW - boxX * 2;
        const boxH = isWide ? 470 : 960;
        const gap = 22;

        if (loaded.length === 1) {
          drawImageCover(ctx, loaded[0], boxX, boxY, boxW, boxH, 24);
        } else if (loaded.length === 2) {
          const cw = (boxW - gap) / 2;
          drawImageCover(ctx, loaded[0], boxX, boxY, cw, boxH, 20);
          drawImageCover(ctx, loaded[1], boxX + cw + gap, boxY, cw, boxH, 20);
        } else {
          const cw = (boxW - gap) / 2;
          const ch = (boxH - gap) / 2;
          loaded.forEach((im, idx) => {
            const col = idx % 2;
            const row = Math.floor(idx / 2);
            drawImageCover(ctx, im, boxX + col * (cw + gap), boxY + row * (ch + gap), cw, ch, 18);
          });
        }
      }

      ctx.fillStyle = '#64748b';
      ctx.font = '22px sans-serif';
      ctx.fillText('Anı Galeri ile oluşturuldu', pageW / 2, pageH - 80);

      const jpeg = dataUrlToUint8(canvas.toDataURL('image/jpeg', 0.88));
      pdfPages.push({ widthPt, heightPt, imgWidth: pageW, imgHeight: pageH, jpegBytes: jpeg });
    }

    const perPage = template === 'grid4' ? 4 : template === 'grid2' ? 2 : 1;
    const totalContentPages = Math.ceil(photos.length / perPage);

    for (let pageIdx = 0; pageIdx < totalContentPages; pageIdx++) {
      const pct = 12 + Math.round(((pageIdx + 1) / totalContentPages) * 80);
      if (onProgress) onProgress('PDF sayfası oluşturuluyor (' + (pageIdx + 1) + '/' + totalContentPages + ')...', pct);

      const slice = photos.slice(pageIdx * perPage, (pageIdx + 1) * perPage);
      const canvas = document.createElement('canvas');
      canvas.width = pageW;
      canvas.height = pageH;
      const ctx = canvas.getContext('2d');

      ctx.fillStyle = isWide ? '#0b0f19' : '#f8fafc';
      ctx.fillRect(0, 0, pageW, pageH);

      // Üst başlık şeridi
      ctx.fillStyle = isWide ? '#94a3b8' : '#475569';
      ctx.font = 'bold 22px sans-serif';
      ctx.textAlign = 'left';
      ctx.fillText(albumTitle.slice(0, 48), 64, 58);
      ctx.textAlign = 'right';
      ctx.fillText('Sayfa ' + (pageIdx + 1) + ' / ' + totalContentPages, pageW - 64, 58);
      ctx.textAlign = 'left';

      const padX = 64;
      const topY = 92;
      const bottomMargin = 68;
      const availW = pageW - padX * 2;
      const availH = pageH - topY - bottomMargin;

      for (let j = 0; j < slice.length; j++) {
        const photo = slice[j];
        const img = await loadImage(photo.dataUrl || photo.thumbDataUrl);
        const names = getPeopleNamesForPhoto(photo, peopleMap);

        let rx = padX, ry = topY, rw = availW, rh = availH;
        if (perPage === 2) {
          const gap = 36;
          rh = (availH - gap) / 2;
          ry = topY + j * (rh + gap);
        } else if (perPage === 4) {
          const gap = 30;
          rw = (availW - gap) / 2;
          rh = (availH - gap) / 2;
          const col = j % 2;
          const row = Math.floor(j / 2);
          rx = padX + col * (rw + gap);
          ry = topY + row * (rh + gap);
        }

        // Kart arka planı
        ctx.fillStyle = isWide ? '#131a29' : '#ffffff';
        roundRectPath(ctx, rx, ry, rw, rh, 18);
        ctx.fill();
        ctx.strokeStyle = isWide ? 'rgba(255,255,255,0.08)' : '#e2e8f0';
        ctx.lineWidth = 2;
        ctx.stroke();

        const captionAreaH = perPage === 4 ? 92 : 112;
        const innerPad = 18;
        drawImageContain(
          ctx,
          img,
          rx + innerPad,
          ry + innerPad,
          rw - innerPad * 2,
          rh - captionAreaH - innerPad * 2,
          12
        );

        // Alt bilgi (başlık, tarih, etiketlenen kişiler)
        const textY = ry + rh - captionAreaH + 28;
        ctx.fillStyle = isWide ? '#f8fafc' : '#0f172a';
        ctx.font = 'bold ' + (perPage === 4 ? 22 : 28) + 'px sans-serif';
        const titleLine = (photo.title || 'Anı Fotoğrafı') + (photo.dateTaken ? '  •  ' + photo.dateTaken : '');
        ctx.fillText(titleLine.slice(0, perPage === 4 ? 38 : 62), rx + 22, textY);

        ctx.fillStyle = isWide ? '#fbbf24' : '#b45309';
        ctx.font = 'bold ' + (perPage === 4 ? 19 : 23) + 'px sans-serif';
        const peopleText = names.length > 0 ? 'Kişiler: ' + names.join(', ') : 'Etiketlenmemiş';
        ctx.fillText(peopleText.slice(0, perPage === 4 ? 42 : 76), rx + 22, textY + (perPage === 4 ? 28 : 36));

        if (photo.note) {
          ctx.fillStyle = isWide ? '#94a3b8' : '#64748b';
          ctx.font = (perPage === 4 ? 16 : 20) + 'px sans-serif';
          ctx.fillText(String(photo.note).slice(0, perPage === 4 ? 48 : 88), rx + 22, textY + (perPage === 4 ? 52 : 68));
        }
      }

      const jpeg = dataUrlToUint8(canvas.toDataURL('image/jpeg', 0.87));
      pdfPages.push({ widthPt, heightPt, imgWidth: pageW, imgHeight: pageH, jpegBytes: jpeg });
    }

    if (onProgress) onProgress('PDF belgesi paketleniyor...', 95);
    return encodePdfFromJpegPages(pdfPages);
  }

  // ===========================================================================
  // 3. TEK DOSYA ETKİLEŞİMLİ HTML ALBÜM (.html)
  // ===========================================================================
  function buildStandaloneHtmlAlbum(photos, people, opts) {
    const cfg = opts || {};
    const title = cfg.albumTitle || 'Anı Galeri Albümü';
    const peopleMap = new Map((people || []).map((p) => [p.id, p.name]));

    const exportedPhotos = (photos || []).map((p) => {
      const names = getPeopleNamesForPhoto(p, peopleMap);
      return {
        id: p.id,
        title: p.title || 'Anı Fotoğrafı',
        note: p.note || '',
        dateTaken: p.dateTaken || '',
        people: names,
        src: p.dataUrl || p.thumbDataUrl || '',
      };
    });

    const uniquePeople = Array.from(
      new Set(exportedPhotos.reduce((acc, item) => acc.concat(item.people), []))
    ).sort((a, b) => a.localeCompare(b, 'tr-TR'));

    // Script içi güvenli JSON gömme
    const safeJson = JSON.stringify({ title, people: uniquePeople, photos: exportedPhotos })
      .replace(/<\//g, '<\\/');

    return `<!DOCTYPE html>
<html lang="tr">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>${escapeHtml(title)} — Anı Galeri</title>
<style>
*{box-sizing:border-box;margin:0;padding:0}
body{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;background:#090c14;color:#f8fafc;min-height:100vh;padding-bottom:60px}
header{position:sticky;top:0;z-index:20;background:rgba(9,12,20,.92);backdrop-filter:blur(12px);border-bottom:1px solid rgba(255,255,255,.08);padding:16px 20px;display:flex;flex-wrap:wrap;gap:12px;align-items:center;justify-content:space-between}
h1{font-size:20px;color:#fbbf24}
.sub{font-size:12px;color:#94a3b8}
.btn{background:#f59e0b;color:#090c14;border:none;border-radius:10px;padding:10px 14px;font-weight:700;cursor:pointer;font-size:13px}
.btn.sec{background:#1e293b;color:#f8fafc}
.chips{display:flex;flex-wrap:wrap;gap:8px;padding:14px 20px}
.chip{background:#141b2d;color:#cbd5e1;border:1px solid rgba(255,255,255,.1);border-radius:999px;padding:7px 14px;font-size:13px;cursor:pointer}
.chip.active{background:#f59e0b;color:#090c14;border-color:#f59e0b;font-weight:700}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(220px,1fr));gap:14px;padding:0 20px}
.card{background:#121826;border:1px solid rgba(255,255,255,.08);border-radius:14px;overflow:hidden;cursor:pointer;transition:transform .2s}
.card:hover{transform:translateY(-2px)}
.card img{width:100%;aspect-ratio:4/3;object-fit:cover;display:block}
.meta{padding:10px 12px}
.meta h3{font-size:14px;margin-bottom:4px}
.meta .dt{font-size:11px;color:#94a3b8}
.tags{display:flex;flex-wrap:wrap;gap:4px;margin-top:6px}
.tag{background:rgba(245,158,11,.16);color:#fbbf24;padding:2px 8px;border-radius:999px;font-size:11px}
.player{position:fixed;inset:0;background:#000;z-index:100;display:none;flex-direction:column;align-items:center;justify-content:center}
.player.open{display:flex}
.player img{max-width:96vw;max-height:80vh;object-fit:contain;border-radius:8px;transition:transform 5s ease}
.player.playing img{transform:scale(1.06)}
.pcap{position:absolute;bottom:76px;left:20px;right:20px;text-align:center;background:rgba(0,0,0,.6);padding:10px 16px;border-radius:12px}
.pbar{position:absolute;bottom:16px;display:flex;gap:10px}
</style>
</head>
<body>
<header>
  <div><h1>${escapeHtml(title)}</h1><div class="sub" id="summary"></div></div>
  <div style="display:flex;gap:8px">
    <button class="btn" onclick="openShow(true)">Müzikli Gösteri</button>
    <button class="btn sec" onclick="openShow(false)">Slayt</button>
  </div>
</header>
<div class="chips" id="chips"></div>
<div class="grid" id="grid"></div>
<div class="player" id="player">
  <img id="pimg" src="" alt="">
  <div class="pcap" id="pcap"></div>
  <div class="pbar">
    <button class="btn sec" onclick="step(-1)">Önceki</button>
    <button class="btn" id="toggleBtn" onclick="togglePlay()">Duraklat</button>
    <button class="btn sec" onclick="step(1)">Sonraki</button>
    <button class="btn sec" onclick="closeShow()">Kapat</button>
  </div>
</div>
<script>
const DATA = ${safeJson};
let activePerson = "";
let list = DATA.photos.slice();
let idx = 0, timer = null, audioCtx = null, audioTimer = null, playing = false;

function render() {
  list = activePerson ? DATA.photos.filter(p => p.people.includes(activePerson)) : DATA.photos.slice();
  document.getElementById("summary").textContent = list.length + " fotoğraf • Çevrimdışı Anı Albümü";
  const chips = document.getElementById("chips");
  chips.innerHTML = "";
  const allBtn = document.createElement("button");
  allBtn.className = "chip" + (!activePerson ? " active" : "");
  allBtn.textContent = "Tümü (" + DATA.photos.length + ")";
  allBtn.onclick = () => { activePerson = ""; render(); };
  chips.appendChild(allBtn);
  DATA.people.forEach(name => {
    const b = document.createElement("button");
    b.className = "chip" + (activePerson === name ? " active" : "");
    b.textContent = name;
    b.onclick = () => { activePerson = name; render(); };
    chips.appendChild(b);
  });
  const grid = document.getElementById("grid");
  grid.innerHTML = "";
  list.forEach((p, i) => {
    const c = document.createElement("div");
    c.className = "card";
    c.onclick = () => { idx = i; openShow(false, i); };
    c.innerHTML = '<img src="' + p.src + '"><div class="meta"><h3>' + esc(p.title) + '</h3><div class="dt">' + esc(p.dateTaken) + '</div><div class="tags">' + p.people.map(n => '<span class="tag">' + esc(n) + '</span>').join('') + '</div></div>';
    grid.appendChild(c);
  });
}
function esc(s){return String(s||"").replace(/[&<>"']/g,m=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[m]));}
function showSlide(){
  if(!list.length) return;
  idx = (idx + list.length) % list.length;
  const p = list[idx];
  const img = document.getElementById("pimg");
  img.src = p.src;
  document.getElementById("pcap").innerHTML = '<strong>' + esc(p.title) + '</strong>' + (p.dateTaken ? ' • ' + esc(p.dateTaken) : '') + (p.people.length ? '<br><span style="color:#fbbf24">' + esc(p.people.join(', ')) + '</span>' : '');
}
function startMusic(){
  stopMusic();
  const AC = window.AudioContext || window.webkitAudioContext;
  if(!AC) return;
  audioCtx = new AC();
  const chords = [[261.63,329.63,392],[220,261.63,329.63],[174.61,220,261.63],[196,246.94,293.66]];
  let s = 0;
  const tick = () => {
    if(!audioCtx) return;
    const now = audioCtx.currentTime;
    chords[s % chords.length].forEach((f,k)=>{
      const o = audioCtx.createOscillator(), g = audioCtx.createGain();
      o.type = "triangle"; o.frequency.value = f;
      g.gain.setValueAtTime(0.0001, now + k*0.04);
      g.gain.exponentialRampToValueAtTime(0.06, now + k*0.04 + 0.08);
      g.gain.exponentialRampToValueAtTime(0.0001, now + 1.7);
      o.connect(g); g.connect(audioCtx.destination);
      o.start(now + k*0.04); o.stop(now + 1.8);
    });
    s++;
  };
  tick();
  audioTimer = setInterval(tick, 1700);
}
function stopMusic(){
  if(audioTimer){clearInterval(audioTimer);audioTimer=null;}
  if(audioCtx){try{audioCtx.close();}catch(e){}audioCtx=null;}
}
function openShow(withMusic, startIndex){
  if(!list.length) return;
  if(typeof startIndex === "number") idx = startIndex; else idx = 0;
  document.getElementById("player").classList.add("open");
  showSlide();
  playing = true;
  document.getElementById("player").classList.add("playing");
  document.getElementById("toggleBtn").textContent = "Duraklat";
  clearInterval(timer);
  timer = setInterval(()=>{ idx++; showSlide(); }, 4500);
  if(withMusic) startMusic();
}
function togglePlay(){
  playing = !playing;
  document.getElementById("toggleBtn").textContent = playing ? "Duraklat" : "Devam Et";
  if(playing){ timer = setInterval(()=>{ idx++; showSlide(); }, 4500); }
  else { clearInterval(timer); }
}
function step(d){ idx += d; showSlide(); }
function closeShow(){
  clearInterval(timer); stopMusic();
  document.getElementById("player").classList.remove("open","playing");
}
render();
</script>
</body>
</html>`;
  }

  // ===========================================================================
  // 4. YÜKSEK ÇÖZÜNÜRLÜKLÜ KOLAJ POSTER (PNG)
  // ===========================================================================
  async function generateCollagePoster(photos, people, opts, onProgress) {
    const cfg = opts || {};
    const title = cfg.albumTitle || 'Anı Kolajı';
    const picked = photos.slice(0, 16);
    if (picked.length === 0) throw new Error('Kolaj için fotoğraf yok.');

    const W = 1800;
    const H = 2200;
    const canvas = document.createElement('canvas');
    canvas.width = W;
    canvas.height = H;
    const ctx = canvas.getContext('2d');

    const grad = ctx.createLinearGradient(0, 0, W, H);
    grad.addColorStop(0, '#0b101c');
    grad.addColorStop(1, '#1a2338');
    ctx.fillStyle = grad;
    ctx.fillRect(0, 0, W, H);

    // Üst başlık
    ctx.fillStyle = '#fbbf24';
    ctx.font = 'bold 28px sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('ANI GALERİ HATIRA POSTERİ', W / 2, 86);

    ctx.fillStyle = '#ffffff';
    ctx.font = 'bold 62px sans-serif';
    ctx.fillText(title.slice(0, 32), W / 2, 164);

    const dates = picked.map((p) => p.dateTaken).filter(Boolean).sort();
    const sub = picked.length + ' Fotoğraf' + (dates.length ? ' • ' + dates[0] + (dates.length > 1 ? ' – ' + dates[dates.length - 1] : '') : '');
    ctx.fillStyle = '#94a3b8';
    ctx.font = '26px sans-serif';
    ctx.fillText(sub, W / 2, 214);

    const cols = picked.length <= 2 ? picked.length : picked.length <= 4 ? 2 : picked.length <= 9 ? 3 : 4;
    const rows = Math.ceil(picked.length / cols);
    const pad = 64;
    const gap = 24;
    const startY = 264;
    const gridW = W - pad * 2;
    const gridH = H - startY - 108;
    const cellW = (gridW - gap * (cols - 1)) / cols;
    const cellH = (gridH - gap * (rows - 1)) / rows;

    for (let i = 0; i < picked.length; i++) {
      if (onProgress) onProgress('Poster karesi çiziliyor (' + (i + 1) + '/' + picked.length + ')...', Math.round(((i + 1) / picked.length) * 90));
      const img = await loadImage(picked[i].dataUrl || picked[i].thumbDataUrl);
      const c = i % cols;
      const r = Math.floor(i / cols);
      const x = pad + c * (cellW + gap);
      const y = startY + r * (cellH + gap);

      // Polaroid çerçevesi
      ctx.fillStyle = '#111827';
      roundRectPath(ctx, x, y, cellW, cellH, 20);
      ctx.fill();
      ctx.strokeStyle = 'rgba(245,158,11,0.35)';
      ctx.lineWidth = 3;
      ctx.stroke();

      drawImageCover(ctx, img, x + 10, y + 10, cellW - 20, cellH - 20, 14);
    }

    ctx.fillStyle = '#64748b';
    ctx.font = '24px sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText('Anı Galeri', W / 2, H - 44);

    if (onProgress) onProgress('PNG poster hazırlanıyor...', 96);
    return dataUrlToUint8(canvas.toDataURL('image/png'));
  }

  // ===========================================================================
  // 5. MÜZİKLİ VİDEO DIŞA AKTARIM (Ken Burns + Crossfade + Web Audio Mix)
  // ===========================================================================
  async function generateMusicalVideo(photos, people, opts, onProgress) {
    if (typeof MediaRecorder === 'undefined') {
      throw new Error('Bu cihazda tarayıcı içi video kodlayıcı desteklenmiyor.');
    }
    const cfg = opts || {};
    const slideSec = Math.max(2, Math.min(8, Number(cfg.slideSec || 3.5)));
    const trackId = cfg.trackId || 'builtin:piano';
    const customMusicList = cfg.customMusicList || [];
    const showCaptions = cfg.showCaptions !== false;
    const peopleMap = new Map((people || []).map((p) => [p.id, p.name]));

    const W = 1280;
    const H = 720;
    const canvas = document.createElement('canvas');
    canvas.width = W;
    canvas.height = H;
    const ctx = canvas.getContext('2d');

    if (onProgress) onProgress('Video kareleri hazırlanıyor...', 5);
    const loadedImgs = [];
    for (let i = 0; i < photos.length; i++) {
      loadedImgs.push(await loadImage(photos[i].dataUrl || photos[i].thumbDataUrl));
    }

    const canvasStream = canvas.captureStream(25);
    const tracks = canvasStream.getVideoTracks().slice();

    // Müzik ses akışını videoya bağla
    const musicEngine = root.AniMusic && root.AniMusic.engine;
    if (musicEngine && trackId && trackId !== 'none') {
      musicEngine.start(trackId, customMusicList, { forRecording: true });
      const audioTrack = musicEngine.getRecordingAudioTrack();
      if (audioTrack) tracks.push(audioTrack);
    }

    const mixedStream = new MediaStream(tracks);
    const mimeCandidates = [
      'video/mp4;codecs=avc1,mp4a.40.2',
      'video/mp4',
      'video/webm;codecs=vp9,opus',
      'video/webm;codecs=vp8,opus',
      'video/webm',
    ];
    let chosenMime = '';
    for (let i = 0; i < mimeCandidates.length; i++) {
      if (MediaRecorder.isTypeSupported(mimeCandidates[i])) {
        chosenMime = mimeCandidates[i];
        break;
      }
    }

    const recorder = new MediaRecorder(
      mixedStream,
      chosenMime ? { mimeType: chosenMime, videoBitsPerSecond: 2600000 } : undefined
    );
    const chunks = [];
    recorder.ondataavailable = (ev) => {
      if (ev.data && ev.data.size > 0) chunks.push(ev.data);
    };

    const donePromise = new Promise((resolve, reject) => {
      recorder.onerror = (e) => reject(e.error || new Error('Video kaydı başarısız.'));
      recorder.onstop = async () => {
        try {
          const blob = new Blob(chunks, { type: chosenMime || 'video/webm' });
          const ab = await blob.arrayBuffer();
          const ext = (chosenMime && chosenMime.includes('mp4')) ? 'mp4' : 'webm';
          resolve({ bytes: new Uint8Array(ab), mimeType: chosenMime || 'video/webm', ext });
        } catch (err) {
          reject(err);
        }
      };
    });

    recorder.start(250);

    const totalDurationMs = photos.length * slideSec * 1000;
    const startTs = performance.now();

    await new Promise((resolve) => {
      function drawFrame() {
        const elapsed = performance.now() - startTs;
        if (elapsed >= totalDurationMs) {
          resolve();
          return;
        }
        const pct = 10 + Math.round((elapsed / totalDurationMs) * 85);
        const slideIdx = Math.min(photos.length - 1, Math.floor(elapsed / (slideSec * 1000)));
        const localT = (elapsed - slideIdx * slideSec * 1000) / (slideSec * 1000);
        if (onProgress) {
          onProgress('Müzikli video işleniyor (' + (slideIdx + 1) + '/' + photos.length + ')...', pct);
        }

        ctx.fillStyle = '#070a12';
        ctx.fillRect(0, 0, W, H);

        // Ken Burns yakınlaşma efekti
        const img = loadedImgs[slideIdx];
        const iw = img.naturalWidth || img.width;
        const ih = img.naturalHeight || img.height;
        const baseScale = Math.min(W / iw, H / ih);
        const zoom = 1 + localT * 0.08;
        const dw = iw * baseScale * zoom;
        const dh = ih * baseScale * zoom;
        const panX = (slideIdx % 2 === 0 ? -1 : 1) * localT * 24;
        const dx = (W - dw) / 2 + panX;
        const dy = (H - dh) / 2;

        // Yumuşak giriş/çıkış solması
        let alpha = 1;
        if (localT < 0.14) alpha = localT / 0.14;
        else if (localT > 0.88) alpha = (1 - localT) / 0.12;
        ctx.save();
        ctx.globalAlpha = Math.max(0, Math.min(1, alpha));
        ctx.drawImage(img, dx, dy, dw, dh);
        ctx.restore();

        if (showCaptions) {
          const p = photos[slideIdx];
          const names = getPeopleNamesForPhoto(p, peopleMap);
          const barGrad = ctx.createLinearGradient(0, H - 140, 0, H);
          barGrad.addColorStop(0, 'rgba(0,0,0,0)');
          barGrad.addColorStop(1, 'rgba(0,0,0,0.82)');
          ctx.fillStyle = barGrad;
          ctx.fillRect(0, H - 140, W, 140);

          ctx.fillStyle = '#ffffff';
          ctx.font = 'bold 30px sans-serif';
          ctx.textAlign = 'left';
          ctx.fillText((p.title || 'Anı') + (p.dateTaken ? '  •  ' + p.dateTaken : ''), 42, H - 62);
          if (names.length > 0) {
            ctx.fillStyle = '#fbbf24';
            ctx.font = 'bold 24px sans-serif';
            ctx.fillText(names.join(', '), 42, H - 26);
          }
        }

        requestAnimationFrame(drawFrame);
      }
      requestAnimationFrame(drawFrame);
    });

    if (musicEngine) musicEngine.stop();
    if (recorder.state !== 'inactive') recorder.stop();
    if (onProgress) onProgress('Video dosyası tamamlanıyor...', 97);
    return donePromise;
  }

  // ===========================================================================
  // DOSYA KAYDETME & PAYLAŞMA (APK Native Chunked Bridge + Tarayıcı İndirme)
  // ===========================================================================
  async function saveExportedBytes(bytes, fileName, mimeType, opts) {
    const saveToDownloads = !(opts && opts.saveToDownloads === false);
    const openShare = Boolean(opts && opts.openShare);

    if (
      typeof root.AndroidBridge !== 'undefined' &&
      typeof root.AndroidBridge.beginExportFile === 'function'
    ) {
      const begin = JSON.parse(root.AndroidBridge.beginExportFile(fileName, mimeType));
      if (!begin.ok) throw new Error(begin.error || 'Dosya başlatılamadı.');
      const token = begin.token;

      // 180KB ham byte (yaklaşık 240KB base64) parçalar halinde gönder
      const CHUNK = 180 * 1024;
      for (let i = 0; i < bytes.length; i += CHUNK) {
        const sub = bytes.subarray(i, Math.min(i + CHUNK, bytes.length));
        const b64 = uint8ToBase64(sub);
        const step = JSON.parse(root.AndroidBridge.appendExportChunk(token, b64));
        if (!step.ok) throw new Error(step.error || 'Parça yazılamadı.');
      }
      const fin = JSON.parse(root.AndroidBridge.finishExportFile(token, saveToDownloads, openShare));
      if (!fin.ok) throw new Error(fin.error || 'Çıktı tamamlanamadı.');
      return fin;
    }

    // Tarayıcı indirme fallback
    const blob = new Blob([bytes], { type: mimeType });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    document.body.appendChild(a);
    a.click();
    setTimeout(() => {
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    }, 1500);
    return { ok: true, fileName, sizeBytes: bytes.length, savedLocation: 'Tarayıcı İndirilenler' };
  }

  return {
    encodeMultiPageTiff,
    encodePdfFromJpegPages,
    buildStandaloneHtmlAlbum,
    generateMultiPageTiff,
    generatePdfAlbum,
    generateCollagePoster,
    generateMusicalVideo,
    saveExportedBytes,
    encodeUtf8Bytes,
    escapeHtml,
  };
});
