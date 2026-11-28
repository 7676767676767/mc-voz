// Relé de MC Voz: reenvía audio entre los de una sala y las posiciones que manda el anfitrión.
const http = require('http');
const { WebSocketServer } = require('ws');

const server = http.createServer((req, res) => {
  res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8' });
  res.end('MC Voz relay OK');
});
const wss = new WebSocketServer({ server, maxPayload: 8192 });
const rooms = new Map(); // código -> { members: Map(nombre -> ws), host }

function sendPlayers(room) {
  const msg = JSON.stringify({ t: 'players', list: [...room.members.keys()] });
  for (const s of room.members.values()) if (s.readyState === 1) s.send(msg);
}

function fail(ws, msg) {
  try { ws.send(JSON.stringify({ t: 'err', msg })); } catch (e) {}
  ws.close();
}

wss.on('connection', (ws, req) => {
  ws.isAlive = true;
  ws.on('pong', () => { ws.isAlive = true; });
  ws.on('error', () => {});

  const url = new URL(req.url, 'http://localhost');
  const code = (url.searchParams.get('room') || '').trim().toLowerCase().slice(0, 32);
  const name = (url.searchParams.get('name') || '').trim().slice(0, 32);
  const wantsHost = url.searchParams.get('host') === '1';
  if (!code || !name) return fail(ws, 'Falta el código de sala o tu gamertag');

  let room = rooms.get(code);
  if (!room) {
    room = { members: new Map(), host: null };
    rooms.set(code, room);
  }

  const old = room.members.get(name);
  if (old) old.terminate(); // reconexión del mismo jugador

  if (wantsHost) {
    if (room.host && room.host !== name && room.members.has(room.host)) {
      return fail(ws, 'Esta sala ya tiene anfitrión');
    }
    room.host = name;
  }

  room.members.set(name, ws);
  sendPlayers(room);

  ws.on('message', (data, isBinary) => {
    if (isBinary) {
      if (data.length < 2 || data.length > 2048) return;
      const nb = Buffer.from(name, 'utf8');
      const frame = Buffer.concat([Buffer.from([nb.length]), nb, data]);
      for (const [n, s] of room.members) {
        if (n !== name && s.readyState === 1 && s.bufferedAmount < 65536) {
          s.send(frame, { binary: true });
        }
      }
    } else if (name === room.host) {
      const text = data.toString();
      if (text.length > 6000) return;
      for (const [n, s] of room.members) {
        if (n !== name && s.readyState === 1) s.send(text);
      }
    }
  });

  ws.on('close', () => {
    if (room.members.get(name) !== ws) return;
    room.members.delete(name);
    if (room.host === name) room.host = null;
    if (room.members.size === 0) rooms.delete(code);
    else sendPlayers(room);
  });
});

setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) { ws.terminate(); continue; }
    ws.isAlive = false;
    try { ws.ping(); } catch (e) {}
  }
}, 30000);

const port = process.env.PORT || 8080;
server.listen(port, () => console.log('MC Voz relay escuchando en ' + port));
