// Cloudflare Worker + Durable Object (one object per group). Free tier is plenty for a few groups.
import { Room, GROUP_ID } from "./room.js";

export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const m = url.pathname.match(/^\/g\/([^/]+)$/);
    if (url.pathname === "/" ) return new Response("Kinostash relay\n");
    if (!m || !GROUP_ID.test(m[1])) return new Response("not found", { status: 404 });
    const stub = env.ROOMS.get(env.ROOMS.idFromName(m[1]));
    return stub.fetch(req);
  },
};

const EXPIRE_MS = 120 * 24 * 3600 * 1000; // groups nobody touches for 120 days are deleted

export class GroupRoom {
  constructor(ctx) {
    this.ctx = ctx;
    const storage = {
      get: async () => strip(await ctx.storage.list({ prefix: "i/" })),
      put: async (k, v) => { await ctx.storage.put("i/" + k, v); await this.touch(); },
      del: async (k) => { await ctx.storage.delete("i/" + k); await this.touch(); },
    };
    this.room = new Room(storage, () => ctx.getWebSockets(), (ws, s) => ws.send(s));
  }

  async touch() { await this.ctx.storage.setAlarm(Date.now() + EXPIRE_MS); }
  async alarm() { await this.ctx.storage.deleteAll(); }

  async fetch(req) {
    if (req.headers.get("Upgrade") !== "websocket") {
      const items = await this.room.storage.get();
      return Response.json({ t: Date.now(), items });
    }
    const [client, server] = Object.values(new WebSocketPair());
    this.ctx.acceptWebSocket(server); // hibernation API: no cost while idle
    await this.room.hello(server);
    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, msg) { await this.room.onMessage(ws, typeof msg === "string" ? msg : ""); }
  async webSocketClose(ws) { try { ws.close(); } catch (_) {} }
}

function strip(map) {
  const out = {};
  for (const [k, v] of map) out[k.slice(2)] = v;
  return out;
}
