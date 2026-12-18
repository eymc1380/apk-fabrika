#!/usr/bin/env node
'use strict';

const http = require('http');
const fs = require('fs');
const path = require('path');
const os = require('os');
const STARTER_WORDS = require('./www/words.js');
const E = require('./www/engine.js');

const PORT = Number(process.env.PORT || 49152);
const WWW_DIR = path.join(__dirname, 'www');

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png'
};

let activeRoom = null;

function getLocalLanIp() {
  const ifaces = os.networkInterfaces();
  let fallback = '127.0.0.1';
  for (const name of Object.keys(ifaces)) {
    for (const addr of ifaces[name] || []) {
      if (addr.family === 'IPv4' && !addr.internal) {
        if (/wlan|wi-fi|wifi|eth|en0|enp/i.test(name)) return addr.address;
        fallback = addr.address;
      }
    }
  }
  return fallback;
}

function sendJson(res, status, obj) {
  const body = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': body.length,
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
    'Access-Control-Allow-Headers': 'Content-Type',
    'Cache-Control': 'no-store'
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on('data', (c) => {
      total += c.length;
      if (total > 2 * 1024 * 1024) {
        reject(new Error('Body too large'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => {
      try {
        const raw = Buffer.concat(chunks).toString('utf8');
        resolve(raw ? JSON.parse(raw) : {});
      } catch (e) {
        reject(new Error('Geçersiz JSON'));
      }
    });
    req.on('error', reject);
  });
}

function serveStatic(reqPath, res) {
  let clean = reqPath === '/' ? '/index.html' : reqPath;
  clean = path.posix.normalize(clean).replace(/^(\.\.(\/|\\|$))+/, '');
  const fullPath = path.join(WWW_DIR, clean);
  if (!fullPath.startsWith(WWW_DIR)) {
    sendJson(res, 403, { error: 'Forbidden' });
    return;
  }
  fs.readFile(fullPath, (err, data) => {
    if (err) {
      sendJson(res, 404, { error: 'Not Found' });
      return;
    }
    const ext = path.extname(fullPath).toLowerCase();
    res.writeHead(200, {
      'Content-Type': MIME[ext] || 'application/octet-stream',
      'Content-Length': data.length,
      'Cache-Control': 'no-store'
    });
    res.end(data);
  });
}

function attachJoinUrl(pub, port) {
  const ip = getLocalLanIp();
  pub.joinUrl = 'http://' + ip + ':' + port;
  pub.canServeApk = false;
  return pub;
}

function createServerInstance(listenPort) {
  const actualPort = Number(listenPort != null ? listenPort : PORT);
  const timer = setInterval(() => {
    if (activeRoom) {
      activeRoom.checkTurnTimeout(Date.now());
    }
  }, 500);
  timer.unref();

  const server = http.createServer(async (req, res) => {
    if (req.method === 'OPTIONS') {
      res.writeHead(204, {
        'Access-Control-Allow-Origin': '*',
        'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
        'Access-Control-Allow-Headers': 'Content-Type'
      });
      res.end();
      return;
    }

    const urlObj = new URL(req.url, 'http://localhost');
    const pathname = urlObj.pathname;
    const boundPort = (server.address() && server.address().port) || actualPort;

    if (req.method === 'GET' && pathname === '/api/info') {
      const ip = getLocalLanIp();
      if (!activeRoom) {
        sendJson(res, 200, {
          app: 'kelimekovasi',
          hasActiveRoom: false,
          ip,
          httpPort: boundPort
        });
        return;
      }
      const st = activeRoom.state;
      const host = st.players.find((p) => p.id === st.hostId);
      sendJson(res, 200, {
        app: 'kelimekovasi',
        hasActiveRoom: true,
        roomId: st.roomId,
        roomName: st.roomName,
        hostName: host ? host.name : 'Kurucu',
        playerCount: st.players.length,
        phase: st.phase,
        ip,
        httpPort: boundPort
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/room/state') {
      if (!activeRoom) {
        sendJson(res, 200, { ok: false, closed: true, error: 'Aktif oda bulunmuyor.' });
        return;
      }
      const playerId = urlObj.searchParams.get('playerId') || '';
      const clientV = Number(urlObj.searchParams.get('v') || -1);
      if (playerId) activeRoom.heartbeat(playerId);
      activeRoom.checkTurnTimeout(Date.now());
      if (clientV === activeRoom.state.version) {
        sendJson(res, 200, { ok: true, unchanged: true, version: activeRoom.state.version, serverNowMs: Date.now() });
        return;
      }
      sendJson(res, 200, {
        ok: true,
        unchanged: false,
        state: attachJoinUrl(activeRoom.getPublicState(playerId), boundPort)
      });
      return;
    }

    if (req.method === 'POST' && pathname.startsWith('/api/room/')) {
      let body;
      try {
        body = await readJsonBody(req);
      } catch (e) {
        sendJson(res, 400, { ok: false, error: e.message });
        return;
      }

      if (pathname === '/api/room/create') {
        const words = Array.isArray(body.words) && body.words.length > 0 ? body.words : STARTER_WORDS;
        const room = E.createGameRoom({
          roomName: body.roomName || 'Kelime Kovası Odası',
          hostId: body.hostId || 'host_1',
          rules: body.rules || {},
          starterWords: words
        });
        room.addOrReconnectPlayer({
          id: body.hostId || 'host_1',
          name: body.hostName || 'Kurucu',
          isHost: true
        });
        activeRoom = room;
        sendJson(res, 200, {
          ok: true,
          joinUrl: 'http://' + getLocalLanIp() + ':' + boundPort,
          canServeApk: false,
          state: attachJoinUrl(activeRoom.getPublicState(body.hostId || 'host_1'), boundPort)
        });
        return;
      }

      if (!activeRoom) {
        sendJson(res, 404, { ok: false, closed: true, error: 'Aktif oda bulunmuyor.' });
        return;
      }

      const actorId = body.playerId || '';
      const isHost = actorId === activeRoom.state.hostId;
      let result = { ok: false, error: 'Bilinmeyen işlem' };

      if (pathname === '/api/room/stop') {
        if (!isHost && body.hostId !== activeRoom.state.hostId) {
          sendJson(res, 403, { ok: false, error: 'Sadece oda kurucusu kapatabilir.' });
          return;
        }
        activeRoom = null;
        sendJson(res, 200, { ok: true });
        return;
      } else if (pathname === '/api/room/join') {
        result = activeRoom.addOrReconnectPlayer({ id: body.playerId, name: body.name, isHost: false });
      } else if (pathname === '/api/room/leave') {
        result = activeRoom.removePlayer(actorId);
      } else if (pathname === '/api/room/kick') {
        if (!isHost) result = { ok: false, error: 'Sadece kurucu oyuncu çıkarabilir.' };
        else result = activeRoom.removePlayer(body.targetId);
      } else if (pathname === '/api/room/categories') {
        if (!isHost) result = { ok: false, error: 'Sadece kurucu değiştirebilir.' };
        else result = activeRoom.setSelectedCategories(body.categories);
      } else if (pathname === '/api/room/add-word') {
        result = activeRoom.addWordToPool(body.hint, body.word, actorId);
      } else if (pathname === '/api/room/start') {
        if (!isHost) result = { ok: false, error: 'Sadece kurucu başlatabilir.' };
        else result = activeRoom.startMatch();
      } else if (pathname === '/api/room/letter') {
        result = activeRoom.pickLetter(actorId, body.letter);
      } else if (pathname === '/api/room/guess') {
        result = activeRoom.guessWord(actorId, body.guess);
      } else if (pathname === '/api/room/pass') {
        result = activeRoom.passTurn(actorId, { forceByHost: Boolean(body.forceByHost && isHost) });
      } else if (pathname === '/api/room/next') {
        if (!isHost) result = { ok: false, error: 'Sadece kurucu devam ettirebilir.' };
        else result = activeRoom.proceedFromRoundEnd();
      } else if (pathname === '/api/room/reset') {
        if (!isHost) result = { ok: false, error: 'Sadece kurucu sıfırlayabilir.' };
        else result = activeRoom.resetToLobby();
      }

      if (!result.ok) {
        sendJson(res, 400, result);
        return;
      }

      sendJson(res, 200, Object.assign({}, result, {
        state: attachJoinUrl(activeRoom.getPublicState(actorId), boundPort)
      }));
      return;
    }

    if (req.method === 'GET') {
      serveStatic(pathname, res);
      return;
    }

    sendJson(res, 404, { error: 'Not Found' });
  });

  return server;
}

if (require.main === module) {
  const srv = createServerInstance(PORT);
  srv.listen(PORT, '0.0.0.0', () => {
    const ip = getLocalLanIp();
    console.log('Kelime Kovası LAN Sunucusu aktif!');
    console.log('Yerel adres: http://localhost:' + PORT);
    console.log('Aynı Wi-Fi adresi: http://' + ip + ':' + PORT);
  });
}

module.exports = { createServerInstance };
