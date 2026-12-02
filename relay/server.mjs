// Self-hosted relay (same protocol as the Cloudflare one): `npm install && node server.mjs`.
// PORT (default 8787) and DATA_DIR (default ./data) can be set in the environment.
import http from "node:http";
import fs from "node:fs";
import path from "node:path";
import { WebSocketServer } from "ws";
import { Room, GROUP_ID } from "./src/room.js";

const PORT = Number(process.env.PORT || 8787);
const DATA = process.env.DATA_DIR || "./data";
fs.mkdirSync(DATA, { recursive: true });
const rooms = new Map();

function room(id) {
  if (rooms.has(id)) return rooms.get(id);
  const file = path.join(DATA, id + ".json");
  let data = { items: {}, auth: null };
  try { data = JSON.parse(fs.readFileSync(file, "utf8")); if (!data.items) data = { items: data, auth: null }; } catch (_) {}
  const items = data.items;
  const save = () => fs.writeFileSync(file + ".tmp", JSON.stringify(data)) || fs.renameSync(file + ".tmp", file);
  const sockets = new Set();
  const r = new Room(
    {
      get: async () => ({ ...items }), put: async (k, v) => { items[k] = v; save(); }, del: async (k) => { delete items[k]; save(); },
      getAuth: async () => data.auth, setAuth: async (h) => { data.auth = h; save(); },
    },
    () => sockets, (ws, s) => ws.send(s),
  );
  r.sockets = sockets;
  rooms.set(id, r);
  return r;
}

const server = http.createServer(async (req, res) => {
  const m = req.url.split("?")[0].match(/^\/g\/([^/]+)$/);
  if (req.url === "/") { res.end("Kinostash relay\n"); return; }
  if (!m || !GROUP_ID.test(m[1])) { res.statusCode = 404; res.end("not found"); return; }
  const r = room(m[1]);
  if (!(await r.storage.getAuth())) { res.statusCode = 404; res.end('{"exists":false}'); return; }
  if (!(await r.checkToken((req.headers.authorization || "").replace(/^Bearer /, ""), false))) { res.statusCode = 401; res.end("unauthorized"); return; }
  res.setHeader("content-type", "application/json");
  res.end(JSON.stringify({ t: Date.now(), items: await r.storage.get() }));
});
const wss = new WebSocketServer({ noServer: true, maxPayload: 70 * 1024 });
server.on("upgrade", (req, socket, head) => {
  const m = req.url.split("?")[0].match(/^\/g\/([^/]+)$/);
  if (!m || !GROUP_ID.test(m[1])) return socket.destroy();
  wss.handleUpgrade(req, socket, head, async (ws) => {
    const r = room(m[1]);
    r.sockets.add(ws);
    ws.on("close", () => r.sockets.delete(ws));
    ws.on("error", () => { r.sockets.delete(ws); ws.terminate(); }); // e.g. oversized frame: drop that client only
    ws.on("message", (data) => r.onMessage(ws, data.toString()));
  });
});
server.listen(PORT, () => console.log(`Kinostash relay on :${PORT}`));
