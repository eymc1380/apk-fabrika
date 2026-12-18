(function () {
  'use strict';

  const E = window.KelimeEngine;
  const STARTER_WORDS = window.KelimeStarterWords || [];
  const QR = window.KelimeQR;
  const AB = window.AndroidBridge || null;

  const STORAGE_KEYS = {
    profile: 'kelime_kovasi_profile_v1',
    customWords: 'kelime_kovasi_custom_words_v1',
    session: 'kelime_kovasi_last_session_v1'
  };

  const $ = (id) => document.getElementById(id);

  let profile = { playerId: '', name: '' };
  let customWords = [];
  let activeTab = 'home'; // home | words | rules
  let localType = 'bot'; // bot | passplay

  // Active game session state
  let mode = 'none'; // none | local_bot | local_pass | wifi_host | wifi_client
  let localRoom = null;
  let remoteBaseUrl = ''; // e.g. '' (same-origin) or 'http://192.168.1.35:49152'
  let myPlayerId = '';
  let roomState = null;
  let lastVersion = -1;
  let pollTimer = null;
  let tickTimer = null;
  let botTimer = null;
  let scanTimer = null;
  let toastTimer = null;
  let discoveredRooms = [];
  let browserHostInfo = null;
  let cachedJoinUrl = '';
  let cachedCanServeApk = false;
  let clockOffsetMs = 0;

  function uid(prefix) {
    return (prefix || 'p') + '_' + Math.random().toString(36).slice(2, 10) + Date.now().toString(36).slice(-4);
  }

  function esc(str) {
    return String(str == null ? '' : str)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function showToast(msg) {
    const el = $('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.add('hidden'), 3200);
  }

  function haptic() {
    try {
      if (AB && typeof AB.hapticTick === 'function') AB.hapticTick();
    } catch (e) { }
  }

  // ---------------- Storage ----------------
  function loadStoredData() {
    try {
      let rawProf = '';
      if (AB && typeof AB.loadProfile === 'function') rawProf = AB.loadProfile();
      if (!rawProf) rawProf = localStorage.getItem(STORAGE_KEYS.profile) || '';
      if (rawProf) {
        const parsed = JSON.parse(rawProf);
        if (parsed && parsed.playerId) profile.playerId = parsed.playerId;
        if (parsed && parsed.name) profile.name = parsed.name;
      }
    } catch (e) { }
    if (!profile.playerId) profile.playerId = uid('plr');
    if (!profile.name && AB && typeof AB.getDeviceInfo === 'function') {
      try {
        const info = JSON.parse(AB.getDeviceInfo());
        if (info && info.deviceName) profile.name = String(info.deviceName).slice(0, 18);
      } catch (e) { }
    }
    if (!profile.name) profile.name = 'Oyuncu';

    try {
      let rawWords = '';
      if (AB && typeof AB.loadCustomWords === 'function') rawWords = AB.loadCustomWords();
      if (!rawWords) rawWords = localStorage.getItem(STORAGE_KEYS.customWords) || '';
      if (rawWords) {
        const list = JSON.parse(rawWords);
        if (Array.isArray(list)) {
          customWords = list.filter((w) => w && E.validateWordEntry(w.hint, w.word).ok).map((w) => ({
            hint: E.cleanHint(w.hint),
            word: E.trUpper(w.word),
            custom: true
          }));
        }
      }
    } catch (e) { customWords = []; }
  }

  function saveProfile() {
    const json = JSON.stringify(profile);
    try { localStorage.setItem(STORAGE_KEYS.profile, json); } catch (e) { }
    try { if (AB && typeof AB.saveProfile === 'function') AB.saveProfile(json); } catch (e) { }
  }

  function saveCustomWords() {
    const json = JSON.stringify(customWords);
    try { localStorage.setItem(STORAGE_KEYS.customWords, json); } catch (e) { }
    try { if (AB && typeof AB.saveCustomWords === 'function') AB.saveCustomWords(json); } catch (e) { }
    updateWordCounters();
  }

  function saveLastSession(sess) {
    try {
      if (sess) localStorage.setItem(STORAGE_KEYS.session, JSON.stringify(sess));
      else localStorage.removeItem(STORAGE_KEYS.session);
    } catch (e) { }
  }

  function getMergedWordBank() {
    return E.mergeWordBank(STARTER_WORDS, customWords);
  }

  function updateWordCounters() {
    const total = getMergedWordBank().length;
    $('navWordCount').textContent = String(total);
    $('homeWordChip').textContent = total + ' Kelime Hazır';
    $('wordBankStatsText').textContent = STARTER_WORDS.length + ' başlangıç kelimesi + ' + customWords.length + ' özel kelime';
  }

  // ---------------- HTTP Transport (AndroidBridge or fetch) ----------------
  function safeParse(raw) {
    try { return JSON.parse(raw); } catch (e) { throw new Error('Sunucuya ulaşılamadı'); }
  }
  async function parseJsonSafe(res) {
    const txt = await res.text();
    return safeParse(txt);
  }

  async function apiGet(baseUrl, path) {
    const fullUrl = (baseUrl || '') + path;
    if (AB && typeof AB.httpGet === 'function' && /^https?:\/\//i.test(fullUrl)) {
      const raw = await new Promise((resolve) => {
        setTimeout(() => {
          try { resolve(AB.httpGet(fullUrl)); } catch (e) { resolve(''); }
        }, 0);
      });
      if (!raw) throw new Error('Sunucuya ulaşılamadı');
      return safeParse(raw);
    }
    const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const t = ctrl ? setTimeout(() => ctrl.abort(), 4500) : null;
    try {
      const res = await fetch(fullUrl, { cache: 'no-store', signal: ctrl ? ctrl.signal : undefined });
      const data = await parseJsonSafe(res);
      if (!res.ok && data && data.error) throw new Error(data.error);
      return data;
    } finally {
      if (t) clearTimeout(t);
    }
  }

  async function apiPost(baseUrl, path, bodyObj) {
    const fullUrl = (baseUrl || '') + path;
    const payload = JSON.stringify(bodyObj || {});
    if (AB && typeof AB.httpPost === 'function' && /^https?:\/\//i.test(fullUrl)) {
      const raw = await new Promise((resolve) => {
        setTimeout(() => {
          try { resolve(AB.httpPost(fullUrl, payload)); } catch (e) { resolve(''); }
        }, 0);
      });
      if (!raw) throw new Error('Sunucuya ulaşılamadı');
      return safeParse(raw);
    }
    const ctrl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    const t = ctrl ? setTimeout(() => ctrl.abort(), 6000) : null;
    try {
      const res = await fetch(fullUrl, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: payload,
        signal: ctrl ? ctrl.signal : undefined
      });
      return await parseJsonSafe(res);
    } finally {
      if (t) clearTimeout(t);
    }
  }

  // ---------------- Screen / View Routing ----------------
  function syncVisibleScreen() {
    ['viewHome', 'viewLobby', 'viewGame', 'viewFinished', 'viewWords', 'viewRules'].forEach((id) => {
      $(id).classList.add('hidden');
    });

    const inRoom = mode !== 'none' && roomState != null;
    $('topNav').classList.toggle('hidden', inRoom);

    if (!inRoom) {
      if (activeTab === 'words') {
        $('viewWords').classList.remove('hidden');
        renderWordBankView();
      } else if (activeTab === 'rules') {
        $('viewRules').classList.remove('hidden');
      } else {
        $('viewHome').classList.remove('hidden');
      }
      $('statusSubtitle').textContent = AB ? 'Android Wi-Fi Modu Hazır' : 'Aynı Wi-Fi Kelime Yarışması';
      return;
    }

    if (roomState.phase === 'lobby') {
      $('viewLobby').classList.remove('hidden');
      renderLobby();
    } else if (roomState.phase === 'finished') {
      $('viewFinished').classList.remove('hidden');
      renderFinished();
    } else {
      $('viewGame').classList.remove('hidden');
      renderGame();
    }
  }

  function setNavTab(tab) {
    activeTab = tab;
    document.querySelectorAll('.nav-pill').forEach((btn) => {
      btn.classList.toggle('active', btn.getAttribute('data-view') === tab);
    });
    syncVisibleScreen();
  }

  function hideHomePanels() {
    ['panelHostSetup', 'panelJoinSetup', 'panelLocalSetup'].forEach((id) => $(id).classList.add('hidden'));
  }

  function syncPlayerNameInput() {
    const val = E.cleanHint($('inputPlayerName').value);
    if (val) {
      profile.name = val.slice(0, 20);
      saveProfile();
    }
    return profile.name;
  }

  // ---------------- Room Session Management ----------------
  function stopTimers() {
    clearInterval(pollTimer); pollTimer = null;
    clearInterval(tickTimer); tickTimer = null;
    clearTimeout(botTimer); botTimer = null;
    clearInterval(scanTimer); scanTimer = null;
  }

  function leaveRoom() {
    stopTimers();
    if (mode === 'wifi_host' && AB && typeof AB.stopHostRoom === 'function') {
      try { AB.stopHostRoom(); } catch (e) { }
    } else if (mode === 'wifi_host' && remoteBaseUrl === '') {
      apiPost('', '/api/room/stop', { hostId: myPlayerId }).catch(() => { });
    } else if (mode === 'wifi_client' && remoteBaseUrl !== null) {
      apiPost(remoteBaseUrl, '/api/room/leave', { playerId: myPlayerId }).catch(() => { });
    }
    mode = 'none';
    localRoom = null;
    roomState = null;
    lastVersion = -1;
    cachedJoinUrl = '';
    cachedCanServeApk = false;
    saveLastSession(null);
    closeGuessModal();
    syncVisibleScreen();
  }

  function startSessionLoops() {
    stopTimers();
    tickTimer = setInterval(() => {
      if (!roomState) return;
      if ((mode === 'local_bot' || mode === 'local_pass') && localRoom) {
        if (localRoom.checkTurnTimeout(Date.now())) {
          roomState = localRoom.getPublicState(getEffectiveViewerId());
          lastVersion = -1;
          syncVisibleScreen();
          maybeScheduleBot();
          return;
        }
      }
      updateTimerDisplayOnly();
    }, 500);

    if (mode === 'wifi_host' || mode === 'wifi_client') {
      pollTimer = setInterval(pollRemoteState, 450);
    }
  }

  async function pollRemoteState() {
    try {
      const data = await apiGet(remoteBaseUrl, '/api/room/state?playerId=' + encodeURIComponent(myPlayerId) + '&v=' + lastVersion);
      if (!data || data.ok === false) {
        if (data && data.closed) {
          showToast('Oda kurucusu oyunu sonlandırdı.');
          leaveRoom();
        }
        return;
      }
      if (data.unchanged) {
        if (typeof data.serverNowMs === 'number') {
          clockOffsetMs = Date.now() - data.serverNowMs;
        }
        return;
      }
      if (data.state) {
        const prevVersion = lastVersion;
        roomState = data.state;
        if (typeof roomState.serverNowMs === 'number') {
          clockOffsetMs = Date.now() - roomState.serverNowMs;
        }
        lastVersion = roomState.version;
        if (prevVersion !== lastVersion) {
          syncVisibleScreen();
        }
      }
    } catch (e) {
      // Transient LAN packet drop ignored; next poll recovers
    }
  }

  // ---------------- Host Wi-Fi Room ----------------
  async function createWifiRoom() {
    const name = syncPlayerNameInput();
    if (!name || name.length < 2) {
      $('hostError').textContent = 'Lütfen en az 2 harfli bir oyuncu adı yazın.';
      $('hostError').classList.remove('hidden');
      return;
    }
    $('hostError').classList.add('hidden');

    const rules = E.normalizeRules({
      startingScore: $('ruleStartScore').value,
      startingTabela: $('ruleStartTabela').value,
      wordCount: $('ruleWordCount').value,
      turnSeconds: $('ruleTurnSec').value,
      letterValue: 2,
      correctLetterCost: 1,
      wrongLetterPenalty: 2,
      wrongGuessPenalty: 5
    });
    const roomName = E.cleanHint($('hostRoomName').value) || (name + ' Odası');
    myPlayerId = profile.playerId;

    const payload = {
      roomName,
      hostId: myPlayerId,
      hostName: name,
      rules,
      words: getMergedWordBank()
    };

    try {
      if (AB && typeof AB.startHostRoom === 'function') {
        const res = JSON.parse(AB.startHostRoom(JSON.stringify(payload)));
        if (!res.ok) throw new Error(res.error || 'Oda başlatılamadı');
        remoteBaseUrl = res.baseUrl; // e.g. http://127.0.0.1:49152
        roomState = res.state;
        cachedJoinUrl = res.joinUrl || res.baseUrl;
        cachedCanServeApk = Boolean(res.canServeApk);
      } else {
        // PC / Node.js server hosting
        const res = await apiPost('', '/api/room/create', payload);
        if (!res.ok) throw new Error(res.error || 'Oda başlatılamadı');
        remoteBaseUrl = '';
        roomState = res.state;
        cachedJoinUrl = res.joinUrl || location.origin;
        cachedCanServeApk = false;
      }

      mode = 'wifi_host';
      lastVersion = roomState.version;
      $('statusSubtitle').textContent = 'Wi-Fi Oda Kurucusu';
      saveLastSession({ mode: 'wifi_host', baseUrl: remoteBaseUrl, playerId: myPlayerId, roomId: roomState.roomId });
      startSessionLoops();
      syncVisibleScreen();
      haptic();
    } catch (err) {
      $('hostError').textContent = err.message || 'Oda başlatılamadı.';
      $('hostError').classList.remove('hidden');
    }
  }

  // ---------------- Discover & Join Wi-Fi Room ----------------
  async function scanWifiRooms() {
    $('scanStatusText').textContent = 'Aynı Wi-Fi ağı taranıyor…';
    $('btnScanLan').disabled = true;
    try {
      if (AB && typeof AB.scanRooms === 'function') {
        const raw = await new Promise((resolve) => {
          setTimeout(() => {
            try { resolve(AB.scanRooms()); } catch (e) { resolve('[]'); }
          }, 30);
        });
        discoveredRooms = JSON.parse(raw || '[]');
      } else {
        const info = await apiGet('', '/api/info');
        discoveredRooms = (info && info.hasActiveRoom) ? [info] : [];
      }
      renderDiscoveredRooms();
      $('scanStatusText').textContent = discoveredRooms.length > 0
        ? (discoveredRooms.length + ' aktif oda bulundu')
        : 'Aktif oda bulunamadı (IP ile bağlanabilirsiniz)';
    } catch (e) {
      $('scanStatusText').textContent = 'Tarama tamamlandı (manuel IP girebilirsiniz)';
    } finally {
      $('btnScanLan').disabled = false;
    }
  }

  function renderDiscoveredRooms() {
    const listEl = $('discoveredRoomsList');
    if (!discoveredRooms || discoveredRooms.length === 0) {
      listEl.innerHTML = '<div class="empty-hint">Ağda açık oda görünmüyor. Oda kuran cihazın IP adresini yazarak bağlanabilirsiniz.</div>';
      return;
    }
    listEl.innerHTML = discoveredRooms.map((r, idx) => {
      const url = 'http://' + r.ip + ':' + (r.httpPort || 49152);
      const statusTxt = r.phase === 'lobby' ? 'Lobide • Katılıma Açık' : 'Oyun Devam Ediyor';
      return '<div class="discovered-item">'
        + '<div>'
        + '<div class="discovered-title">' + esc(r.roomName || 'Kelime Odası') + '</div>'
        + '<div class="discovered-meta">' + esc(r.hostName || r.ip) + ' • ' + (r.playerCount || 1) + ' oyuncu • ' + statusTxt + '</div>'
        + '</div>'
        + '<button type="button" class="btn btn-amber btn-sm" data-join-idx="' + idx + '" data-join-url="' + esc(url) + '">Katıl</button>'
        + '</div>';
    }).join('');
  }

  function parseHostAddress(raw) {
    let s = String(raw || '').trim().replace(/^https?:\/\//i, '').replace(/\/.*$/, '');
    if (!s) return '';
    if (!s.includes(':')) s += ':49152';
    return 'http://' + s;
  }

  async function joinRemoteRoom(baseUrl, customName) {
    const name = E.cleanHint(customName || syncPlayerNameInput());
    if (!name || name.length < 2) {
      $('joinError').textContent = 'Önce en az 2 harfli oyuncu adınızı yazın.';
      $('joinError').classList.remove('hidden');
      return;
    }
    profile.name = name.slice(0, 20);
    $('inputPlayerName').value = profile.name;
    saveProfile();
    $('joinError').classList.add('hidden');
    myPlayerId = profile.playerId;

    try {
      const res = await apiPost(baseUrl, '/api/room/join', {
        playerId: myPlayerId,
        name: profile.name
      });
      if (!res || !res.ok) {
        throw new Error((res && res.error) || 'Odaya katılınamadı');
      }
      remoteBaseUrl = baseUrl;
      roomState = res.state;
      mode = 'wifi_client';
      lastVersion = roomState.version;
      $('statusSubtitle').textContent = 'Wi-Fi Bağlı • ' + (roomState.roomName || 'Oda');
      saveLastSession({ mode: 'wifi_client', baseUrl: remoteBaseUrl, playerId: myPlayerId, roomId: roomState.roomId });
      startSessionLoops();
      syncVisibleScreen();
      haptic();
    } catch (err) {
      $('joinError').textContent = err.message || 'Bağlantı başarısız. Aynı Wi-Fi ağında olduğunuzdan emin olun.';
      $('joinError').classList.remove('hidden');
      showToast($('joinError').textContent);
    }
  }

  // ---------------- Local Practice / Bot Mode ----------------
  function startLocalGame() {
    const name = syncPlayerNameInput();
    const rules = E.normalizeRules({
      startingScore: $('localStartScore').value,
      startingTabela: $('localStartTabela').value,
      wordCount: $('localWordCount').value,
      turnSeconds: 30,
      letterValue: 2,
      correctLetterCost: 1,
      wrongLetterPenalty: 2,
      wrongGuessPenalty: 5
    });

    myPlayerId = profile.playerId;
    localRoom = E.createGameRoom({
      roomName: localType === 'bot' ? 'Pratik: Bota Karşı' : 'Tek Cihaz Sırayla',
      hostId: myPlayerId,
      rules,
      starterWords: getMergedWordBank()
    });

    if (localType === 'bot') {
      localRoom.addOrReconnectPlayer({ id: myPlayerId, name: name || 'Oyuncu', isHost: true });
      localRoom.addOrReconnectPlayer({ id: 'bot_1', name: 'Kelime Botu', isBot: true });
      mode = 'local_bot';
    } else {
      const rawNames = String($('inputLocalPlayers').value || '')
        .split(',')
        .map((s) => E.cleanHint(s))
        .filter(Boolean);
      const list = rawNames.length >= 2 ? rawNames.slice(0, 6) : [name || '1. Oyuncu', '2. Oyuncu'];
      list.forEach((pName, idx) => {
        localRoom.addOrReconnectPlayer({
          id: idx === 0 ? myPlayerId : ('local_p_' + idx),
          name: pName,
          isHost: idx === 0
        });
      });
      mode = 'local_pass';
    }

    localRoom.startMatch();
    roomState = localRoom.getPublicState(getEffectiveViewerId());
    lastVersion = roomState.version;
    $('statusSubtitle').textContent = localType === 'bot' ? 'Pratik • Bota Karşı' : 'Tek Cihaz Sırayla';
    startSessionLoops();
    syncVisibleScreen();
    maybeScheduleBot();
  }

  function getEffectiveViewerId() {
    if (mode === 'local_pass' && roomState && roomState.round && roomState.phase === 'playing') {
      return roomState.round.currentTurnPlayerId;
    }
    return myPlayerId;
  }

  function maybeScheduleBot() {
    clearTimeout(botTimer);
    if (mode !== 'local_bot' || !localRoom || !roomState) return;
    if (roomState.phase !== 'playing' || !roomState.round) return;
    if (roomState.round.currentTurnPlayerId !== 'bot_1') return;

    botTimer = setTimeout(() => {
      if (mode !== 'local_bot' || !localRoom) return;
      const pub = localRoom.getPublicState('bot_1');
      if (pub.phase !== 'playing' || !pub.round || pub.round.currentTurnPlayerId !== 'bot_1') return;
      const move = E.chooseBotAction(pub, 'bot_1');
      if (move.action === 'guess') {
        localRoom.guessWord('bot_1', move.guess);
      } else if (move.action === 'letter') {
        localRoom.pickLetter('bot_1', move.letter);
      } else {
        localRoom.passTurn('bot_1');
      }
      roomState = localRoom.getPublicState(myPlayerId);
      lastVersion = roomState.version;
      syncVisibleScreen();
      maybeScheduleBot();
    }, 950);
  }

  // ---------------- Room Actions (Host & Player) ----------------
  async function sendGameAction(endpoint, body) {
    if ((mode === 'local_bot' || mode === 'local_pass') && localRoom) {
      let res = { ok: false };
      const actor = getEffectiveViewerId();
      if (endpoint === 'letter') res = localRoom.pickLetter(actor, body.letter);
      else if (endpoint === 'guess') res = localRoom.guessWord(actor, body.guess);
      else if (endpoint === 'pass') res = localRoom.passTurn(actor, body);
      else if (endpoint === 'next') res = localRoom.proceedFromRoundEnd();
      else if (endpoint === 'start') res = localRoom.startMatch();
      else if (endpoint === 'reset') res = localRoom.resetToLobby();
      else if (endpoint === 'add-word') res = localRoom.addWordToPool(body.hint, body.word, actor);

      if (!res.ok) {
        showToast(res.error || 'İşlem başarısız');
        return res;
      }
      roomState = localRoom.getPublicState(getEffectiveViewerId());
      lastVersion = roomState.version;
      syncVisibleScreen();
      maybeScheduleBot();
      return res;
    }

    const res = await apiPost(remoteBaseUrl, '/api/room/' + endpoint, Object.assign({ playerId: myPlayerId }, body || {}));
    if (!res || !res.ok) {
      showToast((res && res.error) || 'İşlem gerçekleştirilemedi');
      return res || { ok: false };
    }
    if (res.state) {
      roomState = res.state;
      lastVersion = roomState.version;
      syncVisibleScreen();
    }
    return res;
  }

  // ---------------- Render Lobby ----------------
  function renderLobby() {
    const st = roomState;
    const isHost = st.hostId === myPlayerId;
    $('lobbyCodeTag').textContent = st.roomId || 'ODA';
    $('lobbyRoomTitle').textContent = st.roomName || 'Kelime Kovası';

    const r = st.rules;
    $('lobbyRulesPills').innerHTML = [
      'Başlangıç: ' + r.startingScore + 'p',
      'Kova: ' + r.startingTabela + 'p (artmaz)',
      r.wordCount + ' Kelime',
      'Harf: Kapalı × ' + r.letterValue,
      'Doğru Harf: -' + r.correctLetterCost + 'p',
      'Yanlış Harf: -' + r.wrongLetterPenalty + 'p',
      'Yanlış Tahmin: -' + r.wrongGuessPenalty + 'p',
      r.turnSeconds > 0 ? ('Süre: ' + r.turnSeconds + 'sn') : 'Süresiz'
    ].map((txt) => '<span class="mini-pill">' + esc(txt) + '</span>').join('');

    // Share / QR card
    const joinUrl = st.joinUrl || cachedJoinUrl || (remoteBaseUrl && !remoteBaseUrl.includes('127.0.0.1') ? remoteBaseUrl : (location.protocol.startsWith('http') ? location.origin : ''));
    const canApk = Boolean(st.canServeApk || cachedCanServeApk);
    if (joinUrl && (mode === 'wifi_host' || mode === 'wifi_client')) {
      $('lobbyShareCard').classList.remove('hidden');
      $('lobbyJoinUrl').textContent = joinUrl;
      $('apkShareHint').classList.toggle('hidden', !canApk);
      if (QR) $('lobbyQrBox').innerHTML = QR.renderSvg(joinUrl, 132);
    } else {
      $('lobbyShareCard').classList.add('hidden');
    }

    $('lobbyPlayerCount').textContent = String(st.players.length);
    $('lobbyWaitHint').textContent = isHost
      ? (st.players.length < 2 ? 'Arkadaşlarınızı bekleyin veya tek başlarsanız hemen başlatın' : 'Herkes hazır olduğunda başlatın')
      : 'Oda kurucusunun oyunu başlatması bekleniyor…';

    $('lobbyPlayersList').innerHTML = st.players.map((p) => {
      const kickBtn = (isHost && !p.isHost)
        ? '<button type="button" class="btn-ghost-sm" data-kick-id="' + esc(p.id) + '">Çıkar</button>'
        : '';
      return '<li class="player-lobby-item">'
        + '<div class="player-name-wrap">'
        + '<span class="dot-status' + (p.connected ? '' : ' offline') + '"></span>'
        + '<span>' + esc(p.name) + '</span>'
        + (p.isHost ? '<span class="role-tag">Kurucu</span>' : '')
        + (p.id === myPlayerId ? '<span class="mini-pill">Sen</span>' : '')
        + '</div>'
        + kickBtn
        + '</li>';
    }).join('');

    $('lobbyHostControls').classList.toggle('hidden', !isHost);
    if (isHost) {
      const cats = Object.keys(st.categoryCounts || {}).sort((a, b) => a.localeCompare(b, 'tr'));
      const selected = new Set(st.selectedCategories || []);
      const allBtn = '<button type="button" class="cat-chip' + (selected.size === 0 ? ' active' : '') + '" data-cat="__ALL__">Tümü (' + st.wordBankCount + ')</button>';
      const catBtns = cats.map((c) => {
        const act = selected.has(c);
        return '<button type="button" class="cat-chip' + (act ? ' active' : '') + '" data-cat="' + esc(c) + '">' + esc(c) + ' (' + st.categoryCounts[c] + ')</button>';
      }).join('');
      $('lobbyCategoryChips').innerHTML = allBtn + catBtns;
    }
  }

  // ---------------- Render Game Arena ----------------
  function renderGame() {
    const st = roomState;
    const r = st.round;
    if (!r) return;

    const effMe = getEffectiveViewerId();
    const isHost = st.hostId === myPlayerId;
    const isMyTurn = st.phase === 'playing' && r.currentTurnPlayerId === effMe;
    const currentTurnPlayer = st.players.find((p) => p.id === r.currentTurnPlayerId);

    // Bucket Liquid Level
    const initTab = Math.max(1, st.initialTabela || 100);
    const ratio = Math.max(0, Math.min(1, st.tabela / initTab));
    const offsetY = ((1 - ratio) * 49).toFixed(2);
    $('bucketLiquidRect').setAttribute('transform', 'translate(0,' + offsetY + ')');
    $('bucketLiquidWave').setAttribute('transform', 'translate(0,' + offsetY + ')');
    $('hudTabelaValue').textContent = String(st.tabela);
    $('hudTabelaSub').textContent = '/ ' + st.initialTabela + ' • Azalır, artmaz';

    // Word Value
    $('hudWordPoints').textContent = r.currentPoints + 'p';
    $('hudWordProgress').textContent = r.unrevealedCount + ' / ' + r.totalLetters + ' kapalı × ' + st.rules.letterValue + 'p';

    // Round Label
    $('hudRoundLabel').textContent = st.isTieBreaker
      ? 'ALTIN KELİME'
      : ('KELİME ' + st.roundNumber + ' / ' + st.totalRounds);

    updateTimerDisplayOnly();

    // Scoreboard Strip
    $('gameScoreStrip').innerHTML = st.players.map((p) => {
      const active = st.phase === 'playing' && p.id === r.currentTurnPlayerId;
      const isMe = p.id === effMe;
      return '<div class="score-pill' + (active ? ' active-turn' : '') + (isMe ? ' is-me' : '') + '">'
        + '<div class="sp-top"><span class="sp-name">' + esc(p.name) + (isMe && mode !== 'local_pass' ? ' (Sen)' : '') + '</span>'
        + (active ? '<span>🎯</span>' : '')
        + '</div>'
        + '<div class="sp-score">' + p.score + 'p</div>'
        + '<div class="sp-meta">' + p.wordsSolved + ' kelime</div>'
        + '</div>';
    }).join('');

    // Word Tiles
    $('boardHintText').textContent = r.hint + ' (' + r.totalLetters + ' harf)';
    const turnPill = $('boardTurnPill');
    if (st.phase === 'round_end') {
      turnPill.textContent = 'Tur Tamamlandı';
      turnPill.className = 'turn-pill';
    } else {
      turnPill.textContent = isMyTurn
        ? (mode === 'local_pass' ? ('Sıra: ' + (currentTurnPlayer ? currentTurnPlayer.name : '')) : 'Sıra Sende!')
        : ('Sıra: ' + (currentTurnPlayer ? currentTurnPlayer.name : '-'));
      turnPill.className = 'turn-pill' + (isMyTurn ? ' my-turn' : '');
    }

    // Group tiles by space so multi-word phrases wrap cleanly between words
    const groups = [[]];
    r.maskedLetters.forEach((m) => {
      if (m.isSpace) groups.push([]);
      else groups[groups.length - 1].push(m);
    });
    const wonClass = (st.phase === 'round_end' && r.outcome === 'solved') ? ' won-reveal' : '';
    $('boardTiles').innerHTML = groups.map((grp) => {
      return '<div class="word-group">' + grp.map((m) => {
        const revealed = m.ch !== null;
        return '<div class="letter-tile' + (revealed ? (' revealed' + wonClass) : '') + '">'
          + (revealed ? esc(m.ch) : '')
          + '</div>';
      }).join('') + '</div>';
    }).join('');

    $('boardTryHint').textContent = 'Harf bul: -' + st.rules.correctLetterCost + 'p • Yanlış harf: -' + st.rules.wrongLetterPenalty + 'p • Yanlış tahmin: -' + st.rules.wrongGuessPenalty + 'p';
    $('btnHostSkipTurn').classList.toggle('hidden', !(isHost && st.phase === 'playing' && st.players.length > 1));

    // Round end vs Playing controls
    if (st.phase === 'round_end') {
      $('roundEndBanner').classList.remove('hidden');
      $('gameControlsCard').classList.add('hidden');
      closeGuessModal();

      const badge = $('roundEndBadge');
      if (r.outcome === 'solved') {
        badge.textContent = 'DOĞRU TAHMİN!';
        badge.className = 'round-end-badge';
        $('roundEndTitle').textContent = r.winnerName + ' bildi (+' + r.pointsWon + ' puan)';
      } else {
        badge.textContent = r.outcome === 'all_passed' ? 'PAS GEÇİLDİ' : (r.outcome === 'all_revealed' ? 'TÜM HARFLER AÇILDI' : 'TAHMİN HAKKI DOLDU');
        badge.className = 'round-end-badge miss';
        $('roundEndTitle').textContent = 'Bu kelimeden puan alınamadı';
      }
      $('roundEndSub').textContent = 'Cevap: ' + (r.revealedWord || '');
      const canNext = isHost || mode === 'local_bot' || mode === 'local_pass';
      $('btnNextRound').classList.toggle('hidden', !canNext);
      $('btnNextRound').textContent = (st.roundNumber >= st.totalRounds && !st.isTieBreaker) ? 'Sonucu Gör →' : 'Sonraki Kelime →';
      $('waitHostNextText').classList.toggle('hidden', canNext);
    } else {
      $('roundEndBanner').classList.add('hidden');
      $('gameControlsCard').classList.remove('hidden');

      const usedWrong = (r.wrongGuessesThisWord && r.wrongGuessesThisWord[effMe]) || 0;
      const maxWrong = st.rules.maxWrongGuessesPerWord || 2;
      const leftWrong = Math.max(0, maxWrong - usedWrong);
      $('guessQuotaPill').textContent = 'Tahmin hakkı: ' + leftWrong + '/' + maxWrong;

      $('controlsStatusMsg').textContent = isMyTurn
        ? (r.canPickLetter ? 'Alfabeden bir harf seçin veya Tahmin Et basın' : 'Son 1 harf kaldı — Tahmin Et veya Pas!')
        : ((currentTurnPlayer ? currentTurnPlayer.name : 'Rakip') + ' hamlesini yapıyor…');

      $('lastLetterWarn').classList.toggle('hidden', r.canPickLetter);

      const triedMap = new Map();
      (r.triedLetters || []).forEach((t) => triedMap.set(t.letter, t));

      $('alphabetGrid').innerHTML = E.TR_ALPHABET.map((ch) => {
        const t = triedMap.get(ch);
        let cls = 'key-btn';
        let disabled = false;
        if (t) {
          cls += t.hit ? ' key-hit' : ' key-miss';
          disabled = true;
        } else if (!isMyTurn || !r.canPickLetter) {
          cls += ' key-locked';
          disabled = true;
        }
        return '<button type="button" class="' + cls + '" data-letter="' + ch + '"' + (disabled ? ' disabled' : '') + '>' + ch + '</button>';
      }).join('');

      const canGuessNow = isMyTurn && leftWrong > 0;
      $('btnOpenGuessModal').disabled = !canGuessNow;
      $('btnGuessPointsLabel').textContent = r.currentPoints + 'p';
      $('btnPassTurn').disabled = !isMyTurn;
    }

    // Event log
    $('gameEventsList').innerHTML = (st.events || []).slice(0, 6).map((ev) => {
      const cls = ev.type === 'win' || ev.type === 'match_end' ? ' win' : (ev.type === 'guess_miss' || ev.type === 'letter_miss' ? ' miss' : '');
      return '<li class="event-item' + cls + '">' + esc(ev.text) + '</li>';
    }).join('');
  }

  function updateTimerDisplayOnly() {
    if (!roomState || roomState.phase !== 'playing' || !roomState.round) return;
    const r = roomState.round;
    const secTotal = roomState.rules.turnSeconds || 0;
    if (!secTotal || !r.turnDeadlineAt) {
      $('hudTimerValue').textContent = '∞';
      $('hudTimerBar').style.width = '100%';
      $('hudTimerBar').classList.remove('urgent');
      return;
    }
    const nowAdj = (mode === 'wifi_client' || mode === 'wifi_host') ? (Date.now() - clockOffsetMs) : Date.now();
    const remMs = Math.max(0, r.turnDeadlineAt - nowAdj);
    const remSec = Math.ceil(remMs / 1000);
    const pct = Math.max(0, Math.min(100, (remMs / (secTotal * 1000)) * 100));
    $('hudTimerValue').textContent = remSec + 's';
    $('hudTimerBar').style.width = pct.toFixed(1) + '%';
    $('hudTimerBar').classList.toggle('urgent', remSec <= 7);
  }

  // ---------------- Render Finished Podium ----------------
  function renderFinished() {
    const st = roomState;
    const sorted = st.players.slice().sort((a, b) => b.score - a.score);
    const winnersSet = new Set(st.winners || []);
    const winnerNames = sorted.filter((p) => winnersSet.has(p.id)).map((p) => p.name);
    const isHost = st.hostId === myPlayerId;

    $('podiumWinnerTitle').textContent = winnerNames.length > 1
      ? ('Beraberlik! Kazananlar: ' + winnerNames.join(' & '))
      : ('Şampiyon: ' + (winnerNames[0] || '-'));
    $('podiumTabelaSub').textContent = st.tabelaAwarded > 0
      ? ('Tabela Kovasındaki ' + st.tabelaAwarded + ' puan kazanan hanesine eklendi!')
      : 'Tabela Kovası tamamen boşaldığı için ekstra ödül kalmadı.';

    $('btnPlayAgainLobby').classList.toggle('hidden', !(isHost || mode === 'local_bot' || mode === 'local_pass'));

    $('finalStandingsList').innerHTML = sorted.map((p, idx) => {
      const isWin = winnersSet.has(p.id);
      return '<div class="standing-row' + (isWin ? ' winner' : '') + '">'
        + '<div class="standing-rank">' + (idx + 1) + '.</div>'
        + '<div class="standing-info">'
        + '<div class="standing-name">' + esc(p.name) + (isWin ? ' 🏆' : '') + '</div>'
        + '<div class="standing-sub">' + p.wordsSolved + ' kelime • ' + p.lettersHit + ' isabet / ' + p.wrongGuesses + ' hata'
        + (p.tabelaBonus > 0 ? (' • +' + p.tabelaBonus + 'p Tabela') : '') + '</div>'
        + '</div>'
        + '<div class="standing-pts">' + p.score + 'p</div>'
        + '</div>';
    }).join('');

    $('finalWordHistory').innerHTML = (st.roundHistory || []).map((h) => {
      const resTxt = h.winnerName ? (h.winnerName + ' (+' + h.pointsWon + 'p)') : 'Bilinemedi';
      return '<div class="history-row">'
        + '<div>'
        + '<div class="wb-word">' + esc(h.word) + '</div>'
        + '<div class="discovered-meta">' + esc(h.hint) + ' • Başlangıç: ' + h.startingPoints + 'p</div>'
        + '</div>'
        + '<span class="mini-pill">' + esc(resTxt) + '</span>'
        + '</div>';
    }).join('');
  }

  // ---------------- Word Bank View ----------------
  function renderWordBankView() {
    updateWordCounters();
    const merged = getMergedWordBank();
    const categories = Array.from(new Set(merged.map((w) => w.hint))).sort((a, b) => a.localeCompare(b, 'tr'));

    $('hintSuggestions').innerHTML = categories.map((c) => '<option value="' + esc(c) + '">').join('');

    const curCat = $('wordCategoryFilter').value || 'ALL';
    $('wordCategoryFilter').innerHTML = '<option value="ALL">Tüm İpuçları (' + merged.length + ')</option>'
      + '<option value="CUSTOM">Sadece Eklediklerim (' + customWords.length + ')</option>'
      + categories.map((c) => '<option value="' + esc(c) + '">' + esc(c) + '</option>').join('');
    $('wordCategoryFilter').value = (curCat === 'ALL' || curCat === 'CUSTOM' || categories.includes(curCat)) ? curCat : 'ALL';

    const q = E.trUpper($('wordSearchInput').value || '');
    const cat = $('wordCategoryFilter').value;

    const filtered = merged.filter((item) => {
      if (cat === 'CUSTOM' && !item.custom) return false;
      if (cat !== 'ALL' && cat !== 'CUSTOM' && item.hint !== cat) return false;
      if (q) {
        const matchWord = item.word.includes(q);
        const matchHint = E.trUpper(item.hint).includes(q);
        if (!matchWord && !matchHint) return false;
      }
      return true;
    }).sort((a, b) => (b.custom ? 1 : 0) - (a.custom ? 1 : 0) || a.hint.localeCompare(b.hint, 'tr'));

    const listEl = $('wordBankList');
    if (filtered.length === 0) {
      listEl.innerHTML = '<div class="empty-hint">Aramanıza uygun kelime bulunamadı.</div>';
      return;
    }

    listEl.innerHTML = filtered.slice(0, 180).map((item) => {
      const len = item.word.replace(/\s+/g, '').length;
      const delBtn = item.custom
        ? '<button type="button" class="btn-ghost-sm" data-del-word="' + esc(item.word) + '">Sil</button>'
        : '';
      return '<div class="word-bank-item">'
        + '<div class="wb-main">'
        + '<span class="wb-hint">' + esc(item.hint) + '</span>'
        + '<span class="wb-word">' + esc(item.word) + '</span>'
        + '<span class="wb-pts">' + len + ' harf (' + (len * 2) + 'p)</span>'
        + (item.custom ? '<span class="wb-custom-tag">Özel</span>' : '')
        + '</div>'
        + delBtn
        + '</div>';
    }).join('');
  }

  function addCustomWord(hintRaw, wordRaw) {
    const v = E.validateWordEntry(hintRaw, wordRaw);
    if (!v.ok) return v;
    const all = getMergedWordBank();
    const dup = all.find((x) => x.word === v.word);
    if (dup) {
      return { ok: false, error: '"' + v.word + '" zaten havuzda mevcut (' + dup.hint + ').' };
    }
    customWords.unshift({ hint: v.hint, word: v.word, custom: true });
    saveCustomWords();
    return { ok: true, entry: { hint: v.hint, word: v.word } };
  }

  // ---------------- Guess Modal ----------------
  function openGuessModal() {
    if (!roomState || !roomState.round) return;
    const r = roomState.round;
    const pen = roomState.rules.wrongGuessPenalty;
    $('guessModalSub').textContent = 'Doğru bilirseniz +' + r.currentPoints + ' puan kazanırsınız. Yanlış tahminde -' + pen + ' puan ceza kesilir.';
    $('guessModalError').classList.add('hidden');
    $('inputWordGuess').value = '';
    $('guessModal').classList.remove('hidden');
    setTimeout(() => { try { $('inputWordGuess').focus(); } catch (e) { } }, 50);
  }

  function closeGuessModal() {
    $('guessModal').classList.add('hidden');
  }

  // ---------------- Event Wiring ----------------
  function bindEvents() {
    $('btnBrandHome').addEventListener('click', () => {
      if (mode === 'none') setNavTab('home');
    });

    document.querySelectorAll('.nav-pill').forEach((btn) => {
      btn.addEventListener('click', () => setNavTab(btn.getAttribute('data-view')));
    });

    $('inputPlayerName').addEventListener('change', syncPlayerNameInput);

    $('btnOpenHostSetup').addEventListener('click', () => {
      const wasHidden = $('panelHostSetup').classList.contains('hidden');
      hideHomePanels();
      if (wasHidden) $('panelHostSetup').classList.remove('hidden');
    });

    $('btnOpenJoinSetup').addEventListener('click', () => {
      const wasHidden = $('panelJoinSetup').classList.contains('hidden');
      hideHomePanels();
      if (wasHidden) {
        $('panelJoinSetup').classList.remove('hidden');
        scanWifiRooms();
      }
    });

    $('btnOpenLocalSetup').addEventListener('click', () => {
      const wasHidden = $('panelLocalSetup').classList.contains('hidden');
      hideHomePanels();
      if (wasHidden) $('panelLocalSetup').classList.remove('hidden');
    });

    document.querySelectorAll('[data-close-panel]').forEach((btn) => {
      btn.addEventListener('click', hideHomePanels);
    });

    $('localModeTypeChips').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-local-type]');
      if (!btn) return;
      localType = btn.getAttribute('data-local-type');
      document.querySelectorAll('[data-local-type]').forEach((b) => b.classList.toggle('active', b === btn));
      $('localPassPlayNames').classList.toggle('hidden', localType !== 'passplay');
    });

    $('btnCreateWifiRoom').addEventListener('click', createWifiRoom);
    $('btnScanLan').addEventListener('click', scanWifiRooms);

    $('discoveredRoomsList').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-join-url]');
      if (!btn) return;
      joinRemoteRoom(btn.getAttribute('data-join-url'));
    });

    $('btnManualConnect').addEventListener('click', () => {
      const url = parseHostAddress($('manualHostInput').value);
      if (!url) {
        $('joinError').textContent = 'Lütfen oda IP adresini girin (örn: 192.168.1.35:49152).';
        $('joinError').classList.remove('hidden');
        return;
      }
      joinRemoteRoom(url);
    });

    $('btnBrowserJoinNow').addEventListener('click', () => {
      const n = E.cleanHint($('browserJoinName').value);
      if (!n) {
        showToast('Lütfen adınızı yazın.');
        $('browserJoinName').focus();
        return;
      }
      joinRemoteRoom('', n);
    });

    $('btnStartLocalGame').addEventListener('click', startLocalGame);

    // Lobby Events
    $('btnLeaveRoom').addEventListener('click', leaveRoom);
    $('btnGameExitToHome').addEventListener('click', leaveRoom);
    $('btnFinishedHome').addEventListener('click', leaveRoom);

    $('btnCopyJoinUrl').addEventListener('click', () => {
      const txt = $('lobbyJoinUrl').textContent || '';
      if (AB && typeof AB.copyToClipboard === 'function') {
        AB.copyToClipboard(txt);
      } else if (navigator.clipboard) {
        navigator.clipboard.writeText(txt).catch(() => { });
      }
      showToast('Bağlantı adresi kopyalandı!');
    });

    $('lobbyPlayersList').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-kick-id]');
      if (!btn) return;
      sendGameAction('kick', { targetId: btn.getAttribute('data-kick-id') });
    });

    $('btnLobbyAddWordToggle').addEventListener('click', () => {
      $('lobbyQuickWordBox').classList.toggle('hidden');
    });

    $('btnLobbyQuickWordSave').addEventListener('click', async () => {
      const hint = $('lobbyQuickHint').value;
      const word = $('lobbyQuickWord').value;
      const localRes = addCustomWord(hint, word);
      if (!localRes.ok && !localRes.error.includes('zaten havuzda')) {
        showToast(localRes.error);
        return;
      }
      const res = await sendGameAction('add-word', { hint, word });
      if (res.ok) {
        $('lobbyQuickHint').value = '';
        $('lobbyQuickWord').value = '';
        showToast('Kelime odaya eklendi!');
      }
    });

    $('lobbyCategoryChips').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-cat]');
      if (!btn || !roomState) return;
      const cat = btn.getAttribute('data-cat');
      let next = [];
      if (cat !== '__ALL__') {
        const cur = new Set(roomState.selectedCategories || []);
        if (cur.has(cat)) cur.delete(cat); else cur.add(cat);
        next = Array.from(cur);
      }
      sendGameAction('categories', { categories: next });
    });

    $('btnHostStartMatch').addEventListener('click', () => {
      haptic();
      sendGameAction('start', {});
    });

    // Game Events
    $('alphabetGrid').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-letter]');
      if (!btn || btn.disabled) return;
      haptic();
      sendGameAction('letter', { letter: btn.getAttribute('data-letter') });
    });

    $('btnOpenGuessModal').addEventListener('click', openGuessModal);
    $('btnCloseGuessModal').addEventListener('click', closeGuessModal);
    $('guessModal').addEventListener('click', (e) => {
      if (e.target === $('guessModal')) closeGuessModal();
    });

    $('formSubmitGuess').addEventListener('submit', async (e) => {
      e.preventDefault();
      const guess = $('inputWordGuess').value;
      if (!E.trUpper(guess)) {
        $('guessModalError').textContent = 'Lütfen tahmininizi yazın.';
        $('guessModalError').classList.remove('hidden');
        return;
      }
      haptic();
      closeGuessModal();
      await sendGameAction('guess', { guess });
    });

    $('btnPassTurn').addEventListener('click', () => {
      haptic();
      sendGameAction('pass', {});
    });

    $('btnHostSkipTurn').addEventListener('click', () => {
      sendGameAction('pass', { forceByHost: true });
    });

    $('btnNextRound').addEventListener('click', () => {
      haptic();
      sendGameAction('next', {});
    });

    $('btnPlayAgainLobby').addEventListener('click', () => {
      sendGameAction('reset', {});
    });

    // Word Bank Manager
    $('formAddWord').addEventListener('submit', (e) => {
      e.preventDefault();
      const res = addCustomWord($('newWordHint').value, $('newWordText').value);
      if (!res.ok) {
        $('addWordError').textContent = res.error;
        $('addWordError').classList.remove('hidden');
        return;
      }
      $('addWordError').classList.add('hidden');
      $('newWordText').value = '';
      showToast('Eklendi: ' + res.entry.hint + ' / ' + res.entry.word);
      renderWordBankView();
    });

    $('btnToggleBulkImport').addEventListener('click', () => {
      $('bulkImportBox').classList.toggle('hidden');
    });

    $('btnImportBulkWords').addEventListener('click', () => {
      const lines = String($('bulkWordsText').value || '').split(/\r?\n/);
      let added = 0, skipped = 0;
      for (const line of lines) {
        const trimmed = line.trim();
        if (!trimmed) continue;
        const parts = trimmed.split(/[\/|\t;-]+/);
        if (parts.length < 2) { skipped++; continue; }
        const hint = parts[0].trim();
        const word = parts.slice(1).join(' ').trim();
        const res = addCustomWord(hint, word);
        if (res.ok) added++; else skipped++;
      }
      if (added > 0) $('bulkWordsText').value = '';
      showToast(added + ' kelime eklendi' + (skipped > 0 ? (', ' + skipped + ' satır atlandı') : ''));
      renderWordBankView();
    });

    $('btnExportCustomWords').addEventListener('click', () => {
      if (customWords.length === 0) {
        showToast('Henüz özel kelime eklenmedi.');
        return;
      }
      const txt = customWords.map((w) => w.hint + ' / ' + w.word).join('\n');
      if (AB && typeof AB.copyToClipboard === 'function') AB.copyToClipboard(txt);
      else if (navigator.clipboard) navigator.clipboard.writeText(txt).catch(() => { });
      showToast(customWords.length + ' özel kelime panoya kopyalandı!');
    });

    $('wordSearchInput').addEventListener('input', renderWordBankView);
    $('wordCategoryFilter').addEventListener('change', renderWordBankView);

    $('wordBankList').addEventListener('click', (e) => {
      const btn = e.target.closest('[data-del-word]');
      if (!btn) return;
      const target = btn.getAttribute('data-del-word');
      customWords = customWords.filter((w) => w.word !== target);
      saveCustomWords();
      renderWordBankView();
      showToast(target + ' silindi.');
    });
  }

  // ---------------- Boot & Browser Auto-Detect ----------------
  async function checkBrowserAutoRoom() {
    if (AB || !location.protocol.startsWith('http')) return;
    try {
      const info = await apiGet('', '/api/info');
      if (info && info.app === 'kelimekovasi' && info.hasActiveRoom) {
        browserHostInfo = info;
        $('browserRoomTitle').textContent = (info.roomName || 'Kelime Odası') + ' (' + (info.playerCount || 1) + ' oyuncu)';
        $('browserJoinName').value = profile.name || '';
        $('browserJoinBanner').classList.remove('hidden');

        // Auto-reconnect if player already belonged to this exact roomId
        const rawSess = localStorage.getItem(STORAGE_KEYS.session);
        if (rawSess) {
          const sess = JSON.parse(rawSess);
          if (sess && sess.roomId === info.roomId && sess.playerId === profile.playerId) {
            await joinRemoteRoom('', profile.name);
          }
        }
      }
    } catch (e) { }
  }

  window.handleAndroidBack = function () {
    if (!$('guessModal').classList.contains('hidden')) {
      closeGuessModal();
      return true;
    }
    if (mode === 'none' && activeTab !== 'home') {
      setNavTab('home');
      return true;
    }
    return false;
  };

  function init() {
    loadStoredData();
    $('inputPlayerName').value = profile.name;
    updateWordCounters();
    bindEvents();
    syncVisibleScreen();
    checkBrowserAutoRoom();
  }

  init();
})();
