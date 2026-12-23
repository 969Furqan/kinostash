// A friend to watch with, for the check on a real Android: joins the group, comes into its watch party and plays along
// the way a perfect player would (no picture, only where it would be). Does what it's told over HTTP:
//   /join?group=…&password=…   /state   /play   /pause   /jump?to=<ms>   /stall?ms=<ms>   /leave
// Speaks what the app speaks (Groups.kt, PartySession.kt, relay/src/room.js).
// Usage: node friend.mjs <relay address> <port to listen on>, from the project's folder (it borrows relay/node_modules).
import crypto from "node:crypto";
import http from "node:http";
import { createRequire } from "node:module";
import path from "node:path";
const { WebSocket } = createRequire(path.resolve("relay") + "/")("ws");

const [relay, port] = [process.argv[2], Number(process.argv[3])];
const ME = "friend" + crypto.randomBytes(5).toString("hex"), NAME = "Ben";
const b64 = (b) => Buffer.from(b).toString("base64url");
let ws, key, clock = 0, party = null, items = {}, visit = null; // visit: what it does in the party it's in

function derive(handle, password) {
  const out = crypto.pbkdf2Sync(password, "kinostash:" + handle, 120_000, 64, "sha256");
  return { id: b64(crypto.createHash("sha256").update("kinostash-group:" + handle).digest()).slice(0, 24), key: out.subarray(0, 32), token: b64(out.subarray(32)) };
}
function lock(o) {
  const iv = crypto.randomBytes(12), c = crypto.createCipheriv("aes-256-gcm", key, iv);
  return b64(Buffer.concat([iv, c.update(JSON.stringify(o)), c.final(), c.getAuthTag()]));
}
function unlock(s) {
  try {
    const b = Buffer.from(s, "base64url"), d = crypto.createDecipheriv("aes-256-gcm", key, b.subarray(0, 12));
    d.setAuthTag(b.subarray(-16));
    return JSON.parse(Buffer.concat([d.update(b.subarray(12, -16)), d.final()]).toString());
  } catch { return null; }
}
const now = () => Date.now() + clock;
const put = (k, o) => ws.send(JSON.stringify({ op: "put", key: k, val: lock(o) }));
const say = (type, more = {}) => ws.send(JSON.stringify({ op: "msg", val: lock({ ...more, type, from: ME, name: NAME, party: party?.id }) }));
/** Where the party is at this moment. */
const place = (p = party) => (!p ? null : p.playing && now() >= p.at ? p.pos + (now() - p.at) * p.rate : p.pos);

function know(p) {
  party = p;
  if (!p) { visit = null; return; }
  if (visit?.id === p.id) return;
  visit = { id: p.id, ready: false, stuckUntil: 0, stuck: false };
  say("join"); say("here", { buf: false });
}
setInterval(() => {
  if (!party || !visit) return;
  if (party.lobby && !visit.ready) { visit.ready = true; say("ready", { on: true }); }
  const stuck = Date.now() < visit.stuckUntil;
  if (stuck !== visit.stuck) { visit.stuck = stuck; say("buffer", { on: stuck }); }
}, 200);
setInterval(() => { if (party && visit) say("here", { buf: visit.stuck }); }, 10_000);

let acts = 0;
function act(change) { put("party", { ...party, pos: Math.round(place()), at: Math.round(now()), hold: undefined, rev: (party.rev || 0) + 1, auto: false, act: `${ME} ${++acts}`, ...change }); }

function join(group, password) {
  const d = derive(group, password); key = d.key;
  ws = new WebSocket(relay.replace(/^http/, "ws") + "/g/" + d.id);
  return new Promise((ok, no) => {
    ws.on("open", () => ws.send(JSON.stringify({ op: "auth", token: d.token })));
    ws.on("error", no); ws.on("close", () => no(new Error("closed")));
    ws.on("message", (text) => {
      const m = JSON.parse(text); if (m.t) clock = m.t - Date.now();
      if (m.op === "denied") return no(new Error("wrong password"));
      if (m.op === "hello") {
        items = Object.fromEntries(Object.entries(m.items).map(([k, v]) => [k, unlock(v)]));
        put("m:" + ME, { name: NAME, seen: now(), device: "check" }); know(items.party || null); ok();
      }
      if (m.op === "put") { items[m.key] = unlock(m.val); if (m.key === "party") know(items.party); }
      if (m.op === "del") { delete items[m.key]; if (m.key === "party") know(null); }
      if (m.op === "msg") { const e = unlock(m.val); if (e?.type === "join") say("here", { buf: !!visit?.stuck }); }
    });
  });
}

http.createServer(async (req, res) => {
  const u = new URL(req.url, "http://x"), q = (n) => u.searchParams.get(n);
  try {
    if (u.pathname === "/join") await join(q("group"), q("password"));
    if (u.pathname === "/play") act({ playing: true });
    if (u.pathname === "/pause") act({ playing: false });
    if (u.pathname === "/jump") act({ pos: Number(q("to")) });
    if (u.pathname === "/stall") visit.stuckUntil = Date.now() + Number(q("ms"));
    if (u.pathname === "/leave") { say("leave"); visit = { id: party?.id }; }
    const members = Object.keys(items).filter((k) => k.startsWith("m:")).length;
    res.end(JSON.stringify({ members, party: party && { title: party.title, host: party.hostName, mine: party.host === ME, playing: party.playing, lobby: !!party.lobby, hold: party.hold || null, at: place() / 1000, rev: party.rev, stream: !!party.stream } }));
  } catch (e) { res.statusCode = 500; res.end(String(e)); }
}).listen(port, () => console.log("friend on :" + port));
