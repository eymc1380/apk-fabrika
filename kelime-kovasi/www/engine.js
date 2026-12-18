(function (global) {
  'use strict';

  const TR_ALPHABET = [
    'A', 'B', 'C', 'Ç', 'D', 'E', 'F', 'G', 'Ğ', 'H',
    'I', 'İ', 'J', 'K', 'L', 'M', 'N', 'O', 'Ö', 'P',
    'R', 'S', 'Ş', 'T', 'U', 'Ü', 'V', 'Y', 'Z'
  ];

  const TR_SET = new Set(TR_ALPHABET);

  const DEFAULT_RULES = {
    startingScore: 100,
    letterValue: 2,
    correctLetterCost: 1,
    wrongLetterPenalty: 2,
    wrongGuessPenalty: 5,
    wordCount: 10,
    maxWrongGuessesPerWord: 2,
    turnSeconds: 30,
    allowNegativeScore: false
  };

  function trUpper(str) {
    if (str == null) return '';
    let s = String(str)
      .replace(/I\u0307/g, 'İ')
      .replace(/i\u0307/g, 'İ')
      .replace(/i/g, 'İ')
      .replace(/ı/g, 'I');
    s = s.toLocaleUpperCase('tr-TR');
    return s.replace(/\s+/g, ' ').trim();
  }

  function cleanHint(str) {
    if (str == null) return '';
    return String(str).replace(/\s+/g, ' ').trim();
  }

  function validateWordEntry(hint, rawWord) {
    const h = cleanHint(hint);
    const w = trUpper(rawWord);
    if (!h || h.length < 2 || h.length > 40) {
      return { ok: false, error: 'İpucu 2 ile 40 karakter arasında olmalıdır.' };
    }
    if (!w) {
      return { ok: false, error: 'Kelime boş bırakılamaz.' };
    }
    let letterCount = 0;
    const distinct = new Set();
    for (let i = 0; i < w.length; i++) {
      const ch = w[i];
      if (ch === ' ') continue;
      if (!TR_SET.has(ch)) {
        return { ok: false, error: 'Kelime yalnızca Türkçe harflerden oluşmalıdır ("' + ch + '" geçersiz).' };
      }
      letterCount++;
      distinct.add(ch);
    }
    if (letterCount < 3 || letterCount > 20) {
      return { ok: false, error: 'Kelime en az 3, en fazla 20 harf olmalıdır.' };
    }
    if (distinct.size < 2) {
      return { ok: false, error: 'Kelime en az 2 farklı harf içermelidir.' };
    }
    return { ok: true, hint: h, word: w, letterCount };
  }

  function normalizeRules(input) {
    const r = Object.assign({}, DEFAULT_RULES, input || {});
    const clamp = (v, min, max, def) => {
      const n = Number(v);
      if (!Number.isFinite(n)) return def;
      return Math.max(min, Math.min(max, Math.round(n)));
    };
    return {
      startingScore: clamp(r.startingScore, 0, 1000, 100),
      letterValue: clamp(r.letterValue, 1, 20, 2),
      correctLetterCost: clamp(r.correctLetterCost, 0, 10, 1),
      wrongLetterPenalty: clamp(r.wrongLetterPenalty, 0, 20, 2),
      wrongGuessPenalty: clamp(r.wrongGuessPenalty, 0, 50, 5),
      wordCount: clamp(r.wordCount, 1, 50, 10),
      maxWrongGuessesPerWord: clamp(r.maxWrongGuessesPerWord, 1, 10, 2),
      turnSeconds: [0, 15, 20, 30, 45, 60].includes(Number(r.turnSeconds))
        ? Number(r.turnSeconds)
        : clamp(r.turnSeconds, 0, 120, 30),
      allowNegativeScore: Boolean(r.allowNegativeScore)
    };
  }

  function shuffleArray(arr, rng) {
    const copy = arr.slice();
    const rand = typeof rng === 'function' ? rng : Math.random;
    for (let i = copy.length - 1; i > 0; i--) {
      const j = Math.floor(rand() * (i + 1));
      const tmp = copy[i];
      copy[i] = copy[j];
      copy[j] = tmp;
    }
    return copy;
  }

  function mergeWordBank(starterList, customList) {
    const map = new Map();
    const addList = (list, isCustom) => {
      if (!Array.isArray(list)) return;
      for (const item of list) {
        if (!item) continue;
        const v = validateWordEntry(item.hint, item.word);
        if (!v.ok) continue;
        map.set(v.word, {
          hint: v.hint,
          word: v.word,
          custom: Boolean(isCustom || item.custom),
          addedBy: item.addedBy || null
        });
      }
    };
    addList(starterList, false);
    addList(customList, true);
    return Array.from(map.values());
  }

  function createGameRoom(options) {
    const opts = options || {};
    const rules = normalizeRules(opts.rules);
    const roomName = cleanHint(opts.roomName || 'Kelime Kovası Odası') || 'Kelime Kovası Odası';
    const rng = typeof opts.rng === 'function' ? opts.rng : Math.random;

    const state = {
      roomId: opts.roomId || ('ODA-' + Math.floor(1000 + rng() * 9000)),
      roomName,
      hostId: opts.hostId || 'host_1',
      rules,
      phase: 'lobby', // lobby | playing | round_end | finished
      version: 1,
      createdAt: Date.now(),
      updatedAt: Date.now(),
      wordBank: mergeWordBank(opts.starterWords || [], opts.customWords || []),
      selectedCategories: Array.isArray(opts.selectedCategories) ? opts.selectedCategories.slice() : [],
      players: [],
      tabela: 0, // Tabela = o an oyundaki ortak havuz: kelime×2 + oyunculardan gelen cezalar
      initialTabela: 0,
      roundNumber: 0,
      totalRounds: rules.wordCount,
      isTieBreaker: false,
      tieBreakerCount: 0,
      eligibleTurnPlayerIds: null, // null = all active players; array = tie-breaker leaders
      deck: [],
      currentWord: null,
      roundState: null,
      roundHistory: [],
      events: [],
      winners: [],
      tabelaAwarded: 0
    };

    function touch(msg, type) {
      state.version += 1;
      state.updatedAt = Date.now();
      if (msg) {
        state.events.unshift({
          id: state.version,
          ts: state.updatedAt,
          type: type || 'info',
          text: msg
        });
        if (state.events.length > 30) state.events.length = 30;
      }
    }

    function applyScoreDelta(player, delta) {
      const next = player.score + delta;
      if (!state.rules.allowNegativeScore && next < 0) {
        player.score = 0;
      } else {
        player.score = next;
      }
    }

    // Oyuncudan Tabela'ya puan aktarır (oyuncunun puanı 0'ın altına düşemez; sadece gerçekten düşen miktar Tabela'ya geçer).
    function payToTabela(player, amount) {
      const due = Math.max(0, amount);
      const paid = state.rules.allowNegativeScore ? due : Math.min(due, Math.max(0, player.score));
      player.score -= paid;
      state.tabela += paid;
      if (state.roundState) state.roundState.currentPoints = state.tabela;
      return paid;
    }

    function getPlayer(playerId) {
      return state.players.find((p) => p.id === playerId) || null;
    }

    function addOrReconnectPlayer(playerInput) {
      const id = String((playerInput && playerInput.id) || '').trim();
      const rawName = cleanHint(playerInput && playerInput.name);
      if (!id || !rawName) {
        return { ok: false, error: 'Oyuncu adı boş olamaz.' };
      }
      const name = rawName.slice(0, 20);
      const existing = getPlayer(id);
      if (existing) {
        existing.name = name;
        existing.connected = true;
        existing.lastSeenAt = Date.now();
        touch(name + ' odaya yeniden bağlandı.', 'join');
        return { ok: true, player: existing, reconnected: true };
      }
      if (state.phase !== 'lobby') {
        return { ok: false, error: 'Oyun şu an devam ediyor; yeni oyuncu lobi aşamasında katılabilir.' };
      }
      if (state.players.length >= 12) {
        return { ok: false, error: 'Oda dolu (en fazla 12 oyuncu).' };
      }
      const nameTaken = state.players.some((p) => trUpper(p.name) === trUpper(name));
      const finalName = nameTaken ? (name.slice(0, 17) + ' #' + (state.players.length + 1)) : name;
      const p = {
        id,
        name: finalName,
        isHost: Boolean(playerInput.isHost || id === state.hostId),
        isBot: Boolean(playerInput.isBot),
        score: state.rules.startingScore,
        wordsSolved: 0,
        lettersHit: 0,
        lettersMissed: 0,
        wrongGuesses: 0,
        tabelaBonus: 0,
        connected: true,
        lastSeenAt: Date.now()
      };
      state.players.push(p);
      touch(finalName + ' odaya katıldı.', 'join');
      return { ok: true, player: p, reconnected: false };
    }

    function removePlayer(playerId) {
      const idx = state.players.findIndex((p) => p.id === playerId);
      if (idx === -1) return { ok: false, error: 'Oyuncu bulunamadı.' };
      const removed = state.players[idx];
      if (removed.isHost) return { ok: false, error: 'Oda kurucusu çıkarılamaz.' };
      state.players.splice(idx, 1);
      if (state.eligibleTurnPlayerIds) {
        state.eligibleTurnPlayerIds = state.eligibleTurnPlayerIds.filter((id) => id !== playerId);
      }
      if (state.phase === 'playing' && state.roundState) {
        if (state.roundState.currentTurnPlayerId === playerId) {
          advanceTurn();
        }
        if (getTurnOrderPlayers().length === 0) {
          finishMatchNow();
        }
      }
      touch(removed.name + ' odadan ayrıldı.', 'leave');
      return { ok: true };
    }

    function heartbeat(playerId) {
      const p = getPlayer(playerId);
      if (!p) return false;
      p.lastSeenAt = Date.now();
      p.connected = true;
      return true;
    }

    function addWordToPool(hint, word, addedBy) {
      const v = validateWordEntry(hint, word);
      if (!v.ok) return v;
      const dup = state.wordBank.find((e) => e.word === v.word);
      if (dup) {
        return { ok: false, error: '"' + v.word + '" zaten kelime havuzunda mevcut (' + dup.hint + ').' };
      }
      const entry = {
        hint: v.hint,
        word: v.word,
        custom: true,
        addedBy: addedBy || null
      };
      state.wordBank.push(entry);
      if (state.phase === 'playing' || state.phase === 'lobby') {
        state.deck.push(entry);
      }
      touch('Yeni kelime eklendi: ' + v.hint + ' (' + v.letterCount + ' harf)', 'word');
      return { ok: true, entry };
    }

    function updateRules(newRules) {
      if (state.phase !== 'lobby') {
        return { ok: false, error: 'Kurallar yalnızca lobi aşamasında değiştirilebilir.' };
      }
      state.rules = normalizeRules(newRules);
      state.tabela = 0;
      state.initialTabela = 0;
      state.totalRounds = state.rules.wordCount;
      for (const p of state.players) {
        p.score = state.rules.startingScore;
      }
      touch('Oda kuralları güncellendi.', 'rules');
      return { ok: true, rules: state.rules };
    }

    function setSelectedCategories(cats) {
      if (state.phase !== 'lobby') {
        return { ok: false, error: 'Kategoriler yalnızca lobi aşamasında değiştirilebilir.' };
      }
      state.selectedCategories = Array.isArray(cats) ? cats.slice() : [];
      touch('Kelime kategorileri güncellendi.', 'rules');
      return { ok: true };
    }

    function buildDeck() {
      let pool = state.wordBank.filter((w) => {
        if (state.selectedCategories.length > 0 && !state.selectedCategories.includes(w.hint)) {
          return false;
        }
        return true;
      });
      if (pool.length === 0) pool = state.wordBank.slice();
      return shuffleArray(pool, rng);
    }

    function getTurnOrderPlayers() {
      if (Array.isArray(state.eligibleTurnPlayerIds) && state.eligibleTurnPlayerIds.length > 0) {
        const set = new Set(state.eligibleTurnPlayerIds);
        return state.players.filter((p) => set.has(p.id));
      }
      return state.players;
    }

    function startMatch() {
      if (state.players.length < 1) {
        return { ok: false, error: 'Başlamak için en az 1 oyuncu gereklidir.' };
      }
      const deck = buildDeck();
      if (deck.length === 0) {
        return { ok: false, error: 'Kelime havuzunda hiç kelime yok!' };
      }
      state.rules = normalizeRules(state.rules);
      state.tabela = 0;
      state.initialTabela = 0;
      state.roundNumber = 0;
      state.totalRounds = Math.min(state.rules.wordCount, deck.length);
      state.isTieBreaker = false;
      state.tieBreakerCount = 0;
      state.eligibleTurnPlayerIds = null;
      state.deck = deck;
      state.roundHistory = [];
      state.winners = [];
      state.tabelaAwarded = 0;
      for (const p of state.players) {
        p.score = state.rules.startingScore;
        p.wordsSolved = 0;
        p.lettersHit = 0;
        p.lettersMissed = 0;
        p.wrongGuesses = 0;
        p.tabelaBonus = 0;
      }
      return beginNextWord();
    }

    function beginNextWord() {
      if (state.deck.length === 0) {
        finishMatchNow();
        return { ok: true, finished: true };
      }
      const nextEntry = state.deck.shift();
      state.roundNumber += 1;
      state.currentWord = nextEntry;

      const chars = Array.from(nextEntry.word);
      const revealed = chars.map((ch) => ch === ' ');
      const unrevealedCount = revealed.filter((r) => !r).length;

      const order = getTurnOrderPlayers();
      const starterIdx = (state.roundNumber - 1) % order.length;
      const starter = order[starterIdx];

      // Tabela: devreden puan (kimse bilemediyse) + kelime başlangıç değeri (kapalı harf × 2)
      const basePot = unrevealedCount * state.rules.letterValue;
      state.tabela += basePot;
      state.initialTabela = state.tabela;

      state.phase = 'playing';
      state.roundState = {
        hint: nextEntry.hint,
        chars,
        revealed,
        totalLetters: unrevealedCount,
        unrevealedCount,
        startingPoints: state.tabela,
        currentPoints: state.tabela,
        basePot,
        triedLetters: [], // { letter, hit, byId, byName, openedCount }
        wrongGuessesThisWord: {},
        consecutivePasses: 0,
        currentTurnPlayerId: starter.id,
        turnStartedAt: Date.now(),
        turnDeadlineAt: state.rules.turnSeconds > 0 ? Date.now() + state.rules.turnSeconds * 1000 : 0,
        outcome: null, // solved | all_revealed | all_passed | exhausted
        winnerId: null,
        winnerName: null,
        pointsWon: 0
      };

      const label = state.isTieBreaker ? 'ALTIN KELİME (Uzatma)' : (state.roundNumber + '. Kelime');
      touch(label + ' başladı! İpucu: ' + nextEntry.hint + ' (' + unrevealedCount + ' harf, Tabela: ' + state.roundState.startingPoints + ' puan). Sıra: ' + starter.name, 'round_start');
      return { ok: true };
    }

    function advanceTurn() {
      const rs = state.roundState;
      const order = getTurnOrderPlayers();
      if (!rs || order.length === 0) return null;
      const curIdx = order.findIndex((p) => p.id === rs.currentTurnPlayerId);
      const nextIdx = curIdx === -1 ? 0 : (curIdx + 1) % order.length;
      const nextPlayer = order[nextIdx];
      rs.currentTurnPlayerId = nextPlayer.id;
      rs.turnStartedAt = Date.now();
      rs.turnDeadlineAt = state.rules.turnSeconds > 0 ? Date.now() + state.rules.turnSeconds * 1000 : 0;
      return nextPlayer;
    }

    function endRound(outcome, winnerPlayer, pointsWon, logText) {
      const rs = state.roundState;
      rs.outcome = outcome;
      rs.winnerId = winnerPlayer ? winnerPlayer.id : null;
      rs.winnerName = winnerPlayer ? winnerPlayer.name : null;
      rs.pointsWon = pointsWon || 0;
      // Reveal all boxes at round end
      for (let i = 0; i < rs.revealed.length; i++) {
        rs.revealed[i] = true;
      }
      rs.unrevealedCount = 0;
      rs.currentPoints = 0;
      rs.turnDeadlineAt = 0;

      state.roundHistory.push({
        roundNumber: state.roundNumber,
        isTieBreaker: state.isTieBreaker,
        hint: state.currentWord.hint,
        word: state.currentWord.word,
        startingPoints: rs.startingPoints,
        outcome,
        winnerId: rs.winnerId,
        winnerName: rs.winnerName,
        pointsWon: rs.pointsWon,
        tabelaAfter: state.tabela
      });

      state.phase = 'round_end';
      touch(logText, outcome === 'solved' ? 'win' : 'round_end');
    }

    function checkAllExhaustedWhenLastLetter() {
      const rs = state.roundState;
      if (!rs || rs.unrevealedCount > 1) return false;
      const order = getTurnOrderPlayers();
      const allExhausted = order.every((p) => (rs.wrongGuessesThisWord[p.id] || 0) >= state.rules.maxWrongGuessesPerWord);
      if (allExhausted) {
        endRound('exhausted', null, 0, 'Son harf kaldı ve tüm oyuncuların tahmin hakkı doldu. Cevap: ' + state.currentWord.word);
        return true;
      }
      return false;
    }

    function pickLetter(playerId, rawLetter) {
      if (state.phase !== 'playing' || !state.roundState) {
        return { ok: false, error: 'Aktif bir kelime turu yok.' };
      }
      const rs = state.roundState;
      if (rs.currentTurnPlayerId !== playerId) {
        return { ok: false, error: 'Şu an sıra sizde değil.' };
      }
      const player = getPlayer(playerId);
      if (!player) return { ok: false, error: 'Oyuncu bulunamadı.' };

      const letter = trUpper(rawLetter);
      if (letter.length !== 1 || !TR_SET.has(letter)) {
        return { ok: false, error: 'Geçerli bir Türkçe harf seçin.' };
      }
      if (rs.unrevealedCount <= 1) {
        return { ok: false, error: 'Son 1 harf kaldığı için artık harf alınamaz, Tahmin Et veya Pas kullanın.' };
      }
      if (rs.triedLetters.some((t) => t.letter === letter)) {
        return { ok: false, error: letter + ' harfi zaten seçildi.' };
      }

      rs.consecutivePasses = 0;
      let openedCount = 0;
      for (let i = 0; i < rs.chars.length; i++) {
        if (!rs.revealed[i] && rs.chars[i] === letter) {
          rs.revealed[i] = true;
          openedCount++;
        }
      }

      const hit = openedCount > 0;
      rs.triedLetters.push({
        letter,
        hit,
        byId: player.id,
        byName: player.name,
        openedCount
      });

      if (hit) {
        player.lettersHit += 1;
        payToTabela(player, state.rules.correctLetterCost);

        rs.unrevealedCount = rs.revealed.filter((r) => !r).length;

        if (rs.unrevealedCount === 0) {
          endRound('all_revealed', null, 0, player.name + ' "' + letter + '" harfini açtı ve tüm harfler tamamlandı! Puan verilmedi. Cevap: ' + state.currentWord.word);
          return { ok: true, hit: true, openedCount, roundEnded: true };
        }

        // Keep turn on current player, refresh turn deadline
        rs.turnStartedAt = Date.now();
        rs.turnDeadlineAt = state.rules.turnSeconds > 0 ? Date.now() + state.rules.turnSeconds * 1000 : 0;

        if (!checkAllExhaustedWhenLastLetter()) {
          touch(player.name + ' "' + letter + '" harfini buldu (' + openedCount + ' kutu açıldı). Tabela: ' + state.tabela + 'p. Sıra devam ediyor!', 'letter_hit');
        }
        return { ok: true, hit: true, openedCount, roundEnded: state.phase === 'round_end' };
      } else {
        player.lettersMissed += 1;
        payToTabela(player, state.rules.wrongLetterPenalty);
        const nextP = advanceTurn();
        touch(player.name + ' "' + letter + '" dedi — kelimede yok! (-' + state.rules.wrongLetterPenalty + 'p). Sıra: ' + (nextP ? nextP.name : '-'), 'letter_miss');
        return { ok: true, hit: false, openedCount: 0, roundEnded: false };
      }
    }

    function guessWord(playerId, rawGuess) {
      if (state.phase !== 'playing' || !state.roundState) {
        return { ok: false, error: 'Aktif bir kelime turu yok.' };
      }
      const rs = state.roundState;
      if (rs.currentTurnPlayerId !== playerId) {
        return { ok: false, error: 'Şu an sıra sizde değil.' };
      }
      const player = getPlayer(playerId);
      if (!player) return { ok: false, error: 'Oyuncu bulunamadı.' };

      const usedWrong = rs.wrongGuessesThisWord[playerId] || 0;
      if (usedWrong >= state.rules.maxWrongGuessesPerWord) {
        return { ok: false, error: 'Bu kelimede en fazla ' + state.rules.maxWrongGuessesPerWord + ' yanlış tahmin hakkınız var.' };
      }

      const guess = trUpper(rawGuess);
      if (!guess) {
        return { ok: false, error: 'Tahmin alanı boş bırakılamaz.' };
      }

      rs.consecutivePasses = 0;

      if (guess === state.currentWord.word) {
        const won = state.tabela; // Tabela'daki tüm birikim son doğru tahmini yapana gider
        player.score += won;
        state.tabela = 0;
        player.wordsSolved += 1;
        endRound('solved', player, won, 'TEBRİKLER! ' + player.name + ' "' + state.currentWord.word + '" kelimesini bildi ve Tabela\'daki +' + won + ' puanı aldı!');
        return { ok: true, correct: true, pointsWon: won };
      } else {
        player.wrongGuesses += 1;
        rs.wrongGuessesThisWord[playerId] = usedWrong + 1;
        payToTabela(player, state.rules.wrongGuessPenalty);
        if (!checkAllExhaustedWhenLastLetter()) {
          const nextP = advanceTurn();
          touch(player.name + ' "' + guess + '" tahmin etti — YANLIŞ (-' + state.rules.wrongGuessPenalty + 'p)! Sıra: ' + (nextP ? nextP.name : '-'), 'guess_miss');
        }
        return { ok: true, correct: false, penalty: state.rules.wrongGuessPenalty };
      }
    }

    function passTurn(playerId, optionsPass) {
      const opt = optionsPass || {};
      if (state.phase !== 'playing' || !state.roundState) {
        return { ok: false, error: 'Aktif bir kelime turu yok.' };
      }
      const rs = state.roundState;
      const isHostForce = Boolean(opt.forceByHost);
      if (!isHostForce && rs.currentTurnPlayerId !== playerId) {
        return { ok: false, error: 'Şu an sıra sizde değil.' };
      }
      const currentPlayer = getPlayer(rs.currentTurnPlayerId);
      const order = getTurnOrderPlayers();
      rs.consecutivePasses += 1;

      if (rs.consecutivePasses >= order.length) {
        endRound('all_passed', null, 0, 'Tüm oyuncular pas geçti. Cevap: ' + state.currentWord.word + ' (Puan verilmedi)');
        return { ok: true, roundEnded: true };
      }

      const nextP = advanceTurn();
      const reason = opt.timeout ? 'süresi doldu' : (isHostForce ? 'sırası geçildi' : 'pas geçti');
      touch((currentPlayer ? currentPlayer.name : 'Oyuncu') + ' ' + reason + '. Sıra: ' + (nextP ? nextP.name : '-'), 'pass');
      return { ok: true, roundEnded: false };
    }

    function checkTurnTimeout(nowMs) {
      if (state.phase !== 'playing' || !state.roundState) return false;
      const rs = state.roundState;
      if (!rs.turnDeadlineAt || rs.turnDeadlineAt <= 0) return false;
      const now = nowMs || Date.now();
      if (now >= rs.turnDeadlineAt) {
        passTurn(rs.currentTurnPlayerId, { timeout: true });
        return true;
      }
      return false;
    }

    function finishMatchNow() {
      const sorted = state.players.slice().sort((a, b) => b.score - a.score);
      if (sorted.length === 0) {
        state.phase = 'finished';
        return { ok: true, finished: true };
      }
      const topScore = sorted[0].score;
      const leaders = sorted.filter((p) => p.score === topScore);
      const remainingTabela = state.tabela;

      if (leaders.length === 1) {
        const champ = leaders[0];
        champ.tabelaBonus = remainingTabela;
        champ.score += remainingTabela;
        state.tabelaAwarded = remainingTabela;
        state.tabela = 0;
        state.winners = [champ.id];
        state.phase = 'finished';
        touch('MAÇ BİTTİ! Şampiyon ' + champ.name + (remainingTabela > 0 ? ' (Tabela\'da kalan ' + remainingTabela + ' puanı da aldı)' : '') + '!', 'match_end');
      } else {
        // Equal share if no tiebreaker possible or already played tiebreakers
        const each = Math.floor(remainingTabela / leaders.length);
        const rem = remainingTabela % leaders.length;
        leaders.forEach((p, idx) => {
          const bonus = each + (idx === 0 ? rem : 0);
          p.tabelaBonus = bonus;
          p.score += bonus;
        });
        state.tabelaAwarded = remainingTabela;
        state.tabela = 0;
        state.winners = leaders.map((p) => p.id);
        state.phase = 'finished';
        touch('MAÇ BERABERE BİTTİ!' + (remainingTabela > 0 ? ' Tabela\'da kalan ' + remainingTabela + 'p liderler arasında paylaşıldı.' : ''), 'match_end');
      }
      return { ok: true, finished: true };
    }

    function proceedFromRoundEnd() {
      if (state.phase !== 'round_end') {
        return { ok: false, error: 'Tur sonu durumunda değil.' };
      }
      if (state.roundNumber < state.totalRounds && state.deck.length > 0) {
        return beginNextWord();
      }
      // Check for 1st place tie -> trigger Altın Kelime if possible!
      const sorted = state.players.slice().sort((a, b) => b.score - a.score);
      if (sorted.length > 1) {
        const topScore = sorted[0].score;
        const leaders = sorted.filter((p) => p.score === topScore);
        if (leaders.length > 1 && state.tieBreakerCount < 2 && state.deck.length > 0) {
          state.isTieBreaker = true;
          state.tieBreakerCount += 1;
          state.eligibleTurnPlayerIds = leaders.map((p) => p.id);
          touch('BERABERLİK! ' + leaders.map((l) => l.name).join(' ve ') + ' arasında ALTIN KELİME uzatması başlıyor!', 'tie_breaker');
          return beginNextWord();
        }
      }
      return finishMatchNow();
    }

    function resetToLobby() {
      state.phase = 'lobby';
      state.currentWord = null;
      state.roundState = null;
      state.roundHistory = [];
      state.winners = [];
      state.tabelaAwarded = 0;
      state.isTieBreaker = false;
      state.tieBreakerCount = 0;
      state.eligibleTurnPlayerIds = null;
      state.tabela = 0;
      state.initialTabela = 0;
      for (const p of state.players) {
        p.score = state.rules.startingScore;
        p.wordsSolved = 0;
        p.lettersHit = 0;
        p.lettersMissed = 0;
        p.wrongGuesses = 0;
        p.tabelaBonus = 0;
      }
      touch('Oda yeni maç için lobiye döndü.', 'lobby');
      return { ok: true };
    }

    function getPublicState(viewerId) {
      const rs = state.roundState;
      const revealSecret = state.phase === 'round_end' || state.phase === 'finished';
      let publicRound = null;
      if (rs) {
        const maskedLetters = rs.chars.map((ch, idx) => ({
          isSpace: ch === ' ',
          ch: (ch === ' ' || rs.revealed[idx] || revealSecret) ? ch : null
        }));
        publicRound = {
          hint: rs.hint,
          maskedLetters,
          totalLetters: rs.totalLetters,
          unrevealedCount: rs.unrevealedCount,
          startingPoints: rs.startingPoints,
          currentPoints: rs.currentPoints,
          canPickLetter: rs.unrevealedCount > 1,
          triedLetters: rs.triedLetters.slice(),
          wrongGuessesThisWord: Object.assign({}, rs.wrongGuessesThisWord),
          consecutivePasses: rs.consecutivePasses,
          currentTurnPlayerId: rs.currentTurnPlayerId,
          turnStartedAt: rs.turnStartedAt,
          turnDeadlineAt: rs.turnDeadlineAt,
          outcome: rs.outcome,
          winnerId: rs.winnerId,
          winnerName: rs.winnerName,
          pointsWon: rs.pointsWon,
          revealedWord: revealSecret ? state.currentWord.word : null
        };
      }

      const categoryCounts = {};
      for (const w of state.wordBank) {
        categoryCounts[w.hint] = (categoryCounts[w.hint] || 0) + 1;
      }

      return {
        roomId: state.roomId,
        roomName: state.roomName,
        hostId: state.hostId,
        viewerId: viewerId || null,
        phase: state.phase,
        version: state.version,
        serverNowMs: Date.now(),
        rules: Object.assign({}, state.rules),
        tabela: state.tabela,
        initialTabela: state.initialTabela,
        tabelaAwarded: state.tabelaAwarded,
        roundNumber: state.roundNumber,
        totalRounds: state.totalRounds,
        isTieBreaker: state.isTieBreaker,
        eligibleTurnPlayerIds: state.eligibleTurnPlayerIds ? state.eligibleTurnPlayerIds.slice() : null,
        wordBankCount: state.wordBank.length,
        selectedCategories: state.selectedCategories.slice(),
        categoryCounts,
        players: state.players.map((p) => ({
          id: p.id,
          name: p.name,
          isHost: p.isHost,
          isBot: p.isBot,
          score: p.score,
          wordsSolved: p.wordsSolved,
          lettersHit: p.lettersHit,
          lettersMissed: p.lettersMissed,
          wrongGuesses: p.wrongGuesses,
          tabelaBonus: p.tabelaBonus,
          connected: p.connected
        })),
        round: publicRound,
        roundHistory: state.roundHistory.slice(),
        events: state.events.slice(0, 12),
        winners: state.winners.slice()
      };
    }

    return {
      state,
      addOrReconnectPlayer,
      removePlayer,
      heartbeat,
      addWordToPool,
      updateRules,
      setSelectedCategories,
      startMatch,
      pickLetter,
      guessWord,
      passTurn,
      checkTurnTimeout,
      proceedFromRoundEnd,
      resetToLobby,
      getPublicState
    };
  }

  // Smart bot decision helper for solo practice mode
  function chooseBotAction(publicState, botId) {
    const r = publicState && publicState.round;
    if (!r || publicState.phase !== 'playing') return { action: 'pass' };
    const tried = new Set(r.triedLetters.map((t) => t.letter));
    const maxWrong = (publicState.rules && publicState.rules.maxWrongGuessesPerWord) || 2;
    const usedWrong = (r.wrongGuessesThisWord && botId) ? (r.wrongGuessesThisWord[botId] || 0) : 0;
    const canGuess = usedWrong < maxWrong;

    const commonOrder = [
      'A', 'E', 'İ', 'N', 'R', 'L', 'I', 'K', 'T', 'S', 'M', 'U', 'Y', 'D', 'O',
      'B', 'Ü', 'Ş', 'Z', 'G', 'Ç', 'H', 'Ö', 'V', 'C', 'P', 'Ğ', 'F', 'J'
    ];

    const words = (global.KelimeStarterWords || []);
    const candidates = words.filter((entry) => {
      if (entry.hint !== r.hint) return false;
      const chars = Array.from(entry.word);
      if (chars.length !== r.maskedLetters.length) return false;
      for (let i = 0; i < chars.length; i++) {
        const m = r.maskedLetters[i];
        if (m.ch !== null && m.ch !== chars[i]) return false;
        if (m.ch === null && tried.has(chars[i])) return false;
      }
      return true;
    });

    const revealedCount = r.totalLetters - r.unrevealedCount;
    if (canGuess && candidates.length === 1 && (r.unrevealedCount <= 2 || revealedCount >= 2)) {
      return { action: 'guess', guess: candidates[0].word };
    }
    if (!r.canPickLetter || r.unrevealedCount <= 1) {
      if (canGuess && candidates.length > 0) {
        return { action: 'guess', guess: candidates[0].word };
      }
      return { action: 'pass' };
    }
    if (canGuess && candidates.length >= 2 && r.unrevealedCount <= 2 && Math.random() < 0.55) {
      return { action: 'guess', guess: candidates[0].word };
    }

    if (candidates.length > 0) {
      const freq = {};
      for (const c of candidates) {
        for (const ch of new Set(Array.from(c.word))) {
          if (ch !== ' ' && !tried.has(ch)) {
            freq[ch] = (freq[ch] || 0) + 1;
          }
        }
      }
      const best = Object.entries(freq).sort((a, b) => b[1] - a[1])[0];
      if (best) return { action: 'letter', letter: best[0] };
    }

    for (const ch of commonOrder) {
      if (!tried.has(ch)) return { action: 'letter', letter: ch };
    }
    return { action: 'pass' };
  }

  const api = {
    TR_ALPHABET,
    DEFAULT_RULES,
    trUpper,
    cleanHint,
    validateWordEntry,
    normalizeRules,
    mergeWordBank,
    createGameRoom,
    chooseBotAction
  };

  global.KelimeEngine = api;
  if (typeof module !== 'undefined' && module.exports) {
    module.exports = api;
  }
})(typeof window !== 'undefined' ? window : globalThis);
