#!/usr/bin/env python3
"""Does the streaming server get stuck while a torrent is downloaded as Kinostash does it on the phone? With real peers.

Usage: hang.py server.js <hash> <variant,variant,…> <rounds> <at once>
A variant: "phone" (the server's own window: 15 MB ahead in 45), "8of45", with "+3MB" for a speed limit of 3 MB a second.
Four parts are read for half a minute; every second the server's asked for something. No answer for ten seconds: stuck.
Then its own debugger tells where (see stuck.py). RESULT lines say how often.
"""
import collections, http.client, json, os, re, shutil, subprocess, sys, tempfile, threading, time, urllib.parse
from concurrent.futures import ThreadPoolExecutor
import stuck

server, HASH, variants, rounds, at_once = sys.argv[1], sys.argv[2], sys.argv[3].split(","), int(sys.argv[4]), int(sys.argv[5])
FAST = {"cacheSize": 0, "btMaxConnections": 200, "btHandshakeTimeout": 20000, "btRequestTimeout": 4000, "btDownloadSpeedSoftLimit": 4194304, "btDownloadSpeedHardLimit": 39321600, "btMinPeersForStable": 10}
TRACKERS = ["udp://tracker.opentrackr.org:1337/announce", "udp://open.demonii.com:1337/announce", "udp://open.stealth.si:80/announce", "udp://tracker.torrent.eu.org:451/announce", "udp://exodus.desync.com:6969/announce", "udp://explodie.org:6969/announce", "udp://tracker.dler.org:6969/announce"]
SOURCES = ["tracker:" + t for t in TRACKERS] + ["dht:" + HASH]
looking = threading.Lock(); looks = [0]


def run(variant):
    home = tempfile.mkdtemp(); log = open(home + "/log", "wb")
    p = subprocess.Popen(["node", server], env={**os.environ, "APP_PATH": home, "NO_CORS": "1", "NO_HTTPS_SERVER": "1", "CASTING_DISABLED": "1"}, cwd=home, stdout=log, stderr=subprocess.STDOUT); lines = []; stop = threading.Event()
    try:
        port = None; end = time.time() + 60
        while not port and time.time() < end:
            time.sleep(0.3)
            for l in open(home + "/log", errors="replace"):
                if "started at http://127.0.0.1:" in l: port = int(l.split("127.0.0.1:")[1].split()[0].strip("/"))
        def ask(method, path, body=None, timeout=90):
            c = http.client.HTTPConnection("127.0.0.1", port, timeout=timeout); c.request(method, path, json.dumps(body) if body is not None else None, {"Content-Type": "application/json"}); r = c.getresponse().read(); c.close(); return json.loads(r) if r else None
        limit = re.search(r"\+(\d+)MB", variant); cap = int(limit[1]) << 20 if limit else None
        ask("POST", "/settings", {**FAST, **({"btDownloadSpeedSoftLimit": cap, "btDownloadSpeedHardLimit": cap} if cap else {})})
        window = re.search(r"(\d+)of(\d+)", variant); options = {"circularBuffer": {"type": "memory", "size": int(window[2]) << 20}, "buffer": int(window[1]) << 20} if window else {}
        made = ask("POST", f"/{HASH}/create", {"torrent": {"infoHash": HASH}, "peerSearch": {"sources": SOURCES, "min": 40, "max": 200}, "guessFileIdx": {}, **options})
        files = made["files"]; idx = max(range(len(files)), key=lambda i: files[i]["length"]); size = files[idx]["length"]; quarter = size // 4; got = [0] * 4
        path = f"/{HASH}/{idx}?download=1&" + "&".join("tr=" + urllib.parse.quote(s, safe="") for s in SOURCES); t0 = time.time(); rate = (cap or 10e6) / 4
        def part(i):
            at = i * quarter
            while not stop.is_set():
                c = http.client.HTTPConnection("127.0.0.1", port, timeout=60)
                try:
                    c.request("GET", path, headers={"Range": f"bytes={at}-{(i + 1) * quarter - 1}"}); r = c.getresponse()
                    while not stop.is_set():
                        x = r.read(1 << 16)
                        if not x: return
                        at += len(x); got[i] += len(x); ahead = got[i] / rate - (time.time() - t0)
                        if ahead > 0: time.sleep(min(ahead, 5))
                except Exception: time.sleep(0.5)
                finally: c.close()
        for i in range(4): threading.Thread(target=part, args=(i,), daemon=True).start()
        hung = None
        while time.time() - t0 < 30 and not hung:
            time.sleep(1); asked = time.time()
            try: ask("GET", "/settings", timeout=10)
            except Exception as e: hung = asked - t0; lines.append(f"no answer ({type(e).__name__}) from second {hung:.1f} on, {sum(got) >> 20} MB there")
        if hung is not None:
            with looking:
                if looks[0] < 6: looks[0] += 1; lines += stuck.where(p.pid)
            lines += ["its last words: " + l[:200] for l in open(home + "/log", errors="replace").read().replace("Debugger", "\nDebugger").split("\n") if "GET /" not in l][-6:]
        full = open(home + "/log", errors="replace").read().count("circular buf is full")
        return variant, "stuck" if hung is not None else "fine", sum(got) / 1e6 / (time.time() - t0), full, lines
    except Exception as e: return variant, "failed", 0, 0, [f"{type(e).__name__} {e}"]
    finally: stop.set(); p.kill(); p.wait(); shutil.rmtree(home, ignore_errors=True)


count = collections.defaultdict(collections.Counter); rate = collections.defaultdict(list)
with ThreadPoolExecutor(at_once) as pool:
    for v, how, speed, full, lines in pool.map(run, variants * rounds):
        count[v][how] += 1; rate[v].append(round(speed, 1)); print(f"{v:14} {how}, {speed:.1f} MB/s, no room {full} times", flush=True)
        for l in lines: print("      " + l, flush=True)
for v in variants: print(f"RESULT {v:14} {dict(count[v])}; MB/s: {sorted(rate[v])}", flush=True)
