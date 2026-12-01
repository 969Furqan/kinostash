// Kinostash relay: one "room" per group. It stores the group's state as opaque key/value items and
// passes messages between connected members. Everything is end-to-end encrypted by the apps with
// the group key (which never reaches the relay), so the relay only ever sees ciphertext.
//
// Protocol (JSON text frames):
//   client -> relay  {op:"put", key, val} | {op:"del", key} | {op:"msg", val} | {op:"ping"}
//   relay -> client  {op:"hello", t, items:{key:val}} on connect, then
//                    {op:"put", key, val, t} | {op:"del", key, t} | {op:"msg", val, t} | {op:"pong", t}
// `t` is the relay's clock (ms), which apps use to agree on time during watch parties.

export const LIMITS = { keys: 2000, keyLen: 120, val: 64 * 1024, msg: 16 * 1024, perSecond: 30 };
export const GROUP_ID = /^[A-Za-z0-9_-]{16,64}$/;
const KEY = /^[A-Za-z0-9:_.-]{1,120}$/;

/**
 * storage: { get(): Promise<Object>, put(key,val), del(key) } (all async)
 * peers:   () => iterable of sockets; send(socket, string)
 */
export class Room {
  constructor(storage, peers, send) {
    this.storage = storage; this.peers = peers; this.send = send;
    this.rate = new WeakMap();
  }

  async hello(socket) {
    this.send(socket, JSON.stringify({ op: "hello", t: Date.now(), items: await this.storage.get() }));
  }

  broadcast(obj, except) {
    const s = JSON.stringify(obj);
    for (const p of this.peers()) if (p !== except) { try { this.send(p, s); } catch (_) {} }
  }

  allow(socket) {
    const now = Date.now();
    const r = this.rate.get(socket) || { at: now, n: 0 };
    if (now - r.at > 1000) { r.at = now; r.n = 0; }
    r.n++; this.rate.set(socket, r);
    return r.n <= LIMITS.perSecond;
  }

  async onMessage(socket, text) {
    if (typeof text !== "string" || text.length > LIMITS.val + 512) return;
    let m; try { m = JSON.parse(text); } catch (_) { return; }
    const t = Date.now();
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
