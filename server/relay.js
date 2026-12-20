// Tiny WebSocket relay for HLK Radar P2P ("Own server" option).
// It only passes small, already-encrypted messages between phones.
//
//   npm install ws
//   PORT=8080 node relay.js
//
// Put it behind HTTPS (e.g. Caddy or nginx) and use wss://your-host/ in the app.

const { WebSocketServer } = require("ws");
const port = Number(process.env.PORT || 8080);
const wss = new WebSocketServer({ port });
const topics = new Map(); // topic -> Set<socket>

function unsubscribeAll(ws) {
  for (const set of topics.values()) set.delete(ws);
}

wss.on("connection", (ws) => {
  ws.isAlive = true;
  ws.on("pong", () => (ws.isAlive = true));
  ws.on("message", (raw) => {
    let msg;
    try { msg = JSON.parse(raw.toString()); } catch { return; }
    if (msg.op === "sub" && Array.isArray(msg.topics)) {
      unsubscribeAll(ws);
      for (const t of msg.topics.slice(0, 50)) {
        if (typeof t !== "string" || t.length > 64) continue;
        if (!topics.has(t)) topics.set(t, new Set());
        topics.get(t).add(ws);
      }
    } else if (msg.op === "pub" && typeof msg.topic === "string" && typeof msg.body === "string") {
      if (msg.body.length > 16000) return;
      const out = JSON.stringify({ topic: msg.topic, body: msg.body });
      for (const peer of topics.get(msg.topic) || []) {
        if (peer !== ws && peer.readyState === 1) peer.send(out);
      }
    }
  });
  ws.on("close", () => unsubscribeAll(ws));
});

setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) { ws.terminate(); continue; }
    ws.isAlive = false;
    ws.ping();
  }
}, 30000);

console.log(`HLK Radar relay listening on :${port}`);
