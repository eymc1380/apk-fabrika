const assert = require('assert');
const STARTER_WORDS = require('../www/words.js');
const E = require('../www/engine.js');

function testStarterWords() {
  assert(STARTER_WORDS.length >= 200, 'Expected 200+ starter words, got ' + STARTER_WORDS.length);
  const seen = new Set();
  for (const item of STARTER_WORDS) {
    const v = E.validateWordEntry(item.hint, item.word);
    assert(v.ok, 'Invalid starter word: ' + JSON.stringify(item) + ' -> ' + v.error);
    assert(!seen.has(v.word), 'Duplicate starter word: ' + v.word);
    seen.add(v.word);
  }
  console.log('✓ Starter word bank valid (' + STARTER_WORDS.length + ' unique words)');
}

function testTurkishNormalization() {
  assert.strictEqual(E.trUpper('istanbul'), 'İSTANBUL');
  assert.strictEqual(E.trUpper('ığdır'), 'IĞDIR');
  assert.strictEqual(E.trUpper('şanlıurfa'), 'ŞANLIURFA');
  assert.strictEqual(E.trUpper('çanakkale  '), 'ÇANAKKALE');
  assert.strictEqual(E.trUpper('i\u0307zmir'), 'İZMİR');
  console.log('✓ Turkish normalization works accurately');
}

function testAdanaScoringAndBucketMath() {
  const room = E.createGameRoom({
    starterWords: [{ hint: 'İl', word: 'ADANA' }, { hint: 'İl', word: 'İSTANBUL' }],
    rules: { wordCount: 2, startingScore: 100, letterValue: 2, correctLetterCost: 1, wrongLetterPenalty: 2, wrongGuessPenalty: 5 },
    rng: () => 0.99 // preserves order
  });
  room.addOrReconnectPlayer({ id: 'p1', name: 'Ali', isHost: true });
  room.addOrReconnectPlayer({ id: 'p2', name: 'Veli' });

  assert(room.startMatch().ok);
  let pub = room.getPublicState('p1');
  assert.strictEqual(pub.round.hint, 'İl');
  assert.strictEqual(pub.round.currentTurnPlayerId, 'p1');
  // Tabela başlangıcı = kapalı harf x 2 = 5 x 2 = 10
  assert.strictEqual(pub.tabela, 10);
  assert.strictEqual(pub.players[0].score, 100);

  // p1 'A' -> doğru: oyuncudan -1, Tabela'ya +1, sıra p1'de kalır
  const r1 = room.pickLetter('p1', 'a');
  assert(r1.ok && r1.hit && r1.openedCount === 3);
  pub = room.getPublicState('p1');
  assert.strictEqual(pub.players[0].score, 99);
  assert.strictEqual(pub.tabela, 11);
  assert.strictEqual(pub.round.currentTurnPlayerId, 'p1');
  assert(!room.pickLetter('p1', 'A').ok);

  // Doğru tahmin: Tabela'nın tamamı (11) p1'e geçer, Tabela sıfırlanır
  const g1 = room.guessWord('p1', 'adana');
  assert(g1.ok && g1.correct && g1.pointsWon === 11);
  pub = room.getPublicState('p1');
  assert.strictEqual(pub.players[0].score, 110);
  assert.strictEqual(pub.tabela, 0);
  assert.strictEqual(pub.phase, 'round_end');
  assert.strictEqual(pub.round.revealedWord, 'ADANA');

  // İSTANBUL: 8 harf x 2 = 16
  room.proceedFromRoundEnd();
  pub = room.getPublicState('p2');
  assert.strictEqual(pub.phase, 'playing');
  assert.strictEqual(pub.tabela, 16);
  assert.strictEqual(pub.round.currentTurnPlayerId, 'p2');
  assert.strictEqual(pub.round.revealedWord, null);

  // p2 yanlış harf: -2 oyuncudan, +2 Tabela, sıra geçer
  assert(!room.pickLetter('p2', 'Q').ok);
  const missL = room.pickLetter('p2', 'Z');
  assert(missL.ok && !missL.hit);
  pub = room.getPublicState('p1');
  assert.strictEqual(pub.players[1].score, 98);
  assert.strictEqual(pub.tabela, 18);
  assert.strictEqual(pub.round.currentTurnPlayerId, 'p1');

  // p1 yanlış tahmin: -5 oyuncudan, +5 Tabela, sıra p2'ye geçer
  const missG = room.guessWord('p1', 'ankara');
  assert(missG.ok && !missG.correct);
  pub = room.getPublicState('p2');
  assert.strictEqual(pub.players[0].score, 105);
  assert.strictEqual(pub.tabela, 23);
  assert.strictEqual(pub.round.currentTurnPlayerId, 'p2');

  // p2 doğru bilir: hatalar dahil Tabela'nın tamamını (23) alır -> kötü oynayan hatasını geri alabilir
  const winG = room.guessWord('p2', 'istanbul');
  assert(winG.ok && winG.correct && winG.pointsWon === 23);
  room.proceedFromRoundEnd();
  pub = room.getPublicState('p2');
  assert.strictEqual(pub.phase, 'finished');
  assert.strictEqual(pub.players[1].score, 121);
  assert.strictEqual(pub.players[0].score, 105);
  assert.strictEqual(pub.tabela, 0);
  assert.strictEqual(pub.tabelaAwarded, 0);
  assert.deepStrictEqual(pub.winners, ['p2']);
  console.log('✓ ADANA/İSTANBUL: Tabela = kapalı x 2, cezalar Tabela\'ya akar, doğru tahmin Tabela\'yı alır');
}

function testEdgeCases() {
  // 1) Last 1 letter lock & all-exhausted auto-end
  const room = E.createGameRoom({
    starterWords: [{ hint: 'Test', word: 'ABCA' }],
    rules: { wordCount: 1, startingScore: 10, maxWrongGuessesPerWord: 2, wrongGuessPenalty: 5 },
    rng: () => 0.99
  });
  room.addOrReconnectPlayer({ id: 'p1', name: 'A', isHost: true });
  room.addOrReconnectPlayer({ id: 'p2', name: 'B' });
  room.startMatch();

  room.pickLetter('p1', 'A'); // A B C A -> _ _ -> A _ _ A (2 left)
  room.pickLetter('p1', 'B'); // A B _ A (1 left!)
  let pub = room.getPublicState('p1');
  assert.strictEqual(pub.round.unrevealedCount, 1);
  assert.strictEqual(pub.round.canPickLetter, false);
  assert(!room.pickLetter('p1', 'C').ok, 'Should block picking last hidden letter');

  // Exhaust guesses (2 wrong each) -> auto ends without soft-lock, tabela floor at 0!
  room.guessWord('p1', 'ABDA'); // p1 wrong #1 -> tabela 6-2(wait: 6-1-1=4 -> 4-5=0!)
  room.guessWord('p2', 'ABEA'); // p2 wrong #1
  room.guessWord('p1', 'ABFA'); // p1 wrong #2
  room.guessWord('p2', 'ABGA'); // p2 wrong #2 -> all exhausted when 1 left -> auto round_end!
  pub = room.getPublicState('p1');
  assert.strictEqual(pub.phase, 'round_end');
  assert.strictEqual(pub.round.outcome, 'exhausted');
  assert(pub.players.every((p) => p.score >= 0), 'Player scores must not go below 0');
  // Puan korunumu: oyuncu puanları + Tabela = 2x10 + 8 (kapalı 4 harf x 2) = 28
  assert.strictEqual(pub.players.reduce((t, p) => t + p.score, 0) + pub.tabela, 28);
  assert.strictEqual(pub.tabela, 28, 'Kimse bilemediyse Tabela devreder / maç sonunda lidere gider');

  // 2) All pass & Tie-breaker
  const room2 = E.createGameRoom({
    starterWords: [
      { hint: 'İl', word: 'VAN' },
      { hint: 'İl', word: 'KARS' }
    ],
    rules: { wordCount: 1, startingScore: 100 },
    rng: () => 0.99
  });
  room2.addOrReconnectPlayer({ id: 'p1', name: 'P1', isHost: true });
  room2.addOrReconnectPlayer({ id: 'p2', name: 'P2' });
  room2.startMatch();
  room2.passTurn('p1');
  room2.passTurn('p2'); // all passed -> round_end
  let p2State = room2.getPublicState('p1');
  assert.strictEqual(p2State.phase, 'round_end');
  assert.strictEqual(p2State.round.outcome, 'all_passed');
  // Both tied at 100 -> proceedFromRoundEnd triggers tie-breaker!
  room2.proceedFromRoundEnd();
  p2State = room2.getPublicState('p1');
  assert.strictEqual(p2State.phase, 'playing');
  assert.strictEqual(p2State.isTieBreaker, true);
  // Kimse bilemediği için VAN'ın Tabelası (6) Altın Kelime'ye devretti: 6 + KARS (8) = 14
  assert.strictEqual(p2State.tabela, 14);

  // 3) Custom word validation & duplicate check
  assert(!room2.addWordToPool('İl', 'VAN').ok, 'Duplicate word rejected');
  assert(!room2.addWordToPool('İl', 'AAA').ok, 'Single distinct letter rejected');
  assert(room2.addWordToPool('İlçe', 'Kaş').ok, 'Valid 3-letter Turkish word accepted'); // Wait: KAŞ has 3 distinct letters K, A, Ş!

  console.log('✓ Edge cases (last-letter lock, exhausted lock, 0-floor, all-pass, tie-breaker, custom words) verified');
}

testStarterWords();
testTurkishNormalization();
testAdanaScoringAndBucketMath();
testEdgeCases();
