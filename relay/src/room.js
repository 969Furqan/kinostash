// Kinostash relay: one "room" per group. It stores the group's state as opaque key/value items and
// passes messages between connected members. Everything is end-to-end encrypted by the apps with
// the group key (which never reaches the relay), so the relay only ever sees ciphertext.
//
// Access: the first frame must be {op:"auth", token}. The token is derived from the group's password
// (separately from the encryption key, so the relay still can't read anything). The first token a
// group ever sees claims it; after that only the same token gets in. Wrong tokens get {op:"denied"}.
//
// Protocol (JSON text frames):
//   client -> relay  {op:"auth", token} first, then
//                    {op:"put", key, val} | {op:"del", key} | {op:"msg", val} | {op:"ping"}
//   relay -> client  {op:"hello", t, items:{key:val}} after auth, then
//                    {op:"put", key, val, t} | {op:"del", key, t} | {op:"msg", val, t} | {op:"pong", t}
// `t` is the relay's clock (ms), which apps use to agree on time during watch parties.

export const LIMITS = { keys: 2000, keyLen: 120, val: 64 * 1024, msg: 16 * 1024, perSecond: 30, authFailsPerMinute: 10 };
export const GROUP_ID = /^[A-Za-z0-9_-]{16,64}$/;
const KEY = /^[A-Za-z0-9:_.-]{1,120}$/;

export async function sha256(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/**
 * storage: { get(): Promise<Object>, put(key,val), del(key), getAuth(), setAuth(hash) } (all async)
 * peers:   () => iterable of sockets; send(socket, string)
 * authed:  { has(socket), add(socket) } — which sockets passed auth
 */
export class Room {
  constructor(storage, peers, send, authed) {
    this.storage = storage; this.peers = peers; this.send = send;
    this.authed = authed || new WeakSet();
    this.rate = new WeakMap();
    this.fails = [];
  }

  async hello(socket) {
    this.send(socket, JSON.stringify({ op: "hello", t: Date.now(), items: await this.storage.get() }));
  }

  /** True if [token] is this group's (claims the group when it has no password yet and [claim]). */
  async checkToken(token, claim) {
    if (typeof token !== "string" || token.length < 16 || token.length > 200) return false;
    const now = Date.now();
    this.fails = this.fails.filter((t) => now - t < 60_000);
    if (this.fails.length >= LIMITS.authFailsPerMinute) return false;
    const hash = await sha256(token);
    const stored = await this.storage.getAuth();
    if (!stored) { if (claim) { await this.storage.setAuth(hash); return true; } return false; }
    if (stored === hash) return true;
    this.fails.push(now);
    return false;
  }

  broadcast(obj, except) {
    const s = JSON.stringify(obj);
    for (const p of this.peers()) if (p !== except && this.authed.has(p)) { try { this.send(p, s); } catch (_) {} }
  }

  allow(socket) {
    const now = Date.now();
    const r = this.rate.get(socket) || { at: now, n: 0 };
    if (now - r.at > 1000) { r.at = now; r.n = 0; }
    r.n++; this.rate.set(socket, r);
    return r.n <= LIMITS.perSecond;
  }

  /** Messages from one socket are handled strictly in order (auth must finish before the rest). */
  onMessage(socket, text) {
    this.queues = this.queues || new WeakMap();
    const next = (this.queues.get(socket) || Promise.resolve()).then(() => this.handle(socket, text)).catch(() => {});
    this.queues.set(socket, next);
    return next;
  }

  async handle(socket, text) {
    if (typeof text !== "string" || text.length > LIMITS.val + 512) return;
    let m; try { m = JSON.parse(text); } catch (_) { return; }
    const t = Date.now();
    if (!this.authed.has(socket)) {
      if (m.op !== "auth") return;
      if (await this.checkToken(m.token, true)) { this.authed.add(socket); return this.hello(socket); }
      return this.send(socket, JSON.stringify({ op: "denied", t }));
    }
    if (m.op === "ping") return this.send(socket, JSON.stringify({ op: "pong", t }));
    if (!this.allow(socket)) return;
    if (m.op === "msg") {
      if (typeof m.val !== "string" || m.val.length > LIMITS.msg) return;
      return this.broadcast({ op: "msg", val: m.val, t }, socket);
    }
    if (typeof m.key !== "string" || !KEY.test(m.key)) return;
    if (m.op === "put") {
      if (typeof m.val !== "string" || m.val.length > LIMITS.val) return;
      const items = await this.storage.get();
      if (!(m.key in items) && Object.keys(items).length >= LIMITS.keys) return;
      await this.storage.put(m.key, m.val);
      return this.broadcast({ op: "put", key: m.key, val: m.val, t });
    }
    if (m.op === "del") {
      await this.storage.del(m.key);
      return this.broadcast({ op: "del", key: m.key, t });
    }
  }
}
