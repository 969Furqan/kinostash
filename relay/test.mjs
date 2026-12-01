// End-to-end test of the relay protocol against the self-hosted server.
import { spawn } from "node:child_process";
import fs from "node:fs";
import WebSocket from "ws";
import assert from "node:assert/strict";

const PORT = 18787;
const dir = fs.mkdtempSync("/tmp/ksrelay-");
const srv = spawn(process.execPath, ["server.mjs"], { env: { ...process.env, PORT: String(PORT), DATA_DIR: dir }, stdio: "inherit" });
await new Promise((r) => setTimeout(r, 600));
const G = "testgroup_0123456789abcd";
const open = () => new Promise((res) => {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/g/${G}`);
  const inbox = [];
  ws.on("message", (d) => inbox.push(JSON.parse(d.toString())));
  ws.on("open", () => res({ ws, inbox }));
});
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
try {
  const a = await open(); const b = await open();
  await wait(200);
  assert.equal(a.inbox[0].op, "hello"); assert.deepEqual(a.inbox[0].items, {});
  a.ws.send(JSON.stringify({ op: "put", key: "meta", val: "CIPHERTEXT1" }));
  a.ws.send(JSON.stringify({ op: "msg", val: "chat-ciphertext" }));
  await wait(300);
  assert.ok(b.inbox.some((m) => m.op === "put" && m.key === "meta" && m.val === "CIPHERTEXT1" && m.t > 0));
  assert.ok(b.inbox.some((m) => m.op === "msg" && m.val === "chat-ciphertext"));
  assert.ok(!a.inbox.some((m) => m.op === "msg"), "sender doesn't get its own message back");
  a.ws.send(JSON.stringify({ op: "put", key: "bad key!", val: "x" }));
  const big = await open(); big.ws.on("error", () => {});
  big.ws.send(JSON.stringify({ op: "put", key: "big", val: "x".repeat(70 * 1024) }));
  await wait(200);
  const c = await open(); await wait(200);
  assert.deepEqual(c.inbox[0].items, { meta: "CIPHERTEXT1" }, "late joiners get the stored state; invalid puts were ignored");
  b.ws.send(JSON.stringify({ op: "del", key: "meta" })); await wait(200);
  const snap = await (await fetch(`http://127.0.0.1:${PORT}/g/${G}`)).json();
  assert.deepEqual(snap.items, {}, "HTTP snapshot reflects deletes");
  const bad = await fetch(`http://127.0.0.1:${PORT}/g/x`); assert.equal(bad.status, 404);
  console.log("relay tests passed");
  assert.equal(a.ws.readyState, WebSocket.OPEN, "others stay connected after an oversized message");
  [a, b, c].forEach((x) => x.ws.close());
} finally { srv.kill(); fs.rmSync(dir, { recursive: true, force: true }); }
