#!/usr/bin/env python3
"""How a player gets on with a real torrent: Stremio's streaming server as Kinostash runs it, real peers, free things.

Usage: swarm.py server.js <torrent address or magnet hash> <variant,variant,…> <times> [open]  (open: only how it's opened)
It opens the "film" as players do (its start, its end, the place it goes on at), plays for a while and jumps. Per step: seconds
to the first byte, and the longest wait after that. A variant: "memory" (as on the phone and the TV), "disk" (as on Windows),
with "+keep" for one connection that's kept open meanwhile, "+8of45" for a look-ahead of 8 MB in a window of 45 (as Kinostash
asks for on the phone), "+330of512" for one like that in a computer's memory. At last it downloads for half a minute, in four
parts, onto something that takes 10 MB a second: what's got of that, and how often the server ran out of room.
"""
import hashlib, http.client, json, os, re, shutil, socket, statistics, subprocess, sys, tempfile, threading, time, urllib.parse, urllib.request

server, what, variants, times, only_open = sys.argv[1], sys.argv[2], sys.argv[3].split(","), int(sys.argv[4]), "open" in sys.argv[5:]
FAST = {"btMaxConnections": 200, "btHandshakeTimeout": 20000, "btRequestTimeout": 4000, "btDownloadSpeedSoftLimit": 4194304, "btDownloadSpeedHardLimit": 39321600, "btMinPeersForStable": 10}
TRACKERS = ["udp://tracker.opentrackr.org:1337/announce", "udp://open.demonii.com:1337/announce", "udp://open.stealth.si:80/announce", "udp://tracker.torrent.eu.org:451/announce", "udp://exodus.desync.com:6969/announce", "udp://explodie.org:6969/announce", "udp://tracker.dler.org:6969/announce"]


def info_hash(t):
    """The hash of a .torrent file, and its trackers."""
    at = [0]; span = {}
    def read(key=None):
        i = at[0]; c = t[i:i + 1]
        if c == b"i": e = t.index(b"e", i); at[0] = e + 1; return int(t[i + 1:e])
        if c == b"l":
            at[0] += 1; out = []
            while t[at[0]:at[0] + 1] != b"e": out.append(read())
            at[0] += 1; return out
        if c == b"d":
            at[0] += 1; out = {}
            while t[at[0]:at[0] + 1] != b"e":
                k = read(); s = at[0]; out[k] = read(k)
                if k == b"info" and b"info" not in span: span[b"info"] = (s, at[0])
            at[0] += 1; return out
        e = t.index(b":", i); n = int(t[i:e]); at[0] = e + 1 + n; return t[e + 1:at[0]]
    d = read(); a, b = span[b"info"]
    return hashlib.sha1(t[a:b]).hexdigest(), [x.decode() for l in d.get(b"announce-list", [[d.get(b"announce", b"")]]) for x in l if x]


if len(what) == 40 and "/" not in what: HASH, own = what, []
else: HASH, own = info_hash(urllib.request.urlopen(urllib.request.Request(what, headers={"User-Agent": "curl/8"}), timeout=60).read())
SOURCES = ["tracker:" + t for t in dict.fromkeys(own + TRACKERS)] + ["dht:" + HASH]


def run(variant):
    home = tempfile.mkdtemp(); log = open(home + "/log", "wb")
    p = subprocess.Popen(["node", server], env={**os.environ, "APP_PATH": home, "NO_CORS": "1", "NO_HTTPS_SERVER": "1", "CASTING_DISABLED": "1"}, cwd=home, stdout=log, stderr=subprocess.STDOUT); out = {}; keep = None
    try:
        port = None; end = time.time() + 60
        while not port and time.time() < end:
            time.sleep(0.3)
            for l in open(home + "/log", errors="replace"):
                if "started at http://127.0.0.1:" in l: port = int(l.split("127.0.0.1:")[1].split()[0].strip("/"))
        def ask(method, path, body=None, timeout=90):
            c = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout); c.request(method, path, json.dumps(body) if body is not None else None, {"Content-Type": "application/json"}); r = c.getresponse().read(); c.close(); return json.loads(r) if r else None
        ask("POST", "/settings", {**FAST, **({"cacheSize": 0} if "memory" in variant else {})})
        window = re.search(r"\+(\d+)of(\d+)", variant)
        options = {"circularBuffer": {"type": "memory", "size": int(window[2]) << 20}, "buffer": int(window[1]) << 20} if window else {}
        t0 = time.time(); made = ask("POST", f"/{HASH}/create", {"torrent": {"infoHash": HASH}, "peerSearch": {"sources": SOURCES, "min": 40, "max": 200}, "guessFileIdx": {}, **options})
        out["details"] = round(time.time() - t0, 1); files = made["files"]; idx = max(range(len(files)), key=lambda i: files[i]["length"]); size = files[idx]["length"]
        path = f"/{HASH}/{idx}?" + "&".join("tr=" + urllib.parse.quote(s, safe="") for s in SOURCES)
        if "+keep" in variant:
            keep = socket.create_connection(("127.0.0.1", port)); keep.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096); keep.sendall(f"GET {path} HTTP/1.1\r\nHost: x\r\nRange: bytes=0-\r\n\r\n".encode())
        def read(name, at, n, rate=None):
            c = http.client.HTTPConnection("127.0.0.1", port, timeout=60); s = time.time(); got = 0; first = None; worst = 0; last = s; bad = ""
            try:
                c.request("GET", path, headers={"Range": f"bytes={at}-"}); r = c.getresponse()
                while got < n:
                    x = r.read(min(1 << 16, n - got)); now = time.time()
                    if not x: bad = " ended"; break
                    if first is None: first = now - s
                    else: worst = max(worst, now - last)
                    got += len(x); ahead = got / rate - (time.time() - s) if rate else 0
                    if ahead > 0: time.sleep(ahead)
                    last = time.time()
            except Exception as e: bad = f" {type(e).__name__}"
            finally: c.close()
            out[name] = (round(first if first is not None else 99, 1), round(worst, 1)); out.setdefault("bad", []).append(name + bad) if bad else None
            return time.time() - s
        t0 = time.time(); read("start", 0, 300 << 10); read("end", size - (400 << 10), 400 << 10); mid = int(size * 0.4); read("there", mid, 2 << 20); out["opened"] = round(time.time() - t0, 1)
        if only_open: read("plays", mid + (2 << 20), 12 << 20, 2.5e6); return out
        read("plays", mid + (2 << 20), 40 << 20, 2.5e6)
        t0 = time.time()
        for i, share in enumerate((0.6, 0.2, 0.8)): read(f"jump{i + 1}", int(size * share), 5 << 20)
        out["jumps"] = round(time.time() - t0, 1)
        # The download: four parts at once, 10 MB a second together.
        got = [0] * 4; errors = []; quarter = size // 4; t0 = time.time(); worst = [0.0] * 4; total = 10e6
        def part(i):
            at = i * quarter; last = time.time()
            while time.time() - t0 < 30:
                c = http.client.HTTPConnection("127.0.0.1", port, timeout=40)
                try:
                    c.request("GET", path + "&download=1", headers={"Range": f"bytes={at}-{(i + 1) * quarter - 1}"}); r = c.getresponse()
                    while time.time() - t0 < 30:
                        x = r.read(1 << 16); now = time.time()
                        if not x: return
                        worst[i] = max(worst[i], now - last); at += len(x); got[i] += len(x); ahead = got[i] / (total / 4) - (now - t0)
                        if ahead > 0: time.sleep(ahead)
                        last = time.time()
                except Exception as e: errors.append(type(e).__name__)
                finally: c.close()
        ts = [threading.Thread(target=part, args=(i,)) for i in range(4)]; [t.start() for t in ts]; [t.join() for t in ts]
        out["download"] = round(sum(got) / (time.time() - t0) / 1e6, 1); out["stood still"] = round(max(worst), 1); out["full"] = open(home + "/log", errors="replace").read().count("circular buf is full"); out["errors"] = len(errors)
        s = ask("GET", f"/{HASH}/{idx}/stats.json", timeout=10) or {}; out["peers"] = s.get("peers"); out["open"] = s.get("unchoked"); out["MB"] = (s.get("downloaded") or 0) >> 20
    except Exception as e: out["failed"] = f"{type(e).__name__} {e}"
    finally:
        if keep: keep.close()
        p.kill(); p.wait(); shutil.rmtree(home, ignore_errors=True)
    return out


all = {v: [] for v in variants}
for n in range(times):
    for v in (variants if n % 2 == 0 else variants[::-1]):
        o = run(v); all[v].append(o); print(f"{v:14} {json.dumps(o)}", flush=True); time.sleep(5)
print("RESULT " + what.rsplit("/", 1)[-1][:60])
for v, l in all.items():
    if only_open:
        o = sorted(o["opened"] for o in l if "opened" in o); w = sorted(o["plays"][1] for o in l if "plays" in o); d = sorted(o["details"] for o in l if "details" in o)
        print(f"RESULT {v:14} {len(o)}/{len(l)} runs: opened in {statistics.median(o) if o else -1:.1f} s, {sum(o) / max(1, len(o)):.1f} on average {o}; details after {d}; longest waits {w}", flush=True); continue
    ok = [o for o in l if "jumps" in o]; mid = lambda k: statistics.median(o[k] for o in ok) if ok else -1
    waits = sorted(o["plays"][1] for o in ok); ends = sorted(o["end"][0] for o in ok); jumps = sorted(o[f"jump{i}"][0] for o in ok for i in (1, 2, 3))
    print(f"RESULT {v:14} {len(ok)}/{len(l)} runs: opened in {mid('opened')} s ({sorted(o['opened'] for o in ok)}); its end after {ends}; longest waits while playing {waits}; first byte after a jump {jumps}; {mid('peers')} peers; download {sorted(o.get('download', -1) for o in ok)} MB/s, stood still for {sorted(o.get('stood still', -1) for o in ok)} s, full {[o.get('full') for o in ok]}", flush=True)
