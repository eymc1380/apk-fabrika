/* YZ TV - Yapay zekâ destekli M3U tarayıcı, otomatik motor seçici ve çoklu motorlu TV oynatıcı */
(() => {
  'use strict';

  const APP_VERSION = '1.5.8';
  const HAS_NATIVE = !!(window.YZNative && typeof window.YZNative.fetchText === 'function');
  const CACHE_TTL_MS = 12 * 60 * 60 * 1000;

  const DEFAULT_SOURCES = [
    {
      id: 'iptv-tr',
      name: 'iptv-org · Türkiye (Herkese Açık)',
      url: 'https://iptv-org.github.io/iptv/countries/tr.m3u',
      enabled: true,
      builtin: true
    },
    {
      id: 'freetv',
      name: 'Free-TV · Dünya Seçkisi',
      url: 'https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8',
      enabled: true,
      builtin: true
    },
    {
      id: 'iptv-all',
      name: 'iptv-org · Tüm Dünya Arşivi',
      url: 'https://iptv-org.github.io/iptv/index.m3u',
      enabled: true,
      builtin: true
    }
  ];

  const DEFAULT_SETTINGS = {
    geminiKey: '',
    geminiModel: 'gemini-flash-latest',
    engine: 'auto',
    tvMode: 'auto',
    autoSaveMode: 'all',
    country: 'TR',
    autoSave: true,
    confirmSave: true,
    autoTest: true,
    autoLanSync: true,
    syncRole: 'both',
    autoTrAudio: true,
    autoTrSub: false,
    ttsSub: false,
    ttsEngine: 'auto',
    androidTtsPkg: '',
    androidTtsVoice: 'auto',
    geminiVoice: 'Aoede',
    ttsRate: 1.08,
    testCount: 30
  };

  const ENGINES = [
    { id: 'auto', short: 'Otomatik', label: 'Otomatik (Çalışan Motoru Seç)', desc: 'Yayın formatını ve canlı oynatmayı test ederek çalışan en iyi motoru otomatik seçer ve kanala kaydeder.' },
    { id: 'native', short: 'Media3', label: 'Media3 / ExoPlayer (Yerel Android)', desc: 'HLS, DASH, SmoothStreaming, RTSP, RTMP, TS, MKV, MP4; TR ses/altyazı seçimi ve donanım çözme.' },
    { id: 'hls', short: 'HLS.js', label: 'HLS.js (v1.7.5)', desc: 'Gelişmiş HLS (.m3u8) ve düşük gecikmeli LL-HLS akış motoru.' },
    { id: 'shaka', short: 'Shaka', label: 'Shaka Player (v5.3.8)', desc: 'Google’ın açık kaynaklı DASH (.mpd), HLS ve uyarlanabilir akış motoru.' },
    { id: 'dash', short: 'dash.js', label: 'dash.js (v5.3.0)', desc: 'Resmî DASH Industry Forum MPEG-DASH referans oynatıcısı.' },
    { id: 'mpegts', short: 'mpegts.js', label: 'mpegts.js (v1.8.2)', desc: 'Ham MPEG-TS (.ts) ve HTTP-FLV (.flv) canlı yayın motoru.' },
    { id: 'html5', short: 'HTML5', label: 'HTML5 Yerleşik <video>', desc: 'Tarayıcı/WebView yerel MP4, WebM ve yerleşik HLS oynatıcısı.' },
    { id: 'external', short: 'Harici', label: 'Harici Oynatıcı (VLC / MX / Kodi)', desc: 'Yayını cihazdaki VLC, MX Player, Just Player gibi harici uygulamalara gönderir.' }
  ];

  const ENGINE_SHORT = Object.fromEntries(ENGINES.map(e => [e.id, e.short]));

  const LOCAL_INTENTS = [
    { triggers: ['haber', 'news', 'gundem', 'son dakika'], groups: ['news', 'haber'], names: ['ntv', 'cnn turk', 'haberturk', 'trt haber', 'halk tv', 'a haber', '24 tv', 'sozcu', 'tgrt haber', 'ulke tv', 'tele1', 'krt', 'tvnet', 'haber global', 'euronews', 'bbc', 'al jazeera', 'cnn'] },
    { triggers: ['spor', 'mac', 'futbol', 'basketbol', 'sport', 'sports'], groups: ['sports', 'sport', 'spor'], names: ['trt spor', 'a spor', 'bein', 's sport', 'tivibu', 'ht spor', 'fb tv', 'gs tv', 'sports tv', 'trt spor yildiz', 'eurosport'] },
    { triggers: ['belgesel', 'doga', 'tarih', 'bilim', 'documentary'], groups: ['documentary', 'belgesel', 'science', 'education'], names: ['trt belgesel', 'national geographic', 'nat geo', 'discovery', 'dmax', 'tlc', 'history', 'yaban tv', 'nasa'] },
    { triggers: ['cocuk', 'cizgi', 'animasyon', 'kids', 'cartoon'], groups: ['kids', 'animation', 'cocuk', 'family'], names: ['trt cocuk', 'minika', 'cartoon network', 'boomerang', 'disney', 'nickelodeon', 'baby'] },
    { triggers: ['muzik', 'sarki', 'klip', 'music'], groups: ['music', 'muzik'], names: ['kral', 'power', 'dream', 'trt muzik', 'number1', 'nr1', 'mtv'] },
    { triggers: ['sinema', 'film', 'dizi', 'yesilcam', 'movie', 'movies', 'cinema'], groups: ['movies', 'movie', 'series', 'cinema', 'entertainment'], names: ['sinema', 'film', 'yesilcam', 'trt 2', 'teve2', 'a2'] },
    { triggers: ['ulusal', 'genel', 'turk kanallari', 'turkiye', 'yerli'], groups: ['general', 'entertainment', 'ulusal'], names: ['trt 1', 'atv', 'show tv', 'star tv', 'kanal d', 'now', 'fox', 'tv8', 'kanal 7', 'beyaz tv', '360', 'trt 2', 'a2'] },
    { triggers: ['ekonomi', 'finans', 'borsa', 'business'], groups: ['business', 'economy'], names: ['bloomberg', 'a para', 'ekoturk', 'cnbc'] },
    { triggers: ['dini', 'diyanet', 'kuran', 'islami', 'religious'], groups: ['religious', 'culture'], names: ['diyanet', 'lalegul', 'semerkand', 'dost tv', 'hilal', 'mekke', 'medine'] }
  ];

  const ALIAS_GROUPS = [
    ['fox', 'fox tv', 'now', 'now tv'],
    ['trt1', 'trt 1'], ['trt2', 'trt 2'], ['trthaber', 'trt haber'], ['trtspor', 'trt spor'],
    ['trtbelgesel', 'trt belgesel', 'trt documentary'], ['trtcocuk', 'trt cocuk'], ['trtmuzik', 'trt muzik'],
    ['kanald', 'kanal d'], ['showtv', 'show tv'], ['startv', 'star tv'], ['cnnturk', 'cnn turk'],
    ['haberturk', 'haber turk'], ['ahaber', 'a haber'], ['aspor', 'a spor'], ['apara', 'a para'],
    ['halktv', 'halk tv'], ['beyaztv', 'beyaz tv'], ['tgrt', 'tgrt haber'],
    ['natgeo', 'nat geo', 'national geographic'], ['tv85', 'tv8.5', 'tv 8,5', 'tv 8.5'],
    ['teve2', 'tv2'], ['bbc', 'bbc news', 'bbc world']
  ];

  let state = {
    channels: [],
    tombstones: [],
    sources: structuredClone(DEFAULT_SOURCES),
    settings: structuredClone(DEFAULT_SETTINGS),
    activeGroup: 'Tümü',
    sortMode: 'default',
    lastChannelId: '',
    lastSyncAt: 0,
    deviceId: '',
    deviceName: '',
    history: []
  };

  let lanPeers = [];
  let dismissedApkKey = '';
  let m3uCache = {};
  let lastSearchResults = [];
  let importPreview = [];
  let activePlayer = null; // { list, index, requestedEngine, activeEngine, urlIndex, triedEngines, cleanup }
  let reqSeq = 0;
  const pendingNative = new Map();

  // ---------------- Native Köprü ----------------
  window.onYZNative = (reqId) => {
    const entry = pendingNative.get(reqId);
    if (!entry) return;
    pendingNative.delete(reqId);
    clearTimeout(entry.timer);
    try {
      entry.resolve(JSON.parse(window.YZNative.takeResult(reqId) || '{}'));
    } catch (e) {
      entry.resolve({ status: 0, error: String(e) });
    }
  };

  function nativeCall(method, ...args) {
    return new Promise((resolve) => {
      const reqId = 'r_' + (++reqSeq);
      const timer = setTimeout(() => {
        pendingNative.delete(reqId);
        resolve({ status: 0, error: 'Zaman aşımı' });
      }, 65000);
      pendingNative.set(reqId, { resolve, timer });
      try {
        window.YZNative[method](reqId, ...args);
      } catch (e) {
        pendingNative.delete(reqId);
        clearTimeout(timer);
        resolve({ status: 0, error: String(e) });
      }
    });
  }

  async function httpFetchText(url, headers = {}) {
    if (HAS_NATIVE) return await nativeCall('fetchText', url, JSON.stringify(headers));
    const t0 = performance.now();
    try {
      const ctrl = new AbortController();
      const tm = setTimeout(() => ctrl.abort(), 30000);
      const r = await fetch(url, { headers, signal: ctrl.signal });
      clearTimeout(tm);
      const body = await r.text();
      return { status: r.status, finalUrl: r.url || url, contentType: r.headers.get('content-type') || '', body, ms: Math.round(performance.now() - t0) };
    } catch (e) {
      return { status: 0, error: e.message || String(e), ms: Math.round(performance.now() - t0) };
    }
  }

  async function httpPostJson(url, headers, bodyObj) {
    const bodyStr = typeof bodyObj === 'string' ? bodyObj : JSON.stringify(bodyObj);
    if (HAS_NATIVE) return await nativeCall('postJson', url, JSON.stringify(headers || {}), bodyStr);
    const t0 = performance.now();
    try {
      const ctrl = new AbortController();
      const tm = setTimeout(() => ctrl.abort(), 45000);
      const r = await fetch(url, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...(headers || {}) },
        body: bodyStr,
        signal: ctrl.signal
      });
      clearTimeout(tm);
      return { status: r.status, body: await r.text(), ms: Math.round(performance.now() - t0) };
    } catch (e) {
      return { status: 0, error: e.message || String(e), ms: Math.round(performance.now() - t0) };
    }
  }

  // ---------------- Akış Türü & Çalışan Motor Algılama ----------------
  function detectStreamKind(url, contentType = '', body = '') {
    const u = (url || '').trim().toLowerCase();
    const ct = (contentType || '').toLowerCase();
    const b = (body || '').trim();
    const head = b.slice(0, 400).toLowerCase();

    if (/^rtsp(s)?:\/\//.test(u)) return 'rtsp';
    if (/^rtmp(s)?:\/\//.test(u)) return 'rtmp';
    if (b.startsWith('#EXTM3U') || ct.includes('mpegurl') || u.includes('.m3u8') || u.includes('/hls/')) return 'hls';
    if (head.includes('<mpd') || ct.includes('dash+xml') || /\.mpd(\?|$|#)/.test(u)) return 'dash';
    if (head.includes('<smoothstreamingmedia') || /\.ism(\/manifest|\?|$)/.test(u)) return 'ss';
    if (b.startsWith('FLV') || /\.flv(\?|$|#)/.test(u)) return 'flv';
    if ((body && body.charCodeAt(0) === 0x47) || ct.includes('mp2t') || (/\.ts(\?|$|#)/.test(u) && !u.includes('.m3u8'))) return 'mpegts';
    if (ct.includes('video/') || ct.includes('audio/') || /\.(mp4|webm|mkv|ogg|mp3|aac|m4a)(\?|$|#)/.test(u)) return 'media';
    return 'unknown';
  }

  function candidateWebEngines(kind) {
    if (kind === 'dash') return ['dash', 'shaka', 'html5'];
    if (kind === 'ss') return ['shaka', 'html5'];
    if (kind === 'mpegts' || kind === 'flv') return ['mpegts', 'html5'];
    if (kind === 'media') return ['html5', 'hls', 'mpegts'];
    if (kind === 'rtsp' || kind === 'rtmp') return [];
    if (kind === 'unknown') return ['hls', 'mpegts', 'shaka', 'html5'];
    return ['hls', 'shaka', 'html5'];
  }

  function suggestEngineFromProbe(kind, corsOk, hasCustomHeaders) {
    if (kind === 'rtsp' || kind === 'rtmp') return 'native';
    if (HAS_NATIVE) return 'native';
    const web = candidateWebEngines(kind);
    if (web.length) return web[0];
    return 'html5';
  }

  function looksLikeNonStreamBody(body, kind) {
    const t = (body || '').trim().toLowerCase();
    if (!t) return false;
    if (t.startsWith('<!doctype') || t.startsWith('<html') || t.startsWith('<head') || t.startsWith('<body')) return true;
    if (t.startsWith('{') || t.startsWith('[')) return true;
    if (t.startsWith('<') && kind !== 'dash' && kind !== 'ss') return true;
    return false;
  }

  async function probeStream(url, ua = '', ref = '') {
    const lower = (url || '').trim().toLowerCase();
    if (!lower) return { ok: false, reason: 'Boş link', ms: 0, kind: 'unknown', engine: '' };

    if (HAS_NATIVE) {
      const hdrs = {};
      if (ua) hdrs['User-Agent'] = ua;
      if (ref) hdrs['Referer'] = ref;
      const r = await nativeCall('probe', url, JSON.stringify(hdrs));
      if (r.tcpOk) {
        const kind = detectStreamKind(url);
        return { ok: true, reason: (r.protocol || 'TCP') + ' erişilebilir', ms: r.ms || 0, kind, cors: false, engine: 'native' };
      }
      if (r.error) return { ok: false, reason: r.error, ms: r.ms || 0, kind: 'unknown', engine: '' };
      if (r.status < 200 || r.status >= 400) return { ok: false, reason: 'HTTP ' + r.status, ms: r.ms || 0, kind: 'unknown', engine: '' };
      const ct = (r.contentType || '').toLowerCase();
      const body = (r.body || '').trim();
      const kind = detectStreamKind(r.finalUrl || url, ct, r.body || '');
      if (ct.includes('text/html') || looksLikeNonStreamBody(body, kind)) {
        return { ok: false, reason: 'Yayın dışı yanıt (HTML/JSON/Metin)', ms: r.ms || 0, kind: 'html', engine: '' };
      }
      if (r.chainOk === false) {
        return { ok: false, reason: r.chainError || 'Alt akış / segment erişilemiyor', ms: r.ms || 0, kind: kind === 'unknown' ? 'hls' : kind, engine: '' };
      }
      const valid = kind !== 'unknown' || ct.includes('octet-stream') || ct.includes('mp2t');
      if (valid) {
        const eng = suggestEngineFromProbe(kind, !!r.cors, !!(ua || ref));
        return {
          ok: true,
          reason: 'Canlı akış doğrulandı',
          ms: r.ms || 0,
          kind,
          cors: !!r.cors,
          recommendedUa: r.recommendedUa || '',
          engine: eng
        };
      }
      return { ok: false, reason: 'Geçerli akış formatı değil', ms: r.ms || 0, kind: 'unknown', engine: '' };
    }

    if (/^(rtsp|rtmp|rtmps|mms):\/\//i.test(lower)) {
      return { ok: null, reason: 'Web test edemez (APK Media3 açar)', ms: 0, kind: detectStreamKind(url), cors: false, engine: 'native' };
    }
    const t0 = performance.now();
    try {
      const ctrl = new AbortController();
      const tm = setTimeout(() => ctrl.abort(), 7000);
      const r = await fetch(url, { signal: ctrl.signal });
      clearTimeout(tm);
      const ms = Math.round(performance.now() - t0);
      if (!r.ok) return { ok: false, reason: 'HTTP ' + r.status, ms, kind: 'unknown', engine: '' };
      const ct = (r.headers.get('content-type') || '').toLowerCase();
      const txt = ct.includes('video/') || ct.includes('octet-stream') || ct.includes('mp2t') ? '' : (await r.text()).slice(0, 4096);
      const kind = detectStreamKind(r.url || url, ct, txt);
      if (ct.includes('text/html') || looksLikeNonStreamBody(txt, kind)) {
        return { ok: false, reason: 'Yayın dışı yanıt (HTML/JSON/Metin)', ms, kind: 'html', engine: '' };
      }
      if (txt.trim().startsWith('#EXTM3U')) {
        const childLine = txt.split(/\r?\n/).map(s => s.trim()).find(s => s && !s.startsWith('#'));
        if (!childLine) return { ok: false, reason: 'Boş HLS çalma listesi', ms, kind: 'hls', engine: '' };
        try {
          const childUrl = new URL(childLine, r.url || url).href;
          const c2 = new AbortController();
          const tm2 = setTimeout(() => c2.abort(), 4500);
          const cr = await fetch(childUrl, { signal: c2.signal });
          clearTimeout(tm2);
          if (!cr.ok) return { ok: false, reason: 'Alt akış HTTP ' + cr.status, ms, kind: 'hls', engine: '' };
        } catch {
          /* Çapraz alan alt akış hatası canlı oynatmada yakalanır */
        }
      }
      const valid = kind !== 'unknown' || ct.includes('octet-stream') || ct.includes('mp2t');
      if (!valid) return { ok: false, reason: 'Geçerli akış formatı değil', ms, kind: 'unknown', engine: '' };
      return { ok: true, reason: 'Akış erişilebilir', ms, kind, cors: true, engine: suggestEngineFromProbe(kind, true, false) };
    } catch {
      const kind = detectStreamKind(url);
      return { ok: null, reason: 'Tarayıcı CORS (APK test eder)', ms: Math.round(performance.now() - t0), kind, cors: false, engine: HAS_NATIVE ? 'native' : suggestEngineFromProbe(kind, false, false) };
    }
  }

  /** Verilen motorla akışın gerçekten segment yükleyip kare/ses çözebildiğini test eder. */
  function probeWebPlayback(url, engineId, timeoutMs = 5500) {
    return new Promise((resolve) => {
      if (!url || engineId === 'native' || engineId === 'external') {
        return resolve({ ok: false, engine: engineId });
      }
      const v = document.createElement('video');
      v.muted = true;
      v.playsInline = true;
      v.preload = 'auto';

      let settled = false;
      let instCleanup = null;
      const done = (ok) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        v.onloadeddata = null;
        v.oncanplay = null;
        v.onplaying = null;
        v.onerror = null;
        if (instCleanup) { try { instCleanup(); } catch { /* yoksay */ } }
        try { v.pause(); v.removeAttribute('src'); v.load(); } catch { /* yoksay */ }
        resolve({ ok, engine: engineId });
      };
      const timer = setTimeout(() => done(false), timeoutMs);

      const onDecodedReady = () => { if (!v.error) done(true); };
      v.onloadeddata = onDecodedReady;
      v.oncanplay = onDecodedReady;
      v.onplaying = onDecodedReady;
      v.onerror = () => done(false);

      try {
        if (engineId === 'hls') {
          if (typeof Hls === 'undefined' || !Hls.isSupported()) return done(false);
          const hls = new Hls({ enableWorker: false, lowLatencyMode: true, manifestLoadingMaxRetry: 1, fragLoadingMaxRetry: 1 });
          instCleanup = () => hls.destroy();
          hls.on(Hls.Events.MANIFEST_PARSED, () => { v.play().catch(() => {}); });
          hls.on(Hls.Events.ERROR, (_, d) => { if (d.fatal) done(false); });
          hls.loadSource(url);
          hls.attachMedia(v);
        } else if (engineId === 'shaka') {
          if (typeof shaka === 'undefined') return done(false);
          shaka.polyfill.installAll();
          const sp = new shaka.Player();
          instCleanup = () => sp.destroy();
          sp.addEventListener('error', () => done(false));
          sp.attach(v)
            .then(() => sp.load(url))
            .then(() => {
              v.play().catch(() => {});
              if (v.readyState >= 2 && !v.error) done(true);
            })
            .catch(() => done(false));
        } else if (engineId === 'dash') {
          if (typeof dashjs === 'undefined') return done(false);
          const dp = dashjs.MediaPlayer().create();
          instCleanup = () => dp.destroy();
          dp.on(dashjs.MediaPlayer.events.STREAM_INITIALIZED, () => { v.play().catch(() => {}); });
          dp.on(dashjs.MediaPlayer.events.ERROR, () => done(false));
          dp.initialize(v, url, true);
        } else if (engineId === 'mpegts') {
          if (typeof mpegts === 'undefined' || !mpegts.isSupported()) return done(false);
          const mp = mpegts.createPlayer({ type: /\.flv(\?|$)/i.test(url) ? 'flv' : 'mpegts', isLive: true, url });
          instCleanup = () => { mp.unload(); mp.detachMediaElement(); mp.destroy(); };
          mp.on(mpegts.Events.ERROR, () => done(false));
          mp.attachMediaElement(v);
          mp.load();
          Promise.resolve(mp.play()).catch(() => {});
        } else {
          v.src = url;
          v.play().catch(() => {});
        }
      } catch {
        done(false);
      }
    });
  }

  /** Tek bir linki tam test eder ve gerçekten oynatan motoru bularak döndürür. */
  async function verifyAndPickBestEngine(url, ua = '', ref = '', existingProbe = null) {
    const p = existingProbe || await probeStream(url, ua, ref);
    if (p.ok === false) return { ...p, engine: '' };

    const kind = p.kind || detectStreamKind(url);
    if (HAS_NATIVE) {
      return { ...p, ok: true, engine: 'native', verified: true };
    }
    if (p.ok === null) {
      return { ...p, engine: candidateWebEngines(kind)[0] || 'html5' };
    }

    const webList = candidateWebEngines(kind);
    for (const eng of webList) {
      const res = await probeWebPlayback(url, eng, 5000);
      if (res.ok) return { ...p, ok: true, reason: 'Canlı oynatma doğrulandı', engine: eng, verified: true };
    }
    return { ...p, ok: false, reason: 'Web oynatıcı akışı çözemedi (CORS / Codec)', engine: '' };
  }

  // ---------------- Kalıcı Depolama ----------------
  function openIdb() {
    return new Promise((resolve, reject) => {
      if (!window.indexedDB) return reject(new Error('No IDB'));
      const req = indexedDB.open('yztv_db', 1);
      req.onupgradeneeded = () => req.result.createObjectStore('kv');
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => reject(req.error);
    });
  }

  async function idbGet(key) {
    try {
      const db = await openIdb();
      return await new Promise((res) => {
        const tx = db.transaction('kv', 'readonly');
        const g = tx.objectStore('kv').get(key);
        g.onsuccess = () => res(g.result || null);
        g.onerror = () => res(null);
      });
    } catch { return null; }
  }

  async function idbSet(key, val) {
    try {
      const db = await openIdb();
      await new Promise((res) => {
        const tx = db.transaction('kv', 'readwrite');
        tx.objectStore('kv').put(val, key);
        tx.oncomplete = () => res(true);
        tx.onerror = () => res(false);
      });
    } catch { /* yoksay */ }
  }

  function sanitizeChannelsList(arr) {
    if (!Array.isArray(arr)) return [];
    const out = [];
    for (const ch of arr) {
      if (!ch || typeof ch !== 'object') continue;
      const urls = Array.isArray(ch.urls)
        ? ch.urls.filter(u => u && typeof u.url === 'string' && u.url.trim())
        : [];
      if (!urls.length) continue;
      ch.urls = urls;
      ch.name = String(ch.name || 'Kanal').trim() || 'Kanal';
      ch.id = ch.id || ('ch_' + Date.now() + '_' + Math.random().toString(36).slice(2, 6));
      const baseTs = ch.addedAt || ch.updatedAt || Date.now();
      ch.addedAt = ch.addedAt || baseTs;
      ch.updatedAt = Math.max(ch.updatedAt || 0, ch.addedAt);
      out.push(ch);
    }
    return out;
  }

  async function loadAllStorage() {
    let rawState = HAS_NATIVE ? (window.YZNative.readFile('yztv_state.json') || '') : '';
    if (!rawState) {
      try { rawState = localStorage.getItem('yztv_state_v1') || ''; } catch { rawState = ''; }
    }
    if (rawState) {
      try {
        const parsed = JSON.parse(rawState);
        if (Array.isArray(parsed.channels)) state.channels = sanitizeChannelsList(parsed.channels);
        if (Array.isArray(parsed.tombstones)) state.tombstones = parsed.tombstones;
        if (Array.isArray(parsed.sources) && parsed.sources.length) state.sources = parsed.sources;
        if (parsed.settings) {
          state.settings = { ...DEFAULT_SETTINGS, ...parsed.settings };
          if (parsed.settings.autoTr !== undefined && parsed.settings.autoTrAudio === undefined) {
            state.settings.autoTrAudio = !!parsed.settings.autoTr;
          }
        }
        state.activeGroup = 'Tümü';
        if (parsed.sortMode) state.sortMode = parsed.sortMode;
        if (parsed.lastChannelId) state.lastChannelId = parsed.lastChannelId;
        if (parsed.lastSyncAt) state.lastSyncAt = parsed.lastSyncAt;
        if (parsed.deviceId) state.deviceId = parsed.deviceId;
        if (parsed.deviceName) state.deviceName = parsed.deviceName;
        if (Array.isArray(parsed.history)) state.history = parsed.history;
        if (HAS_NATIVE && (!parsed.schemaVersion || parsed.schemaVersion < 2)) {
          state.channels.forEach(ch => {
            if (!ch.engineLocked && ch.engine && ch.engine !== 'auto' && ch.engine !== 'external') {
              ch.engine = 'native';
            }
            if (Array.isArray(ch.urls)) {
              ch.urls.forEach(u => {
                if (!ch.engineLocked && u.engine && u.engine !== 'auto' && u.engine !== 'external') {
                  u.engine = 'native';
                }
              });
            }
          });
          state.schemaVersion = 2;
        }
        if (!parsed.schemaVersion || parsed.schemaVersion < 3) {
          state.settings.confirmSave = true;
          state.schemaVersion = 3;
          saveState({ skipBackup: true, skipLan: true });
        }
      } catch { /* yoksay */ }
    }
    state.schemaVersion = 3;
    state.activeGroup = 'Tümü';
    state.channels = sanitizeChannelsList(state.channels);
    if (!state.deviceId) {
      state.deviceId = HAS_NATIVE && window.YZNative.getSyncInfo
        ? (safeJsonParse(window.YZNative.getSyncInfo()).deviceId || genDevId())
        : genDevId();
    }
    if (!state.deviceName) {
      state.deviceName = HAS_NATIVE && window.YZNative.getSyncInfo
        ? (safeJsonParse(window.YZNative.getSyncInfo()).deviceName || 'Android Cihaz')
        : 'Web Tarayıcı';
    }
    if (HAS_NATIVE && window.YZNative.setSyncRole) {
      try { window.YZNative.setSyncRole(state.settings.syncRole || 'both'); } catch { /* yoksay */ }
    }
    if (HAS_NATIVE) {
      const rawCache = window.YZNative.readFile('yztv_cache.json');
      if (rawCache) {
        try { m3uCache = JSON.parse(rawCache) || {}; } catch { m3uCache = {}; }
      }
    } else {
      const c = await idbGet('m3u_cache');
      if (c && typeof c === 'object') m3uCache = c;
    }
  }

  function safeJsonParse(str, fb = {}) {
    try { return JSON.parse(str || '{}') || fb; } catch { return fb; }
  }

  function genDevId() {
    return 'dev_' + Date.now().toString(36) + Math.random().toString(36).slice(2, 7);
  }

  function buildChannelsM3u(list = state.channels) {
    const lines = ['#EXTM3U'];
    (list || []).forEach(c => {
      const u = c.urls && c.urls[0];
      if (!u || !u.url) return;
      lines.push(`#EXTINF:-1 tvg-logo="${c.logo || ''}" group-title="${c.group || 'Genel'}",${c.name}`);
      lines.push(u.url);
    });
    return lines.join('\n');
  }

  function syncNameKey(s) {
    return cleanChannelName(s).replace(/\s+/g, '');
  }

  function syncChannelKey(ch) {
    const n = syncNameKey(ch?.name || '');
    if (n) return 'n:' + n;
    const u = ch?.urls?.[0]?.url || '';
    return u ? ('u:' + u) : ('i:' + (ch?.id || ''));
  }

  function tombCanonicalKey(t) {
    if (!t) return '';
    const nk = (t.nameKey || '').trim();
    if (nk) return 'n:' + nk;
    const uk = (t.urlKey || '').trim();
    if (uk) return 'u:' + uk;
    const id = (t.id || '').trim();
    return id ? ('i:' + id) : '';
  }

  function recordTombstone(ch) {
    if (!ch) return;
    const nk = syncNameKey(ch.name || '');
    const uk = (ch.urls?.[0]?.url || '').trim();
    const id = (ch.id || '').trim();
    const ck = nk ? ('n:' + nk) : (uk ? ('u:' + uk) : (id ? ('i:' + id) : ''));
    if (!ck) return;
    const chAdded = Number(ch.addedAt || ch.updatedAt || 0);
    const now = Math.max(Date.now(), chAdded + 1);
    const cutoff = now - 90 * 24 * 3600 * 1000;
    state.tombstones = (state.tombstones || []).filter(t => (t.deletedAt || 0) >= cutoff && tombCanonicalKey(t) !== ck);
    state.tombstones.push({ id, nameKey: nk, urlKey: uk, deletedAt: now });
  }

  function clearTombstonesForChannel(info = {}) {
    const nk = syncNameKey(info.name || info.n || '');
    const id = (info.id || '').trim();
    const urlSet = new Set();
    if (info.url) urlSet.add(String(info.url).trim());
    if (info.u) urlSet.add(String(info.u).trim());
    if (Array.isArray(info.urls)) {
      for (const u of info.urls) {
        const raw = typeof u === 'string' ? u : u?.url;
        if (raw) urlSet.add(String(raw).trim());
      }
    }
    let maxTombTs = 0;
    const kept = [];
    for (const t of (state.tombstones || [])) {
      if (!t) continue;
      const tnk = (t.nameKey || '').trim();
      const tid = (t.id || '').trim();
      const tuk = (t.urlKey || '').trim();
      const hit = (nk && tnk === nk) || (id && tid === id) || (tuk && urlSet.has(tuk));
      if (hit) {
        maxTombTs = Math.max(maxTombTs, Number(t.deletedAt || 0));
      } else {
        kept.push(t);
      }
    }
    if (maxTombTs > 0) state.tombstones = kept;
    return maxTombTs;
  }

  function mergeUrlArrays(a = [], b = []) {
    const map = new Map();
    for (const src of [a, b]) {
      if (!Array.isArray(src)) continue;
      for (const u of src) {
        if (!u || !u.url) continue;
        const prev = map.get(u.url);
        if (!prev || (u.lastCheck || 0) > (prev.lastCheck || 0)) {
          map.set(u.url, { ...u });
        }
      }
    }
    return [...map.values()].sort((x, y) => (y.ok === true ? 1 : 0) - (x.ok === true ? 1 : 0));
  }

  function computeTombstonesSigJS(arr) {
    if (!Array.isArray(arr) || !arr.length) return '';
    return arr.filter(Boolean).map(t => `${tombCanonicalKey(t)}:${t.deletedAt || 0}`).sort().join('|');
  }

  function mergeChannelSnapshots(remoteObj, mode = 'sync') {
    if (!remoteObj || typeof remoteObj !== 'object') {
      return { ok: false, added: 0, updated: 0, deleted: 0, changed: false };
    }
    const localRole = state.settings.syncRole || 'both';
    if (localRole === 'master' && mode !== 'replace') {
      return { ok: true, added: 0, updated: 0, deleted: 0, changed: false };
    }
    const remCh = Array.isArray(remoteObj.channels) ? remoteObj.channels : [];
    const remTombs = Array.isArray(remoteObj.tombstones) ? remoteObj.tombstones : [];
    const remSrc = Array.isArray(remoteObj.sources) ? remoteObj.sources : [];

    if (mode === 'replace' || mode === 'master_push') {
      const oldKeys = new Set(state.channels.map(syncChannelKey));
      const newKeys = new Set(remCh.map(syncChannelKey));
      let added = 0; let deleted = 0;
      newKeys.forEach(k => { if (!oldKeys.has(k)) added++; });
      oldKeys.forEach(k => { if (!newKeys.has(k)) deleted++; });
      state.channels = sanitizeChannelsList(remCh.map(c => ({ ...c, addedAt: c.addedAt || c.updatedAt || Date.now(), updatedAt: c.updatedAt || c.addedAt || Date.now() })));
      state.tombstones = remTombs;
      if (state.lastChannelId && !state.channels.some(c => c.id === state.lastChannelId)) state.lastChannelId = '';
      if (remSrc.length) {
        const urls = new Set(state.sources.map(s => s.url));
        remSrc.forEach(s => { if (s?.url && !urls.has(s.url)) state.sources.push(s); });
      }
      state.lastSyncAt = Date.now();
      saveState({ skipLan: true });
      renderChannels(); renderSources(); renderSearchResults();
      return { ok: true, added, updated: 0, deleted, changed: true };
    }

    const now = Date.now();
    const cutoff = now - 90 * 24 * 3600 * 1000;
    const beforeTombSig = computeTombstonesSigJS(state.tombstones || []);

    const canonTombs = new Map();
    const collectTomb = (t) => {
      if (!t) return;
      const delAt = Number(t.deletedAt || 0);
      if (delAt < cutoff) return;
      const ck = tombCanonicalKey(t);
      if (!ck) return;
      const prev = canonTombs.get(ck);
      if (!prev) {
        canonTombs.set(ck, { ...t });
      } else if (delAt > (prev.deletedAt || 0)) {
        canonTombs.set(ck, {
          ...t,
          id: t.id || prev.id || '',
          nameKey: t.nameKey || prev.nameKey || '',
          urlKey: t.urlKey || prev.urlKey || ''
        });
      } else {
        if (!prev.id && t.id) prev.id = t.id;
        if (!prev.nameKey && t.nameKey) prev.nameKey = t.nameKey;
        if (!prev.urlKey && t.urlKey) prev.urlKey = t.urlKey;
      }
    };
    (state.tombstones || []).forEach(collectTomb);
    remTombs.forEach(collectTomb);

    const tombLookup = new Map();
    const putLookup = (lk, t) => {
      if (!lk || !t) return;
      const prev = tombLookup.get(lk);
      if (!prev || (t.deletedAt || 0) > (prev.deletedAt || 0)) tombLookup.set(lk, t);
    };
    for (const t of canonTombs.values()) {
      const nk = (t.nameKey || '').trim();
      const id = (t.id || '').trim();
      const uk = (t.urlKey || '').trim();
      if (nk) putLookup('n:' + nk, t);
      if (id) putLookup('i:' + id, t);
      if (uk) putLookup('u:' + uk, t);
    }

    const supersededTombs = new Set();
    const getChAddedAt = (ch) => Number(ch.addedAt || 0) > 0 ? Number(ch.addedAt) : Number(ch.updatedAt || 0);

    const isDeleted = (ch) => {
      if (!tombLookup.size) return false;
      const chAdded = getChAddedAt(ch);
      const matches = [];
      let maxDel = 0;
      const checkLk = (lk) => {
        const t = lk ? tombLookup.get(lk) : null;
        if (t) {
          matches.push(t);
          if ((t.deletedAt || 0) > maxDel) maxDel = t.deletedAt || 0;
        }
      };
      checkLk(syncChannelKey(ch));
      const nk = syncNameKey(ch.name || '');
      if (nk) checkLk('n:' + nk);
      if (ch.id) checkLk('i:' + ch.id);
      if (Array.isArray(ch.urls)) {
        for (const u of ch.urls) {
          if (u?.url) checkLk('u:' + u.url.trim());
        }
      }
      if (!matches.length) return false;
      if (maxDel > chAdded) return true;
      matches.forEach(m => supersededTombs.add(m));
      return false;
    };

    const byKey = new Map();
    let added = 0; let updated = 0; let deleted = 0;
    for (const lc of state.channels) {
      if (isDeleted(lc)) { deleted++; continue; }
      const lcAdded = getChAddedAt(lc) || now;
      if (!lc.addedAt) lc.addedAt = lcAdded;
      byKey.set(syncChannelKey(lc), lc);
    }
    for (const rc of remCh) {
      if (isDeleted(rc)) continue;
      const key = syncChannelKey(rc);
      const rcAdded = getChAddedAt(rc) || now;
      const lc = byKey.get(key);
      if (!lc) {
        byKey.set(key, { ...rc, addedAt: rcAdded, updatedAt: Math.max(rc.updatedAt || 0, rcAdded) });
        added++;
      } else {
        const lcAdded = getChAddedAt(lc);
        const mergedAdded = Math.max(lcAdded, rcAdded);
        const lu = Math.max(lc.updatedAt || 0, lcAdded);
        const ru = Math.max(rc.updatedAt || 0, rcAdded);
        const newer = ru >= lu ? rc : lc;
        const older = ru >= lu ? lc : rc;
        const merged = {
          ...newer,
          urls: mergeUrlArrays(newer.urls, older.urls),
          logo: newer.logo || older.logo || '',
          addedAt: mergedAdded,
          updatedAt: Math.max(lu, ru, mergedAdded)
        };
        byKey.set(key, merged);
        if (ru > lu || rcAdded > lcAdded) updated++;
      }
    }

    const nextTombs = [...canonTombs.values()].filter(t => !supersededTombs.has(t) && (t.deletedAt || 0) >= cutoff);
    const afterTombSig = computeTombstonesSigJS(nextTombs);
    const tombChanged = beforeTombSig !== afterTombSig;
    let srcChanged = false;
    if (remSrc.length) {
      const urls = new Set(state.sources.map(s => s.url));
      remSrc.forEach(s => { if (s?.url && !urls.has(s.url)) { state.sources.push(s); srcChanged = true; } });
    }

    const chChanged = added > 0 || updated > 0 || deleted > 0 || srcChanged;
    if (chChanged || tombChanged) {
      state.channels = sanitizeChannelsList([...byKey.values()]);
      state.tombstones = nextTombs;
      if (state.lastChannelId && !state.channels.some(c => c.id === state.lastChannelId)) state.lastChannelId = '';
      state.lastSyncAt = now;
      saveState({ skipLan: true });
      if (chChanged) {
        renderChannels(); renderSources(); renderSearchResults();
      }
    }
    return { ok: true, added, updated, deleted, changed: chChanged, metaChanged: tombChanged };
  }

  let folderTimer = null;
  let lanPushTimer = null;
  function saveState(opts = {}) {
    const json = JSON.stringify(state);
    if (HAS_NATIVE) window.YZNative.writeFile('yztv_state.json', json);
    try { localStorage.setItem('yztv_state_v1', json); } catch { /* yoksay */ }

    if (!opts.skipBackup) {
      clearTimeout(folderTimer);
      folderTimer = setTimeout(() => saveFolderSnapshot(true), 600);
    }
    if (!opts.skipLan && HAS_NATIVE && state.settings.autoLanSync && lanPeers.length && (state.settings.syncRole || 'both') !== 'receiver') {
      clearTimeout(lanPushTimer);
      lanPushTimer = setTimeout(() => { syncAllPeersQuiet().catch(() => {}); }, 1200);
    }
  }

  function formatBackupTs(d = new Date()) {
    const p = (n) => String(n).padStart(2, '0');
    return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}_${p(d.getHours())}-${p(d.getMinutes())}-${p(d.getSeconds())}`;
  }

  const MAX_FOLDER_BACKUPS = 4;
  function saveFolderSnapshot(isAuto = false) {
    const json = JSON.stringify(state);
    const m3u = buildChannelsM3u(state.channels);
    if (HAS_NATIVE && window.YZNative.saveFolderBackup) {
      const res = safeJsonParse(window.YZNative.saveFolderBackup(json, m3u, !!isAuto));
      if (!isAuto && $('#page-sync')?.classList.contains('active')) renderFolderBackups();
      return res;
    }
    const list = safeJsonParse(localStorage.getItem('yztv_folder_backups_v1') || '[]', []);
    const now = new Date();
    const dev = (state.deviceName || 'Tarayici').replace(/[^A-Za-z0-9_-]/g, '_').slice(0, 20) || 'Tarayici';
    const name = `${formatBackupTs(now)}_${isAuto ? 'otoyedek_' : ''}${dev}_${state.channels.length}kanal.json`;
    if (isAuto && list.length && (now.getTime() - (list[0].modifiedAt || 0)) < 300000) {
      return { ok: true, fileName: list[0].name, folderPath: 'Tarayıcı Yerel Klasörü (YZTV_Sync)', publicFolderPath: 'localStorage/YZTV_Sync' };
    }
    const entry = { name, size: json.length, modifiedAt: now.getTime(), dateStr: formatBackupTs(now).replace('_', ' '), body: json };
    const next = [entry, ...list].slice(0, MAX_FOLDER_BACKUPS);
    try { localStorage.setItem('yztv_folder_backups_v1', JSON.stringify(next)); } catch { /* yoksay */ }
    if (!isAuto && $('#page-sync')?.classList.contains('active')) renderFolderBackups();
    return { ok: true, fileName: name, folderPath: 'Tarayıcı Yerel Klasörü (YZTV_Sync)', publicFolderPath: 'localStorage/YZTV_Sync' };
  }

  function applyTvModeClass() {
    const pref = state.settings.tvMode || 'auto';
    const autoDetected = (HAS_NATIVE && window.YZNative.isTv()) || location.search.includes('tv=1');
    const enable = pref === 'on' ? true : (pref === 'off' ? false : autoDetected);
    document.body.classList.toggle('tv', !!enable);
  }

  let cacheSaveTimer = null;
  function scheduleSaveCache() {
    clearTimeout(cacheSaveTimer);
    cacheSaveTimer = setTimeout(() => {
      if (HAS_NATIVE) window.YZNative.writeFile('yztv_cache.json', JSON.stringify(m3uCache));
      else idbSet('m3u_cache', m3uCache);
    }, 250);
  }

  // ---------------- Türkçe Normalleştirme & M3U Ayrıştırıcı ----------------
  function trFold(s) {
    return (s || '')
      .replace(/İ/g, 'i').replace(/I/g, 'i').replace(/ı/g, 'i')
      .replace(/Ş/g, 's').replace(/ş/g, 's')
      .replace(/Ğ/g, 'g').replace(/ğ/g, 'g')
      .replace(/Ü/g, 'u').replace(/ü/g, 'u')
      .replace(/Ö/g, 'o').replace(/ö/g, 'o')
      .replace(/Ç/g, 'c').replace(/ç/g, 'c')
      .toLowerCase();
  }

  function cleanChannelName(s) {
    return trFold(s)
      .replace(/\((?:1440p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd)\)/gi, ' ')
      .replace(/\[[^\]]*\]/g, ' ')
      .replace(/[^a-z0-9]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function prettyChannelInfo(rawName) {
    const raw = (rawName || '').trim();
    const qMatch = raw.match(/\((1440p|1080p|720p|480p|360p|4K|UHD|FHD)\)/i);
    const geoBlocked = /\[geo-blocked\]/i.test(raw);
    const not247 = /\[not 24\/7\]/i.test(raw);
    const title = raw
      .replace(/\s*\((?:1440p|1080p|720p|480p|360p|4k|uhd|fhd|hd|sd)\)/gi, '')
      .replace(/\s*\[(?:geo-blocked|not 24\/7)\]/gi, '')
      .replace(/\s+/g, ' ')
      .trim() || raw;
    return { title, quality: qMatch ? qMatch[1] : '', geoBlocked, not247 };
  }

  function attr(line, key) {
    const m = line.match(new RegExp(key + '=\\"([^\\"]*)\\"', 'i'))
      || line.match(new RegExp(key + "='([^']*)'", 'i'));
    return m ? m[1].trim() : '';
  }

  function parseM3U(text, sourceId = 'manual', sourceName = 'Manuel') {
    const items = [];
    if (!text) return items;
    const lines = text.replace(/^\uFEFF/, '').split(/\r?\n/);
    let cur = null;
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i].trim();
      if (!line) continue;
      if (line.startsWith('#EXTINF')) {
        const comma = line.lastIndexOf(',');
        const name = (comma >= 0 ? line.slice(comma + 1) : '').trim() || attr(line, 'tvg-name') || 'Adsız Kanal';
        const id = attr(line, 'tvg-id');
        let country = attr(line, 'tvg-country').toUpperCase();
        if (!country && id) {
          const cm = id.match(/\.([a-z]{2})(?:@|$)/i);
          if (cm) country = cm[1].toUpperCase();
        }
        cur = {
          n: name,
          l: attr(line, 'tvg-logo'),
          g: (attr(line, 'group-title') || 'Genel').split(';')[0].trim() || 'Genel',
          c: country,
          id,
          ua: attr(line, 'http-user-agent'),
          ref: attr(line, 'http-referrer') || attr(line, 'http-referer'),
          s: sourceId,
          sn: sourceName
        };
      } else if (line.startsWith('#EXTGRP:') && cur) {
        cur.g = line.slice(8).trim() || cur.g;
      } else if (line.startsWith('#EXTVLCOPT:') && cur) {
        const opt = line.slice(11).trim();
        const eq = opt.indexOf('=');
        if (eq > 0) {
          const k = opt.slice(0, eq).toLowerCase();
          const v = opt.slice(eq + 1).trim();
          if (k === 'http-user-agent') cur.ua = v;
          if (k === 'http-referrer' || k === 'http-referer') cur.ref = v;
        }
      } else if (!line.startsWith('#')) {
        if (/^(https?|rtsp|rtsps|rtmp|rtmps|mms):\/\//i.test(line)) {
          if (cur) {
            cur.u = line;
            items.push(cur);
            cur = null;
          } else {
            let fallbackName = 'Yayın';
            try {
              const u = new URL(line);
              const seg = u.pathname.split('/').filter(Boolean).pop() || u.hostname;
              fallbackName = seg.replace(/\.(m3u8?|mpd|ts|mp4|flv)$/i, '') || u.hostname;
            } catch { /* yoksay */ }
            items.push({ n: fallbackName, u: line, l: '', g: 'Genel', c: '', id: '', ua: '', ref: '', s: sourceId, sn: sourceName });
          }
        }
      }
    }
    return items;
  }

  // ---------------- Kaynak Önbelleği ----------------
  async function ensureSourceLoaded(src, force = false) {
    const cached = m3uCache[src.id];
    if (String(src.url || '').startsWith('local://')) {
      return (cached && Array.isArray(cached.items))
        ? { items: cached.items, fromCache: true }
        : { items: [], error: 'Yerel M3U önbelleği bulunamadı; 📂 Dosya Seç ile tekrar ekleyin' };
    }
    const fresh = cached && Array.isArray(cached.items) && (Date.now() - cached.fetchedAt < CACHE_TTL_MS);
    if (!force && fresh) return { items: cached.items, fromCache: true };

    const res = await httpFetchText(src.url);
    if (res.status >= 200 && res.status < 400 && res.body && (res.body.includes('#EXT') || res.body.includes('://'))) {
      const items = parseM3U(res.body, src.id, src.name);
      if (items.length > 0) {
        m3uCache[src.id] = { fetchedAt: Date.now(), items };
        scheduleSaveCache();
        return { items, fromCache: false };
      }
    }
    if (cached && Array.isArray(cached.items)) {
      return { items: cached.items, fromCache: true, warn: res.error || ('HTTP ' + res.status) };
    }
    return { items: [], error: res.error || ('HTTP ' + res.status) };
  }

  async function gatherEnabledChannels(forceRefresh = false, onProgress = null) {
    const enabled = state.sources.filter(s => s.enabled);
    const all = [];
    const errors = [];
    for (let i = 0; i < enabled.length; i++) {
      const src = enabled[i];
      if (onProgress) onProgress(`Kaynak taranıyor (${i + 1}/${enabled.length}): ${src.name}`, Math.round(((i + 0.2) / enabled.length) * 40));
      const r = await ensureSourceLoaded(src, forceRefresh);
      if (r.error) errors.push(`${src.name}: ${r.error}`);
      for (let j = 0; j < r.items.length; j++) all.push(r.items[j]);
    }
    return { all, errors };
  }

  // ---------------- Yerel Akıllı Arama + Gemini YZ ----------------
  function expandLocalAliases(qClean, qComp) {
    const aliases = new Set([qClean]);
    const groups = new Set();
    for (const grp of ALIAS_GROUPS) {
      const hit = grp.some(a => {
        const ac = cleanChannelName(a);
        return ac === qClean || ac.replace(/\s+/g, '') === qComp || (qComp.length >= 3 && ac.replace(/\s+/g, '').includes(qComp));
      });
      if (hit) grp.forEach(a => aliases.add(cleanChannelName(a)));
    }
    for (const intent of LOCAL_INTENTS) {
      const hit = intent.triggers.some(t => qClean.includes(t) || qComp.includes(t.replace(/\s+/g, '')));
      if (hit) {
        intent.groups.forEach(g => groups.add(g));
        intent.names.forEach(n => aliases.add(cleanChannelName(n)));
      }
    }
    return { aliases: [...aliases], groups: [...groups] };
  }

  function diceSimilarity(a, b) {
    if (!a || !b) return 0;
    if (a === b) return 1;
    if (a.length < 2 || b.length < 2) return 0;
    const map = new Map();
    for (let i = 0; i < a.length - 1; i++) {
      const bg = a.slice(i, i + 2);
      map.set(bg, (map.get(bg) || 0) + 1);
    }
    let matches = 0;
    for (let i = 0; i < b.length - 1; i++) {
      const bg = b.slice(i, i + 2);
      const cnt = map.get(bg) || 0;
      if (cnt > 0) { matches++; map.set(bg, cnt - 1); }
    }
    return (2 * matches) / (a.length + b.length - 2);
  }

  function scoreCandidates(allItems, query, aiPlan = null) {
    const qClean = cleanChannelName(query);
    const qComp = qClean.replace(/\s+/g, '');
    const qTokens = qClean.split(' ').filter(Boolean);
    const localExp = expandLocalAliases(qClean, qComp);

    const extraAliases = new Set(localExp.aliases);
    if (aiPlan && Array.isArray(aiPlan.aliases)) {
      aiPlan.aliases.forEach(a => { const c = cleanChannelName(a); if (c) extraAliases.add(c); });
    }
    const extraAliasArr = [...extraAliases].map(a => ({ clean: a, comp: a.replace(/\s+/g, '') }));

    const targetGroups = new Set(localExp.groups);
    if (aiPlan && Array.isArray(aiPlan.categories)) {
      aiPlan.categories.forEach(g => targetGroups.add(cleanChannelName(g)));
    }
    const targetGroupArr = [...targetGroups].filter(Boolean);
    const preferredCountry = (aiPlan && aiPlan.countryHint) ? aiPlan.countryHint.toUpperCase() : (state.settings.country || 'TR').toUpperCase();

    const scored = [];
    for (let i = 0; i < allItems.length; i++) {
      const ch = allItems[i];
      const nClean = cleanChannelName(ch.n);
      const nComp = nClean.replace(/\s+/g, '');
      const gClean = cleanChannelName(ch.g);
      let s = 0;

      if (nComp === qComp && qComp) s += 130;
      else if (nClean === qClean && qClean) s += 120;
      else if (qComp.length >= 2 && nComp.startsWith(qComp)) s += 95;
      else if (qComp.length >= 2 && nComp.includes(qComp)) s += 75;

      if (qTokens.length > 0) {
        let hitTokens = 0;
        for (const t of qTokens) if (nClean.includes(t)) hitTokens++;
        if (hitTokens === qTokens.length) s += 68;
        else if (hitTokens > 0) s += Math.round((hitTokens / qTokens.length) * 38);
      }

      for (const al of extraAliasArr) {
        if (!al.comp || al.clean === qClean) continue;
        if (nComp === al.comp) { s += 90; break; }
        if (nComp.includes(al.comp)) { s += 56; break; }
      }

      if (targetGroupArr.length && gClean) {
        for (const tg of targetGroupArr) if (gClean.includes(tg)) { s += 38; break; }
      }

      if (s < 40 && qComp.length >= 3) {
        const sim = diceSimilarity(qComp, nComp);
        if (sim >= 0.62) s += Math.round(sim * 50);
      }

      if (s <= 0) continue;

      if (preferredCountry && ch.c === preferredCountry) s += 36;
      if (ch.n.includes('1080p') || ch.n.includes('1440p')) s += 4;
      else if (ch.n.includes('720p')) s += 2;
      if (/geo-blocked/i.test(ch.n) && ch.c && ch.c !== preferredCountry) s -= 22;
      if (/not 24\/7/i.test(ch.n)) s -= 10;

      scored.push({ ...ch, score: s, probe: null });
    }

    scored.sort((a, b) => b.score - a.score);

    const seenUrl = new Set();
    const unique = [];
    for (const item of scored) {
      if (seenUrl.has(item.u)) continue;
      seenUrl.add(item.u);
      unique.push(item);
      if (unique.length >= 80) break;
    }
    return unique;
  }

  function addSearchHistory(q) {
    const clean = q.trim();
    if (!clean) return;
    state.history = [clean, ...state.history.filter(x => x.toLowerCase() !== clean.toLowerCase())].slice(0, 6);
    saveState();
    renderQuickChips();
  }

  async function callGeminiJson(prompt) {
    const key = (state.settings.geminiKey || '').trim();
    if (!key) return null;
    const models = [state.settings.geminiModel || 'gemini-2.5-flash', 'gemini-flash-latest'];
    const tried = new Set();

    for (const model of models) {
      if (!model || tried.has(model)) continue;
      tried.add(model);
      const url = `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(key)}`;
      const body = {
        contents: [{ parts: [{ text: prompt }] }],
        generationConfig: { temperature: 0.2, responseMimeType: 'application/json' }
      };
      const res = await httpPostJson(url, { 'Content-Type': 'application/json' }, body);
      if (res.status >= 200 && res.status < 300 && res.body) {
        const data = JSON.parse(res.body);
        const text = data?.candidates?.[0]?.content?.parts?.[0]?.text || '';
        const clean = text.replace(/^```json\s*/i, '').replace(/```\s*$/, '').trim();
        return JSON.parse(clean);
      }
      if (res.status !== 404) {
        let msg = res.error || ('HTTP ' + res.status);
        try { msg = JSON.parse(res.body)?.error?.message || msg; } catch { /* yoksay */ }
        throw new Error(msg);
      }
    }
    throw new Error('Gemini modeli bulunamadı');
  }

  async function askGeminiExpand(query) {
    const prompt =
      `Kullanıcı bir TV uygulamasında "${query}" yazarak canlı TV kanalı arıyor.\n` +
      `M3U listelerinde bu kanalı veya kategoriyi bulmak için şu JSON nesnesini döndür:\n` +
      `{"aliases":["olası kanal adları (en fazla 10 adet)"],"categories":["M3U group-title kelimeleri"],"countryHint":"TR veya varsa 2 harfli ülke kodu yoksa boş","note":"Kullanıcıya Türkçe 1 cümlelik kısa özet"}`;
    return await callGeminiJson(prompt);
  }

  async function askGeminiRerank(query, candidates) {
    const list = candidates.slice(0, 35).map((c, idx) => `${idx}|${c.n}|${c.g}|${c.c}`).join('\n');
    const prompt =
      `Kullanıcı araması: "${query}".\nAşağıdaki M3U adaylarından en alakalı olanları önem sırasına göre seç (en fazla 20 indeks).\n` +
      `Sadece JSON döndür: {"ids":[0,3,...],"note":"Kısa Türkçe açıklama"}\n\nAdaylar:\n${list}`;
    return await callGeminiJson(prompt);
  }

  // ---------------- Arama ve Tam Otomatik Kaydetme ----------------
  async function runSearch(query) {
    query = (query || '').trim();
    if (!query) return;
    addSearchHistory(query);
    const prog = $('#searchProgress');
    const bar = prog.querySelector('.bar');
    const pTxt = prog.querySelector('span');
    const noteEl = $('#aiNote');

    const setProg = (msg, pct) => {
      prog.hidden = false;
      bar.style.width = Math.max(4, Math.min(100, pct)) + '%';
      pTxt.textContent = msg;
    };

    noteEl.hidden = true;
    $('#resultsBar').hidden = true;
    $('#results').innerHTML = '';
    setProg('Arama başlatılıyor…', 8);

    let aiPlan = null;
    let aiUsed = false;
    let aiWarn = '';

    if ((state.settings.geminiKey || '').trim()) {
      setProg('Gemini YZ sorguyu genişletiyor…', 15);
      try {
        aiPlan = await askGeminiExpand(query);
        aiUsed = true;
      } catch (e) {
        aiWarn = 'Gemini yanıt veremedi (' + e.message + '); yerel akıllı arama kullanıldı.';
      }
    }

    const { all, errors } = await gatherEnabledChannels(false, (msg, pct) => setProg(msg, pct));
    if (all.length === 0) {
      prog.hidden = true;
      noteEl.hidden = false;
      noteEl.textContent = 'Hiçbir M3U kaynağından kanal okunamadı. ' + (errors.join(' · ') || 'Kaynaklar sekmesini kontrol edin.');
      return;
    }

    setProg(`${all.length.toLocaleString('tr-TR')} kanal içinde eşleştiriliyor…`, 48);
    let candidates = scoreCandidates(all, query, aiPlan);

    if (aiUsed && candidates.length > 3) {
      setProg('Gemini YZ en iyi eşleşmeleri sıralıyor…', 56);
      try {
        const rr = await askGeminiRerank(query, candidates);
        if (rr && Array.isArray(rr.ids) && rr.ids.length) {
          const picked = [];
          const usedIdx = new Set();
          for (const id of rr.ids) {
            if (Number.isInteger(id) && candidates[id] && !usedIdx.has(id)) {
              usedIdx.add(id);
              picked.push({ ...candidates[id], aiPicked: true, score: candidates[id].score + 100 });
            }
          }
          candidates.forEach((c, idx) => { if (!usedIdx.has(idx)) picked.push(c); });
          candidates = picked;
        }
        if (rr && rr.note) aiPlan = { ...(aiPlan || {}), note: rr.note };
      } catch { /* yereldeki sıralama kalsın */ }
    }

    lastSearchResults = candidates;
    renderSearchResults();

    if (candidates.length === 0) {
      prog.hidden = true;
      noteEl.hidden = false;
      noteEl.textContent = `"${query}" için açık M3U kaynaklarında eşleşme bulunamadı. "Ekle" sekmesinden manuel ekleyebilir veya "Kaynaklar"a yeni liste ekleyebilirsiniz.`;
      return;
    }

    const noteParts = [];
    if (aiPlan?.note) noteParts.push('✨ ' + aiPlan.note);
    if (aiWarn) noteParts.push('⚠️ ' + aiWarn);
    if (errors.length) noteParts.push('⚠️ Bazı kaynaklar yüklenemedi: ' + errors.join(', '));
    if (noteParts.length) {
      noteEl.hidden = false;
      noteEl.textContent = noteParts.join(' · ');
    }

    if (state.settings.autoTest) {
      const limit = Math.min(candidates.length, Math.max(3, Number(state.settings.testCount) || 30));
      let done = 0;
      const queue = candidates.slice(0, limit);
      const worker = async () => {
        while (queue.length) {
          const item = queue.shift();
          item.probe = { testing: true };
          renderSearchResults();
          let pr = await probeStream(item.u, item.ua, item.ref);
          if (!HAS_NATIVE && pr.ok === true) {
            pr = await verifyAndPickBestEngine(item.u, item.ua, item.ref, pr);
          }
          item.probe = pr;
          done++;
          setProg(`Linkler & motorlar test ediliyor (${done}/${limit})…`, 60 + Math.round((done / limit) * 35));
          renderSearchResults();
        }
      };
      await Promise.all([worker(), worker(), worker(), worker(), worker()]);

      lastSearchResults.sort((a, b) => {
        const rank = (x) => x.probe?.ok === true ? 2 : (x.probe?.ok === null ? 1 : (x.probe?.ok === false ? -1 : 0));
        const diff = rank(b) - rank(a);
        if (diff !== 0) return diff;
        if (b.score !== a.score) return b.score - a.score;
        return (a.probe?.ms || 9999) - (b.probe?.ms || 9999);
      });
      renderSearchResults();
    }

    if (state.settings.autoSave && lastSearchResults.length) {
      const groups = getWorkingSearchGroups(lastSearchResults);
      if (!groups.length) {
        const brokenCnt = lastSearchResults.filter(x => x.probe?.ok === false).length;
        toast(brokenCnt ? `Çalışan kanal bulunamadı (${brokenCnt} bozuk kanal hariç tutuldu)` : 'Kaydedilecek çalışan kanal bulunamadı');
      } else if (state.settings.confirmSave !== false) {
        prog.hidden = true;
        openSearchSavePrompt(groups);
        return;
      } else {
        const savedCount = saveSearchGroups(groups);
        if (savedCount > 0) {
          toast(`💾 ${savedCount} çalışan kanal uygun motoruyla kaydedildi`);
        }
      }
    }

    prog.hidden = true;
  }

  function getWorkingSearchGroups(results) {
    let pool = results.filter(x => x.probe?.ok === true);
    if (!pool.length && !HAS_NATIVE && state.settings.autoTest) {
      pool = results.filter(x => x.probe && x.probe.ok !== false);
    }
    if (!pool.length && !state.settings.autoTest) {
      pool = results.filter(x => !x.probe || x.probe.ok !== false).slice(0, 30);
    }
    if (state.settings.autoSaveMode === 'best' && pool.length) {
      const best = pool[0];
      const bestKey = cleanChannelName(best.n) || best.u;
      pool = pool.filter(x => (cleanChannelName(x.n) || x.u) === bestKey).slice(0, 3);
    }
    const groups = new Map();
    for (const c of pool) {
      const key = cleanChannelName(c.n) || c.u;
      if (!groups.has(key)) groups.set(key, []);
      groups.get(key).push(c);
    }
    return [...groups.values()];
  }

  function saveSearchGroups(groupArr) {
    if (!Array.isArray(groupArr) || !groupArr.length) return 0;
    let touched = 0;
    for (const arr of groupArr) {
      const res = saveChannelCandidate(arr[0], arr.slice(1, 4), true);
      if (res.addedUrl) touched++;
    }
    saveState();
    renderChannels();
    renderSearchResults();
    return touched || groupArr.length;
  }

  function openSearchSavePrompt(groups) {
    if (!groups || !groups.length) {
      const brokenSkipped = lastSearchResults.filter(x => x.probe?.ok === false).length;
      return toast(brokenSkipped ? `Çalışan kanal bulunamadı (${brokenSkipped} bozuk kanal hariç tutuldu)` : 'Kaydedilecek çalışan kanal bulunamadı');
    }
    const modal = $('#modal');
    const box = $('#modalBox');
    const brokenSkipped = lastSearchResults.filter(x => x.probe?.ok === false).length;
    const rows = groups.map((arr, idx) => {
      const primary = arr[0];
      const info = prettyChannelInfo(primary.n);
      const alreadySaved = arr.some(x => isUrlSaved(x.u));
      const engLabel = primary.probe?.engine ? (ENGINE_SHORT[primary.probe.engine] || primary.probe.engine) : '';
      const msTxt = primary.probe?.ms ? `${primary.probe.ms} ms` : 'Hazır';
      const bkTxt = arr.length > 1 ? ` · +${arr.length - 1} yedek` : '';
      return `
        <label style="display:flex;align-items:center;gap:10px;padding:8px 10px;border-bottom:1px solid var(--line);margin:0;color:var(--text)">
          <input type="checkbox" data-ss-idx="${idx}" ${alreadySaved ? '' : 'checked'} style="width:18px;height:18px;margin:0;flex-shrink:0">
          <span style="flex:1;min-width:0">
            <b>${esc(info.title)}</b>
            ${engLabel ? `<span class="badge eng">${esc(engLabel)}</span>` : ''}
            ${alreadySaved ? '<span class="badge">✔ Kayıtlı</span>' : ''}
            <span class="muted small" style="display:block">${esc(msTxt)}${esc(bkTxt)} · ${esc(primary.sn)}</span>
          </span>
        </label>`;
    }).join('');

    box.innerHTML = `
      <h3>✨ Çalışan Kanalları Kaydet (${groups.length})</h3>
      <p class="muted small">Çalışmayan kanallar hariç tutuldu${brokenSkipped ? ` (${brokenSkipped} bozuk link elendi)` : ''}. Kaydetmek istediklerinizi seçip onaylayın:</p>
      <div class="row wrap" style="margin:6px 0">
        <button class="ghost" id="ssToggleAll">Tümünü Seç / Bırak</button>
        <button class="ghost" id="ssOnlyNew">🆕 Yalnızca Yeniler</button>
      </div>
      <div class="import-list" style="max-height:280px">${rows}</div>
      <div class="row wrap" style="margin-top:12px">
        <button class="primary" id="ssConfirm">💾 Seçilenleri Kaydet</button>
        <button class="ghost" id="ssCancel">Vazgeç</button>
      </div>`;

    modal.hidden = false;
    const syncCountBtn = () => {
      const chks = [...box.querySelectorAll('[data-ss-idx]')];
      const n = chks.filter(c => c.checked).length;
      const btn = $('#ssConfirm');
      if (btn) btn.textContent = `💾 Seçilenleri Kaydet (${n})`;
    };
    if (box.querySelectorAll('[data-ss-idx]:checked').length === 0) {
      box.querySelectorAll('[data-ss-idx]').forEach(c => { c.checked = true; });
    }
    syncCountBtn();

    box.querySelectorAll('[data-ss-idx]').forEach(c => { c.onchange = syncCountBtn; });
    $('#ssToggleAll').onclick = () => {
      const chks = [...box.querySelectorAll('[data-ss-idx]')];
      const allSel = chks.every(c => c.checked);
      chks.forEach(c => { c.checked = !allSel; });
      syncCountBtn();
    };
    $('#ssOnlyNew').onclick = () => {
      box.querySelectorAll('[data-ss-idx]').forEach(c => {
        const arr = groups[Number(c.dataset.ssIdx)];
        c.checked = !arr.some(x => isUrlSaved(x.u));
      });
      syncCountBtn();
    };
    $('#ssCancel').onclick = () => { modal.hidden = true; };
    $('#ssConfirm').onclick = () => {
      const chosen = [];
      box.querySelectorAll('[data-ss-idx]').forEach(c => {
        if (c.checked) chosen.push(groups[Number(c.dataset.ssIdx)]);
      });
      if (!chosen.length) return toast('En az 1 kanal seçin veya Vazgeç’e basın');
      const count = saveSearchGroups(chosen);
      modal.hidden = true;
      toast(`💾 ${count} çalışan kanal uygun motoruyla kaydedildi`);
    };
    setTimeout(() => { $('#ssConfirm')?.focus(); }, 25);
  }

  function saveAllWorkingCandidates() {
    return saveSearchGroups(getWorkingSearchGroups(lastSearchResults));
  }

  // ---------------- Kanal Kaydetme / Birleştirme ----------------
  function isUrlSaved(url) {
    return state.channels.some(ch => ch.urls.some(u => u.url === url));
  }

  function removeSavedCandidate(cand) {
    const targetUrl = (cand?.u || cand?.url || '').trim();
    if (!targetUrl) return '';
    let removedName = '';
    const next = [];
    for (const ch of state.channels) {
      const had = ch.urls.some(u => u.url === targetUrl);
      if (!had) { next.push(ch); continue; }
      removedName = removedName || ch.name;
      const kept = ch.urls.filter(u => u.url !== targetUrl);
      if (kept.length > 0) {
        ch.urls = kept;
        ch.updatedAt = Date.now();
        next.push(ch);
      } else {
        recordTombstone(ch);
      }
    }
    state.channels = next;
    saveState();
    return removedName;
  }

  function saveChannelCandidatesBatch(items) {
    if (!Array.isArray(items) || !items.length) return 0;
    const byName = new Map();
    const byUrl = new Map();
    for (const ch of state.channels) {
      const k = cleanChannelName(ch.name);
      if (k && !byName.has(k)) byName.set(k, ch);
      if (Array.isArray(ch.urls)) {
        for (const u of ch.urls) {
          if (u?.url && !byUrl.has(u.url)) byUrl.set(u.url, ch);
        }
      }
    }
    let added = 0;
    const now = Date.now();
    const makeUrlObj = (c) => ({
      url: c.u,
      ua: c.ua || c.probe?.recommendedUa || '',
      ref: c.ref || '',
      ok: c.probe ? c.probe.ok : null,
      ms: c.probe ? c.probe.ms : 0,
      engine: c.probe?.engine || '',
      lastCheck: c.probe ? now : 0
    });
    const toInsert = [];
    for (let idx = 0; idx < items.length; idx++) {
      const cand = items[idx];
      if (!cand || !cand.u) continue;
      const cleanTarget = cleanChannelName(cand.n);
      const existing = (cleanTarget && byName.get(cleanTarget)) || byUrl.get(cand.u);
      const candEngine = cand.probe?.engine || suggestEngineFromProbe(detectStreamKind(cand.u), !HAS_NATIVE, !!(cand.ua || cand.ref));
      if (existing) {
        if (!existing.logo && cand.l) existing.logo = cand.l;
        if ((!existing.engine || (!existing.engineLocked && cand.probe?.ok === true)) && candEngine) {
          existing.engine = candEngine;
        }
        if (!existing.urls.some(u => u.url === cand.u)) {
          const maxTombTs = clearTombstonesForChannel({ id: existing.id, name: cand.n, urls: [cand.u] });
          const addTs = Math.max(now, maxTombTs + 1);
          const uo = makeUrlObj(cand);
          if (uo.ok === true) existing.urls.unshift(uo);
          else existing.urls.push(uo);
          existing.addedAt = Math.max(existing.addedAt || 0, addTs);
          existing.updatedAt = Math.max(existing.updatedAt || 0, addTs);
          byUrl.set(cand.u, existing);
          added++;
        }
      } else {
        const maxTombTs = clearTombstonesForChannel({ name: cand.n, urls: [cand.u] });
        const addTs = Math.max(now, maxTombTs + 1);
        const created = {
          id: 'ch_' + now + '_' + idx + '_' + Math.random().toString(36).slice(2, 5),
          name: prettyChannelInfo(cand.n).title,
          logo: cand.l || '',
          group: cand.g || 'Genel',
          engine: candEngine || 'auto',
          urls: [makeUrlObj(cand)],
          favorite: false,
          addedAt: addTs,
          updatedAt: addTs,
          source: cand.sn || 'Manuel'
        };
        toInsert.push(created);
        if (cleanTarget) byName.set(cleanTarget, created);
        byUrl.set(cand.u, created);
        added++;
      }
    }
    if (toInsert.length) {
      state.channels.unshift(...toInsert.reverse());
    }
    saveState();
    return added;
  }

  function saveChannelCandidate(cand, extraBackups = [], skipSave = false) {
    const cleanTarget = cleanChannelName(cand.n);
    const makeUrlObj = (c) => ({
      url: c.u,
      ua: c.ua || c.probe?.recommendedUa || '',
      ref: c.ref || '',
      ok: c.probe ? c.probe.ok : null,
      ms: c.probe ? c.probe.ms : 0,
      engine: c.probe?.engine || '',
      lastCheck: c.probe ? Date.now() : 0
    });

    let existing = state.channels.find(ch =>
      cleanChannelName(ch.name) === cleanTarget || ch.urls.some(u => u.url === cand.u)
    );
    let addedUrl = false;
    const now = Date.now();
    const allUrls = [cand, ...extraBackups].map(x => x?.u).filter(Boolean);
    const maxTombTs = clearTombstonesForChannel({ id: existing?.id, name: cand.n, urls: allUrls });
    const addTs = Math.max(now, maxTombTs + 1);
    const candEngine = cand.probe?.engine || suggestEngineFromProbe(detectStreamKind(cand.u), !HAS_NATIVE, !!(cand.ua || cand.ref));

    if (existing) {
      if (!existing.logo && cand.l) existing.logo = cand.l;
      if ((!existing.engine || (!existing.engineLocked && cand.probe?.ok === true)) && candEngine) {
        existing.engine = candEngine;
      }
      for (const item of [cand, ...extraBackups]) {
        if (!existing.urls.some(u => u.url === item.u)) {
          const uo = makeUrlObj(item);
          if (uo.ok === true) existing.urls.unshift(uo);
          else existing.urls.push(uo);
          addedUrl = true;
        }
      }
      if (addedUrl) {
        existing.addedAt = Math.max(existing.addedAt || 0, addTs);
        existing.updatedAt = Math.max(existing.updatedAt || 0, addTs);
      } else if (cand.probe?.ok === true) {
        existing.updatedAt = Math.max(existing.updatedAt || 0, now);
      }
    } else {
      const urls = [makeUrlObj(cand)];
      for (const b of extraBackups) {
        if (!urls.some(u => u.url === b.u)) urls.push(makeUrlObj(b));
      }
      existing = {
        id: 'ch_' + now + '_' + Math.random().toString(36).slice(2, 6),
        name: prettyChannelInfo(cand.n).title,
        logo: cand.l || '',
        group: cand.g || 'Genel',
        engine: candEngine || 'auto',
        urls,
        favorite: false,
        addedAt: addTs,
        updatedAt: addTs,
        source: cand.sn || 'Manuel'
      };
      state.channels.unshift(existing);
      addedUrl = true;
    }

    if (!skipSave) saveState();
    return { channel: existing, addedUrl };
  }

  // ---------------- Çoklu Motorlu Oynatma + Otomatik Geçiş ----------------
  function detectWebEngine(url) {
    const kind = detectStreamKind(url);
    return candidateWebEngines(kind)[0] || 'html5';
  }

  function playChannelList(list, index, forcedEngine = null) {
    if (!list || !list.length) return;
    index = Math.max(0, Math.min(index, list.length - 1));
    const ch = list[index];
    if (ch.id) {
      state.lastChannelId = ch.id;
      saveState({ skipBackup: true, skipLan: true });
      renderResumeBar();
    }
    const settingEng = state.settings.engine || 'auto';
    const savedUrlEng = (ch.urls[0]?.engine && ch.urls[0].engine !== 'auto') ? ch.urls[0].engine : '';
    const savedChEng = (ch.engine && ch.engine !== 'auto') ? ch.engine : '';
    const chosen = forcedEngine || (settingEng !== 'auto' ? settingEng : (savedChEng || savedUrlEng || 'auto'));
    const firstUrl = ch.urls[0]?.url || '';

    if (chosen === 'external') {
      if (HAS_NATIVE) window.YZNative.playExternal(firstUrl, ch.name);
      else window.open(firstUrl, '_blank');
      return;
    }

    if (chosen === 'native' || (chosen === 'auto' && HAS_NATIVE)) {
      if (HAS_NATIVE) {
        const payload = list.map(c => ({ id: c.id || '', name: c.name, logo: c.logo || '', engine: c.engine || 'auto', urls: c.urls }));
        window.YZNative.playNative(JSON.stringify(payload), index);
        return;
      }
      if (chosen === 'native') toast('Media3 yalnızca Android APK üzerinde çalışır; web motoruna geçiliyor.');
    }

    const reqMode = forcedEngine || (settingEng !== 'auto' ? settingEng : 'auto');
    openWebPlayer(list, index, reqMode, 0, chosen === 'auto' ? null : chosen);
  }

  function deleteChannelById(id, toastMsg = '') {
    if (!id) return false;
    const ch = state.channels.find(c => c.id === id);
    if (!ch) return false;
    recordTombstone(ch);
    state.channels = state.channels.filter(c => c.id !== id);
    if (state.lastChannelId === id) state.lastChannelId = '';
    saveState();
    renderChannels();
    renderSearchResults();
    if (toastMsg) toast(toastMsg);
    return true;
  }

  window.onYZPlayerAction = (channelId, urlIndex, switchEngine, savedEngine, deleteChannelId) => {
    if (deleteChannelId) {
      const delCh = state.channels.find(c => c.id === deleteChannelId);
      deleteChannelById(deleteChannelId, `🗑️ "${delCh?.name || 'Kanal'}" silindi`);
      return;
    }
    const ch = channelId ? state.channels.find(c => c.id === channelId) : null;
    if (savedEngine && ch) {
      rememberWorkingEngine(ch, urlIndex || 0, savedEngine, true, true);
      toast(`💾 ${ch.name}: ${ENGINE_SHORT[savedEngine] || savedEngine} kaydedildi`);
    }
    if (switchEngine && ch) {
      const list = getFilteredChannels();
      const idx = list.findIndex(c => c.id === ch.id);
      if (switchEngine === '__try_web_all__') {
        if (idx >= 0) openWebPlayer(list, idx, 'auto', urlIndex || 0, null, ['native']);
        else openWebPlayer([ch], 0, 'auto', urlIndex || 0, null, ['native']);
        return;
      }
      if (idx >= 0) openWebPlayer(list, idx, switchEngine, urlIndex || 0, switchEngine, []);
      else openWebPlayer([ch], 0, switchEngine, urlIndex || 0, switchEngine, []);
    }
  };

  function destroyWebEngine() {
    if (activePlayer) {
      activePlayer.disposed = true;
      clearTimeout(activePlayer.stallTimer);
      if (typeof activePlayer.cleanup === 'function') {
        try { activePlayer.cleanup(); } catch { /* yoksay */ }
      }
    }
    clearTimeout(webBannerTimer);
    clearTimeout(webCueTimer);
    webBannerSeq++;
    const v = $('#video');
    v.oncanplay = null;
    v.onplaying = null;
    v.onerror = null;
    v.classList.remove('hide-raw-cue');
    v.pause();
    v.removeAttribute('src');
    v.load();
    $('#pAudio').hidden = true;
    $('#pSubs').hidden = true;
    if ($('#pSubBanner')) $('#pSubBanner').hidden = true;
  }

  function rememberWorkingEngine(ch, urlIndex, engineId, forceSave = false, lock = false) {
    if (!ch || !ch.id) return;
    const saved = state.channels.find(c => c.id === ch.id);
    if (!saved) return;
    let changed = false;
    if ((forceSave || !saved.engine || saved.engine === 'auto') && saved.engine !== engineId) {
      saved.engine = engineId;
      changed = true;
    }
    if (lock && !saved.engineLocked) {
      saved.engineLocked = true;
      changed = true;
    }
    if (saved.urls[urlIndex] && (forceSave || !saved.urls[urlIndex].engine) && saved.urls[urlIndex].engine !== engineId) {
      saved.urls[urlIndex].engine = engineId;
      saved.urls[urlIndex].ok = true;
      changed = true;
    }
    if (changed) {
      saved.updatedAt = Date.now();
      saveState();
      renderChannels();
    }
  }

  function isTurkishTrack(lang, label) {
    const l = (lang || '').toLowerCase();
    const n = trFold(label || '');
    return l.startsWith('tr') || l === 'tur' || n.includes('turk') || n.includes('turkish');
  }

  function pickBestSubtitleTrackIndex(tracks, getLang, getLabel) {
    if (!Array.isArray(tracks) || !tracks.length) return -1;
    let bestIdx = 0;
    let bestScore = -1;
    for (let i = 0; i < tracks.length; i++) {
      const lang = (getLang(tracks[i]) || '').toLowerCase();
      const label = getLabel(tracks[i]) || '';
      let sc = 10;
      if (isTurkishTrack(lang, label)) sc = 100;
      else if (lang.startsWith('en') || lang === 'eng') sc = 60;
      else if (lang && lang !== 'und') sc = 30;
      if (sc > bestScore) { bestScore = sc; bestIdx = i; }
    }
    return bestIdx;
  }

  function populateWebTracks(audioList, subList, onAudio, onSub, audioAutoInfo = null) {
    const aSel = $('#pAudio');
    const sSel = $('#pSubs');
    if (audioList && audioList.length > 0) {
      const hasTr = audioList.some(t => isTurkishTrack(t.lang, t.label));
      const activeItem = audioList.find(t => t.active);
      const isAuto = audioAutoInfo ? audioAutoInfo.isAuto : true;
      const activeLbl = activeItem?.label || '';
      const autoText = state.settings.autoTrAudio
        ? (hasTr ? 'Otomatik (Türkçe)' : `Otomatik (TR yok → ${activeLbl || 'Akış'})`)
        : `Otomatik (${activeLbl || 'Akış'})`;
      aSel.innerHTML = `<option value="auto" ${isAuto ? 'selected' : ''}>🔊 ${esc(autoText)}</option>` +
        audioList.map((t, i) => `<option value="${esc(t.id)}" ${!isAuto && t.active ? 'selected' : ''}>🔊 ${esc(t.label || ('Ses ' + (i + 1)))}</option>`).join('');
      aSel.hidden = false;
      aSel.onchange = () => onAudio(aSel.value);
    } else {
      aSel.hidden = true;
    }
    if (subList && subList.length > 0) {
      const anyActive = subList.some(t => t.active);
      sSel.innerHTML = `<option value="-1" ${!anyActive ? 'selected' : ''}>💬 Altyazı: Kapalı</option>` +
        subList.map((t, i) => `<option value="${esc(t.id)}" ${t.active ? 'selected' : ''}>💬 ${esc(t.label || ('Altyazı ' + (i + 1)))}</option>`).join('');
      sSel.hidden = false;
      sSel.onchange = () => onSub(sSel.value);
    } else {
      sSel.hidden = true;
    }
  }

  let lastWebCue = '';
  let webCueTimer = null;
  let webBannerTimer = null;
  let webBannerSeq = 0;
  const webTrCache = new Map();

  function syncWebPlayerSubButton() {
    const btn = $('#pSubToggle');
    if (!btn) return;
    btn.classList.toggle('primary', !!state.settings.autoTrSub);
    btn.classList.toggle('ghost', !state.settings.autoTrSub);
    btn.textContent = state.settings.autoTrSub ? '💬 Açık' : '💬';
  }

  function syncWebPlayerTtsButton() {
    const btn = $('#pTts');
    if (!btn) return;
    btn.classList.toggle('primary', !!state.settings.ttsSub);
    btn.classList.toggle('ghost', !state.settings.ttsSub);
    btn.textContent = state.settings.ttsSub ? '🗣️ Açık' : '🗣️';
  }

  function cleanWebSubText(s) {
    return String(s || '')
      .replace(/<[^>]+>/g, ' ')
      .replace(/\{\\[^}]+\}/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function stripWebWordOverlap(prev, next) {
    const pw = prev.split(' ');
    const nw = next.split(' ');
    const maxO = Math.min(pw.length, nw.length);
    for (let k = maxO; k >= 2; k--) {
      let ok = true;
      for (let i = 0; i < k; i++) {
        if (pw[pw.length - k + i].toLowerCase() !== nw[i].toLowerCase()) { ok = false; break; }
      }
      if (ok) return nw.slice(k).join(' ').trim();
    }
    return next;
  }

  function isLikelyTurkishWeb(text, trackLang = '') {
    const t = (text || '').trim();
    if (!t) return true;
    const hasUniqueTr = /[ğĞıİşŞ]/.test(t);
    const hasForeign = /[\u0400-\u04FF\u0600-\u06FF\u0370-\u03FF\u4E00-\u9FFFñÑáéíóúÁÉÍÓÚàèìòùÀÈÌÒÙêîôûÊÎÔÛäëïÿÄËÏß¿¡]/.test(t);
    if (hasForeign && !hasUniqueTr) return false;
    if (hasUniqueTr) return true;
    const tl = (trackLang || '').toLowerCase();
    if (tl && tl !== 'und' && !tl.startsWith('tr') && !tl.startsWith('tur')) return false;
    const lower = ' ' + t.toLowerCase().replace(/[^a-z0-9çöü]+/g, ' ') + ' ';
    const hits = ['ve', 'bir', 'bu', 'ama', 'çok', 'değil', 'degil', 'var', 'yok', 'için', 'icin', 'gibi', 'ne', 'ben', 'sen', 'biz', 'evet', 'hayır', 'hayir']
      .filter(w => lower.includes(' ' + w + ' ')).length;
    return hits >= 2;
  }

  async function translateWebSubtitleToTr(text) {
    const clean = cleanWebSubText(text);
    if (clean.length < 2) return clean;
    if (webTrCache.has(clean)) return webTrCache.get(clean);
    let result = '';
    if (state.settings.geminiKey) {
      try {
        const model = state.settings.geminiModel || 'gemini-flash-latest';
        const r = await httpPostJson(
          `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent?key=${encodeURIComponent(state.settings.geminiKey)}`,
          {},
          {
            contents: [{ parts: [{ text: 'Şu TV altyazısını kısa ve doğal günlük Türkçeye çevir, yalnız çeviriyi yaz:\n' + clean }] }],
            generationConfig: { temperature: 0.1, maxOutputTokens: 120 }
          }
        );
        if (r.status >= 200 && r.status < 300) {
          const j = safeJsonParse(r.body);
          const txt = j?.candidates?.[0]?.content?.parts?.[0]?.text?.trim() || '';
          if (txt) result = txt;
        }
      } catch { /* gtx'e düş */ }
    }
    if (!result) {
      try {
        const gUrl = 'https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=tr&dt=t&q=' + encodeURIComponent(clean);
        const r = await httpFetchText(gUrl);
        if (r.status >= 200 && r.status < 300 && r.body) {
          const arr = safeJsonParse(r.body, null);
          if (Array.isArray(arr) && Array.isArray(arr[0])) {
            result = arr[0].map(s => (Array.isArray(s) && s[0]) ? s[0] : '').join('').trim();
          }
        }
      } catch { /* yoksay */ }
    }
    if (result) {
      if (webTrCache.size >= 120) {
        const firstKey = webTrCache.keys().next().value;
        webTrCache.delete(firstKey);
      }
      webTrCache.set(clean, result);
    }
    return result || clean;
  }

  function showWebSubBanner(text, hideRawCue = true) {
    const b = $('#pSubBanner');
    const v = $('#video');
    if (!b) return;
    if (v) v.classList.toggle('hide-raw-cue', hideRawCue);
    b.textContent = text;
    b.hidden = false;
    clearTimeout(webBannerTimer);
    webBannerTimer = setTimeout(() => {
      if ($('#pSubBanner')) $('#pSubBanner').hidden = true;
    }, 4500);
  }

  function speakWebCue(text, force = false) {
    if ((!state.settings.ttsSub && !force) || !('speechSynthesis' in window)) return;
    const clean = cleanWebSubText(text);
    if (!clean) return;
    const v = $('#video');
    // Kuyruk birikmesini önlemek için eski bekleyen satırları iptal ederek senkronu koru
    if (!force && (window.speechSynthesis.pending || window.speechSynthesis.speaking)) {
      window.speechSynthesis.cancel();
    }
    const u = new SpeechSynthesisUtterance(clean);
    u.lang = 'tr-TR';
    u.rate = Number(state.settings.ttsRate) || 1.08;
    const trVoice = window.speechSynthesis.getVoices().find(x => (x.lang || '').toLowerCase().startsWith('tr'));
    if (trVoice) {
      try { u.voice = trVoice; } catch { /* yoksay */ }
    }
    u.onstart = () => { if (v && !force) v.volume = Math.min(v.volume, 0.25); };
    u.onend = u.onerror = () => {
      if (v && !force && !window.speechSynthesis.pending && !window.speechSynthesis.speaking) v.volume = 1.0;
    };
    window.speechSynthesis.speak(u);
  }

  async function processWebCue(rawText, trackLang = '') {
    const raw = cleanWebSubText(rawText);
    if (!raw || raw === lastWebCue || (lastWebCue.length > 6 && lastWebCue.includes(raw))) return;
    let toSpeak = raw;
    if (lastWebCue && raw.startsWith(lastWebCue)) {
      toSpeak = raw.substring(lastWebCue.length).trim();
    } else if (lastWebCue) {
      toSpeak = stripWebWordOverlap(lastWebCue, raw);
    }
    lastWebCue = raw;
    const ts = Date.now();
    const isTr = isLikelyTurkishWeb(raw, trackLang);

    if (state.settings.autoTrSub) {
      const seq = ++webBannerSeq;
      if (isTr) {
        const v = $('#video');
        if (v) v.classList.remove('hide-raw-cue');
        if ($('#pSubBanner')) $('#pSubBanner').hidden = true;
      } else {
        const translatedFull = await translateWebSubtitleToTr(raw);
        if (state.settings.autoTrSub && activePlayer && seq === webBannerSeq && translatedFull) {
          showWebSubBanner(translatedFull, true);
        }
      }
    }

    if (state.settings.ttsSub && toSpeak.length >= 2) {
      let spoken = toSpeak;
      if (!isLikelyTurkishWeb(toSpeak, trackLang)) {
        spoken = await translateWebSubtitleToTr(toSpeak);
      }
      if (!state.settings.ttsSub || !activePlayer) return;
      if (Date.now() - ts > 3200) return; // Çok gecikmişse senkronu bozmamak için atla
      speakWebCue(spoken, false);
    }
  }

  function attachWebCueWatcher(videoEl) {
    const syncModes = () => {
      if (!videoEl.textTracks) return;
      const wantAny = !!(state.settings.autoTrSub || state.settings.ttsSub);
      let anyEnabled = false;
      for (let i = 0; i < videoEl.textTracks.length; i++) {
        const tr = videoEl.textTracks[i];
        if (!wantAny) {
          if (tr.mode !== 'disabled') tr.mode = 'disabled';
          continue;
        }
        if (tr.mode === 'showing' || tr.mode === 'hidden') anyEnabled = true;
      }
      if (wantAny && !anyEnabled && videoEl.textTracks.length > 0) {
        const tracksArr = [...videoEl.textTracks];
        const idx = pickBestSubtitleTrackIndex(tracksArr, t => t.language, t => t.label);
        if (idx >= 0) tracksArr[idx].mode = state.settings.autoTrSub ? 'showing' : 'hidden';
      }
    };
    const bindTrack = (tr) => {
      if (!tr || tr._yzBound) return;
      tr._yzBound = true;
      tr.oncuechange = () => {
        if (!state.settings.autoTrSub && !state.settings.ttsSub) return;
        const active = tr.activeCues ? [...tr.activeCues].map(c => c.text || '').join(' ').trim() : '';
        if (!active) return;
        clearTimeout(webCueTimer);
        webCueTimer = setTimeout(() => processWebCue(active, tr.language || ''), 90);
      };
    };
    const scan = () => {
      if (!videoEl.textTracks) return;
      for (let i = 0; i < videoEl.textTracks.length; i++) bindTrack(videoEl.textTracks[i]);
      syncModes();
    };
    scan();
    if (videoEl.textTracks) videoEl.textTracks.onaddtrack = scan;
    videoEl._yzSyncCueModes = syncModes;
  }

  async function openWebPlayer(list, index, requestedEngine = 'auto', urlIndex = 0, forceSingleEngine = null, triedEngines = []) {
    destroyWebEngine();
    lastWebCue = '';
    if ('speechSynthesis' in window) window.speechSynthesis.cancel();
    const playerEl = $('#player');
    const v = $('#video');
    const ch = list[index];
    const stream = ch.urls[urlIndex];
    if (!stream) return;

    playerEl.hidden = false;
    syncWebPlayerSubButton();
    syncWebPlayerTtsButton();
    attachWebCueWatcher(v);
    showPlayerBarTemporarily();

    const kind = detectStreamKind(stream.url);
    const nativeAlreadyTried = triedEngines.includes('native');
    const savedUrlEngine = (stream.engine && stream.engine !== 'auto') ? stream.engine : '';
    const savedChEngine = (ch.engine && ch.engine !== 'auto') ? ch.engine : '';
    let engine = forceSingleEngine;
    if (!engine) {
      if (requestedEngine === 'auto') {
        if (HAS_NATIVE && !nativeAlreadyTried) {
          engine = savedChEngine || savedUrlEngine || 'native';
        } else {
          const webSavedUrl = (savedUrlEngine && savedUrlEngine !== 'native') ? savedUrlEngine : '';
          const webSavedCh = (savedChEngine && savedChEngine !== 'native') ? savedChEngine : '';
          const firstUntried = candidateWebEngines(kind).find(e => !triedEngines.includes(e));
          engine = (webSavedUrl && !triedEngines.includes(webSavedUrl))
            ? webSavedUrl
            : ((webSavedCh && !triedEngines.includes(webSavedCh)) ? webSavedCh : (firstUntried || detectWebEngine(stream.url)));
        }
      } else {
        engine = requestedEngine;
      }
    }
    if (engine === 'native' && !HAS_NATIVE) engine = detectWebEngine(stream.url);

    $('#pTitle').textContent = `${ch.name} · ${ENGINE_SHORT[engine] || engine}` + (ch.urls.length > 1 ? ` (${urlIndex + 1}/${ch.urls.length})` : '');
    $('#pEngine').value = requestedEngine === 'auto' ? 'auto' : engine;
    const msgEl = $('#pMsg');
    msgEl.innerHTML = '';

    if (engine === 'native') {
      closeWebPlayer();
      window.YZNative.playNative(JSON.stringify(list.map(c => ({ id: c.id || '', name: c.name, logo: c.logo || '', engine: c.engine || 'auto', urls: c.urls }))), index);
      return;
    }
    if (engine === 'external') {
      if (HAS_NATIVE) window.YZNative.playExternal(stream.url, ch.name);
      else window.open(stream.url, '_blank');
      return;
    }
    if (/^(rtsp|rtmp|rtmps|mms):\/\//i.test(stream.url)) {
      msgEl.innerHTML = `${esc(stream.url.split(':')[0].toUpperCase())} akışları tarayıcıda doğrudan oynatılamaz.`
        + (HAS_NATIVE ? ` <button class="primary" onclick="window._yzFallbackNative()">Media3 ile Aç</button>` : '');
      activePlayer = { list, index, requestedEngine, activeEngine: engine, urlIndex, triedEngines, disposed: false, stallTimer: null, cleanup: null };
      return;
    }

    const nextCascade = triedEngines.includes(engine) ? [...triedEngines] : [...triedEngines, engine];
    const session = {
      list,
      index,
      requestedEngine,
      activeEngine: engine,
      urlIndex,
      triedEngines: nextCascade,
      disposed: false,
      stallTimer: null,
      cleanup: null
    };
    activePlayer = session;

    let settled = false;
    let hasDecoded = false;
    const isDeadSession = () => session.disposed || activePlayer !== session || settled;

    const offerDeleteDeadChannel = (reasonDetail, allTried) => {
      const isSaved = Boolean(ch && ch.id && state.channels.some(c => c.id === ch.id));
      if (!isSaved) return;
      const modal = $('#modal');
      const box = $('#modalBox');
      if (!modal || !box) return;
      const titleText = allTried
        ? '⚠️ Yayın Hiçbir Motorda Çalışmadı'
        : '⚠️ Yayın Açılamadı';
      const hintText = allTried
        ? 'Mevcut tüm oynatıcı motorları ve yedek bağlantılar denendi ancak bu kanal açılamadı. Listeden silmek ister misiniz?'
        : 'Seçili oynatıcı motoru yayını açamadı. Kanalı silebilir veya tüm motorlarla tekrar deneyebilirsiniz.';
      box.innerHTML = `
        <h3 style="margin:0 0 8px 0">${titleText}</h3>
        <p style="margin:0 0 8px 0"><strong>${esc(ch.name)}</strong></p>
        <p style="margin:0 0 10px 0;opacity:.85;font-size:.92em">${hintText}</p>
        ${reasonDetail ? `<p style="margin:0 0 12px 0;opacity:.7;font-size:.82em">Hata: ${esc(String(reasonDetail))}</p>` : ''}
        <div style="display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap;margin-top:14px">
          <button id="btnFailDelCancel" type="button">Kalsın</button>
          <button id="btnFailDelConfirm" class="primary" type="button" style="background:#d93025;border-color:#d93025;color:#fff">🗑️ Kanalı Sil</button>
        </div>
      `;
      modal.hidden = false;
      const btnCancel = $('#btnFailDelCancel');
      const btnConfirm = $('#btnFailDelConfirm');
      if (btnCancel) {
        btnCancel.onclick = () => { modal.hidden = true; };
      }
      if (btnConfirm) {
        btnConfirm.onclick = () => {
          deleteChannelById(ch.id, `🗑️ "${ch.name}" silindi`);
          modal.hidden = true;
          closeWebPlayer();
        };
      }
    };

    const onStreamFatal = (detail) => {
      if (isDeadSession()) return;
      settled = true;
      clearTimeout(session.stallTimer);
      if (typeof session.cleanup === 'function') {
        try { session.cleanup(); } catch { /* yoksay */ }
        session.cleanup = null;
      }
      const poolLeft = candidateWebEngines(kind).filter(e => !nextCascade.includes(e));
      if (requestedEngine === 'auto') {
        if (poolLeft.length) {
          openWebPlayer(list, index, 'auto', urlIndex, poolLeft[0], nextCascade);
          return;
        }
        if (HAS_NATIVE && !nextCascade.includes('native')) {
          toast('Web motorları açamadı; Media3 (Yerel) deneniyor…');
          closeWebPlayer();
          window.YZNative.playNative(JSON.stringify(list.map(c => ({ id: c.id || '', name: c.name, logo: c.logo || '', engine: c.engine || 'auto', urls: c.urls }))), index);
          return;
        }
      }
      if (urlIndex + 1 < ch.urls.length) {
        openWebPlayer(
          list,
          index,
          requestedEngine,
          urlIndex + 1,
          requestedEngine === 'auto' ? null : requestedEngine,
          nextCascade.includes('native') ? ['native'] : []
        );
        return;
      }
      const nativeRemaining = HAS_NATIVE && !nextCascade.includes('native');
      const allTried = poolLeft.length === 0 && !nativeRemaining;
      const isSaved = Boolean(ch && ch.id && state.channels.some(c => c.id === ch.id));
      msgEl.innerHTML = `Yayın açılamadı (${esc(detail)}). `
        + (nativeRemaining ? `<button class="primary" id="btnTryNative">Media3 (Yerel) ile Aç</button> ` : '')
        + (!allTried && poolLeft.length ? `<button id="btnTryAllEngines">🔄 Tüm Motorları Dene</button> ` : '')
        + (allTried ? `<button id="btnRetryAllEngines">🔄 Tekrar Dene</button> ` : '')
        + (isSaved ? `<button id="btnMsgDelete" style="background:#d93025;border-color:#d93025;color:#fff">🗑️ Kanalı Sil</button>` : '');
      const bn = $('#btnTryNative');
      if (bn) bn.onclick = () => {
        closeWebPlayer();
        window.YZNative.playNative(JSON.stringify(list.map(c => ({ id: c.id || '', name: c.name, logo: c.logo || '', engine: c.engine || 'auto', urls: c.urls }))), index);
      };
      const bt = $('#btnTryAllEngines');
      if (bt) bt.onclick = () => {
        openWebPlayer(list, index, 'auto', 0, poolLeft[0] || null, nextCascade);
      };
      const br = $('#btnRetryAllEngines');
      if (br) br.onclick = () => {
        openWebPlayer(list, index, 'auto', 0, null, []);
      };
      const bd = $('#btnMsgDelete');
      if (bd) bd.onclick = () => offerDeleteDeadChannel(detail, allTried);
      if (allTried) {
        offerDeleteDeadChannel(detail, true);
      }
    };

    session.stallTimer = setTimeout(() => {
      if (!hasDecoded) onStreamFatal('Akış zaman aşımına uğradı');
    }, 7000);

    v.oncanplay = () => {
      if (isDeadSession()) return;
      hasDecoded = true;
      clearTimeout(session.stallTimer);
    };
    v.onplaying = () => {
      if (isDeadSession()) return;
      hasDecoded = true;
      clearTimeout(session.stallTimer);
      if (requestedEngine === 'auto') rememberWorkingEngine(ch, urlIndex, engine, true);
    };

    try {
      if (engine === 'hls') {
        if (typeof Hls !== 'undefined' && Hls.isSupported()) {
          const hls = new Hls({
            enableWorker: false,
            lowLatencyMode: true,
            manifestLoadingMaxRetry: 1,
            levelLoadingMaxRetry: 1,
            fragLoadingMaxRetry: 1,
            fragLoadingRetryDelay: 350
          });
          session.cleanup = () => hls.destroy();
          let mediaRecover = 0;
          let audioIsAuto = true;
          let subOverride = null;
          const applyHlsTracks = () => {
            if (isDeadSession()) return;
            if (audioIsAuto && state.settings.autoTrAudio && hls.audioTracks.length) {
              const trA = hls.audioTracks.findIndex(t => isTurkishTrack(t.lang, t.name));
              if (trA >= 0) hls.audioTrack = trA;
            }
            const wantSub = !!(state.settings.autoTrSub || state.settings.ttsSub);
            if (subOverride !== null) {
              hls.subtitleTrack = subOverride;
            } else if (wantSub && hls.subtitleTracks.length) {
              const bestS = pickBestSubtitleTrackIndex(hls.subtitleTracks, t => t.lang, t => t.name);
              if (bestS >= 0) hls.subtitleTrack = bestS;
            } else {
              hls.subtitleTrack = -1;
            }
            v._yzSyncCueModes?.();
          };
          const syncTracks = () => populateWebTracks(
            hls.audioTracks.map((t, i) => ({ id: i, lang: t.lang || '', label: t.name || t.lang, active: hls.audioTrack === i })),
            hls.subtitleTracks.map((t, i) => ({ id: i, label: t.name || t.lang, active: hls.subtitleTrack === i })),
            (id) => {
              if (id === 'auto') { audioIsAuto = true; applyHlsTracks(); }
              else { audioIsAuto = false; hls.audioTrack = Number(id); }
              syncTracks();
            },
            (id) => {
              subOverride = Number(id);
              hls.subtitleTrack = subOverride;
              v._yzSyncCueModes?.();
              syncTracks();
            },
            { isAuto: audioIsAuto }
          );
          session.syncSubMode = () => { applyHlsTracks(); syncTracks(); };
          session.hasSubTracks = () => hls.subtitleTracks.length > 0;
          hls.on(Hls.Events.MANIFEST_PARSED, () => {
            if (isDeadSession()) return;
            applyHlsTracks();
            syncTracks();
            hls.on(Hls.Events.AUDIO_TRACKS_UPDATED, syncTracks);
            hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () => { applyHlsTracks(); syncTracks(); });
          });
          hls.on(Hls.Events.ERROR, (_, data) => {
            if (!data.fatal || isDeadSession()) return;
            if (data.type === Hls.ErrorTypes.MEDIA_ERROR && mediaRecover < 2) {
              mediaRecover++;
              hls.recoverMediaError();
            } else {
              onStreamFatal('HLS: ' + (data.details || 'ağ/CORS hatası'));
            }
          });
          hls.loadSource(stream.url);
          hls.attachMedia(v);
          v.play().catch(() => {});
        } else if (v.canPlayType('application/vnd.apple.mpegurl')) {
          v.onerror = () => onStreamFatal('Yerleşik HLS hatası');
          session.syncSubMode = () => v._yzSyncCueModes?.();
          session.hasSubTracks = () => !!(v.textTracks && v.textTracks.length > 0);
          v.src = stream.url;
          v.play().catch(() => {});
        } else {
          onStreamFatal('Tarayıcı HLS desteklemiyor');
        }
      } else if (engine === 'shaka') {
        shaka.polyfill.installAll();
        const sp = new shaka.Player();
        sp.configure({
          manifest: { retryParameters: { maxAttempts: 1, baseDelay: 300 } },
          streaming: { retryParameters: { maxAttempts: 1, baseDelay: 300 } }
        });
        session.cleanup = () => sp.destroy();
        sp.addEventListener('error', (ev) => onStreamFatal('Shaka #' + (ev?.detail?.code || 'hata')));
        await sp.attach(v);
        if (isDeadSession()) { try { sp.destroy(); } catch { /* yoksay */ } return; }
        await sp.load(stream.url);
        if (isDeadSession()) { try { sp.destroy(); } catch { /* yoksay */ } return; }
        let shakaAudioIsAuto = true;
        let shakaSubOverride = null;
        const applyShakaTracks = () => {
          const aTracks = sp.getAudioTracks();
          const tTracks = sp.getTextTracks();
          if (shakaAudioIsAuto && state.settings.autoTrAudio && aTracks.length) {
            const trA = aTracks.find(t => isTurkishTrack(t.language, t.label));
            if (trA) sp.selectAudioTrack(trA);
          }
          const wantSub = !!(state.settings.autoTrSub || state.settings.ttsSub);
          if (shakaSubOverride !== null) {
            sp.selectTextTrack(shakaSubOverride < 0 ? null : tTracks[shakaSubOverride]);
            sp.setTextTrackVisibility(shakaSubOverride >= 0 && !!state.settings.autoTrSub);
          } else if (wantSub && tTracks.length) {
            const bestS = pickBestSubtitleTrackIndex(tTracks, t => t.language, t => t.label);
            if (bestS >= 0) {
              sp.selectTextTrack(tTracks[bestS]);
              sp.setTextTrackVisibility(!!state.settings.autoTrSub);
            }
          } else {
            sp.selectTextTrack(null);
            sp.setTextTrackVisibility(false);
          }
          v._yzSyncCueModes?.();
        };
        const syncShakaTracks = () => {
          const aTracks = sp.getAudioTracks();
          const tTracks = sp.getTextTracks();
          populateWebTracks(
            aTracks.map((t, i) => ({ id: i, lang: t.language || '', label: t.label || (t.language || 'Ses').toUpperCase(), active: t.active })),
            tTracks.map((t, i) => ({ id: i, label: t.label || (t.language || 'Altyazı').toUpperCase(), active: t.active })),
            (idx) => {
              if (idx === 'auto') { shakaAudioIsAuto = true; applyShakaTracks(); }
              else { shakaAudioIsAuto = false; const t = aTracks[Number(idx)]; if (t) sp.selectAudioTrack(t); }
              syncShakaTracks();
            },
            (idx) => {
              shakaSubOverride = Number(idx);
              applyShakaTracks();
              syncShakaTracks();
            },
            { isAuto: shakaAudioIsAuto }
          );
        };
        session.syncSubMode = () => { applyShakaTracks(); syncShakaTracks(); };
        session.hasSubTracks = () => sp.getTextTracks().length > 0;
        applyShakaTracks();
        syncShakaTracks();
        v.play().catch(() => {});
      } else if (engine === 'dash') {
        const dp = dashjs.MediaPlayer().create();
        session.cleanup = () => dp.destroy();
        dp.on(dashjs.MediaPlayer.events.ERROR, (e) => onStreamFatal('dash.js: ' + (e?.error?.message || 'hata')));
        const applyDashTracks = () => {
          if (isDeadSession()) return;
          if (state.settings.autoTrAudio) {
            const trA = dp.getTracksFor('audio').find(t => isTurkishTrack(t.lang, t.labels?.[0]?.text));
            if (trA) dp.setCurrentTrack(trA);
          }
          const tTracks = dp.getTracksFor('text') || [];
          if ((state.settings.autoTrSub || state.settings.ttsSub) && tTracks.length) {
            const bestS = pickBestSubtitleTrackIndex(tTracks, t => t.lang, t => t.labels?.[0]?.text);
            if (bestS >= 0) dp.setCurrentTrack(tTracks[bestS]);
            dp.enableText(true);
          } else {
            dp.enableText(false);
          }
          v._yzSyncCueModes?.();
        };
        session.syncSubMode = applyDashTracks;
        session.hasSubTracks = () => (dp.getTracksFor('text') || []).length > 0;
        dp.on(dashjs.MediaPlayer.events.STREAM_INITIALIZED, applyDashTracks);
        dp.initialize(v, stream.url, true);
      } else if (engine === 'mpegts') {
        if (typeof mpegts !== 'undefined' && mpegts.isSupported()) {
          const isFlv = /\.flv(\?|$)/i.test(stream.url);
          const mp = mpegts.createPlayer({ type: isFlv ? 'flv' : 'mpegts', isLive: true, url: stream.url });
          session.cleanup = () => { mp.unload(); mp.detachMediaElement(); mp.destroy(); };
          mp.on(mpegts.Events.ERROR, (t, d) => onStreamFatal('mpegts: ' + t + ' ' + (d || '')));
          mp.attachMediaElement(v);
          mp.load();
          Promise.resolve(mp.play()).catch(() => {});
        } else {
          onStreamFatal('MSE desteklenmiyor');
        }
      } else {
        v.onerror = () => onStreamFatal('HTML5 video hatası');
        session.syncSubMode = () => v._yzSyncCueModes?.();
        session.hasSubTracks = () => !!(v.textTracks && v.textTracks.length > 0);
        v.src = stream.url;
        v.play().catch(() => {});
      }
    } catch (e) {
      onStreamFatal(e.message || String(e));
    }
  }

  function closeWebPlayer() {
    destroyWebEngine();
    if ('speechSynthesis' in window) window.speechSynthesis.cancel();
    activePlayer = null;
    $('#player').hidden = true;
  }

  window._yzFallbackNative = () => {
    if (!activePlayer || !HAS_NATIVE) return;
    const { list, index } = activePlayer;
    closeWebPlayer();
    window.YZNative.playNative(JSON.stringify(list.map(c => ({ id: c.id || '', name: c.name, logo: c.logo || '', engine: c.engine || 'auto', urls: c.urls }))), index);
  };

  let barHideTimer = null;
  function showPlayerBarTemporarily() {
    const bar = $('#playerBar');
    if (!bar) return;
    bar.classList.remove('hide');
    clearTimeout(barHideTimer);
    barHideTimer = setTimeout(() => {
      if (activePlayer && !$('#player').hidden) bar.classList.add('hide');
    }, 3500);
  }

  // ---------------- Arayüz Çizimi ----------------
  const $ = (sel) => document.querySelector(sel);
  const $$ = (sel) => [...document.querySelectorAll(sel)];

  function esc(s) {
    return String(s == null ? '' : s)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  }

  function initials(name) {
    const parts = (name || 'TV').trim().split(/\s+/).filter(Boolean);
    return ((parts[0]?.[0] || '') + (parts[1]?.[0] || parts[0]?.[1] || '')).toUpperCase() || 'TV';
  }

  function logoHtml(logo, name) {
    const ini = initials(name);
    if (logo && /^https?:\/\//i.test(logo)) {
      return `<img src="${esc(logo)}" alt="" loading="lazy" data-init="${esc(ini)}" onerror="this.onerror=null;var d=document.createElement('div');d.className='initials';d.textContent=this.dataset.init;this.replaceWith(d);">`;
    }
    return `<div class="initials">${esc(ini)}</div>`;
  }

  let toastTimer = null;
  function toast(msg) {
    const el = $('#toast');
    el.textContent = msg;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), 3200);
  }

  function switchTab(tabId) {
    $$('.tab').forEach(b => b.classList.toggle('active', b.dataset.tab === tabId));
    $$('.page').forEach(p => p.classList.toggle('active', p.id === 'page-' + tabId));
    if (tabId === 'search') $('#searchInput')?.focus();
    if (tabId === 'sync') refreshSyncPage();
  }

  const CH_RENDER_BATCH = 150;
  let renderedListCache = [];
  let channelRenderLimit = CH_RENDER_BATCH;
  let channelGridBound = false;

  function getFilteredChannels() {
    state.activeGroup = 'Tümü';
    const q = cleanChannelName($('#chFilter')?.value || '');
    const filtered = state.channels.filter(ch => {
      if (!ch || !Array.isArray(ch.urls) || !ch.urls.length) return false;
      if (state.sortMode === 'fav' && !ch.favorite) return false;
      if (q && !cleanChannelName(ch.name || '').includes(q)) return false;
      return true;
    });
    if (state.sortMode === 'az') return filtered.sort((a, b) => (a.name || '').localeCompare(b.name || '', 'tr'));
    return filtered.sort((a, b) => ((b.favorite ? 1 : 0) - (a.favorite ? 1 : 0)) || ((b.updatedAt || 0) - (a.updatedAt || 0)));
  }

  function renderResumeBar() {
    const bar = $('#resumeBar');
    if (!bar) return;
    const last = state.lastChannelId && state.channels.find(c => c.id === state.lastChannelId);
    if (!last) { bar.hidden = true; return; }
    bar.hidden = false;
    bar.innerHTML = `<span>Son izlenen: <b>${esc(last.name)}</b></span>
      <button class="primary" id="btnResumeLast">▶ Devam Et</button>`;
    $('#btnResumeLast').onclick = () => {
      const list = getFilteredChannels();
      const idx = list.findIndex(c => c.id === last.id);
      if (idx >= 0) playChannelList(list, idx);
      else playChannelList(state.channels, state.channels.indexOf(last));
    };
  }

  function buildChannelCardHtml(ch, idx) {
    const urls = Array.isArray(ch.urls) ? ch.urls : [];
    const okAny = urls.some(u => u.ok === true);
    const badAll = urls.length > 0 && urls.every(u => u.ok === false);
    const dotCls = okAny ? 'ok' : (badAll ? 'bad' : '');
    const star = ch.favorite ? '★ ' : '';
    const engName = ENGINE_SHORT[ch.engine] || '';
    const engPill = engName && ch.engine !== 'auto' ? `<span class="badge eng">${esc(engName)}</span>` : '';
    const statusTxt = okAny ? 'Hazır' : (badAll ? 'Kırık' : (urls.length > 1 ? `${urls.length} link` : 'Yayın'));
    return `
      <div class="ch-card" tabindex="0" role="button" data-idx="${idx}" data-id="${esc(ch.id)}">
        <button class="menu" data-menu="${esc(ch.id)}" title="Seçenekler">⋮</button>
        <div class="logo">${logoHtml(ch.logo, ch.name)}</div>
        <div class="name">${star}${esc(ch.name)}</div>
        <div class="meta"><span><span class="dot ${dotCls}"></span>${statusTxt}</span>${engPill}</div>
      </div>`;
  }

  function updateChannelMoreUi(shown, total) {
    const wrap = $('#channelMoreWrap');
    const btn = $('#btnChannelMore');
    if (!wrap || !btn) return;
    if (total > shown) {
      wrap.hidden = false;
      const step = Math.min(CH_RENDER_BATCH, total - shown);
      btn.textContent = `📺 ${shown.toLocaleString('tr-TR')} / ${total.toLocaleString('tr-TR')} kanal gösteriliyor · +${step} Daha Yükle`;
    } else {
      wrap.hidden = true;
    }
  }

  function bindChannelGridDelegation(grid) {
    if (channelGridBound || !grid) return;
    channelGridBound = true;
    let lpTimer = null;
    let longPressed = false;

    grid.onclick = (e) => {
      const menuBtn = e.target.closest('[data-menu]');
      if (menuBtn) {
        e.stopPropagation();
        openChannelMenu(menuBtn.dataset.menu);
        return;
      }
      if (longPressed) { longPressed = false; return; }
      const card = e.target.closest('.ch-card');
      if (card) playChannelList(renderedListCache, Number(card.dataset.idx));
    };

    grid.oncontextmenu = (e) => {
      const card = e.target.closest('.ch-card');
      if (!card) return;
      e.preventDefault();
      openChannelMenu(card.dataset.id);
    };

    grid.onkeydown = (e) => {
      if (e.target.closest('[data-menu]')) return;
      const card = e.target.closest('.ch-card');
      if (!card) return;
      const idx = Number(card.dataset.idx);
      const id = card.dataset.id;
      if (e.key === 'Enter' || e.key === ' ') {
        if (e.repeat) { e.preventDefault(); openChannelMenu(id); return; }
        e.preventDefault();
        playChannelList(renderedListCache, idx);
      } else if (e.key === 'ContextMenu' || e.key === 'm' || e.key === 'M' || e.key === 'i' || e.key === 'I' || e.key === 'F10') {
        e.preventDefault();
        openChannelMenu(id);
      }
    };

    grid.addEventListener('pointerdown', (e) => {
      if (e.target.closest('[data-menu]')) return;
      const card = e.target.closest('.ch-card');
      if (!card) return;
      longPressed = false;
      clearTimeout(lpTimer);
      const id = card.dataset.id;
      lpTimer = setTimeout(() => { longPressed = true; openChannelMenu(id); }, 550);
    });
    ['pointerup', 'pointercancel', 'pointerleave'].forEach(ev => grid.addEventListener(ev, () => clearTimeout(lpTimer)));

    const appendNextBatch = () => {
      const current = grid.querySelectorAll('.ch-card').length;
      if (current >= renderedListCache.length) {
        updateChannelMoreUi(renderedListCache.length, renderedListCache.length);
        return;
      }
      const nextLimit = Math.min(renderedListCache.length, current + CH_RENDER_BATCH);
      channelRenderLimit = Math.max(channelRenderLimit, nextLimit);
      const html = renderedListCache.slice(current, nextLimit).map((ch, i) => buildChannelCardHtml(ch, current + i)).join('');
      grid.insertAdjacentHTML('beforeend', html);
      updateChannelMoreUi(nextLimit, renderedListCache.length);
    };

    const moreBtn = $('#btnChannelMore');
    if (moreBtn) moreBtn.onclick = appendNextBatch;

    window.addEventListener('scroll', () => {
      if (!$('#page-channels')?.classList.contains('active')) return;
      if (window.scrollY < 120) return;
      if (renderedListCache.length <= grid.querySelectorAll('.ch-card').length) return;
      const totalH = Math.max(document.documentElement.scrollHeight, document.body.scrollHeight);
      const nearBottom = (window.innerHeight + window.scrollY) >= (totalH - 450);
      if (nearBottom) appendNextBatch();
    }, { passive: true });
  }

  function renderChannels() {
    $('#tabChCount').textContent = state.channels.length;
    renderResumeBar();

    const list = getFilteredChannels();
    renderedListCache = list;
    const grid = $('#channelGrid');
    bindChannelGridDelegation(grid);

    $('#channelEmpty').hidden = state.channels.length > 0;
    if (state.channels.length > 0 && list.length === 0) {
      grid.innerHTML = `<div class="muted">Filtreye uyan kanal yok.</div>`;
      updateChannelMoreUi(0, 0);
      return;
    }

    const limit = Math.max(CH_RENDER_BATCH, channelRenderLimit);
    const slice = list.slice(0, limit);
    grid.innerHTML = slice.map((ch, idx) => buildChannelCardHtml(ch, idx)).join('');
    updateChannelMoreUi(slice.length, list.length);

    const sweepBtn = $('#btnSweepBroken');
    if (sweepBtn) {
      const deadCount = state.channels.filter(c => Array.isArray(c.urls) && (!c.urls.length || c.urls.every(u => u.ok === false))).length;
      const brokenAnyCount = deadCount || state.channels.filter(c => Array.isArray(c.urls) && c.urls.some(u => u.ok === false)).length;
      sweepBtn.hidden = brokenAnyCount === 0;
      if (brokenAnyCount > 0) {
        sweepBtn.textContent = deadCount > 0 ? `🧹 Bozukları Süpür (${deadCount})` : `🧹 Kırık Linkleri Temizle (${brokenAnyCount})`;
      }
    }
  }

  function openChannelMenu(id) {
    const ch = state.channels.find(c => c.id === id);
    if (!ch) return;
    const modal = $('#modal');
    const box = $('#modalBox');

    const linksHtml = ch.urls.map((u, i) => `
      <div class="link-row">
        <span class="dot ${u.ok === true ? 'ok' : (u.ok === false ? 'bad' : '')}"></span>
        <span class="u">${esc(u.url)}${u.engine ? ` <b>(${esc(ENGINE_SHORT[u.engine] || u.engine)})</b>` : ''}</span>
        <button class="ghost" data-test-u="${i}">🩺</button>
        ${ch.urls.length > 1 ? `<button class="danger" data-del-u="${i}">✕</button>` : ''}
      </div>`).join('');

    const engineButtons = ENGINES.map(e =>
      `<button class="${ch.engine === e.id ? 'primary' : 'ghost'}" data-eng="${e.id}">▶ ${esc(e.label)}</button>`
    ).join('');

    box.innerHTML = `
      <h3>${esc(ch.name)}</h3>
      <div class="menu-list">
        <button class="primary" id="mFav">${ch.favorite ? '☆ Favorilerden çıkar' : '★ Favorilere ekle'}</button>
        <button class="ghost" id="mAutoEng">🧪 Çalışan motoru test et &amp; kanala kaydet</button>
        <button class="ghost" id="mRename">✏️ Adını / grubunu düzenle</button>
        <details>
          <summary>🎬 Oynatıcı motoru seç (Kayıtlı: ${esc(ENGINE_SHORT[ch.engine] || 'Otomatik')})</summary>
          <div class="menu-list">${engineButtons}</div>
        </details>
        <details open>
          <summary>🔗 Kayıtlı yayın linkleri (${ch.urls.length})</summary>
          ${linksHtml}
        </details>
        <button class="danger" id="mDelete">🗑️ Kanalı sil</button>
        <button class="ghost" id="mClose">Kapat</button>
      </div>`;

    modal.hidden = false;
    setTimeout(() => { $('#mFav')?.focus(); }, 20);
    $('#mClose').onclick = () => { modal.hidden = true; };
    $('#mFav').onclick = () => { ch.favorite = !ch.favorite; ch.updatedAt = Date.now(); saveState(); renderChannels(); modal.hidden = true; };
    $('#mAutoEng').onclick = async () => {
      $('#mAutoEng').textContent = 'Test ediliyor…';
      let foundOk = false;
      for (const u of ch.urls) {
        const r = await verifyAndPickBestEngine(u.url, u.ua, u.ref);
        u.ok = r.ok; u.ms = r.ms; u.lastCheck = Date.now();
        if (r.recommendedUa && !u.ua) u.ua = r.recommendedUa;
        if (r.ok && r.engine) {
          u.engine = r.engine;
          ch.engine = r.engine;
          ch.engineLocked = false;
          foundOk = true;
          break;
        }
      }
      if (!foundOk && !ch.engineLocked) ch.engine = 'auto';
      ch.updatedAt = Date.now();
      saveState(); renderChannels(); openChannelMenu(id);
      toast(foundOk ? `✔ Seçilen motor: ${ENGINE_SHORT[ch.engine] || 'Otomatik'}` : '✖ Yayın doğrulanamadı');
    };
    $('#mDelete').onclick = () => {
      deleteChannelById(id, 'Kanal silindi');
      modal.hidden = true;
    };
    $('#mRename').onclick = () => {
      box.innerHTML = `
        <h3>Kanalı düzenle</h3>
        <label>Kanal adı<input id="eName" value="${esc(ch.name)}"></label>
        <label>Grup<input id="eGroup" value="${esc(ch.group || 'Genel')}"></label>
        <label>Logo URL<input id="eLogo" value="${esc(ch.logo || '')}"></label>
        <div class="row">
          <button class="ghost" id="eCancel">İptal</button>
          <button class="primary" id="eSave">Kaydet</button>
        </div>`;
      $('#eCancel').onclick = () => openChannelMenu(id);
      $('#eSave').onclick = () => {
        ch.name = $('#eName').value.trim() || ch.name;
        ch.group = $('#eGroup').value.trim() || 'Genel';
        ch.logo = $('#eLogo').value.trim();
        ch.updatedAt = Date.now();
        saveState(); renderChannels(); modal.hidden = true; toast('Güncellendi');
      };
    };
    box.querySelectorAll('[data-eng]').forEach(b => {
      b.onclick = () => {
        ch.engine = b.dataset.eng;
        ch.engineLocked = b.dataset.eng !== 'auto';
        ch.updatedAt = Date.now();
        saveState(); renderChannels(); modal.hidden = true;
        playChannelList([ch], 0, b.dataset.eng);
      };
    });
    box.querySelectorAll('[data-test-u]').forEach(b => {
      b.onclick = async () => {
        const u = ch.urls[Number(b.dataset.testU)];
        b.textContent = '…';
        const r = await verifyAndPickBestEngine(u.url, u.ua, u.ref);
        u.ok = r.ok; u.ms = r.ms; u.lastCheck = Date.now();
        if (r.recommendedUa && !u.ua) u.ua = r.recommendedUa;
        if (r.ok && r.engine) {
          u.engine = r.engine;
          ch.engine = r.engine;
          ch.engineLocked = false;
        }
        ch.updatedAt = Date.now();
        saveState(); renderChannels(); openChannelMenu(id);
        toast(`${r.reason}${r.engine ? ' · ' + (ENGINE_SHORT[r.engine] || r.engine) : ''}`);
      };
    });
    box.querySelectorAll('[data-del-u]').forEach(b => {
      b.onclick = () => {
        ch.urls.splice(Number(b.dataset.delU), 1);
        ch.updatedAt = Date.now();
        saveState(); renderChannels(); openChannelMenu(id);
      };
    });
  }

  function renderSearchResults() {
    const el = $('#results');
    const bar = $('#resultsBar');
    if (!lastSearchResults.length) { el.innerHTML = ''; bar.hidden = true; return; }
    const okCount = lastSearchResults.filter(c => c.probe?.ok === true).length;
    bar.hidden = false;
    $('#resultsSummary').textContent = `${lastSearchResults.length} eşleşme · ${okCount} çalışıyor`;

    const pref = (state.settings.country || 'TR').toUpperCase();
    el.innerHTML = lastSearchResults.map((c, idx) => {
      const saved = isUrlSaved(c.u);
      const info = prettyChannelInfo(c.n);
      let statusHtml = '<span class="dot"></span>Test edilmedi';
      if (c.probe?.testing) statusHtml = '<span class="dot wait"></span>Test ediliyor…';
      else if (c.probe?.ok === true) statusHtml = `<span class="dot ok"></span>Çalışıyor · ${c.probe.ms} ms`;
      else if (c.probe?.ok === false) statusHtml = `<span class="dot bad"></span>${esc(c.probe.reason)}`;
      else if (c.probe?.ok === null) statusHtml = `<span class="dot wait"></span>${esc(c.probe.reason)}`;

      const aiTag = c.aiPicked ? '<span class="badge ai">YZ Seçimi</span>' : '';
      const qTag = info.quality ? `<span class="badge hd">${esc(info.quality)}</span>` : '';
      const engLabel = c.probe?.engine ? (ENGINE_SHORT[c.probe.engine] || c.probe.engine) : '';
      const engTag = engLabel ? `<span class="badge eng">${esc(engLabel)}</span>` : '';
      const geoTag = (info.geoBlocked && (!c.c || c.c !== pref))
        ? '<span class="badge warn" title="Yayıncı başka ülke IP’lerine kısıtlı olabilir">Bölge kısıtlı</span>'
        : '';
      const partTag = info.not247 ? '<span class="badge">Yarı zamanlı</span>' : '';
      return `
        <div class="res ${saved ? 'saved' : ''}">
          <div class="logo">${logoHtml(c.l, info.title)}</div>
          <div class="info">
            <div class="name">${esc(info.title)}${aiTag}${qTag}<span class="badge">${esc(c.g)}</span>${engTag}${geoTag}${partTag}</div>
            <div class="meta">${statusHtml} · ${esc(c.sn)} · ${esc(c.u)}</div>
          </div>
          <button class="ghost" data-r-play="${idx}" title="Oynat">▶</button>
          <button class="${saved ? 'ghost' : 'primary'}" data-r-save="${idx}" title="${saved ? 'Kayıttan silmek için tıklayın' : 'Kanallarıma kaydet'}">${saved ? '✔ Kayıtlı' : '💾 Kaydet'}</button>
        </div>`;
    }).join('');

    $$('[data-r-play]').forEach(b => {
      b.onclick = () => {
        const c = lastSearchResults[Number(b.dataset.rPlay)];
        const info = prettyChannelInfo(c.n);
        playChannelList([{ name: info.title, logo: c.l, group: c.g, engine: c.probe?.engine || 'auto', urls: [{ url: c.u, ua: c.ua || '', ref: c.ref || '', engine: c.probe?.engine || '' }] }], 0);
      };
    });
    $$('[data-r-save]').forEach(b => {
      b.onclick = () => {
        const c = lastSearchResults[Number(b.dataset.rSave)];
        const info = prettyChannelInfo(c.n);
        if (isUrlSaved(c.u)) {
          const removedName = removeSavedCandidate(c);
          renderChannels();
          renderSearchResults();
          toast(`🗑️ "${removedName || info.title}" kayıttan silindi`);
        } else {
          const res = saveChannelCandidate(c);
          renderChannels();
          renderSearchResults();
          toast(`💾 "${res.channel.name}" (${ENGINE_SHORT[res.channel.engine] || 'Otomatik'}) kaydedildi`);
        }
      };
    });
  }

  function renderQuickChips() {
    const el = $('#quickChips');
    if (!el) return;
    const defaults = ['TRT 1', 'Haber', 'Spor', 'Belgesel', 'Çocuk', 'Sinema', 'Müzik', 'Ulusal'];
    const seen = new Set();
    const chips = [];
    state.history.forEach(h => {
      const k = h.toLowerCase();
      if (!seen.has(k)) { seen.add(k); chips.push({ q: h, hist: true }); }
    });
    defaults.forEach(d => {
      const k = d.toLowerCase();
      if (!seen.has(k)) { seen.add(k); chips.push({ q: d, hist: false }); }
    });
    el.innerHTML = chips.map(c =>
      `<button type="button" class="chip ${c.hist ? 'hist' : ''}" data-qchip="${esc(c.q)}">${c.hist ? '🕒 ' : ''}${esc(c.q)}</button>`
    ).join('');
    $$('[data-qchip]').forEach(btn => {
      btn.onclick = () => { $('#searchInput').value = btn.dataset.qchip; runSearch(btn.dataset.qchip); };
    });
  }

  function renderAiStatus() {
    const hasKey = !!(state.settings.geminiKey || '').trim();
    const askTxt = state.settings.confirmSave !== false ? 'Sorup kaydet (bozuklar hariç)' : (state.settings.autoSaveMode === 'best' ? 'En iyi 1 kanal' : 'Çalışan tüm kanallar');
    $('#aiStatus').innerHTML = hasKey
      ? `✨ <b>Gemini YZ (${esc(state.settings.geminiModel || 'gemini-2.5-flash')})</b> aktif · Kayıt: <b>${state.settings.autoSave ? askTxt : 'Kapalı'}</b>`
      : `🧠 <b>Akıllı Arama (Anahtarsız)</b> aktif · Kayıt: <b>${state.settings.autoSave ? askTxt : 'Kapalı'}</b> · İsterseniz Ayarlar’dan Gemini API anahtarı ekleyebilirsiniz.`;
  }

  function renderSources() {
    $('#sourceList').innerHTML = state.sources.map((s, idx) => {
      const cache = m3uCache[s.id];
      const countTxt = cache?.items ? `${cache.items.length.toLocaleString('tr-TR')} kanal önbellekte` : 'Henüz taranmadı';
      return `
        <div class="src">
          <input type="checkbox" data-s-chk="${idx}" ${s.enabled ? 'checked' : ''}>
          <div class="info">
            <div><b>${esc(s.name)}</b> · <span class="muted small">${countTxt}</span></div>
            <div class="u">${esc(s.url)}</div>
          </div>
          ${s.builtin ? '' : `<button class="danger" data-s-del="${idx}">Sil</button>`}
        </div>`;
    }).join('');

    $$('[data-s-chk]').forEach(chk => {
      chk.onchange = () => { state.sources[Number(chk.dataset.sChk)].enabled = chk.checked; saveState(); };
    });
    $$('[data-s-del]').forEach(btn => {
      btn.onclick = () => {
        const idx = Number(btn.dataset.sDel);
        delete m3uCache[state.sources[idx].id];
        state.sources.splice(idx, 1);
        saveState(); scheduleSaveCache(); renderSources();
      };
    });
  }

  async function refreshDeviceTts(enginePkg = '', notify = false) {
    const pkgSel = $('#setAndroidTtsPkg');
    const voiceSel = $('#setAndroidTtsVoice');
    if (!pkgSel || !voiceSel) return;

    if (HAS_NATIVE && typeof window.YZNative.getTtsInfo === 'function') {
      const info = await nativeCall('getTtsInfo', enginePkg || '');
      if (Array.isArray(info.engines)) {
        pkgSel.innerHTML = `<option value="">Varsayılan sistem motoru</option>` +
          info.engines.map(e => `<option value="${esc(e.name)}">${esc(e.label || e.name)}</option>`).join('');
        pkgSel.value = state.settings.androidTtsPkg || '';
      }
      if (Array.isArray(info.voices)) {
        voiceSel.innerHTML = `<option value="auto">Otomatik (En yüksek kaliteli HD/Ağ sesi)</option>` +
          info.voices.map(v => `<option value="${esc(v.name)}">${esc(v.label)}</option>`).join('');
        voiceSel.value = state.settings.androidTtsVoice || 'auto';
      }
      if (notify) toast(`Cihazda ${(info.voices || []).length} Türkçe ses bulundu`);
    } else if ('speechSynthesis' in window) {
      const voices = window.speechSynthesis.getVoices().filter(v => (v.lang || '').toLowerCase().startsWith('tr'));
      voiceSel.innerHTML = `<option value="auto">Otomatik (Tarayıcı Türkçe Sesi)</option>` +
        voices.map(v => `<option value="${esc(v.name)}">${esc(v.name)} (${esc(v.lang)})</option>`).join('');
      if (notify) toast(`Tarayıcıda ${voices.length} Türkçe ses bulundu`);
    }
  }

  function renderSettings() {
    const engineOpts = ENGINES.map(e => `<option value="${e.id}">${esc(e.label)}</option>`).join('');
    $('#setEngine').innerHTML = engineOpts;
    $('#pEngine').innerHTML = engineOpts;

    $('#setKey').value = state.settings.geminiKey || '';
    $('#setModel').value = state.settings.geminiModel || 'gemini-flash-latest';
    $('#setTvMode').value = state.settings.tvMode || 'auto';
    $('#setEngine').value = state.settings.engine || 'auto';
    $('#setAutoSaveMode').value = state.settings.autoSaveMode || 'all';
    $('#setCountry').value = state.settings.country || 'TR';
    $('#setAutoSave').checked = !!state.settings.autoSave;
    if ($('#setConfirmSave')) $('#setConfirmSave').checked = state.settings.confirmSave !== false;
    $('#setAutoTest').checked = !!state.settings.autoTest;
    $('#setAutoLanSync').checked = state.settings.autoLanSync !== false;
    if ($('#setSyncRole')) $('#setSyncRole').value = state.settings.syncRole || 'both';
    $('#setAutoTrAudio').checked = state.settings.autoTrAudio !== false;
    $('#setAutoTrSub').checked = !!state.settings.autoTrSub;
    $('#setTtsSub').checked = !!state.settings.ttsSub;
    $('#setTtsEngine').value = state.settings.ttsEngine || 'auto';
    $('#setGeminiVoice').value = state.settings.geminiVoice || 'Aoede';
    $('#setTtsRate').value = state.settings.ttsRate || 1.08;
    $('#ttsRateLabel').textContent = (Number(state.settings.ttsRate) || 1.08).toFixed(2) + 'x';
    $('#setTestCount').value = state.settings.testCount || 30;

    $('#engineInfo').innerHTML = ENGINES.map(e =>
      `<li><b>${esc(e.label)}</b> — <span class="muted">${esc(e.desc)}</span></li>`
    ).join('');
    $('#versionInfo').textContent = `YZ TV v${APP_VERSION} · ${HAS_NATIVE ? 'Android APK (Native köprü aktif)' : 'Tarayıcı önizlemesi'}`;
  }

  // ---------------- Web Oynatıcı Sürükle Parlaklık/Ses Jestleri ----------------
  function setupPlayerGestures() {
    const playerEl = $('#player');
    const video = $('#video');
    const mask = $('#pBrightMask');
    const gHud = $('#pGesture');
    let brightness = 1.0;
    let gTimer = null;
    let drag = null;

    const showGesture = (txt) => {
      clearTimeout(gTimer);
      gHud.textContent = txt;
      gHud.hidden = false;
      gTimer = setTimeout(() => { gHud.hidden = true; }, 900);
    };

    playerEl.addEventListener('pointerdown', (e) => {
      if (e.target.closest('.player-bar') || e.target.closest('.p-msg')) return;
      showPlayerBarTemporarily();
      drag = {
        id: e.pointerId,
        x: e.clientX,
        y: e.clientY,
        side: e.clientX < window.innerWidth / 2 ? 'bright' : 'vol',
        startVal: e.clientX < window.innerWidth / 2 ? brightness : video.volume,
        active: false
      };
    });

    playerEl.addEventListener('pointermove', (e) => {
      if (!drag || e.pointerId !== drag.id) return;
      const dy = drag.y - e.clientY;
      const dx = Math.abs(e.clientX - drag.x);
      if (!drag.active) {
        if (Math.abs(dy) > 16 && Math.abs(dy) > dx * 1.2) drag.active = true;
        else return;
      }
      const delta = dy / Math.max(220, window.innerHeight * 0.55);
      if (drag.side === 'bright') {
        brightness = Math.max(0.15, Math.min(1.0, drag.startVal + delta));
        mask.style.opacity = (1.0 - brightness).toFixed(2);
        showGesture(`☀️ Parlaklık %${Math.round(brightness * 100)}`);
      } else {
        video.muted = false;
        video.volume = Math.max(0, Math.min(1, drag.startVal + delta));
        showGesture(`🔊 Ses %${Math.round(video.volume * 100)}`);
      }
    });

    const endDrag = () => { drag = null; };
    playerEl.addEventListener('pointerup', endDrag);
    playerEl.addEventListener('pointercancel', endDrag);
  }

  // ---------------- Olay Bağlantıları ----------------
  function bindEvents() {
    $$('.tab').forEach(b => { b.onclick = () => switchTab(b.dataset.tab); });
    $$('[data-goto]').forEach(b => { b.onclick = () => switchTab(b.dataset.goto); });

    $('#chFilter').oninput = () => { channelRenderLimit = CH_RENDER_BATCH; renderChannels(); };
    $('#chSort').value = state.sortMode || 'default';
    $('#chSort').onchange = () => { state.sortMode = $('#chSort').value; channelRenderLimit = CH_RENDER_BATCH; saveState(); renderChannels(); };

    let testAllRunning = false;
    let testAllCancel = false;
    $('#btnTestAll').onclick = async () => {
      if (testAllRunning) {
        testAllCancel = true;
        const b = $('#btnTestAll');
        if (b) { b.disabled = true; b.textContent = 'Durduruluyor…'; }
        return;
      }
      if (!state.channels.length) return;
      testAllRunning = true;
      testAllCancel = false;
      const btn = $('#btnTestAll');
      if (btn) {
        btn.textContent = '⏹ Testi Durdur';
        btn.classList.remove('ghost');
        btn.classList.add('danger');
      }

      const prog = $('#chUpdateProgress');
      const bar = prog?.querySelector('.bar');
      const pTxt = prog?.querySelector('span');
      const noteEl = $('#chUpdateNote');
      if (noteEl) noteEl.hidden = true;
      const setProg = (msg, pct) => {
        if (prog) {
          prog.hidden = false;
          if (bar) bar.style.width = Math.max(4, Math.min(100, pct)) + '%';
          if (pTxt) pTxt.textContent = msg;
        }
      };

      const total = state.channels.length;
      const queue = [...state.channels];
      const deadSet = new Set();
      let tested = 0;
      let removedChannels = 0;
      let removedLinks = 0;
      let keptChannels = 0;
      let pendingFlush = 0;

      const flushDead = () => {
        if (!deadSet.size && pendingFlush === 0) return;
        if (deadSet.size) {
          const next = [];
          for (const c of state.channels) {
            if (deadSet.has(c)) {
              recordTombstone(c);
              if (state.lastChannelId === c.id) state.lastChannelId = '';
            } else {
              next.push(c);
            }
          }
          state.channels = next;
          deadSet.clear();
        }
        pendingFlush = 0;
        renderChannels();
      };

      setProg(`0/${total} kanal test ediliyor (çalışmayanlar otomatik silinir)…`, 4);
      try {
        const workerCount = Math.min(6, Math.max(1, queue.length));
        const workers = Array.from({ length: workerCount }, async () => {
          while (!testAllCancel && queue.length) {
            const ch = queue.shift();
            if (!ch) break;
            const urls = Array.isArray(ch.urls) ? ch.urls : [];
            const keptUrls = [];
            let chLinksDropped = 0;
            let anyOk = false;
            let interrupted = false;

            for (const u of urls) {
              if (testAllCancel) { interrupted = true; break; }
              const r = await verifyAndPickBestEngine(u.url, u.ua, u.ref);
              u.ok = r.ok;
              u.ms = r.ms;
              u.lastCheck = Date.now();
              if (r.recommendedUa && !u.ua) u.ua = r.recommendedUa;
              if (r.ok && r.engine) {
                u.engine = r.engine;
                if (!ch.engineLocked) ch.engine = r.engine;
                anyOk = true;
              }
              if (r.ok === false) {
                chLinksDropped++;
              } else {
                keptUrls.push(u);
              }
            }
            if (interrupted) continue;

            removedLinks += chLinksDropped;
            ch.urls = keptUrls;
            if (!ch.urls.length) {
              deadSet.add(ch);
              removedChannels++;
            } else {
              if (!anyOk && !ch.engineLocked) ch.engine = 'auto';
              ch.updatedAt = Date.now();
              ch.urls.sort((a, b) => (b.ok === true ? 1 : 0) - (a.ok === true ? 1 : 0));
              keptChannels++;
            }
            pendingFlush++;
            tested++;
            setProg(
              `Test: ${tested}/${total} · 🗑️ ${removedChannels} çalışmayan silindi · ✔ ${keptChannels} sağlam`,
              Math.round((tested / Math.max(1, total)) * 96) + 4
            );
            if (pendingFlush >= 6 || deadSet.size >= 3) flushDead();
          }
        });
        await Promise.all(workers);
        flushDead();
        saveState();
        renderChannels();
        renderSearchResults();
        const msg = testAllCancel
          ? `⏹ Test durduruldu: ${removedChannels} çalışmayan kanal süpürüldü (${state.channels.length} kanal kaldı)`
          : (removedChannels > 0 || removedLinks > 0)
            ? `🧹 Süpürme bitti: ${removedChannels} çalışmayan kanal ve ${removedLinks} kırık link silindi; ${state.channels.length} sağlam kanal kaldı`
            : `✔ Tüm kanallar (${state.channels.length}) çalışıyor; bozuk kanal yok`;
        if (noteEl) {
          noteEl.hidden = false;
          noteEl.textContent = msg;
        }
        toast(msg);
      } finally {
        if (prog) prog.hidden = true;
        testAllRunning = false;
        testAllCancel = false;
        if (btn) {
          btn.disabled = false;
          btn.textContent = '🩺 Test Et & Bozukları Sil';
          btn.classList.remove('danger');
          btn.classList.add('ghost');
        }
      }
    };

    if ($('#btnSweepBroken')) {
      $('#btnSweepBroken').onclick = () => {
        if (!state.channels.length) return;
        let removedChannels = 0;
        let removedLinks = 0;
        const next = [];
        for (const ch of state.channels) {
          const urls = Array.isArray(ch.urls) ? ch.urls : [];
          const kept = urls.filter(u => u && u.ok !== false);
          removedLinks += Math.max(0, urls.length - kept.length);
          if (!kept.length) {
            recordTombstone(ch);
            if (state.lastChannelId === ch.id) state.lastChannelId = '';
            removedChannels++;
          } else {
            if (kept.length !== urls.length) {
              ch.urls = kept;
              ch.updatedAt = Date.now();
            }
            next.push(ch);
          }
        }
        state.channels = next;
        saveState();
        renderChannels();
        renderSearchResults();
        const msg = `🧹 Süpürüldü: ${removedChannels} çalışmayan kanal ve ${removedLinks} kırık link silindi (${state.channels.length} kanal kaldı)`;
        if ($('#chUpdateNote')) {
          $('#chUpdateNote').hidden = false;
          $('#chUpdateNote').textContent = msg;
        }
        toast(msg);
      };
    }

    async function updateSavedChannelsWithAi() {
      if (!state.channels.length) return toast('Önce kanallarınıza en az 1 kanal ekleyin');
      const btn = $('#btnUpdateSavedChannels');
      if (btn?.dataset.busy === '1') return;
      if (btn) { btn.dataset.busy = '1'; btn.disabled = true; }

      const prog = $('#chUpdateProgress');
      const bar = prog?.querySelector('.bar');
      const pTxt = prog?.querySelector('span');
      const noteEl = $('#chUpdateNote');
      const setProg = (msg, pct) => {
        if (prog) {
          prog.hidden = false;
          if (bar) bar.style.width = Math.max(4, Math.min(100, pct)) + '%';
          if (pTxt) pTxt.textContent = msg;
        }
      };

      try {
        if (noteEl) noteEl.hidden = true;
        setProg('Aktif M3U kaynakları taze indiriliyor…', 8);

        const { all, errors } = await gatherEnabledChannels(true, (m, pct) => {
          setProg(m, Math.min(40, Math.max(8, pct || 20)));
        });

        const total = state.channels.length;
        let tested = 0;
        const queue = [...state.channels];
        const brokenList = [];
        let alreadyOkCount = 0;

        setProg(`Kayıtlı ${total} kanalın mevcut linkleri test ediliyor…`, 42);
        const testWorker = async () => {
          while (queue.length) {
            const ch = queue.shift();
            let anyOk = false;
            let hasBroken = false;
            for (const u of ch.urls) {
              const r = await verifyAndPickBestEngine(u.url, u.ua, u.ref);
              u.ok = r.ok;
              u.ms = r.ms;
              u.lastCheck = Date.now();
              if (r.recommendedUa && !u.ua) u.ua = r.recommendedUa;
              if (r.ok && r.engine) {
                u.engine = r.engine;
                if (!ch.engineLocked) ch.engine = r.engine;
                anyOk = true;
              } else if (r.ok === false) {
                hasBroken = true;
              }
            }
            if (!ch.urls.length) hasBroken = true;
            if (!anyOk && !ch.engineLocked) ch.engine = 'auto';
            ch.urls.sort((a, b) => (b.ok === true ? 1 : 0) - (a.ok === true ? 1 : 0));

            tested++;
            setProg(`Linkler test ediliyor (${tested}/${total})…`, 42 + Math.round((tested / Math.max(1, total)) * 28));

            const needsRepair = hasBroken || (!anyOk && HAS_NATIVE);
            if (needsRepair) brokenList.push(ch);
            else alreadyOkCount++;
          }
        };
        await Promise.all([testWorker(), testWorker(), testWorker()]);
        renderChannels();

        let repairedCount = 0;
        let cleanedCount = 0;
        let unresolvedCount = 0;
        const hasGemini = !!(state.settings.geminiKey || '').trim();

        for (let i = 0; i < brokenList.length; i++) {
          const ch = brokenList[i];
          setProg(`"${ch.name}" için YZ güncel link arıyor (${i + 1}/${brokenList.length})…`, 70 + Math.round(((i + 1) / Math.max(1, brokenList.length)) * 28));

          const chKey = syncNameKey(ch.name);
          const existingUrls = new Set(ch.urls.map(u => u.url));
          const existingBad = new Set(ch.urls.filter(u => u.ok === false).map(u => u.url));
          const replacements = [];

          if (all.length > 0) {
            let cand = scoreCandidates(all, ch.name).filter(c =>
              c.score >= 55 || syncNameKey(prettyChannelInfo(c.n).title) === chKey
            );
            if (!cand.length && hasGemini) {
              try {
                const aiPlan = await askGeminiExpand(ch.name);
                if (aiPlan) {
                  cand = scoreCandidates(all, ch.name, aiPlan).filter(c =>
                    c.score >= 45 || syncNameKey(prettyChannelInfo(c.n).title) === chKey
                  );
                }
              } catch { /* yerel puanlama yeterli */ }
            }

            for (const c of cand.slice(0, 10)) {
              if (!c.u || existingBad.has(c.u) || existingUrls.has(c.u)) continue;
              existingUrls.add(c.u);
              const r = await verifyAndPickBestEngine(c.u, c.ua, c.ref);
              if (r.ok === true) {
                replacements.push({
                  urlObj: {
                    url: c.u,
                    ua: c.ua || r.recommendedUa || '',
                    ref: c.ref || '',
                    ok: true,
                    ms: r.ms || 0,
                    lastCheck: Date.now(),
                    engine: r.engine || 'auto'
                  },
                  logo: c.l || ''
                });
                if (replacements.length >= 2) break;
              }
            }
          }

          if (replacements.length > 0) {
            const kept = ch.urls.filter(u => u.ok !== false);
            const newUrls = replacements.map(x => x.urlObj);
            ch.urls = [...newUrls, ...kept];
            const firstEng = newUrls[0].engine || kept.find(u => u.ok === true && u.engine)?.engine;
            if (firstEng && !ch.engineLocked) ch.engine = firstEng;
            if (!ch.logo && replacements[0].logo) ch.logo = replacements[0].logo;
            ch.updatedAt = Date.now();
            repairedCount++;
          } else {
            const workingKept = ch.urls.filter(u => u.ok === true);
            if (workingKept.length > 0 && workingKept.length < ch.urls.length) {
              ch.urls = ch.urls.filter(u => u.ok !== false);
              ch.updatedAt = Date.now();
              cleanedCount++;
            } else if (!ch.urls.some(u => u.ok === true)) {
              ch.updatedAt = Date.now();
              unresolvedCount++;
            }
          }
          renderChannels();
        }

        saveState();
        renderChannels();
        renderSearchResults();
        if (prog) prog.hidden = true;

        const srcWarn = errors.length ? ` · ${errors.length} kaynak okunamadı` : '';
        let summary;
        if (repairedCount > 0) {
          summary = `✨ YZ güncelleme bitti: ${repairedCount} kanalın kırık linki yenilendi, ${alreadyOkCount} kanal zaten çalışıyordu` +
            (unresolvedCount ? `, ${unresolvedCount} kanal için çalışan kaynak bulunamadı` : '') + srcWarn;
        } else if (cleanedCount > 0 && !unresolvedCount) {
          summary = `✔ ${cleanedCount} kanaldaki kırık yedek link temizlendi; tüm kanallar çalışıyor` + srcWarn;
        } else if (unresolvedCount > 0) {
          summary = `⚠️ ${unresolvedCount} kanalda kırık link var ancak açık M3U kaynaklarında (${all.length.toLocaleString('tr-TR')} kayıt) çalışan yeni eşleşme bulunamadı` + srcWarn;
        } else {
          summary = `✔ Tüm kayıtlı kanallar (${total}) çalışıyor; kırık link bulunamadı` + srcWarn;
        }

        if (noteEl) {
          noteEl.hidden = false;
          noteEl.textContent = summary;
        }
        toast(repairedCount > 0 ? `✨ ${repairedCount} kanal güncel linkle kaydedildi` : summary);
      } finally {
        if (prog) prog.hidden = true;
        if (btn) { btn.dataset.busy = ''; btn.disabled = false; }
      }
    }
    if ($('#btnUpdateSavedChannels')) $('#btnUpdateSavedChannels').onclick = updateSavedChannelsWithAi;

    $('#searchForm').onsubmit = (e) => { e.preventDefault(); runSearch($('#searchInput').value); };
    $('#btnSaveAllWorking').onclick = () => {
      openSearchSavePrompt(getWorkingSearchGroups(lastSearchResults));
    };

    // Manuel ekleme (kaydetmeden önce motoru otomatik algıla)
    const readManual = () => ({
      n: $('#mName').value.trim(),
      u: $('#mUrl').value.trim(),
      l: $('#mLogo').value.trim(),
      g: $('#mGroup').value.trim() || 'Genel',
      ua: $('#mUa').value.trim(),
      ref: $('#mRef').value.trim()
    });
    let lastManualProbe = null;
    $('#mTest').onclick = async () => {
      const m = readManual();
      if (!m.u) return toast('Önce yayın linki girin');
      $('#mResult').textContent = 'Link ve motor test ediliyor…';
      const r = await verifyAndPickBestEngine(m.u, m.ua, m.ref);
      lastManualProbe = r;
      const engTxt = r.engine ? ` · Motor: ${ENGINE_SHORT[r.engine] || r.engine}` : '';
      $('#mResult').textContent = (r.ok === true ? '✔ ' : (r.ok === false ? '✖ ' : 'ℹ ')) + r.reason + engTxt + (r.ms ? ` (${r.ms} ms)` : '');
    };
    $('#mPlay').onclick = () => {
      const m = readManual();
      if (!m.u) return toast('Önce yayın linki girin');
      playChannelList([{ name: m.n || 'Deneme Yayını', logo: m.l, group: m.g, engine: lastManualProbe?.engine || 'auto', urls: [{ url: m.u, ua: m.ua, ref: m.ref }] }], 0);
    };
    $('#mSave').onclick = async () => {
      const m = readManual();
      if (!m.n || !m.u) return toast('Kanal adı ve yayın linki gerekli');
      if (!lastManualProbe) {
        $('#mResult').textContent = 'Uygun motor doğrulanıyor…';
        lastManualProbe = await verifyAndPickBestEngine(m.u, m.ua, m.ref);
      }
      const res = saveChannelCandidate({ ...m, probe: lastManualProbe });
      lastManualProbe = null;
      renderChannels();
      $('#mName').value = ''; $('#mUrl').value = ''; $('#mLogo').value = '';
      $('#mResult').textContent = `✔ "${res.channel.name}" (${ENGINE_SHORT[res.channel.engine] || 'Otomatik'}) kaydedildi.`;
      toast(`💾 "${res.channel.name}" kaydedildi`);
    };

    // Toplu M3U içe aktarma
    const renderImportList = () => {
      const q = cleanChannelName($('#iFilter').value);
      const shown = importPreview.filter(x => !q || cleanChannelName(x.n + ' ' + x.g).includes(q)).slice(0, 400);
      $('#importList').innerHTML = shown.map(x => `
        <label><input type="checkbox" data-imp="${x._idx}" ${x._sel ? 'checked' : ''}><span><b>${esc(prettyChannelInfo(x.n).title)}</b> <span class="muted small">(${esc(x.g)})</span></span></label>
      `).join('');
      $$('[data-imp]').forEach(cb => {
        cb.onchange = () => { importPreview[Number(cb.dataset.imp)]._sel = cb.checked; };
      });
    };
    const isM3uPathOrUrl = (val) => {
      const s = (val || '').trim();
      return /^(https?:|file:|content:)/i.test(s)
        || s.startsWith('/')
        || s.startsWith('~/')
        || /^(Download|Downloads|YZTV_Sync)\//i.test(s)
        || /^[A-Za-z]:\\/.test(s);
    };
    const resolveSourceDisplayName = (urlOrPath, fallback = 'Özel M3U') => {
      const s = (urlOrPath || '').trim();
      if (!s) return fallback;
      if (/^https?:/i.test(s)) {
        try { return new URL(s).hostname || fallback; } catch { /* yoksay */ }
      }
      const clean = s.split('?')[0].split('#')[0];
      const base = clean.split('/').pop()?.split('\\').pop() || '';
      const decoded = (() => { try { return decodeURIComponent(base); } catch { return base; } })();
      const leaf = decoded.includes(':') ? decoded.split(':').pop() : decoded;
      return leaf || fallback;
    };
    const pickLocalM3uFile = async () => {
      if (HAS_NATIVE && typeof window.YZNative.pickBackupFile === 'function') {
        const r = await nativeCall('pickBackupFile');
        if (r?.canceled) return { canceled: true };
        if (r?.ok && r.body) return r;
        toast('✖ Dosya okunamadı: ' + (r?.error || 'Seçim iptal edildi'));
        return { ok: false };
      }
      return await new Promise((resolve) => {
        const inp = $('#iFileInput');
        if (!inp) return resolve({ ok: false });
        inp.onchange = async (e) => {
          const file = e.target.files?.[0];
          e.target.value = '';
          if (!file) return resolve({ canceled: true });
          const body = await file.text();
          resolve({ ok: true, body, name: file.name, uri: '' });
        };
        inp.click();
      });
    };

    $('#iParse').onclick = async () => {
      let txt = $('#iText').value.trim();
      const url = $('#iUrl').value.trim();
      if (!txt && url) {
        if (!HAS_NATIVE && isM3uPathOrUrl(url) && !/^https?:/i.test(url)) {
          return toast('Tarayıcı önizlemesinde yerel yol okunamaz; yanındaki 📂 Dosyadan Seç butonunu kullanın');
        }
        toast('M3U okunuyor…');
        const r = await httpFetchText(url);
        if (r.status >= 200 && r.status < 400 && r.body) txt = r.body;
        else return toast('M3U okunamadı: ' + (r.error || 'HTTP ' + r.status));
      }
      if (!txt) return toast('M3U adresi, dosya yolu veya içeriği girin');
      importPreview = parseM3U(txt, 'manual-m3u', 'İçe Aktarılan').map((x, idx) => ({ ...x, _idx: idx, _sel: true }));
      if (!importPreview.length) return toast('Geçerli kanal bulunamadı');
      $('#importBox').hidden = false;
      renderImportList();
      toast(`${importPreview.length} kanal okundu`);
    };
    if ($('#iPickFile')) {
      $('#iPickFile').onclick = async () => {
        const r = await pickLocalM3uFile();
        if (!r || r.canceled || !r.ok || !r.body) return;
        $('#iText').value = r.body;
        if (r.uri) $('#iUrl').value = r.uri;
        else if (r.name && !$('#iUrl').value.trim()) $('#iUrl').value = 'Download/' + r.name;
        $('#iParse').click();
      };
    }
    $('#iFilter').oninput = renderImportList;
    $('#iSelAll').onclick = () => {
      const q = cleanChannelName($('#iFilter').value);
      const matching = importPreview.filter(x => !q || cleanChannelName(x.n + ' ' + x.g).includes(q));
      const allSel = matching.every(x => x._sel);
      matching.forEach(x => { x._sel = !allSel; });
      renderImportList();
    };
    $('#iImport').onclick = () => {
      const chosen = importPreview.filter(x => x._sel);
      if (!chosen.length) return toast('En az 1 kanal seçin');
      saveChannelCandidatesBatch(chosen);
      channelRenderLimit = CH_RENDER_BATCH;
      window.scrollTo(0, 0);
      renderChannels();
      toast(`💾 ${chosen.length} kanal kaydedildi`);
      switchTab('channels');
    };
    $('#iAsSource').onclick = () => {
      const url = $('#iUrl').value.trim();
      const rawTxt = $('#iText').value.trim();
      if (!url && rawTxt) {
        const sid = 'src_' + Date.now();
        const items = parseM3U(rawTxt, sid, 'Yerel M3U');
        if (!items.length) return toast('Geçerli M3U kanalı bulunamadı');
        state.sources.push({ id: sid, name: 'Yerel M3U', url: 'local://' + sid, enabled: true, builtin: false });
        m3uCache[sid] = { fetchedAt: Date.now(), items };
        saveState(); scheduleSaveCache(); renderSources();
        toast(`✔ ${items.length} kanallı yerel M3U kaynaklara eklendi`);
        return switchTab('sources');
      }
      if (!isM3uPathOrUrl(url)) return toast('Geçerli bir M3U URL’si, dosya yolu veya seçilmiş dosya girin');
      const name = resolveSourceDisplayName(url, 'Özel M3U');
      const sid = 'src_' + Date.now();
      state.sources.push({ id: sid, name, url, enabled: true, builtin: false });
      if (rawTxt) {
        const items = parseM3U(rawTxt, sid, name);
        if (items.length) { m3uCache[sid] = { fetchedAt: Date.now(), items }; scheduleSaveCache(); }
      }
      saveState(); renderSources();
      toast('Kaynak listesine eklendi');
      switchTab('sources');
    };

    // Kaynaklar
    $('#sAdd').onclick = () => {
      const url = $('#sUrl').value.trim();
      if (!isM3uPathOrUrl(url)) return toast('Geçerli bir http/https adresi veya dosya yolu (/storage/…, Download/…) girin');
      const name = $('#sName').value.trim() || resolveSourceDisplayName(url, 'Özel M3U');
      state.sources.push({ id: 'src_' + Date.now(), name, url, enabled: true, builtin: false });
      $('#sName').value = ''; $('#sUrl').value = '';
      saveState(); renderSources();
      toast('M3U kaynağı eklendi');
    };
    if ($('#sPickFile')) {
      $('#sPickFile').onclick = async () => {
        const r = await pickLocalM3uFile();
        if (!r || r.canceled || !r.ok || !r.body) return;
        const sid = 'src_' + Date.now();
        const name = $('#sName').value.trim() || r.name || resolveSourceDisplayName(r.uri, 'Yerel M3U');
        const srcUrl = r.uri || ('local://' + sid + '/' + (r.name || 'liste.m3u'));
        const items = parseM3U(r.body, sid, name);
        state.sources.push({ id: sid, name, url: srcUrl, enabled: true, builtin: false });
        if (items.length) {
          m3uCache[sid] = { fetchedAt: Date.now(), items };
          scheduleSaveCache();
        }
        $('#sName').value = ''; $('#sUrl').value = '';
        saveState(); renderSources();
        toast(`📂 "${name}" (${items.length} kanal) kaynaklara eklendi`);
      };
    }
    $('#sRefresh').onclick = async () => {
      $('#sInfo').textContent = 'Güncelleniyor…';
      const { all, errors } = await gatherEnabledChannels(true, (m) => { $('#sInfo').textContent = m; });
      renderSources();
      $('#sInfo').textContent = `✔ ${all.length.toLocaleString('tr-TR')} kanal güncellendi` + (errors.length ? ` (${errors.length} hata)` : '');
    };

    // Ayarlar
    const saveSettingsFromUi = () => {
      state.settings.geminiKey = $('#setKey').value.trim();
      state.settings.geminiModel = $('#setModel').value.trim() || 'gemini-flash-latest';
      state.settings.tvMode = $('#setTvMode').value || 'auto';
      state.settings.engine = $('#setEngine').value;
      state.settings.autoSaveMode = $('#setAutoSaveMode').value;
      state.settings.country = ($('#setCountry').value.trim() || 'TR').toUpperCase();
      state.settings.autoSave = $('#setAutoSave').checked;
      state.settings.confirmSave = $('#setConfirmSave') ? $('#setConfirmSave').checked : true;
      state.settings.autoTest = $('#setAutoTest').checked;
      state.settings.autoLanSync = $('#setAutoLanSync').checked;
      if ($('#setSyncRole')) state.settings.syncRole = $('#setSyncRole').value || 'both';
      state.settings.autoTrAudio = $('#setAutoTrAudio').checked;
      state.settings.autoTrSub = $('#setAutoTrSub').checked;
      state.settings.ttsSub = $('#setTtsSub').checked;
      state.settings.ttsEngine = $('#setTtsEngine').value;
      state.settings.geminiVoice = $('#setGeminiVoice').value;
      state.settings.androidTtsPkg = $('#setAndroidTtsPkg').value;
      state.settings.androidTtsVoice = $('#setAndroidTtsVoice').value;
      state.settings.ttsRate = Number($('#setTtsRate').value) || 1.08;
      $('#ttsRateLabel').textContent = state.settings.ttsRate.toFixed(2) + 'x';
      state.settings.testCount = Math.max(3, Math.min(100, Number($('#setTestCount').value) || 30));
      applyTvModeClass();
      if (HAS_NATIVE && window.YZNative.setSyncRole) {
        try { window.YZNative.setSyncRole(state.settings.syncRole || 'both'); } catch { /* yoksay */ }
      }
      saveState();
      renderAiStatus();
    };
    ['#setKey', '#setModel', '#setCountry', '#setTestCount'].forEach(id => $(id).onchange = saveSettingsFromUi);
    ['#setTvMode', '#setEngine', '#setAutoSaveMode', '#setAutoSave', '#setConfirmSave', '#setAutoTest', '#setAutoLanSync', '#setAutoTrAudio', '#setAutoTrSub',
      '#setTtsSub', '#setTtsEngine', '#setGeminiVoice', '#setAndroidTtsVoice'].forEach(id => { if ($(id)) $(id).onchange = saveSettingsFromUi; });
    if ($('#setSyncRole')) {
      $('#setSyncRole').onchange = () => {
        saveSettingsFromUi();
        refreshSyncPage();
        const role = state.settings.syncRole || 'both';
        const txt = role === 'master'
          ? '👑 Bu cihaz Ana Gönderici oldu (kendi listesini diğerlerine gönderir)'
          : (role === 'receiver' ? '📥 Bu cihaz Alıcı oldu (ana cihazdan / ağdan alır)' : '🔄 Çift yönlü tarih-saat senkronizasyonu aktif');
        toast(txt);
      };
    }
    $('#setTtsRate').oninput = saveSettingsFromUi;
    $('#setAndroidTtsPkg').onchange = () => {
      saveSettingsFromUi();
      refreshDeviceTts(state.settings.androidTtsPkg);
    };

    $('#btnRefreshTts').onclick = () => refreshDeviceTts(state.settings.androidTtsPkg, true);
    $('#btnTestTts').onclick = async () => {
      saveSettingsFromUi();
      const sample = 'Merhaba, bu YZ TV seslendirme testi. Cümleler kesilmeden ve doğal bir tonda okunur.';
      $('#ttsTestResult').textContent = 'Seslendiriliyor…';
      if (HAS_NATIVE && typeof window.YZNative.testTts === 'function') {
        const r = await nativeCall('testTts', sample, JSON.stringify(state.settings));
        $('#ttsTestResult').textContent = r.ok ? '✔ Test tamamlandı.' : ('✖ Seslendirilemedi: ' + (r.error || 'Motor hazır değil'));
      } else if ('speechSynthesis' in window) {
        speakWebCue(sample, true);
        $('#ttsTestResult').textContent = '✔ Tarayıcı sesiyle test edildi.';
      } else {
        $('#ttsTestResult').textContent = 'Bu ortamda ses motoru bulunamadı.';
      }
    };

    $('#setTestAi').onclick = async () => {
      saveSettingsFromUi();
      if (!state.settings.geminiKey) return ($('#aiTestResult').textContent = 'Önce API anahtarı girin.');
      $('#aiTestResult').textContent = 'Test ediliyor…';
      try {
        const r = await askGeminiExpand('TRT 1');
        $('#aiTestResult').textContent = '✔ Bağlantı başarılı: ' + (r?.note || 'Gemini yanıt verdi');
      } catch (e) {
        $('#aiTestResult').textContent = '✖ Hata: ' + e.message;
      }
    };
    $('#setGetKey').onclick = () => {
      const u = 'https://aistudio.google.com/apikey';
      if (HAS_NATIVE) window.YZNative.openUrl(u);
      else window.open(u, '_blank');
    };

    // Yedekleme & Paylaşım
    $('#bExport').onclick = () => {
      $('#backupText').hidden = false; $('#backupActions').hidden = false;
      $('#backupText').value = JSON.stringify({
        channels: state.channels,
        tombstones: state.tombstones || [],
        sources: state.sources,
        deviceName: state.deviceName,
        exportedAt: Date.now()
      }, null, 2);
    };
    $('#bExportM3u').onclick = () => {
      $('#backupText').hidden = false; $('#backupActions').hidden = false;
      $('#backupText').value = buildChannelsM3u(state.channels);
    };
    $('#bImport').onclick = () => {
      $('#backupText').hidden = false; $('#backupActions').hidden = false;
      $('#backupText').value = ''; $('#backupText').focus();
    };
    $('#bCopy').onclick = async () => {
      const txt = $('#backupText').value;
      if (HAS_NATIVE && typeof window.YZNative.copyText === 'function' && window.YZNative.copyText(txt)) {
        return toast('Kopyalandı');
      }
      try { await navigator.clipboard.writeText(txt); toast('Kopyalandı'); }
      catch { $('#backupText').select(); document.execCommand('copy'); toast('Kopyalandı'); }
    };
    $('#bShare').onclick = async () => {
      const txt = $('#backupText').value.trim();
      if (!txt) return toast('Önce dışa aktarma yapın');
      if (HAS_NATIVE && typeof window.YZNative.shareText === 'function') {
        window.YZNative.shareText('YZ TV Kanal Listesi', txt);
        return;
      }
      if (navigator.share) {
        try { await navigator.share({ title: 'YZ TV Kanal Listesi', text: txt }); return; } catch { /* iptal */ }
      }
      $('#bCopy').click();
    };
    $('#bApply').onclick = () => {
      const txt = $('#backupText').value.trim();
      if (!txt) return toast('Önce yedek verisi yapıştırın');
      if (txt.startsWith('#EXTM3U') || txt.includes('#EXTINF')) {
        const items = parseM3U(txt, 'backup', 'Yedek');
        items.forEach(c => saveChannelCandidate(c));
        renderChannels();
        return toast(`✔ ${items.length} kanal M3U'dan yüklendi`);
      }
      try {
        const d = JSON.parse(txt);
        const res = mergeChannelSnapshots(d, 'sync');
        toast(`✔ Birleştirildi (+${res.added} yeni, ${res.updated} güncel)`);
      } catch {
        toast('Geçersiz yedek biçimi');
      }
    };

    // Ağ & Klasör Senkronizasyon Kontrolleri
    $('#btnSaveDeviceName').onclick = () => {
      const name = $('#syncDeviceName').value.trim();
      if (!name) return toast('Geçerli bir cihaz adı yazın');
      state.deviceName = name;
      if (HAS_NATIVE && window.YZNative.setDeviceName) window.YZNative.setDeviceName(name);
      saveState({ skipBackup: true });
      refreshSyncPage();
      toast('✔ Cihaz adı kaydedildi: ' + name);
    };
    $('#btnLanSyncNow').onclick = () => syncAllPeersQuiet(true);
    $('#btnLanScan').onclick = async () => {
      $('#lanSyncStatus').textContent = 'Ağdaki YZ TV cihazları taranıyor…';
      if (HAS_NATIVE && window.YZNative.scanPeers) {
        const res = await nativeCall('scanPeers');
        if (Array.isArray(res.peers)) lanPeers = res.peers;
        renderPeers();
        checkNewerApkBanner();
        $('#lanSyncStatus').textContent = lanPeers.length
          ? `✔ ${lanPeers.length} YZ TV cihazı bulundu.`
          : 'Ağda başka YZ TV cihazı bulunamadı (IP ile manuel ekleyebilirsiniz).';
      } else {
        $('#lanSyncStatus').textContent = 'Ağ keşfi Android APK üzerinde tam aktif; bu önizlemede klasör yedekleri kullanılabilir.';
      }
    };
    $('#btnLanAddIp').onclick = async () => {
      const host = $('#lanManualIp').value.trim();
      if (!host) return toast('IP adresi girin (örn: 192.168.1.42)');
      if (!HAS_NATIVE || !window.YZNative.addManualPeer) return toast('IP bağlantısı Android APK üzerinde çalışır');
      $('#lanSyncStatus').textContent = `${host} adresine bağlanılıyor…`;
      const res = await nativeCall('addManualPeer', host, 47892);
      if (res.ok) {
        lanPeers = safeJsonParse(window.YZNative.getPeers(), lanPeers);
        renderPeers(); checkNewerApkBanner();
        $('#lanManualIp').value = '';
        $('#lanSyncStatus').textContent = `✔ Bağlandı: ${res.peer?.deviceName || host}`;
      } else {
        $('#lanSyncStatus').textContent = '✖ ' + (res.error || 'Bağlanılamadı');
      }
    };
    $('#btnFolderBackupNow').onclick = () => {
      const r = saveFolderSnapshot(false);
      renderFolderBackups();
      toast(r.ok ? `💾 Klasöre kaydedildi: ${r.fileName}` : ('✖ Yedek hatası: ' + (r.error || '')));
    };
    const importBackupText = (txt) => {
      if (!txt || !String(txt).trim()) return toast('Dosya boş');
      if (txt.trim().startsWith('#EXTM3U') || txt.includes('#EXTINF')) {
        const items = parseM3U(txt, 'file-restore', 'Dosya');
        saveChannelCandidatesBatch(items);
        renderChannels();
        renderFolderBackups();
        toast(`✔ ${items.length} kanal dosyadan eklendi`);
        return;
      }
      try {
        const d = JSON.parse(txt);
        const r = mergeChannelSnapshots(d, 'sync');
        renderFolderBackups();
        toast(`✔ Dosya birleştirildi (+${r.added} yeni, ${r.updated} güncel)`);
      } catch {
        toast('Geçersiz yedek dosyası');
      }
    };
    $('#btnFolderRefresh').onclick = () => renderFolderBackups();
    if ($('#btnStoragePerm')) {
      $('#btnStoragePerm').onclick = async () => {
        if (!HAS_NATIVE || typeof window.YZNative.requestStoragePermission !== 'function') {
          return toast('Klasör izni yalnızca Android APK üzerinde istenir');
        }
        const r = await nativeCall('requestStoragePermission');
        renderFolderBackups();
        if (r && r.granted) {
          toast('✔ Klasör/depolama izni verildi');
        } else {
          toast('Depolama izni verilmedi veya bu Android sürümünde uygulama klasörü otomatik kullanılıyor');
        }
      };
    }
    $('#btnFileRestore').onclick = async () => {
      if (HAS_NATIVE && typeof window.YZNative.pickBackupFile === 'function') {
        const r = await nativeCall('pickBackupFile');
        if (r?.canceled) return;
        if (r?.ok && r.body) {
          importBackupText(r.body);
        } else {
          toast('✖ Dosya okunamadı: ' + (r?.error || 'Seçim iptal edildi'));
        }
        return;
      }
      $('#restoreFileInput').click();
    };
    $('#restoreFileInput').onchange = async (e) => {
      const file = e.target.files?.[0];
      e.target.value = '';
      if (!file) return;
      const txt = await file.text();
      importBackupText(txt);
    };
    $('#btnBannerDismiss').onclick = () => {
      const newer = findNewerApkPeer();
      if (newer) dismissedApkKey = `${newer.deviceId}:${newer.versionCode}`;
      $('#apkUpdateBanner').hidden = true;
    };
    $('#btnBannerUpdateApk').onclick = async () => {
      const newer = findNewerApkPeer();
      if (newer) await startPeerApkUpdate(newer);
    };

    // Web oynatıcı kontrolleri
    $('#pClose').onclick = closeWebPlayer;
    if ($('#pSubToggle')) {
      $('#pSubToggle').onclick = () => {
        state.settings.autoTrSub = !state.settings.autoTrSub;
        if ($('#setAutoTrSub')) $('#setAutoTrSub').checked = state.settings.autoTrSub;
        saveState();
        syncWebPlayerSubButton();
        if (!state.settings.autoTrSub) {
          if ($('#pSubBanner')) $('#pSubBanner').hidden = true;
          $('#video')?.classList.remove('hide-raw-cue');
        }
        activePlayer?.syncSubMode?.();
        if (state.settings.autoTrSub && activePlayer?.hasSubTracks && !activePlayer.hasSubTracks()) {
          toast('💬 Altyazı açık — bu yayında gömülü metin altyazısı bulunamadı');
        } else {
          toast(state.settings.autoTrSub ? '💬 Türkçe altyazı & çeviri açıldı' : 'Altyazı gösterimi kapatıldı');
        }
      };
    }
    $('#pTts').onclick = () => {
      state.settings.ttsSub = !state.settings.ttsSub;
      $('#setTtsSub').checked = state.settings.ttsSub;
      saveState();
      syncWebPlayerTtsButton();
      if (!state.settings.ttsSub && 'speechSynthesis' in window) window.speechSynthesis.cancel();
      activePlayer?.syncSubMode?.();
      if (state.settings.ttsSub && activePlayer?.hasSubTracks && !activePlayer.hasSubTracks()) {
        toast('🗣️ Seslendirme açık — bu yayında gömülü metin altyazısı bulunamadı');
      } else {
        toast(state.settings.ttsSub ? '🗣️ Altyazı seslendirme açıldı' : 'Seslendirme kapatıldı');
      }
    };
    $('#pEngine').onchange = () => {
      if (!activePlayer) return;
      const val = $('#pEngine').value;
      openWebPlayer(activePlayer.list, activePlayer.index, val, activePlayer.urlIndex, val === 'auto' ? null : val, []);
    };
    $('#pSaveEng').onclick = () => {
      if (!activePlayer) return;
      const ch = activePlayer.list[activePlayer.index];
      const chosen = $('#pEngine').value;
      const engToSave = (chosen && chosen !== 'auto') ? chosen : (activePlayer.activeEngine || 'auto');
      if (ch.id && state.channels.some(c => c.id === ch.id)) {
        rememberWorkingEngine(ch, activePlayer.urlIndex, engToSave, true, engToSave !== 'auto');
      } else {
        const u = ch.urls[activePlayer.urlIndex] || ch.urls[0];
        if (u) {
          const res = saveChannelCandidate({ n: ch.name, l: ch.logo, g: ch.group, u: u.url, ua: u.ua, ref: u.ref, probe: { ok: true, ms: 0, engine: engToSave } });
          if (engToSave !== 'auto') { res.channel.engineLocked = true; res.channel.updatedAt = Date.now(); saveState(); }
          renderChannels();
        }
      }
      toast(`💾 ${ch.name}: ${ENGINE_SHORT[engToSave] || engToSave} kaydedildi`);
    };
    $('#pFit').onclick = () => {
      const covered = $('#video').classList.toggle('cover');
      toast(covered ? 'Ekran: Tam Kapla' : 'Ekran: Sığdır');
    };
    $('#pPrev').onclick = () => {
      if (!activePlayer || activePlayer.list.length < 2) return;
      const n = activePlayer.list.length;
      openWebPlayer(activePlayer.list, (activePlayer.index - 1 + n) % n, activePlayer.requestedEngine);
    };
    $('#pNext').onclick = () => {
      if (!activePlayer || activePlayer.list.length < 2) return;
      openWebPlayer(activePlayer.list, (activePlayer.index + 1) % activePlayer.list.length, activePlayer.requestedEngine);
    };

    setupPlayerGestures();
    setupTvNavigation();

    $('#modal').onclick = (e) => { if (e.target.id === 'modal') $('#modal').hidden = true; };
    document.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') window.yzBack();
      if (activePlayer && (e.key === 'ArrowUp' || e.key === 'ChannelUp')) { e.preventDefault(); $('#pPrev').click(); }
      if (activePlayer && (e.key === 'ArrowDown' || e.key === 'ChannelDown')) { e.preventDefault(); $('#pNext').click(); }
    });
  }

  // ---------------- Ağ Senkronizasyonu, Klasör Yedekler & Ağdan APK Güncelleme ----------------
  function findNewerApkPeer() {
    const newer = lanPeers.filter(p => p.isNewerApk && p.canServeApk);
    newer.sort((a, b) => (b.versionCode || 0) - (a.versionCode || 0));
    return newer[0] || null;
  }

  function checkNewerApkBanner() {
    const banner = $('#apkUpdateBanner');
    if (!banner) return;
    const newer = findNewerApkPeer();
    if (!newer || `${newer.deviceId}:${newer.versionCode}` === dismissedApkKey) {
      banner.hidden = true;
      return;
    }
    $('#apkBannerTitle').textContent = `🚀 Yeni YZ TV sürümü bulundu: v${APP_VERSION} → v${newer.versionName || newer.versionCode}`;
    $('#apkBannerSub').textContent = `Kaynak: ${newer.deviceName} (${newer.ip})`;
    banner.hidden = false;
  }

  async function startPeerApkUpdate(peer) {
    if (!HAS_NATIVE || !window.YZNative.installPeerApk) {
      return toast('APK güncellemesi yalnızca Android APK üzerinde çalışır');
    }
    toast(`📥 ${peer.deviceName} üzerinden v${peer.versionName || ''} indiriliyor…`);
    if ($('#lanSyncStatus')) $('#lanSyncStatus').textContent = `📥 ${peer.deviceName} üzerinden APK indiriliyor…`;
    const r = await nativeCall('installPeerApk', peer.ip, peer.httpPort || 47892);
    if (!r.ok) {
      toast('✖ APK güncelleme hatası: ' + (r.error || 'Bilinmeyen hata'));
      if ($('#lanSyncStatus')) $('#lanSyncStatus').textContent = '✖ APK hatası: ' + (r.error || '');
    } else if (r.needsPermission) {
      toast('Ayarlardan "Bilinmeyen kaynaklardan uygulama yükle" iznini açın; kurulum otomatik başlayacak.');
    }
  }

  async function syncAllPeersQuiet(manual = false) {
    if (!HAS_NATIVE || !window.YZNative.syncPeer) {
      if (manual) {
        saveFolderSnapshot(false);
        renderFolderBackups();
        if ($('#lanSyncStatus')) $('#lanSyncStatus').textContent = '✔ Yerel klasör yedeği güncellendi (Wi-Fi peer sync Android APK’da çalışır).';
      }
      return;
    }
    if (manual || !lanPeers.length) {
      if (manual && $('#lanSyncStatus')) $('#lanSyncStatus').textContent = '🔄 Ağdaki cihazlar taranıyor ve senkronize ediliyor…';
      const scanRes = await nativeCall('scanPeers');
      if (Array.isArray(scanRes.peers)) lanPeers = scanRes.peers;
      renderPeers();
      checkNewerApkBanner();
    }
    if (!lanPeers.length) {
      if (manual && $('#lanSyncStatus')) $('#lanSyncStatus').textContent = 'Ağda senkronize edilecek başka YZ TV cihazı bulunamadı.';
      return;
    }
    const localRole = state.settings.syncRole || 'both';
    const ordered = [...lanPeers].sort((a, b) => ((b.syncRole === 'master' ? 1 : 0) - (a.syncRole === 'master' ? 1 : 0)));
    let totalAdd = 0; let totalUpd = 0; let totalDel = 0; let synced = 0;
    for (const p of ordered) {
      let mode = 'sync';
      if (localRole === 'master') mode = 'master_push';
      else if (localRole === 'receiver' || p.syncRole === 'master') mode = 'pull';
      const r = await nativeCall('syncPeer', p.ip, p.httpPort || 47892, mode);
      if (r.ok) {
        synced++;
        totalAdd += r.added || 0;
        totalUpd += r.updated || 0;
        totalDel += r.deleted || 0;
      }
    }
    window.onYZResumeSync?.();
    const msg = (totalAdd || totalUpd || totalDel)
      ? `🔄 ${synced} cihazla senkronize edildi (+${totalAdd} yeni, ${totalUpd} güncellendi, ${totalDel} silindi)`
      : `✔ ${synced} cihazla tüm kayıtlar güncel`;
    if ($('#lanSyncStatus')) $('#lanSyncStatus').textContent = msg;
    if (manual || totalAdd || totalUpd || totalDel) toast(msg);
    refreshSyncPage();
  }

  function renderPeers() {
    const el = $('#lanPeersList');
    if (!el) return;
    if (!lanPeers.length) {
      el.innerHTML = `<div class="muted small">Henüz aynı Wi-Fi ağında başka YZ TV cihazı görünmedi. Diğer cihazda da YZ TV açık olmalı.</div>`;
      return;
    }
    const localRole = state.settings.syncRole || 'both';
    el.innerHTML = lanPeers.map((p, idx) => `
      <div class="peer-card">
        <div class="peer-head">
          <div>
            <b>${esc(p.deviceName || p.ip)}</b>
            ${p.isTv ? '<span class="badge hd">📺 TV</span>' : '<span class="badge">📱 Mobil</span>'}
            <span class="badge">v${esc(p.versionName || '?')}</span>
            ${p.syncRole === 'master' ? '<span class="badge ai">👑 Ana Cihaz</span>' : (p.syncRole === 'receiver' ? '<span class="badge">📥 Alıcı</span>' : '')}
            ${p.isNewerApk ? '<span class="badge ai">🚀 Yeni Sürüm</span>' : ''}
          </div>
          <span class="muted small">${esc(p.ip)} · ${p.channelCount || 0} kanal</span>
        </div>
        <div class="row wrap" style="margin:0">
          <button class="primary" data-peer-sync="${idx}">${localRole === 'master' ? '👑 Ana Listeyi Gönder' : (localRole === 'receiver' ? '📥 Güncellemeyi Al' : '🔄 Senkronize Et (Tarih/Saat)')}</button>
          <button class="ghost" data-peer-push="${idx}">📤 Tümünü Gönder</button>
          <button class="ghost" data-peer-pull="${idx}">📥 Cihazdan Al</button>
          ${p.canServeApk ? `<button class="${p.isNewerApk ? 'primary' : 'ghost'}" data-peer-apk="${idx}">🚀 APK Güncelle (v${esc(p.versionName || '?')})</button>` : ''}
        </div>
      </div>`).join('');

    el.querySelectorAll('[data-peer-sync]').forEach(b => {
      b.onclick = async () => {
        const p = lanPeers[Number(b.dataset.peerSync)];
        const role = state.settings.syncRole || 'both';
        const mode = role === 'master' ? 'master_push' : ((role === 'receiver' || p.syncRole === 'master') ? 'pull' : 'sync');
        $('#lanSyncStatus').textContent = `${p.deviceName} ile senkronize ediliyor…`;
        const r = await nativeCall('syncPeer', p.ip, p.httpPort || 47892, mode);
        window.onYZResumeSync?.();
        const msg = r.ok ? `✔ ${p.deviceName}: +${r.added || 0} yeni, ${r.updated || 0} güncel, ${r.deleted || 0} silindi` : ('✖ ' + (r.error || 'Hata'));
        $('#lanSyncStatus').textContent = msg;
        toast(msg);
      };
    });
    el.querySelectorAll('[data-peer-push]').forEach(b => {
      b.onclick = async () => {
        const p = lanPeers[Number(b.dataset.peerPush)];
        $('#lanSyncStatus').textContent = `${p.deviceName} cihazına kanallar transfer ediliyor…`;
        const r = await nativeCall('syncPeer', p.ip, p.httpPort || 47892, 'replace');
        const msg = r.ok ? `✔ ${state.channels.length} kanal ${p.deviceName} cihazına aktarıldı` : ('✖ ' + (r.error || 'Transfer hatası'));
        $('#lanSyncStatus').textContent = msg;
        toast(msg);
      };
    });
    el.querySelectorAll('[data-peer-pull]').forEach(b => {
      b.onclick = async () => {
        const p = lanPeers[Number(b.dataset.peerPull)];
        $('#lanSyncStatus').textContent = `${p.deviceName} cihazından alınıyor…`;
        const r = await nativeCall('syncPeer', p.ip, p.httpPort || 47892, 'pull');
        window.onYZResumeSync?.();
        const msg = r.ok ? `✔ ${p.deviceName}: +${r.added || 0} yeni, ${r.updated || 0} güncel, ${r.deleted || 0} silindi` : ('✖ ' + (r.error || 'Hata'));
        $('#lanSyncStatus').textContent = msg;
        toast(msg);
      };
    });
    el.querySelectorAll('[data-peer-apk]').forEach(b => {
      b.onclick = () => startPeerApkUpdate(lanPeers[Number(b.dataset.peerApk)]);
    });
  }

  function renderFolderBackups() {
    const pathEl = $('#syncFolderPath');
    const listEl = $('#folderBackupList');
    if (!pathEl || !listEl) return;

    let info;
    if (HAS_NATIVE && window.YZNative.listFolderBackups) {
      info = safeJsonParse(window.YZNative.listFolderBackups(), { files: [] });
    } else {
      const files = safeJsonParse(localStorage.getItem('yztv_folder_backups_v1') || '[]', []);
      info = { folderPath: 'Tarayıcı Yerel Klasörü (YZTV_Sync)', publicFolderPath: 'localStorage/YZTV_Sync', files };
    }
    pathEl.innerHTML = `<b>Veriyolu:</b> ${esc(info.folderPath || 'YZTV_Sync')}` + (info.publicFolderPath ? `<br><span class="muted">Ortak Erişim: ${esc(info.publicFolderPath)}</span>` : '');

    const files = Array.isArray(info.files) ? info.files : [];
    if (!files.length) {
      listEl.innerHTML = `<div class="muted small">Klasörde henüz tarihli yedek yok. “Klasöre Tarihli Yedek Al” ile oluşturabilirsiniz.</div>`;
      return;
    }
    listEl.innerHTML = files.map((f, idx) => `
      <div class="backup-row">
        <div class="backup-head">
          <b>${esc(f.name)}</b>
          <span class="meta">${esc(f.dateStr || '')} · ${Math.max(1, Math.round((f.size || 0) / 1024))} KB</span>
        </div>
        ${f.name.endsWith('.json') ? `
        <div class="row wrap" style="margin:0">
          <button class="primary" data-bk-merge="${idx}">🔄 Birleştir (Yeni→Eski)</button>
          <button class="ghost" data-bk-restore="${idx}">♻️ Tam Geri Yükle</button>
          <button class="danger" data-bk-del="${idx}">🗑️</button>
        </div>` : `
        <div class="row wrap" style="margin:0">
          <button class="ghost" data-bk-merge="${idx}">📺 M3U İçeriğini Ekle</button>
          <button class="danger" data-bk-del="${idx}">🗑️</button>
        </div>`}
      </div>`).join('');

    const readFileText = (f) => {
      if (HAS_NATIVE && window.YZNative.readFolderBackup) {
        const res = safeJsonParse(window.YZNative.readFolderBackup(f.name));
        return res.ok ? res.body : '';
      }
      return f.body || '';
    };
    listEl.querySelectorAll('[data-bk-merge]').forEach(b => {
      b.onclick = () => {
        const f = files[Number(b.dataset.bkMerge)];
        const txt = readFileText(f);
        if (!txt) return toast('Yedek dosyası okunamadı');
        if (f.name.endsWith('.m3u')) {
          const items = parseM3U(txt, 'folder-m3u', 'Klasör');
          saveChannelCandidatesBatch(items);
          renderChannels();
          return toast(`✔ ${items.length} kanal eklendi`);
        }
        const r = mergeChannelSnapshots(safeJsonParse(txt), 'sync');
        toast(`✔ Birleştirildi (+${r.added} yeni, ${r.updated} güncel${r.deleted ? `, ${r.deleted} silindi` : ''})`);
      };
    });
    listEl.querySelectorAll('[data-bk-restore]').forEach(b => {
      b.onclick = () => {
        const f = files[Number(b.dataset.bkRestore)];
        const txt = readFileText(f);
        if (!txt) return toast('Yedek dosyası okunamadı');
        const r = mergeChannelSnapshots(safeJsonParse(txt), 'replace');
        toast(`✔ Yedek geri yüklendi (${r.added} kanal)`);
      };
    });
    listEl.querySelectorAll('[data-bk-del]').forEach(b => {
      b.onclick = () => {
        const f = files[Number(b.dataset.bkDel)];
        if (HAS_NATIVE && window.YZNative.deleteFolderBackup) {
          window.YZNative.deleteFolderBackup(f.name);
        } else {
          const cur = safeJsonParse(localStorage.getItem('yztv_folder_backups_v1') || '[]', []);
          localStorage.setItem('yztv_folder_backups_v1', JSON.stringify(cur.filter(x => x.name !== f.name)));
        }
        renderFolderBackups();
        toast('Yedek silindi');
      };
    });
  }

  function refreshSyncPage() {
    const info = (HAS_NATIVE && window.YZNative.getSyncInfo)
      ? safeJsonParse(window.YZNative.getSyncInfo())
      : { deviceName: state.deviceName || 'Web Tarayıcı', ip: 'Tarayıcı', httpPort: '-', versionName: APP_VERSION, versionCode: 1, channelCount: state.channels.length };
    if (info.deviceName && !state.deviceName) state.deviceName = info.deviceName;
    if ($('#syncDeviceName')) $('#syncDeviceName').value = state.deviceName || info.deviceName || '';
    const role = state.settings.syncRole || info.syncRole || 'both';
    if ($('#setSyncRole')) $('#setSyncRole').value = role;
    const roleLabel = role === 'master' ? '👑 Ana Gönderici' : (role === 'receiver' ? '📥 Alıcı' : '🔄 Çift Yönlü');
    const lastTxt = state.lastSyncAt ? new Date(state.lastSyncAt).toLocaleString('tr-TR') : 'Henüz yapılmadı';
    if ($('#syncSelfMeta')) {
      $('#syncSelfMeta').innerHTML = `<b>Cihaz:</b> ${esc(state.deviceName || info.deviceName || 'YZ TV')} · <b>Rol:</b> ${roleLabel} · <b>IP:</b> ${esc(info.ip || 'Wi-Fi bekleniyor')}:${esc(info.httpPort || 47892)} · <b>Sürüm:</b> v${esc(info.versionName || APP_VERSION)} · <b>${state.channels.length} kanal</b> · <b>Son senkron:</b> ${esc(lastTxt)}`;
    }
    if (HAS_NATIVE && window.YZNative.getPeers) {
      lanPeers = safeJsonParse(window.YZNative.getPeers(), lanPeers);
    }
    renderPeers();
    checkNewerApkBanner();
    renderFolderBackups();
  }

  window.onYZLanSyncState = (mergedJson, peerName, statsJson) => {
    try {
      const merged = JSON.parse(mergedJson);
      const stats = safeJsonParse(statsJson);
      if (Array.isArray(merged.channels)) state.channels = sanitizeChannelsList(merged.channels);
      if (Array.isArray(merged.tombstones)) state.tombstones = merged.tombstones;
      if (Array.isArray(merged.sources) && merged.sources.length) state.sources = merged.sources;
      if (state.lastChannelId && !state.channels.some(c => c.id === state.lastChannelId)) state.lastChannelId = '';
      state.lastSyncAt = merged.lastSyncAt || Date.now();
      try { localStorage.setItem('yztv_state_v1', JSON.stringify(state)); } catch { /* yoksay */ }
      renderChannels(); renderSources(); renderSearchResults();
      if ($('#page-sync')?.classList.contains('active')) refreshSyncPage();
      if (stats.added || stats.updated || stats.deleted) {
        toast(`🔄 ${peerName} ile senkron: +${stats.added || 0} yeni, ${stats.updated || 0} güncel, ${stats.deleted || 0} silindi`);
      }
    } catch { /* yoksay */ }
  };

  window.onYZPeersChanged = (peersJson) => {
    lanPeers = safeJsonParse(peersJson, []);
    checkNewerApkBanner();
    if ($('#page-sync')?.classList.contains('active')) renderPeers();
  };

  window.onYZApkProgress = (pct, msg) => {
    if ($('#apkBannerSub') && !$('#apkUpdateBanner').hidden) $('#apkBannerSub').textContent = msg;
    if ($('#lanSyncStatus')) $('#lanSyncStatus').textContent = `${msg} (${pct}%)`;
  };

  window.onYZResumeSync = () => {
    if (!HAS_NATIVE) return;
    const raw = window.YZNative.readFile('yztv_state.json') || '';
    if (raw) {
      const disk = safeJsonParse(raw);
      if ((disk.lastSyncAt || 0) > (state.lastSyncAt || 0) && Array.isArray(disk.channels)) {
        state.channels = sanitizeChannelsList(disk.channels);
        if (Array.isArray(disk.tombstones)) state.tombstones = disk.tombstones;
        if (Array.isArray(disk.sources) && disk.sources.length) state.sources = disk.sources;
        if (state.lastChannelId && !state.channels.some(c => c.id === state.lastChannelId)) state.lastChannelId = '';
        state.lastSyncAt = disk.lastSyncAt;
        try { localStorage.setItem('yztv_state_v1', JSON.stringify(state)); } catch { /* yoksay */ }
        renderChannels(); renderSources(); renderSearchResults();
      }
    }
    if (window.YZNative.getPeers) {
      lanPeers = safeJsonParse(window.YZNative.getPeers(), lanPeers);
      checkNewerApkBanner();
      if ($('#page-sync')?.classList.contains('active')) refreshSyncPage();
    }
  };

  // ---------------- Tam TV Kumandası (D-Pad Uzamsal Gezinme) ----------------
  function setupTvNavigation() {
    document.addEventListener('focusin', (e) => {
      if (!document.body.classList.contains('tv')) return;
      const t = e.target;
      if (t && typeof t.scrollIntoView === 'function' && (t.closest('main') || t.closest('#modal'))) {
        try { t.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'nearest' }); } catch { /* yoksay */ }
      }
    });

    document.addEventListener('keydown', (e) => {
      if (activePlayer) return;
      const cur = document.activeElement;
      const inEditable = cur && (cur.tagName === 'TEXTAREA' || cur.tagName === 'SELECT' || (cur.tagName === 'INPUT' && cur.type !== 'checkbox' && cur.type !== 'button'));
      if (e.key === 'Backspace' && !inEditable) {
        if (window.yzBack()) e.preventDefault();
        return;
      }
      if (!['ArrowLeft', 'ArrowRight', 'ArrowUp', 'ArrowDown'].includes(e.key)) return;
      const tvActive = document.body.classList.contains('tv') || (cur && cur.classList.contains('ch-card'));
      if (!tvActive) return;
      if (cur && cur.tagName === 'SELECT') return;
      if (cur && cur.tagName === 'INPUT' && cur.type === 'range') return;
      if (cur && cur.tagName === 'INPUT' && cur.type !== 'checkbox' && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) return;
      if (cur && cur.tagName === 'TEXTAREA') return;

      const root = !$('#modal').hidden ? $('#modalBox') : document;
      const candidates = [...root.querySelectorAll('button, input, select, textarea, summary, [tabindex="0"]')]
        .filter(el => {
          if (el.disabled || el.offsetParent === null) return false;
          const r = el.getBoundingClientRect();
          return r.width > 0 && r.height > 0;
        });
      if (!candidates.length) return;
      if (!cur || !candidates.includes(cur)) {
        e.preventDefault();
        candidates[0].focus();
        return;
      }

      const cr = cur.getBoundingClientRect();
      const cx = cr.left + cr.width / 2;
      const cy = cr.top + cr.height / 2;
      let best = null; let bestScore = Infinity;

      for (const el of candidates) {
        if (el === cur || cur.contains(el) || el.contains(cur)) continue;
        if (cur.classList.contains('ch-card') && el.classList.contains('menu')) continue;
        const r = el.getBoundingClientRect();
        const ex = r.left + r.width / 2;
        const ey = r.top + r.height / 2;
        const dx = ex - cx;
        const dy = ey - cy;
        let ok = false; let primary = 0; let ortho = 0;
        if (e.key === 'ArrowRight') { ok = dx > 8; primary = dx; ortho = Math.abs(dy); }
        else if (e.key === 'ArrowLeft') { ok = dx < -8; primary = -dx; ortho = Math.abs(dy); }
        else if (e.key === 'ArrowDown') { ok = dy > 8; primary = dy; ortho = Math.abs(dx); }
        else if (e.key === 'ArrowUp') { ok = dy < -8; primary = -dy; ortho = Math.abs(dx); }
        if (!ok) continue;
        const score = primary + ortho * 2.4;
        if (score < bestScore) { bestScore = score; best = el; }
      }
      if (best) {
        e.preventDefault();
        best.focus();
      }
    });
  }

  window.yzBack = () => {
    if (!$('#player').hidden) { closeWebPlayer(); return true; }
    if (!$('#modal').hidden) { $('#modal').hidden = true; return true; }
    const activeTab = $('.tab.active')?.dataset.tab;
    if (activeTab && activeTab !== 'channels') { switchTab('channels'); return true; }
    return false;
  };

  async function init() {
    await loadAllStorage();
    applyTvModeClass();
    bindEvents();
    renderSettings();
    renderAiStatus();
    renderQuickChips();
    renderSources();
    renderChannels();
    refreshSyncPage();
    refreshDeviceTts(state.settings.androidTtsPkg);

    if (HAS_NATIVE) {
      setInterval(() => {
        if (state.settings.autoLanSync && !activePlayer) {
          syncAllPeersQuiet(false).catch(() => {});
        }
      }, 28000);
    }
  }

  init();
})();

