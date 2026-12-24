#!/usr/bin/env python3
"""Where a Node program is stuck: its processor use, and the calls it's in (through its own debugger, which a signal switches on).

Usage: stuck.py <process id>, or from another script: where(pid) -> a list of lines."""
import base64, json, os, signal, socket, struct, sys, time, urllib.request

LOOK = """JSON.stringify((()=>{const o={};const t=(k,f)=>{try{o[k]=f()}catch(e){}};
t('i',()=>i);t('j',()=>j);t('wire',()=>({finished:wire._finished,choking:wire.peerChoking,requests:wire.requests.length,at:wires.indexOf(wire),downloaded:wire.downloaded}));t('wires',()=>wires.length);
t('max',()=>maxRequests);t('index',()=>index);t('selection',()=>engine.selection.slice(0,8).map(s=>[s.from,s.offset,s.to,s.selectTo,s.readFrom]).concat([engine.selection.length]));
t('gone',()=>wires.filter(w=>w._finished).length);t('piece',()=>[pieces[index].reservations,pieces[index].parts,pieces[index].cancellations&&pieces[index].cancellations.length]);return o})())"""


class Socket:
    def __init__(self, url):
        host, path = url.split("://")[1].split("/", 1); h, p = host.split(":"); self.s = socket.create_connection((h, int(p)), timeout=20); self.rest = b""; self.n = 0; self.events = []
        self.s.sendall(f"GET /{path} HTTP/1.1\r\nHost: {host}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {base64.b64encode(os.urandom(16)).decode()}\r\nSec-WebSocket-Version: 13\r\n\r\n".encode())
        while b"\r\n\r\n" not in self.rest: self.rest += self.s.recv(4096)
        self.rest = self.rest.split(b"\r\n\r\n", 1)[1]

    def take(self, n):
        while len(self.rest) < n:
            x = self.s.recv(1 << 16)
            if not x: raise EOFError
            self.rest += x
        r, self.rest = self.rest[:n], self.rest[n:]; return r

    def next(self):
        out = b""
        while True:
            a, b = self.take(2); n = b & 127
            if n == 126: n = struct.unpack(">H", self.take(2))[0]
            elif n == 127: n = struct.unpack(">Q", self.take(8))[0]
            out += self.take(n)
            if a & 128: return json.loads(out)

    def ask(self, method, **params):
        self.n += 1; d = json.dumps({"id": self.n, "method": method, "params": params}).encode(); m = os.urandom(4)
        head = bytes([129]) + (bytes([128 | len(d)]) if len(d) < 126 else bytes([254]) + struct.pack(">H", len(d))); self.s.sendall(head + m + bytes(c ^ m[i % 4] for i, c in enumerate(d)))
        while True:
            r = self.next()
            if r.get("id") == self.n: return r.get("result", r)
            if r.get("method") == "Debugger.paused": self.events.append(r["params"])

    def wait(self, seconds):
        self.s.settimeout(seconds)
        while not self.events:
            r = self.next()
            if r.get("method") == "Debugger.paused": self.events.append(r["params"])
        return self.events.pop(0)


def busy(pid, seconds=2):
    f = lambda: sum(int(x) for x in open(f"/proc/{pid}/stat").read().rsplit(")", 1)[1].split()[11:13]); a = f(); time.sleep(seconds); return (f() - a) / seconds


def inside(times=3, port=9229):
    """What its debugger says, once that's on: the calls it's in, and what's in them."""
    out = []
    try:
        s = Socket(json.load(urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=10))[0]["webSocketDebuggerUrl"].replace("localhost", "127.0.0.1")); s.ask("Debugger.enable")
        for n in range(times):
            s.ask("Debugger.pause"); p = s.wait(20)
            out.append(f"look {n + 1}: " + " < ".join(f"{f['functionName'] or '?'}:{f['location']['lineNumber'] + 1}:{f['location'].get('columnNumber', 0)}" for f in p["callFrames"][:9]))
            for f in p["callFrames"][:3]:
                v = s.ask("Debugger.evaluateOnCallFrame", callFrameId=f["callFrameId"], expression=LOOK, returnByValue=True).get("result", {}).get("value")
                if v and v != "{}": out.append(f"   in {f['functionName'] or '?'}: {v[:700]}")
            s.ask("Debugger.resume"); time.sleep(0.4)
    except Exception as e: out.append(f"no look inside: {type(e).__name__} {e}")
    return out


def where(pid, times=3, port=9229):
    out = [f"process {pid}: {busy(pid):.0f}% of a core, state {open(f'/proc/{pid}/stat').read().rsplit(')', 1)[1].split()[0]}, waits in {open(f'/proc/{pid}/wchan').read() or '-'}"]
    os.kill(pid, signal.SIGUSR1); time.sleep(1.5)
    return out + inside(times, port)


if __name__ == "__main__": print("\n".join(where(int(sys.argv[1]))))
