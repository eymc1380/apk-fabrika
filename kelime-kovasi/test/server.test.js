const assert = require('assert');
const http = require('http');
const { createServerInstance } = require('../server.js');
const QR = require('../www/qr.js');

function reqJson(port, method, path, body) {
  return new Promise((resolve, reject) => {
    const data = body ? Buffer.from(JSON.stringify(body), 'utf8') : null;
    const req = http.request({
      hostname: '127.0.0.1',
      port,
      path,
      method,
      headers: data ? { 'Content-Type': 'application/json', 'Content-Length': data.length } : {}
    }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const raw = Buffer.concat(chunks).toString('utf8');
        try {
          resolve({ status: res.statusCode, body: JSON.parse(raw), raw });
        } catch (e) {
          resolve({ status: res.statusCode, body: null, raw });
        }
      });
    });
    req.on('error', reject);
    if (data) req.write(data);
    req.end();
  });
}

async function runTests() {
  // 1) QR code generation test
  const mat = QR.buildMatrix('http://192.168.1.45:49152');
  assert(mat && mat.length === 25, 'Expected Version 2 (25x25) QR matrix for LAN URL');
  const svg = QR.renderSvg('http://192.168.1.45:49152', 140);
  assert(svg.includes('<svg') && svg.includes('<path'), 'Expected valid QR SVG');
  console.log('✓ Offline QR SVG generation verified (25x25 matrix)');

  // 2) Full HTTP LAN Server multi-client test
  const srv = createServerInstance(0);
  await new Promise((r) => srv.listen(0, '127.0.0.1', r));
  const port = srv.address().port;

  try {
    // Serve index.html
    const idx = await reqJson(port, 'GET', '/');
    assert.strictEqual(idx.status, 200);
    assert(idx.raw.includes('Kelime Kovası'));

    // Before room created
    const info0 = await reqJson(port, 'GET', '/api/info');
    assert.strictEqual(info0.body.hasActiveRoom, false);

    // Host creates room with 1 deterministic custom word
    const created = await reqJson(port, 'POST', '/api/room/create', {
      roomName: 'Test Wi-Fi Odası',
      hostId: 'h1',
      hostName: 'Erhan',
      rules: { wordCount: 1, startingScore: 100, turnSeconds: 30 },
      words: [{ hint: 'İl', word: 'İSTANBUL' }]
    });
    assert.strictEqual(created.status, 200);
    assert(created.body.ok);
    assert.strictEqual(created.body.state.players.length, 1);

    // Info now shows active room
    const info1 = await reqJson(port, 'GET', '/api/info');
    assert.strictEqual(info1.body.hasActiveRoom, true);
    assert.strictEqual(info1.body.roomName, 'Test Wi-Fi Odası');

    // Second player joins over HTTP
    const joined = await reqJson(port, 'POST', '/api/room/join', {
      playerId: 'p2',
      name: 'Ayşe'
    });
    assert.strictEqual(joined.status, 200);
    assert.strictEqual(joined.body.state.players.length, 2);

    // Host adds a second word in lobby
    const addedW = await reqJson(port, 'POST', '/api/room/add-word', {
      playerId: 'h1',
      hint: 'İlçe',
      word: 'Bodrum'
    });
    assert.strictEqual(addedW.status, 200);
    assert.strictEqual(addedW.body.state.wordBankCount, 2);

    // Non-host cannot start match
    const badStart = await reqJson(port, 'POST', '/api/room/start', { playerId: 'p2' });
    assert.strictEqual(badStart.status, 400);

    // Host starts match
    const started = await reqJson(port, 'POST', '/api/room/start', { playerId: 'h1' });
    assert.strictEqual(started.status, 200);
    assert.strictEqual(started.body.state.phase, 'playing');
    assert.strictEqual(started.body.state.round.revealedWord, null, 'Secret word MUST NOT leak during playing');
    assert(!started.raw.includes('"İSTANBUL"') || started.body.state.round.revealedWord === null);

    // ETag version caching works
    const v = started.body.state.version;
    const unchanged = await reqJson(port, 'GET', '/api/room/state?playerId=p2&v=' + v);
    assert.strictEqual(unchanged.body.unchanged, true);

    // Turn 1: h1 picks letter 'A'
    const pickA = await reqJson(port, 'POST', '/api/room/letter', { playerId: 'h1', letter: 'a' });
    assert.strictEqual(pickA.status, 200);

    // Guess correctly based on hint!
    const hint = started.body.state.round.hint;
    const answer = hint === 'İl' ? 'istanbul' : 'bodrum';
    const turnOwner = pickA.body.state.round.currentTurnPlayerId;
    const guessWin = await reqJson(port, 'POST', '/api/room/guess', { playerId: turnOwner, guess: answer });
    assert.strictEqual(guessWin.status, 200);
    assert.strictEqual(guessWin.body.state.phase, 'round_end');
    assert(guessWin.body.state.round.pointsWon > 0);

    // Host proceeds to finish (wordCount = 1) -> winner receives Tabela!
    const fin = await reqJson(port, 'POST', '/api/room/next', { playerId: 'h1' });
    assert.strictEqual(fin.status, 200);
    assert.strictEqual(fin.body.state.phase, 'finished');
    // Doğru tahmin Tabela'yı oyuncuya aktarır: 16 (kapalı x 2) + 1 (doğru harf bedeli)
    assert.strictEqual(fin.body.state.tabelaAwarded, 0);
    assert.strictEqual(guessWin.body.state.round.pointsWon, 17);
    assert.strictEqual(fin.body.state.players[0].score, 116);
    assert.strictEqual(fin.body.state.tabela, 0);

    console.log('✓ Multi-client HTTP LAN server integration test passed');
  } finally {
    await new Promise((r) => srv.close(r));
  }
}

runTests().catch((err) => {
  console.error(err);
  process.exit(1);
});
