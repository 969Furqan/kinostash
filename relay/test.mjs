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
const TOKEN = "token-for-the-test-group-0123456789";
const open = (token = TOKEN) => new Promise((res) => {
  const ws = new WebSocket(`ws://127.0.0.1:${PORT}/g/${G}`);
  const inbox = [];
  ws.on("message", (d) => inbox.push(JSON.parse(d.toString())));
  ws.on("open", () => { ws.send(JSON.stringify({ op: "auth", token })); res({ ws, inbox }); });
});
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
try {
  // Messages sent right behind the auth frame must not be lost while it's checked.
  const quick = await open(); quick.ws.send(JSON.stringify({ op: "put", key: "early", val: "E" })); await wait(300);
  quick.ws.send(JSON.stringify({ op: "del", key: "early" })); await wait(100);
  assert.ok(quick.inbox.some((m) => m.op === "put" && m.key === "early"), "a put right after auth is applied");
  quick.ws.close();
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
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/g/unclaimed_group_0123456`)).status, 404, "unknown groups are 404");
  const big = await open(); big.ws.on("error", () => {});
  big.ws.send(JSON.stringify({ op: "put", key: "big", val: "x".repeat(70 * 1024) }));
  await wait(200);
  const c = await open(); await wait(200);
  assert.deepEqual(c.inbox[0].items, { meta: "CIPHERTEXT1" }, "late joiners get the stored state; invalid puts were ignored");
  b.ws.send(JSON.stringify({ op: "del", key: "meta" })); await wait(200);
  const intruder = await open("wrong-token-wrong-token-wrong"); await wait(200);
  assert.deepEqual(intruder.inbox, [{ op: "denied", t: intruder.inbox[0]?.t }], "a wrong password gets nothing");
  intruder.ws.send(JSON.stringify({ op: "put", key: "meta", val: "VANDAL" })); await wait(200);
  assert.ok(!c.inbox.some((m) => m.val === "VANDAL"), "and can't write");
  assert.equal((await fetch(`http://127.0.0.1:${PORT}/g/${G}`)).status, 401, "snapshot needs the token");
  const snap = await (await fetch(`http://127.0.0.1:${PORT}/g/${G}`, { headers: { Authorization: "Bearer " + TOKEN } })).json();
  assert.deepEqual(snap.items, {}, "HTTP snapshot reflects deletes");
  const bad = await fetch(`http://127.0.0.1:${PORT}/g/x`); assert.equal(bad.status, 404);
  console.log("relay tests passed");
  assert.equal(a.ws.readyState, WebSocket.OPEN, "others stay connected after an oversized message");
  [a, b, c].forEach((x) => x.ws.close());
} finally { srv.kill(); fs.rmSync(dir, { recursive: true, force: true }); }
