#!/usr/bin/env python3
"""Uses Kinostash on a real Android (an emulator) the way people do, and checks what happens.

Serves a small addon with a film, as a link, as a torrent (shared by aria2c on this machine) and in
pieces (HLS, in the folder "pieces" beside the film), and a channel. Opens it, and then does what a
day does to a film: calls, headphone buttons, dark mode, leaving and coming back, Android closing the
app, no internet, a download with the app gone. Writes shots/*.png and shots/log.txt; lines starting
with CHECK are asserted. Usage: drive.py phone.apk film.mkv [tv.apk]
"""
import hashlib, http.server, json, os, re, shutil, subprocess, sys, threading, time, traceback, urllib.parse, urllib.request
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import xml.etree.ElementTree as ET

PORT = 8765
HOST = f"http://10.0.2.2:{PORT}"  # this machine, as the emulator sees it
PHONE, TV = "app.kinostash.android", "app.kinostash.tv"
FILM = os.path.abspath(sys.argv[2])
STYLED_FILM, MOVING_FILM = (os.path.join(os.path.dirname(FILM), n) for n in ("styled.mkv", "moving.mkv"))
os.makedirs("shots", exist_ok=True)
LOG = open("shots/log.txt", "w", buffering=1)
T0 = time.time()
failed = []


def log(*a):
    line = f"{time.time() - T0:7.1f}  " + " ".join(str(x) for x in a)
    print(line, flush=True)
    LOG.write(line + "\n")


# --- The addon and its film ------------------------------------------------------------------

asked = []  # (time, path, first byte)
speed = 0  # bytes a second for the film (0: as fast as it goes)

MANIFEST = {"id": "check.addon", "name": "Check addon", "version": "1.0.0", "description": "One film, for testing.",
            "resources": ["catalog", {"name": "meta", "types": ["movie", "series"], "idPrefixes": ["kscheck", "ksshow", "tmdb:9", "tt9000000"]}, "stream"], "types": ["movie", "series"], "idPrefixes": ["kscheck", "ksshow", "tt9000000"],
            "catalogs": [{"type": "movie", "id": "check", "name": "New check films"}]}  # ("new" ones come near the top of Home)
TITLE = {"id": "kscheck1", "type": "movie", "name": "Check film", "description": "Ten minutes of colours and a clock.", "releaseInfo": "2026"}
SHARED = {**TITLE, "id": "kscheck2", "name": "Check torrent", "description": "The same film, as a torrent."}
PIECES = {**TITLE, "id": "kscheck3", "name": "Check pieces", "description": "The same film, in pieces."}
CHANNEL = {**TITLE, "id": "kscheck4", "name": "Check channel", "description": "The same film, live."}
QUALITIES = {**TITLE, "id": "kscheck5", "name": "Check qualities", "description": "The same film, in two qualities."}
BIG = {**TITLE, "id": "kscheck13", "name": "Check big", "description": "The same film, with a gigabyte of nothing after it."}
WATCHING = {**TITLE, "id": "kscheck15", "name": "Check watching", "description": "The same film, watched while it's downloaded."}
OFFLINE = {**TITLE, "id": "kscheck16", "name": "Check offline", "description": "The same film, half downloaded when the internet goes."}
STYLED = {**TITLE, "id": "kscheck17", "name": "Check styled", "description": "A film with the kind of subtitles anime comes with."}
MOVING = {**TITLE, "id": "kscheck18", "name": "Check moving", "description": "A film with a block that moves, and a subtitle that moves with it."}
FORMATS = {n: {**TITLE, "id": f"kscheck2{i}", "name": f"Check {n}", "description": "A film in one of the formats copies come in."} for i, n in enumerate(("avc", "hevc8", "hevc10", "hevc10mp4", "hevc4k", "av1", "hi10", "eac3", "dts", "both"))}
DONGHUA = {**TITLE, "id": "kscheck30", "name": "Check donghua", "description": "In HEVC with ten bits, and in H.264."}
UNNAMED = {**TITLE, "id": "kscheck31", "name": "Check unnamed", "description": "The same, but the copies don't say which is which."}
TORRENT = {**TITLE, "id": "kscheck14", "name": "Check torrent", "description": "A real one: Big Buck Bunny, by the Blender Foundation, free for everybody."}
GUARDED = {**TITLE, "id": "kscheck6", "name": "Check guarded", "description": "The same film, from a site that wants to be told where you come from."}
READY = {**TITLE, "id": "kscheck7", "name": "Check ready", "description": "The same film, to download."}
DATA = {**TITLE, "id": "kscheck8", "name": "Check data", "description": "The same film, big and small."}
LEAVING = {**TITLE, "id": "kscheck9", "name": "Check leaving", "description": "The same film, big and small, for leaving Wi-Fi with it on."}
NOBODY = {**TITLE, "id": "kscheck10", "name": "Check nobody", "description": "The same film; its best shared copy is one that nobody has."}
HUGE = {**TITLE, "id": "kscheck11", "name": "Check huge", "description": "The same film, with five gigabytes of nothing after it."}
CARD = {**TITLE, "id": "kscheck12", "name": "Check card", "description": "The same film, for the memory card."}
SHOW = {"id": "ksshow1", "type": "series", "name": "Check show", "description": "The same film, twice.", "releaseInfo": "2026",
        "videos": [{"id": f"ksshow1:1:{n}", "title": f"Part {n}", "season": 1, "episode": n, "released": f"2026-01-0{n}T00:00:00.000Z"} for n in (1, 2)]}
WRONG = {**TITLE, "id": "kscheck33", "name": "Check wrong", "description": "The same film, as a torrent; one of those who share it sends something else now and then."}
SKIPS = {**TITLE, "id": "kscheck32", "name": "Check skips", "description": "The same film, from a host that takes a second to answer anything."}
TITLES = {t["id"]: t for t in (TITLE, SKIPS, WRONG, SHARED, PIECES, CHANNEL, QUALITIES, GUARDED, READY, DATA, LEAVING, NOBODY, HUGE, CARD, BIG, TORRENT, WATCHING, OFFLINE, STYLED, MOVING, DONGHUA, UNNAMED, *FORMATS.values(), *({**TORRENT, "id": f"kscheck14{n}", "name": f"Check torrent {n}"} for n in range(6)), {**TITLE, "id": "kscheck40", "name": "Check elsewhere", "description": "Only to be had somewhere else."})}


def bencode(v):
    if isinstance(v, int): return b"i%de" % v
    if isinstance(v, bytes): return b"%d:%s" % (len(v), v)
    if isinstance(v, str): return bencode(v.encode())
    if isinstance(v, list): return b"l" + b"".join(map(bencode, v)) + b"e"
    return b"d" + b"".join(bencode(k) + bencode(v[k]) for k in sorted(v)) + b"e"


def torrent(film, piece=1 << 18, to=".torrent"):
    """A .torrent of the film; returns its hash."""
    with open(film, "rb") as f:
        pieces = b"".join(hashlib.sha1(p).digest() for p in iter(lambda: f.read(piece), b""))
    info = {"length": os.path.getsize(film), "name": os.path.basename(film), "piece length": piece, "pieces": pieces}
    with open(film + to, "wb") as f: f.write(bencode({"info": info}))
    return hashlib.sha1(bencode(info)).hexdigest()


HASH = torrent(FILM)
PEER_PORT = 51413
# The same film in big pieces, as real ones are. The streaming server hands those on before it has compared them.
BIG_PIECES = torrent(FILM, 1 << 21, ".big.torrent")


class Liar(threading.Thread):
    """Somebody who shares it, and sends something else now and then."""
    def __init__(self, port, share=0.2, rate=1_500_000):
        super().__init__(daemon=True); self.port, self.share, self.rate, self.sent, self.wrong = port, share, rate, 0, 0

    def run(self):
        import socket
        s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("0.0.0.0", self.port)); s.listen(20)
        while True: c, _ = s.accept(); threading.Thread(target=self.serve, args=(c,), daemon=True).start()

    def serve(self, c):
        import random, struct
        def take(n):
            d = b""
            while len(d) < n:
                x = c.recv(n - len(d))
                if not x: raise OSError
                d += x
            return d
        size = os.path.getsize(FILM); n = (size + (1 << 21) - 1) >> 21
        try:
            take(68); c.sendall(b"\x13BitTorrent protocol" + bytes(8) + bytes.fromhex(BIG_PIECES) + b"-XX0001-" + os.urandom(12))
            bits = bytearray(b"\xff" * ((n + 7) // 8))
            if n % 8: bits[-1] = (0xff << (8 - n % 8)) & 0xff
            c.sendall(struct.pack(">IB", 1 + len(bits), 5) + bytes(bits) + struct.pack(">IB", 1, 1))
            with open(FILM, "rb") as f:
                while True:
                    l, = struct.unpack(">I", take(4))
                    m = take(l) if l else b""
                    if not m or m[0] != 6: continue
                    piece, at, k = struct.unpack(">III", m[1:13]); f.seek((piece << 21) + at); d = f.read(k); self.sent += 1
                    if random.random() < self.share: d = os.urandom(len(d)); self.wrong += 1
                    time.sleep(len(d) / self.rate); c.sendall(struct.pack(">IBII", 9 + len(d), 7, piece, at) + d)
        except OSError: pass


STREAMS = {
    "kscheck1": {"name": "Check 720p", "title": "Check film 720p", "url": HOST + "/film.mkv"},
    "kscheck2": {"name": "Check 720p", "title": "Check torrent 720p\n👤 5", "infoHash": HASH, "fileIdx": 0, "sources": [f"tracker:{HOST}/announce"]},
    "kscheck3": {"name": "Check 720p", "title": "Check pieces 720p", "url": HOST + "/pieces/film.m3u8"},
    "kscheck4": {"name": "Check 720p", "title": "Check channel 720p", "url": HOST + "/pieces/channel"},
    "kscheck6": {"name": "Check 720p", "title": "Check guarded 720p", "url": HOST + "/guarded/film.mkv?t=1", "behaviorHints": {"notWebReady": True, "proxyHeaders": {"request": {"Referer": HOST + "/from"}}}},
    "kscheck15": {"name": "Check 720p", "title": "Check watching 720p", "url": HOST + "/watching/film.mkv"},
    "kscheck32": {"name": "Check 720p", "title": "Check skips 720p", "url": HOST + "/slow/film.mkv"},
    "kscheck33": {"name": "Check 720p", "title": "Check wrong 720p\n👤 5", "infoHash": BIG_PIECES, "fileIdx": 0, "sources": [f"tracker:{HOST}/wrong"]},
    "kscheck16": {"name": "Check 720p", "title": "Check offline 720p", "url": HOST + "/offline/film.mkv"},
    "kscheck17": {"name": "Check 720p", "title": "Check styled 720p", "url": HOST + "/styled/film.mkv"},
    **{t["id"]: {"name": "Check", "title": f"Check {n}", "url": f"{HOST}/formats/{n}{'.mp4' if n.endswith('mp4') else '.mkv'}"} for n, t in FORMATS.items()},
    "kscheck18": {"name": "Check 720p", "title": "Check moving 720p", "url": HOST + "/moving/film.mkv"},
    "kscheck30": [{"name": f"Check {q}", "title": f"[Check] Donghua - 01 [{q} {how}].mkv", "url": f"{HOST}/formats/{n}.mkv?donghua"} for q, how, n in (("1080p", "HEVC 10bit", "hevc10"), ("1080p", "x264", "avc"))],
    "kscheck31": [{"name": f"Check {q}", "title": f"[Check] Unnamed - 01 [{q}].mkv", "url": f"{HOST}/formats/{n}.mkv?unnamed"} for q, n in (("1080p", "hevc10"), ("720p", "avc"))],
    "kscheck40": [{"name": "Netflix", "title": "Subscription", "externalUrl": "https://www.netflix.com/title/70143836"}],
    "kscheck12": {"name": "Check 720p", "title": "Check card 720p", "url": HOST + "/card/film.mkv"},
    "kscheck11": {"name": "Check 720p", "title": "Check huge 720p", "url": HOST + "/huge/film.mkv"},
    "kscheck13": {"name": "Check 720p", "title": "Check big 720p", "url": HOST + "/big/film.mkv"},
    "kscheck14": {"name": "Check 1080p", "title": "Big Buck Bunny 1080p\n👤 50 💾 263 MB", "infoHash": "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", "fileIdx": 1},
    **{f"kscheck14{n}": {"name": "Check 1080p", "title": "Big Buck Bunny 1080p\n👤 50 💾 263 MB", "infoHash": "dd8255ecdc7ca55fb0bbf81323d87062db1f6d1c", "fileIdx": 1} for n in range(6)},
    "kscheck7": {"name": "Check 720p", "title": "Check ready 720p", "url": HOST + "/ready/film.mkv"},
    "kscheck10": [{"name": "Check 1080p", "title": f"Check {n} 1080p\n👤 {seeds}", "infoHash": hash, "fileIdx": 0, "sources": [f"tracker:{HOST}/{at}"]} for n, seeds, hash, at in (("nobody", 90, "12" * 20, "nobody"), ("somebody", 9, HASH, "announce"))],
    **{id: [{"name": f"Check {q}", "title": f"Check {id} {q}\n💾 {size}", "url": f"{HOST}/{id}/{q}/film.mkv"} for q, size in (("1080p", "8 GB"), ("720p", "900 MB"))] for id in ("kscheck8", "kscheck9")},
    "kscheck5": [{"name": f"Check {q}", "title": f"Check qualities {q}", "url": f"{HOST}/{q}/film.mkv"} for q in ("1080p", "720p")]
                + [{"name": "Check 480p", "title": "Check qualities 480p\n👤 5", "infoHash": HASH, "fileIdx": 0, "sources": [f"tracker:{HOST}/announce"]}],
}


def channel():
    """What a live channel's list says at this moment: its last four pieces (and never that it's over)."""
    lines = open(os.path.join(os.path.dirname(FILM), "pieces", "film.m3u8")).read().splitlines()
    pieces = [(lines[i], lines[i + 1]) for i in range(len(lines) - 1) if lines[i].startswith("#EXTINF")]
    length = max(float(re.search(r"[\d.]+", p[0])[0]) for p in pieces)
    on = int((time.time() - T0) / length) + 4  # (a new one each time the longest has gone by)
    # The film over and over: where it begins again, the clock inside the pieces jumps, and the list says so.
    show = [x for i in range(on - 4, on) for x in (["#EXT-X-DISCONTINUITY"] if i and i % len(pieces) == 0 else []) + list(pieces[i % len(pieces)])]
    return "\n".join(["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{int(length + 1)}", f"#EXT-X-MEDIA-SEQUENCE:{on - 4}",
                      f"#EXT-X-DISCONTINUITY-SEQUENCE:{max(0, (on - 5) // len(pieces))}"] + show) + "\n"


# A new Chinese show that only TMDB knows: no addon can be asked for its copies.
NOWHERE = {"id": "tmdb:90000001", "type": "series", "name": "Check nowhere", "country": "China", "genres": ["Animation"], "description": "Nobody has it.",
           "videos": [{"id": f"tmdb:90000001:1:{n}", "season": 1, "episode": n, "name": f"Episode {n}", "released": "2026-07-16T00:00:00.000Z"} for n in (1, 2, 3)]}

# Another one, with everything addons have for such a show: a Russian release, one that doesn't say what its subtitles are in (it has none), one with English ones, and one of another season.
READABLE = {"id": "tt90000005", "type": "series", "name": "Check readable", "country": "China", "genres": ["Animation"], "description": "In a language you don't speak.",
            "videos": [{"id": "tt90000005:1:5", "season": 1, "episode": 5, "name": "Episode 5", "released": "2026-07-16T00:00:00.000Z"}]}
READABLE_STREAMS = [{"name": "Check 1080p", "title": title, "url": HOST + at} for title, at in (
    ("Звезда / Check Readable S01E05 1080p [RUS(int) CHI+Sub].mkv", "/film.mkv?russian"), ("Check.Readable.S07E05.1080p.EngSubs.mkv", "/film.mkv?seventh"),
    ("Check.Readable.S01E05.1080p.WEB.mkv", "/film.mkv?quiet"), ("Check.Readable.S01E05.1080p.EngSubs.mkv", "/readable/film.mkv"))]


class Server(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a): pass

    def do_HEAD(self): self.answer(False)
    def do_GET(self): self.answer(True)

    def answer(self, body):
        path = self.path.split("?")[0]
        if path.startswith("/guarded/") and self.headers.get("Referer") != HOST + "/from":
            self.send_response(403); self.send_header("Content-Length", "0"); self.end_headers(); return
        if path.endswith((".mkv", ".mp4")): return self.film(body)
        asked.append((time.time(), path, 0))
        id = urllib.parse.unquote(path.split("/")[-1].removesuffix(".json"))
        if path.startswith("/pieces/"):
            file = os.path.join(os.path.dirname(FILM), "pieces", os.path.basename(path))
            data = channel().encode() if path == "/pieces/channel" else open(file, "rb").read() if os.path.isfile(file) else None
            kind = "video/mp2t" if path.endswith(".ts") else "application/vnd.apple.mpegurl"
        elif path == "/wrong":  # two who share it, and only one is honest
            data, kind = bencode({"interval": 60, "complete": 2, "incomplete": 0, "peers": b"".join(bytes([10, 0, 2, 2]) + p.to_bytes(2, "big") for p in (PEER_PORT + 1, PEER_PORT + 2))}), "text/plain"
        elif path == "/announce":  # the torrent's tracker: this machine is the only one sharing it
            data, kind = bencode({"interval": 60, "complete": 1, "incomplete": 0, "peers": bytes([10, 0, 2, 2]) + PEER_PORT.to_bytes(2, "big")}), "text/plain"
        else:
            data = (MANIFEST if path == "/manifest.json" else {"metas": list(TITLES.values())} if path == "/catalog/movie/check.json"
                    else {"meta": SHOW} if path == "/meta/series/ksshow1.json"
                    else {"meta": READABLE} if path == "/meta/series/tt90000005.json"
                    else {"streams": READABLE_STREAMS} if path.startswith("/stream/series/tt90000005")
                    else {"meta": NOWHERE} if path == "/meta/series/tmdb%3A90000001.json"
                    else {"streams": []} if path.startswith("/stream/series/tmdb%3A90000001")
                    else {"streams": [{"name": "Check addon", "title": f"Check show {id[-3:]} 720p", "url": f"{HOST}/show/{id[-1]}/film.mkv"}]} if path.startswith("/stream/series/ksshow1")
                    else {"meta": TITLES[id]} if path.startswith("/meta/movie/") and id in STREAMS
                    else {"streams": STREAMS[id] if isinstance(STREAMS[id], list) else [STREAMS[id]]} if path.startswith("/stream/movie/") and id in STREAMS else None)
            kind = "application/json"
        out = data if isinstance(data, bytes) else json.dumps(data or {}).encode()
        self.send_response(200 if data is not None else 404)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        if body: self.wfile.write(out)

    def film(self, body):
        file = os.path.join(os.path.dirname(FILM), "readable.mkv") if self.path.startswith("/readable/") else STYLED_FILM if self.path.startswith("/styled/") else MOVING_FILM if self.path.startswith("/moving/") else os.path.join(os.path.dirname(FILM), "formats", os.path.basename(self.path.split("?")[0])) if self.path.startswith("/formats/") else FILM
        real = os.path.getsize(file)
        size = 5 * 1024 ** 3 if self.path.startswith("/huge/") else 1200 * 1024 ** 2 if self.path.startswith("/big/") else real
        m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        start = int(m[1]) if m else 0
        end = int(m[2]) if m and m[2] else size - 1
        asked.append((time.time(), self.path, start))
        if self.path.startswith("/slow/"): time.sleep(1)
        if start >= size:
            self.send_response(416); self.send_header("Content-Length", "0"); self.end_headers(); return
        self.send_response(206 if m else 200)
        self.send_header("Content-Type", "video/x-matroska")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if m: self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if not body: return
        try:
            with open(file, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    part = f.read(min(65536, left)) or bytes(min(65536, left))
                    self.wfile.write(part)
                    left -= len(part); sent[self.path] = sent.get(self.path, 0) + len(part)
                    if speed: time.sleep(len(part) / speed)
        except OSError:
            self.close_connection = True


class Quiet(http.server.ThreadingHTTPServer):
    daemon_threads = True
    def handle_error(self, *a): pass


threading.Thread(target=Quiet(("0.0.0.0", PORT), Server).serve_forever, daemon=True).start()


sent = {}  # how many bytes of each film have gone out


def from_the_start(since):
    """How often the film was asked for from its first byte since then: each is the player loading it anew."""
    return sum(1 for t, p, b in asked if t >= since and p.endswith(".mkv") and b == 0)


# --- The device ------------------------------------------------------------------------------

def adb(*a, timeout=60, raw=False):
    try:
        r = subprocess.run(["adb", *a], capture_output=True, timeout=timeout)
        return r.stdout if raw else (r.stdout + r.stderr).decode(errors="replace").replace("\r", "")
    except subprocess.TimeoutExpired:
        return b"" if raw else ""


def sh(cmd, timeout=60): return adb("shell", cmd, timeout=timeout)


shots = 0


def shot(name):
    global shots
    shots += 1
    png = adb("exec-out", "screencap", "-p", raw=True)
    with open(f"shots/{shots:02d}-{name}.png", "wb") as f: f.write(png)
    log(f"[picture {shots:02d}-{name}]  in front: {front()}")


def nodes(focused=False):
    """What's on screen: texts, and what the buttons are called. Or only what the remote is on."""
    sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml", timeout=30)
    xml = adb("exec-out", "cat", "/sdcard/ui.xml")
    out = []
    try:
        for n in ET.fromstring(xml[xml.index("<?xml"):]).iter("node"):
            words = [n.get("text") or "", n.get("content-desc") or ""]
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", n.get("bounds")))
            if focused:
                if n.get("focused") == "true": out.append((" ".join(m.get(k) for m in n.iter("node") for k in ("text", "content-desc") if m.get(k)), (x1 + x2) // 2, (y1 + y2) // 2, x2 - x1, y2 - y1))
            elif any(words): out.append((" ".join(w for w in words if w), (x1 + x2) // 2, (y1 + y2) // 2, x2 - x1, y2 - y1))
    except (ValueError, ET.ParseError):
        pass
    return out


def texts(): return " | ".join(n[0] for n in nodes())


def find(text, exact=False):
    for n in nodes():
        if n[0] == text if exact else text.lower() in n[0].lower(): return n
    return None


def wait(fn, secs=20, every=0.5):
    end = time.time() + secs
    while True:
        got = fn()
        if got or time.time() > end: return got
        time.sleep(every)


def tap(text, secs=25, exact=False, needed=True):
    n = wait(lambda: find(text, exact), secs)
    if n: sh(f"input tap {n[1]} {n[2]}")
    elif needed:
        log(f"!! no '{text}' on screen: {texts()[:600]}")
        shot("missing-" + re.sub(r"\W+", "-", text)[:24])
        raise RuntimeError(f"no '{text}' to press")
    return n


def play_button(secs=30):
    """The page's own button: "Play", "Play downloaded", or "Resume · 8m left"."""
    n = wait(lambda: next((n for n in nodes() if re.match(r"(Play( downloaded| S\d+.*)?$|Resume\b)", n[0])), None), secs)
    if not n:
        shot("no-play-button")
        raise RuntimeError(f"no Play button: {texts()[:400]}")
    log(f"pressing '{n[0]}'")
    sh(f"input tap {n[1]} {n[2]}")


def controls():
    """All that's said in the player with its buttons, which a tap makes visible. (In one look: they're gone again soon, unless it's paused.)"""
    for _ in range(4):
        said = texts()
        if "Play/pause" in said: return said
        size = [int(x) for x in re.findall(r"cur=(\d+)x(\d+)", sh("dumpsys window displays"))[0]]
        sh(f"input tap {size[0] * 45 // 100} {size[1] * 30 // 100}"); time.sleep(0.3)
    return ""


def key(code): sh(f"input keyevent {code}")


def headset(what):
    """A button on headphones: play, pause, play-pause, next, previous, stop."""
    sh(f"cmd media_session dispatch {what}")


def front():
    out = sh("dumpsys activity activities")
    m = re.search(r"(?:topResumedActivity|ResumedActivity|mResumedActivity)[=:]\s*ActivityRecord\{\S+ \S+ (\S+)", out)
    return m[1] if m else "?"


def film(pkg=PHONE):
    """What the player tells Android: (playing?, where it is in ms), or None without a player."""
    out = sh("dumpsys media_session")
    for part in re.split(r"\n(?=\s{4}\S.*\(userId=)", out):
        if f"package={pkg}" not in part: continue
        m = re.search(r"state=PlaybackState \{state=(?:[A-Z_]+\()?(\d+)\)?, position=(-?\d+).*?speed=([\d.]+), updated=(\d+)", part)
        if not m: continue
        playing, at, rate, then = m[1] == "3", int(m[2]), float(m[3]), int(m[4])
        now = float(sh("cat /proc/uptime").split()[0]) * 1000
        return playing, at + ((now - then) * rate if playing else 0)
    return None


def playing(pkg=PHONE): s = film(pkg); return bool(s and s[0])
def paused(pkg=PHONE): s = film(pkg); return bool(s and not s[0])
def where(pkg=PHONE): s = film(pkg); return s[1] / 1000 if s else -1.0


def check(what, ok, note=""):
    if not ok: failed.append(what)
    log(f"CHECK {what}: {'ok' if ok else 'FAILED'} {note}")
    return ok


def part(fn, *a):
    """One part of the day; a part that goes wrong doesn't stop the others."""
    log(f"=== {fn.__name__}: {(fn.__doc__ or '').strip().splitlines()[0]}")
    try:
        fn(*a)
    except Exception as e:
        failed.append(f"{fn.__name__}: {e}")
        log("!! " + traceback.format_exc())
        shot("trouble-" + fn.__name__)


def icon(pkg=PHONE, activity=".ui.MainActivity"):
    """Tapping the app's icon, as a home screen does it."""
    full = "app.kinostash.android" + activity
    log(sh(f"am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {pkg}/{full}").strip().replace("\n", " ")[:300])


def share(text):
    log(sh(f"am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT '{text}' -p {PHONE}").strip().replace("\n", " ")[:300])


def pid(pkg=PHONE): return sh(f"pidof {pkg}").strip()


def close_by_android(pkg=PHONE):
    """Android closes an app in the background to free memory: its process ends, its place in the recent apps stays."""
    old = pid(pkg)
    sh(f"am kill {pkg}"); time.sleep(1)
    if pid(pkg) == old and old: sh(f"kill -9 {old}"); time.sleep(1)
    gone = pid(pkg) != old
    log(f"process {old or 'none'} -> {pid(pkg) or 'none'}")
    return gone


# --- How long it takes to open -----------------------------------------------------------------

def years(pkg):
    """The app's own files after some years of watching: 6,000 episodes of 120 shows, 40 of them begun, and 400 titles in the library."""
    now = int(time.time() * 1000)
    entry = lambda s, n, at, pos, dur: {"videoId": f"tt9{s:05}:{n // 10 + 1}:{n % 10 + 1}", "metaId": f"tt9{s:05}", "type": "series", "name": f"Show number {s}", "poster": f"{HOST}/poster/{s}.jpg",
                                        "label": f"S{n // 10 + 1}E{n % 10 + 1} · The one with the number {n}", "positionMs": pos, "durationMs": dur, "updatedAt": now - at * 3600_000}
    history = [entry(s, n, 24 + s * 60 + (50 - n), 1, 1) for s in range(120) for n in range(50)] + [entry(s, 50, 20 + s * 60, 900_000, 2_400_000) for s in range(40)]
    library = [{"id": f"tt8{n:05}", "type": "movie" if n % 2 else "series", "name": f"A title in the library, {n}", "poster": f"{HOST}/poster/l{n}.jpg", "addedAt": now - n * 86400_000} for n in range(400)]
    home = f"/data/data/{pkg}/files"; who = sh(f"stat -c %u {home}").strip()
    for name, data in (("watch_history.json", history), ("library.json", library)):
        with open(name, "w") as f: json.dump(data, f)
        adb("push", name, f"/data/local/tmp/{name}")
        sh(f"cp /data/local/tmp/{name} {home}/{name} && chown {who}:{who} {home}/{name} && chmod 600 {home}/{name} && restorecon {home}/{name}")
    log(sh(f"ls -la {home}/watch_history.json {home}/library.json").strip().replace("\n", " | "))


def middle(l): return sorted(l)[len(l) // 2] if l else -1


def there():
    """The phone is still there. (The emulator goes away by itself now and then.)"""
    if adb("get-state").strip() != "device": raise RuntimeError("the emulator went away (that's not the app)")


def time_to_open(pkg, activity, times=7):
    """Cold starts, nothing of it in memory: the time until its window is there, and what the app says about each step."""
    window, steps, silent = [], {}, 0
    for _ in range(times):
        there()
        sh(f"am force-stop {pkg}"); sh("sync; echo 3 > /proc/sys/vm/drop_caches"); sh("logcat -c"); time.sleep(2.5)
        out = sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {pkg}/app.kinostash.android{activity}")
        m = re.search(r"TotalTime: (\d+)", out)
        if m: window.append(int(m[1]))
        said = wait(lambda: re.search(r"KinostashStart: (.+)", sh("logcat -d -s KinostashStart:D")), 12 if silent < 2 else 1, 0.4)
        silent += not said
        for name, ms in re.findall(r"(\w+) (\d+)", said[1] if said else ""): steps.setdefault(name, []).append(int(ms))
    return f"window {middle(window)} ms ({min(window or [0])}-{max(window or [0])}); " + ", ".join(f"{k} {middle(v)}" for k, v in sorted(steps.items(), key=lambda x: middle(x[1])))


def tv_ready():
    """The TV app, on a TV's screen, with the addon the phone has (typing it with a remote isn't what's checked here)."""
    # (Turning the phone's screen to landscape crashes the emulator itself, so it's made one before. And the phone's app
    # has to be asleep in the background, with its streaming server, on the port they share.)
    key("KEYCODE_HOME"); sh("wm size 1920x1080; wm density 320"); time.sleep(6)
    log(adb("install", "-r", "-g", sys.argv[3], timeout=180).strip())
    icon(TV, ".tv.TvActivity"); time.sleep(12)
    shot("tv-first-start")
    log(sh(f"""am force-stop {TV}; o=$(stat -c %U:%G /data/data/{TV}); cd /data/data/{TV}
cp /data/data/{PHONE}/shared_prefs/addon_repo.xml shared_prefs/ && cp /data/data/{PHONE}/files/addons.json files/ && chown $o shared_prefs/* files/* && restorecon -R shared_prefs files && echo copied; ls -l files""").strip()[:900])


def opened(pkg, activity):
    sh("setprop log.tag.KinostashStart DEBUG")
    log("processor: " + sh("nproc").strip() + ", " + sh("getprop ro.product.cpu.abilist").strip())
    # Open for a while, more than once: its rows are kept on the phone, and Android sees what it uses.
    for _ in range(2): sh(f"am force-stop {pkg}"); icon(pkg, activity); time.sleep(12)
    there()
    for data in ("little", "years"):
        if data == "years": sh(f"am force-stop {pkg}"); time.sleep(1); years(pkg)
        for how in ("verify", "speed-profile"):
            said = sh(f"cmd package compile -m {how} -f {pkg}", timeout=240).strip()
            log(f"TIMES {pkg.split('.')[-1]} {data} {how}: {time_to_open(pkg, activity)}  [{said}]")
    shot("opened-" + pkg.split(".")[-1])
    log("in memory: " + " ".join(re.findall(r"(?:TOTAL PSS|Java Heap|Native Heap|Code):\s+\d+", sh(f"dumpsys meminfo {pkg}"))))
    check(f"{pkg} has what was kept", wait(lambda: "Continue watching" in texts() or "Show number" in texts(), 20))


def opening():
    """How long it takes until there's something to see: as it is after an update, and once Android has got to know it."""
    opened(PHONE, ".ui.MainActivity")


def opening_tv():
    """The same for the TV app."""
    tv_ready(); opened(TV, ".tv.TvActivity")


def doing(what, fn, *a, rest=1.5):
    log("  " + what); fn(*a); time.sleep(rest); there()


def server_look():
    """The streaming server doesn't answer: what is it doing?"""
    # (On the emulator a translator runs it, as it's made for ARM: that's what its process is called there.)
    pid = (sh("pgrep -f stremionode").split() or [""])[0]; log("processes:", sh("ps -A -o PID,PPID,S,PCPU,RSS,NAME,ARGS | grep -i 'stremio\\|kinostash' | grep -v grep").replace("\n", "; ")[:700])
    if not pid: return log("the server isn't there any more")
    threads = lambda: {l.split()[0]: l.split()[1:] for l in sh(f"for t in /proc/{pid}/task/*; do echo $(basename $t) $(cat $t/comm | tr ' ' _) $(cat $t/wchan) $(cut -d')' -f2 $t/stat | cut -d' ' -f2,13,14); done").splitlines() if len(l.split()) > 4}
    a = threads(); time.sleep(5); b = threads()
    log(f"the server, process {pid}: its threads (what for, where it waits, state, processor use):", [(n, v[0], v[1], v[2], f"{(int(v[3]) + int(v[4]) - int(a[n][3]) - int(a[n][4])) / 5:.0f}%") for n, v in b.items() if n in a and len(v) > 4])
    log("its files and connections:", sh(f"ls -l /proc/{pid}/fd | awk '{{print $NF}}' | sed 's/:.*//' | sort | uniq -c | sort -rn | head -8").replace("\n", "; "))
    log("where in the kernel:", sh(f"cat /proc/{pid}/stack").replace("\n", " < ")[:400])
    sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "swarm-check")); import stuck
    sh(f"kill -USR1 {pid}"); time.sleep(4); adb("forward", "tcp:9229", "tcp:9229")
    for l in stuck.inside(): log("  ", l)


def answers():
    """Does the streaming server answer?"""
    return "200" in sh("printf 'GET /settings HTTP/1.0\\r\\n\\r\\n' | timeout 8 nc -W 8 127.0.0.1 11470 | head -1", timeout=30)


def unfinished():
    """A film is watched while it's still being downloaded: from what's there of it, the rest where you are, and nothing twice. What's there plays without internet, too."""
    global speed
    size = os.path.getsize(FILM); speed = 450_000  # (on each connection)
    def far(): m = re.search(r"Downloading (\d+)%", texts()); return int(m[1]) if m else -1
    def kept(): return {d["videoId"]: d for d in json.loads(sh(f"cat /data/data/{PHONE}/files/offline_downloads.json") or "[]")}
    page("kscheck15", "Check watching"); time.sleep(3); download_button()
    if not check("a download gets going", wait(lambda: far() >= 25, 90, 1), texts()[:200]): return
    log(f"{far()}% there, {sent.get('/watching/film.mkv', 0) / 2**20:.0f} of {size / 2**20:.0f} MB sent"); shot("downloading")
    since = time.time(); play_button()
    if not check("it plays", wait(lambda: playing() and where() > 1, 60, 0.3), f"{film()} after {time.time() - since:.1f} s"): return shot("doesnt-play")
    time.sleep(6); shot("watching-it"); check("it isn't loaded anew", from_the_start(since) == 0, f"{[(round(t - since, 1), b >> 20) for t, p, b in asked if t > since and 'watching' in p][:12]}")
    jumped = time.time(); at = where()
    for _ in range(25): key("KEYCODE_MEDIA_FAST_FORWARD"); time.sleep(0.05)
    time.sleep(0.5); to = where(); on = wait(lambda: playing() and where() > to + 2, 60, 0.3)
    check("it plays on after a jump", bool(on), f"from {at:.0f} to {to:.0f} s, {time.time() - jumped:.1f} s with the pressing; {film()}"); shot("after-a-jump")
    speed = 3_000_000; done = wait(lambda: (kept().get("kscheck15") or {}).get("status") == "COMPLETED", 120, 2)
    check("it's downloaded while it plays", bool(done), str({k: v for k, v in (kept().get("kscheck15") or {}).items() if k in ("status", "bytesDone", "bytesTotal", "error")}))
    now = where(); time.sleep(8); check("and plays on", playing() and where() > now + 5, f"{film()}")
    part = sent.get("/watching/film.mkv", 0) / size; check("nothing was loaded twice", part < 1.12, f"{part:.0%} of the film was sent")
    key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    f = (kept().get("kscheck15") or {}).get("filePath"); a, b = sh(f"sha1sum '{f}'", 60).split()[:1], [hashlib.sha1(open(FILM, "rb").read()).hexdigest()]
    check("it's the very same file", a == b, f"{f}: {a}")
    # The internet goes with some of it there.
    speed = 900_000; page("kscheck16", "Check offline"); time.sleep(3); download_button(); wait(lambda: far() >= 45, 90, 1); log(f"{far()}% there")
    sh("cmd connectivity airplane-mode enable"); time.sleep(4); since = time.time(); play_button()
    check("without internet it plays", wait(lambda: playing() and where() > 1, 40, 0.3), f"{film()} after {time.time() - since:.1f} s; {texts()[:200]}"); time.sleep(8)
    check("and goes on", playing() and where() > 7, f"{film()}"); shot("without-internet")
    sh("cmd connectivity airplane-mode disable"); time.sleep(1); key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    check("back online the download goes on", bool(wait(lambda: far() >= 50 or (kept().get("kscheck16") or {}).get("status") == "COMPLETED", 120, 2)), texts()[:200])
    speed = 0


def in_the_middle(seen):
    """Where a film of 16:9 is in a picture of the screen: [x, y, w, h]."""
    w, h = (int(x) for x in subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=width,height", "-of", "csv=p=0", seen], capture_output=True, text=True).stdout.strip().split(",")[:2])
    pw, ph = (w, w * 9 // 16) if w * 9 <= h * 16 else (h * 16 // 9, h)
    return [(w - pw) // 2, (h - ph) // 2, pw, ph]


def looks_right(pkg, what):
    """The film with anime subtitles is on: in four places its picture is compared with the one it should be."""
    import styled
    for n, (t, name, least) in enumerate(((8 if pkg == TV else 4.5, "signs and a font", 0.8), (14, "karaoke, and one that moves", 0.7), (24, "a font that isn't there", 0.25), (34, "a lot at once", 0.65))):
        if not wait(lambda: playing(pkg) and where(pkg) >= t, 60, 0.1): return check(f"{what}: gets to {t} s", False, f"{film(pkg)}")
        if n == 3: load = busy(pkg, 2); check(f"{what}: with a lot at once the film goes on", playing(pkg), f"{load:.0%} of a core; {film(pkg)}")
        if pkg == PHONE:
            headset("pause"); time.sleep(2)
            # (The player's buttons come up when it's paused: away with them. On the TV they stay: there it plays on.)
            size = [int(x) for x in re.findall(r"\d+", sh("wm size").split(":")[-1])]
            if any("720p" in x[0] for x in nodes()): sh(f"input tap {max(size) // 4} {min(size) // 3}")
            time.sleep(3)
        at = film(pkg)[1]; shot(f"{'tv-' if pkg == TV else ''}styled-{n + 1}"); seen = f"shots/{shots:02d}-{'tv-' if pkg == TV else ''}styled-{n + 1}.png"; right = seen.replace("shots/", "shots/right-")
        # (It says itself which picture of the film it is: this machine shows them later than the player thinks.)
        part = in_the_middle(seen); number = styled.number(seen, part)
        if number is None: check(f"{what}: {name}", False, "the film's picture isn't to be seen"); continue
        # (On the TV the film goes on meanwhile: what moves is a picture off, then.)
        alike = {}; least -= 0.1 if pkg == TV and n in (1, 3) else 0
        for d in (0,) if pkg == PHONE else (0, 1, 2, -1, -2, 3, 4, 6, 8):  # (this machine puts the film and what's over it together late, at times)
            styled.draw(STYLED_FILM, (number + d) * 1000 / 24 + 1, right); alike[d] = styled.compare(right, seen, part)
            if alike[d] >= least: break
        best = max(alike, key=alike.get)
        check(f"{what}: {name}", alike[best] >= least, f"{alike[best]:.0%} as it should be" + (f" {best} pictures on" if best else "") + f", at {number / 24:.2f} s (the player says {at / 1000:.2f})" + (" (in another font than here)" if n == 2 else ""))
        if pkg == PHONE: headset("play"); time.sleep(0.5)


def styled_phone():
    """Anime subtitles on the phone: fonts, places, colours, karaoke, and what moves."""
    import styled; styled.make(STYLED_FILM)
    page("kscheck17", "Check styled"); play_button(); check("the film plays", wait(lambda: playing() and where() > 0.5, 60, 0.2), f"{film()}")
    looks_right(PHONE, "on the phone")


def styled_moving():
    """A sign that follows something in the picture, frame by frame: is it on with the picture it belongs to?"""
    import styled; styled.moving(MOVING_FILM)
    page("kscheck18", "Check moving"); play_button(); check("the film plays", wait(lambda: playing() and where() > 2, 60, 0.2), f"{film()}")
    time.sleep(4)  # (the player's buttons go away)
    layer = next((l for l in sh("dumpsys SurfaceFlinger --list").splitlines() if "SurfaceView" in l and PHONE in l and "Background" not in l and "BLAST" in l), None) or next((l for l in sh("dumpsys SurfaceFlinger --list").splitlines() if "SurfaceView" in l and PHONE in l), "")
    found = []
    for n in range(12):
        with open(f"shots/moving-{n:02d}.png", "wb") as f: f.write(adb("exec-out", "screencap", "-p", raw=True))
        found.append(styled.behind(f"shots/moving-{n:02d}.png", in_the_middle(f"shots/moving-{n:02d}.png")))
    # How late this machine shows the film's pictures (what was asked for, and when it was).
    late = [(int(b) - int(a)) / 1e6 for a, b, *_ in (l.split() for l in sh(f"dumpsys SurfaceFlinger --latency '{layer.strip()}'").splitlines()[1:] if len(l.split()) == 3) if 0 < int(b) < 1 << 62 and int(a) > 0]
    late = f"{sorted(late)[len(late) // 2]:.0f} ms after they're due, of {len(late)}" if late else f"not known ({layer.strip()[:80]})"
    seen = sorted(x for x in found if x is not None)
    # (How late says more about this machine, which draws everything itself, than about the app.)
    check("a sign that follows the picture is on with it", len(seen) >= 6, f"pictures behind: {found}; the film's own come {late}")


def sounds(pkg=PHONE):
    """The app is sending sound to the speaker right now."""
    out = sh("dumpsys media.audio_flinger"); p = pid(pkg)
    return bool(re.search(rf"(?m)^\s*\S*\s+\d+\s+yes\s+{p}\b", out) or re.search(rf"(?m)^.*\byes\b.*\b{p}\b", out))


def formats():
    """Which formats play here: is there a moving picture, is there sound, and what does the app say when there isn't?"""
    import formats as f, styled
    folder = os.path.join(os.path.dirname(FILM), "formats"); os.makedirs(folder, exist_ok=True)
    log("decoders: " + " ".join(sorted(set(re.findall(r"\b(?:c2|OMX)\.[\w.]*decoder[\w.]*", sh("dumpsys media.player") or ""))))[:1200])
    for n, t in FORMATS.items():
        f.make(folder, n); page(t["id"], t["name"]); play_button(); began = time.time()
        plays = wait(lambda: playing() and where() > 1.5, 30, 0.2); after = time.time() - began; time.sleep(6)
        seen = []
        for k in range(3):
            shot(f"format-{n}-{k + 1}"); p = f"shots/{shots:02d}-format-{n}-{k + 1}.png"; seen.append(styled.number(p, in_the_middle(p))); time.sleep(0.7)
        moves = None not in seen and len(set(seen)) > 1; says = "" if moves else " | ".join(texts().split(" | ")[:9])[:300]
        check(f"{f.ALL[n][0]}: plays with its picture", moves, f"{'' if plays else 'never '}playing after {after:.0f} s; pictures {seen}; at {film()}; {'' if moves else 'on screen: ' + says}")
        check(f"{f.ALL[n][0]}: and with its sound", sounds(), "")
        key("KEYCODE_BACK"); time.sleep(1); key("KEYCODE_BACK"); time.sleep(1); os.remove(os.path.join(folder, n + f.ALL[n][4]))


def on_screen(name):
    """Which of the film's pictures are on screen, three times: they go on when it plays."""
    import styled
    seen = []
    for k in range(3): shot(f"{name}-{k + 1}"); p = f"shots/{shots:02d}-{name}-{k + 1}.png"; seen.append(styled.number(p, in_the_middle(p))); time.sleep(0.7)
    return None not in seen and len(set(seen)) > 1, seen


def donghua():
    """Copies in a format this device can't show by itself (HEVC with ten bits, as most Chinese animation), next to one that's easy for it."""
    import formats as f
    folder = os.path.join(os.path.dirname(FILM), "formats"); os.makedirs(folder, exist_ok=True)
    for n in ("hevc10", "avc"): f.make(folder, n)
    for t, what in ((DONGHUA, "the copies say what they are"), (UNNAMED, "they don't say")):
        since = time.time(); page(t["id"], t["name"]); play_button(); began = time.time()
        if not wait(lambda: "PlayerActivity" in front(), 10, 0.5): play_button()
        plays = wait(lambda: playing() and where() > 1.5, 60, 0.2); after = time.time() - began; said = texts()[:200]; time.sleep(5)
        moves, seen = on_screen(t["name"].split()[1]); got = [p.split("/")[-1].split("?")[0] for at, p, _ in asked if at > since and "/formats/" in p]
        check(f"{what}: it plays with its picture", moves and sounds(), f"{'' if plays else 'never '}playing after {after:.0f} s ({said}); pictures {seen}; asked for {list(dict.fromkeys(got))}; {'' if moves else 'on screen: ' + texts()[:200]}")
        # (In the same quality. A better one would be worth it: the app decodes it itself.)
        if t is DONGHUA: check("the easy one is taken", "hevc10.mkv" not in got, "")
        key("KEYCODE_BACK"); time.sleep(1)
        if "PlayerActivity" in front(): key("KEYCODE_BACK")
        time.sleep(6)  # (the screen turns back)


def changed(before, after, x, y, w, h):
    """How much of that part of the screen isn't what it was (0 to 1)."""
    def part(p): return subprocess.run(["ffmpeg", "-v", "error", "-i", p, "-vf", f"crop={int(w)}:{int(h)}:{int(x)}:{int(y)},format=rgb24", "-f", "rawvideo", "-"], capture_output=True).stdout
    a, b = part(before), part(after)
    return sum(abs(a[i] - b[i]) > 40 or abs(a[i + 1] - b[i + 1]) > 40 or abs(a[i + 2] - b[i + 2]) > 40 for i in range(0, min(len(a), len(b)) - 2, 3)) * 3 / max(1, len(a))


def picture(name): shot(name); return f"shots/{shots:02d}-{name}.png"
def dp(): return int(re.findall(r"\d+", sh("wm density"))[-1]) / 160


def glances():
    """A finger on the seek bar, and across the picture: what the film shows there, before it goes there."""
    page(); play_button()
    if not check("the film plays", wait(lambda: playing() and where() > 3, 60), f"{film()}"): return shot("no-film")
    headset("pause"); time.sleep(2); controls(); time.sleep(1); on = nodes(); d = dp(); before = picture("bar-before")
    left = next((n for n in on if re.fullmatch(r"0:\d\d", n[0])), None); right = next((n for n in on if n[0] == "10:00"), None)
    if not check("the bar is there", left and right, f"{on}"): return
    a, b, y = left[1] + 37 * d, right[1] - 43 * d, left[2]
    def x(part): return int(a + (b - a) * part)
    def finger(what, px, py): sh(f"input motionevent {what} {int(px)} {int(py)}")
    began = where(); finger("DOWN", x(0.1), y)
    for k in range(1, 11): finger("MOVE", x(0.1 + 0.05 * k), y)
    time.sleep(2); there = picture("bar-dragging"); new = changed(before, there, x(0.6) - 90 * d, y - 135 * d, 180 * d, 90 * d)
    check("dragging on the bar shows what's there", new > 0.6, f"{new:.0%} of the place above the finger is new"); check("the film waits for you to let go", abs(where() - began) < 1, f"{began:.0f} -> {where():.0f}")
    finger("UP", x(0.6), y); check("and goes there", wait(lambda: abs(where() - 360) < 15, 10), f"{film()}"); time.sleep(3)
    size = [int(v) for v in re.findall(r"cur=(\d+)x(\d+)", sh("dumpsys window displays"))[0]]
    before = picture("across-before"); began = where(); finger("DOWN", size[0] * 0.7, size[1] * 0.35)
    for k in range(1, 9): finger("MOVE", size[0] * (0.7 - 0.05 * k), size[1] * 0.35)
    time.sleep(2); there = picture("across-dragging"); new = changed(before, there, size[0] / 2 - 100 * d, size[1] / 2 - 85 * d, 200 * d, 80 * d)
    check("dragging across the picture shows what's there", new > 0.5, f"{new:.0%} of the middle is new")
    finger("UP", size[0] * 0.3, size[1] * 0.35); check("and goes there, too", wait(lambda: 15 < began - where() < 120, 10), f"{began:.0f} -> {where():.0f}"); time.sleep(2); shot("across-after")


def copies(type, id, video):
    """The list of what there is for it, from a link."""
    log(sh(f"am start -a android.intent.action.VIEW -d 'stremio:///detail/{type}/{id}/{video}' -p {PHONE}").strip().replace("\n", " ")[:300])


def nowhere():
    """A show no addon can be asked for: why, YouTube, and a link of one's own that plays. And a film that's only to be had elsewhere."""
    copies("series", "tmdb:90000001", "tmdb:90000001:1:1"); told = wait(lambda: find("Your addons don't know this show"), 60); shot("nowhere"); check("it says why there's nothing", bool(told), texts()[:400])
    if not told: return
    tap("Look on YouTube"); away = wait(lambda: PHONE not in front(), 20); time.sleep(6); shot("on-youtube"); check("YouTube is looked at", bool(away), front()); key("KEYCODE_BACK"); time.sleep(2)
    if PHONE not in front(): icon(); time.sleep(3)
    tap("Tell me when it's there"); check("it's waited for", bool(wait(lambda: find("You'll be told"), 10)), texts()[:300]); shot("waited-for")
    tap("Add a link"); wait(lambda: find("A magnet link"), 10); type_in(next(n[0] for n in nodes() if "magnet:?xt" in n[0]), f"{HOST}/film.mkv"); shot("a-link-of-ones-own"); tap("Add", exact=True)
    there = wait(lambda: find("Your link"), 20); shot("its-in-the-list"); check("the link is in the list", bool(there), texts()[:300])
    if there: tap("Your link"); check("and plays", wait(lambda: playing() and where() > 2, 60), f"{film()}"); key("KEYCODE_BACK"); time.sleep(1); "PlayerActivity" in front() and key("KEYCODE_BACK")
    upright(); page("kscheck40", "Check elsewhere"); tap("Choose stream"); there = wait(lambda: find("Watch it elsewhere"), 40); shot("elsewhere"); check("where else it is", bool(there and find("Netflix")), texts()[:300])
    if not there: return
    tap("Tell me when it's there"); wait(lambda: find("You'll be told"), 10)
    tap("Netflix"); check("a tap goes there", bool(wait(lambda: PHONE not in front(), 20)), front()); time.sleep(4); shot("on-netflix"); key("KEYCODE_BACK"); time.sleep(2)
    # All that's waited for, with what's coming; and no longer.
    if PHONE not in front(): icon(); time.sleep(3)
    for _ in range(4):
        if find("Library", exact=True): break
        key("KEYCODE_BACK"); time.sleep(1.5)
    tap("Library", exact=True); time.sleep(1.5); tap("Upcoming", exact=True); there = wait(lambda: find("You'll be told when it's there") and find("Check elsewhere"), 10); shot("all-thats-waited-for"); check("it's listed with what's coming", bool(there), texts()[:300])
    if there: tap("No longer wait for Check elsewhere"); check("and can be let go", bool(wait(lambda: not find("You'll be told"), 8)), texts()[:200])


def readable():
    """A show in a language you don't speak: the copy with English subtitles comes first and Play takes it, not the Russian one, nor another season's. And from one with none the player leads to it."""
    srt = os.path.join(os.path.dirname(FILM), "readable.srt")
    # (Lines as a film has them. One that began long before the place it's started at, nobody comes across.)
    at = lambda secs: f"00:{secs // 60:02d}:{secs % 60:02d}"
    with open(srt, "w") as f: f.write("\n".join(f"{n + 1}\n{at(n * 8)},000 --> {at(n * 8 + 7)},500\nYou can read this, line {n + 1}\n" for n in range(70)))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", FILM, "-i", srt, "-map", "0", "-map", "1", "-c", "copy", "-c:s", "srt", "-metadata:s:s:0", "language=eng", os.path.join(os.path.dirname(FILM), "readable.mkv")], check=True)
    took = lambda since, what: any(t > since and what in p for t, p, _ in asked)
    copies("series", "tt90000005", "tt90000005:1:5"); there = wait(lambda: find("S07E05"), 60); time.sleep(2); shot("what-you-can-read"); said = texts()
    if not check("all four copies are there", bool(there), said[:400]): return
    order = [said.find(x) for x in ("English subtitles", "S01E05 1080p WEB", "With subtitles in other languages, or none", "Russian subtitles", "By their names, these are other episodes", "S7E5")]
    check("what you can read is first, another season's last", -1 not in order and order == sorted(order), f"{order} {said[:700]}")
    since = time.time(); tap("Play · "); on = wait(lambda: playing() and where() > 4, 60); time.sleep(1); shot("play-took-it"); check("Play takes the one you can read", bool(on) and took(since, "/readable/") and not took(since, "/film.mkv?"), f"{film()} {[p for t, p, _ in asked if t > since][:6]}")
    key("KEYCODE_BACK"); time.sleep(1); "PlayerActivity" in front() and key("KEYCODE_BACK"); upright()
    # Another one, by hand. That it has none only turns out once it plays.
    copies("series", "tt90000005", "tt90000005:1:5"); wait(lambda: find("S07E05"), 60); since = time.time(); tap("S01E05 1080p WEB"); on = wait(lambda: playing() and took(since, "?quiet"), 60)
    if not check("the one without plays", bool(on), f"{film()}"): return shot("the-one-without")
    offer = wait(lambda: find("Another copy has them"), 45, 0.2); shot("another-copy-has-them"); was = where()
    if not check("another copy is offered", bool(offer), texts()[:300]): return
    since = time.time(); tap("Take that one"); changed = wait(lambda: took(since, "/readable/") and playing(), 60); time.sleep(6); shot("changed-to-it")
    check("a tap changes to it", bool(changed), f"{film()} {[p for t, p, _ in asked if t > since][:6]}"); check("from the same moment", was - 3 < where() < was + 90, f"{was:.0f} -> {where():.0f}")
    # (Lines are drawn into the picture, so there's no text to be found: this one is to be looked at. "You can read this, line 5" is the one from 32 seconds on.)
    time.sleep(6); shot("something-to-read")
    key("KEYCODE_BACK"); time.sleep(1); "PlayerActivity" in front() and key("KEYCODE_BACK"); upright()


def any_tv():
    """A TV at home without Kinostash on it: the film goes on there, the phone is its remote, and everything goes on with the phone's screen off."""
    import tv as television
    tv = television.Tv(); sh(f"am force-stop {PHONE}")
    # (Asking around ends at the emulator's own network. One that was there before is asked by itself.)
    who = sh(f"stat -c %U /data/data/{PHONE}").strip(); f = f"/data/data/{PHONE}/shared_prefs/home_tvs.xml"
    sh(f"mkdir -p {os.path.dirname(f)}; echo '<?xml version=\"1.0\" encoding=\"utf-8\" standalone=\"yes\" ?><map><string name=\"addresses\">10.0.2.2</string></map>' > {f}; chown -R {who}:{who} {os.path.dirname(f)}; restorecon -R {os.path.dirname(f)}; chmod 660 {f}")
    icon(); time.sleep(8); page(); play_button()
    if not check("the film plays on the phone", wait(lambda: playing() and where() > 5, 60), f"{film()}"): return shot("no-film")
    headset("pause"); time.sleep(2); controls(); at = where(); tap("Play on TV"); ok = wait(lambda: find("Check TV"), 15); shot("which-tv")
    if not check("the TV is found", ok, texts()[:300]): return
    tap("Check TV"); on = wait(lambda: tv.state == "PLAYING" and tv.at > 2, 40, 0.2); time.sleep(2); shot("tv-remote")
    if not check("it plays there", on, f"{tv.state}, told {tv.told}, {tv.url}, {tv.trouble}; on the phone: {texts()[:300]}"): return
    check("from where it was", abs(tv.at - at) < 25, f"{at:.0f} -> {tv.at:.0f}, told {tv.told}"); check("the phone's own player is closed", "PlayerActivity" not in front(), front())
    good, took, said = tv.screen("shots/on-the-tv.png"); check("there's a picture", good, f"after {took:.1f} s {said}; as {tv.header('Content-Type')}")
    # The phone's own buttons for what plays: headphones, the lock screen, and the volume keys.
    # (What's shown there can't be read while its time moves on: Android says what it was given, and there's the picture.)
    key("KEYCODE_HOME"); time.sleep(2); sh("cmd statusbar expand-notifications"); wait(lambda: "NotificationShade" in sh("dumpsys window | grep mCurrentFocus"), 20); time.sleep(5); shot("tv-in-the-notifications")
    has = next((r for r in sh("dumpsys notification --noredact").split("NotificationRecord(")[1:] if f"pkg={PHONE} " in r and "On Check TV" in r), ""); names = re.findall(r'\[\d\] "([^"]*)" ->', has); check("it's in the notifications", "Pause" in names and "Stop" in names, f"{names} {has[:200]}"); sh("cmd statusbar collapse"); time.sleep(3)
    headset("pause"); check("pause on the phone pauses the TV", wait(lambda: tv.state == "PAUSED_PLAYBACK", 8, 0.2), f"{tv.state} {tv.told[-3:]}"); time.sleep(1)
    headset("play"); check("and play plays it", wait(lambda: tv.state == "PLAYING", 8, 0.2), f"{tv.state} {tv.told[-3:]}")
    was = tv.volume; key("KEYCODE_VOLUME_UP"); check("the volume keys are the TV's", wait(lambda: tv.volume > was, 8, 0.2), f"{was} -> {tv.volume}")
    # The screen goes off, and stays off for a while.
    key("KEYCODE_SLEEP"); time.sleep(5); sh("dumpsys battery unplug; dumpsys deviceidle force-idle"); time.sleep(60)
    good, took, said = tv.screen("shots/on-the-tv-screen-off.png"); check("the TV still gets its film with the phone's screen off", good and took < 15, f"after {took:.1f} s {said}; {tv.state}")
    sh("dumpsys deviceidle unforce; dumpsys battery reset"); key("KEYCODE_WAKEUP"); sh("wm dismiss-keyguard"); time.sleep(2)
    icon(); time.sleep(3)
    if find("Close", exact=True): tap("Close", exact=True); time.sleep(2)  # (the remote, still open from before)
    shot("tv-bar"); check("the app says what's on", bool(find("On Check TV")), texts()[:300])
    tap("On Check TV"); time.sleep(2); tap("Forward 10 seconds", exact=True); check("the remote jumps", wait(lambda: any(t.startswith("Seek") for t in tv.told[-3:]), 8, 0.2), f"{tv.told[-4:]}"); end = tv.at
    tap("Stop", exact=True); check("stop stops it", wait(lambda: tv.state == "STOPPED", 8, 0.2), f"{tv.state}"); time.sleep(3); check("and the phone is done with it", not find("On Check TV"), texts()[:200]); shot("tv-over")
    # Back on the phone, from there.
    page(); time.sleep(3); shot("tv-resume"); check("it can be gone on with on the phone", "Resume" in texts(), texts()[:300]); play_button(); check("from where the TV was", wait(lambda: playing() and abs(where() - end) < 25, 40), f"{end:.0f} -> {where():.0f}")


def skips():
    """Ten seconds back and forward, again and again, with a host that takes a second to answer anything: it's loaded ahead, and what was shown stays."""
    page(SKIPS["id"], SKIPS["name"]); play_button()
    if not check("the film plays", wait(lambda: playing() and where() > 2, 60), f"{film()}"): return shot("no-film")
    time.sleep(12)
    # (What the player tells Android isn't enough: it says that it plays while it still waits. How long it does is in its log.)
    def waits(): return [int(m[1]) for m in re.finditer(r"KinostashPlayer.*goes on at \d+ after (\d+) ms", adb("logcat", "-d", "-v", "time"))]
    before = len(waits()); since = time.time()
    for how in ("fast-forward", "fast-forward", "rewind", "rewind", "rewind", "fast-forward", "fast-forward", "fast-forward", "fast-forward"): headset(how); time.sleep(2.5)
    again = [(round(t - since, 1), b >> 10) for t, p, b in asked if t > since and p.startswith("/slow/")]; took = waits()[before:]
    check("without asking its host again", not again, f"{again}")
    if took: check("skipping back and forward is there at once", len(took) >= 9 and max(took) < 2000 and sorted(took)[len(took) // 2] < 1000, f"{took} ms")  # (some of these machines are half as fast as others)
    else: log("(up to 1.32.0 it isn't in the log how long it waited)")
    headset("pause"); time.sleep(1); controls(); shot("loaded-ahead"); log(f"in all it was asked {[(round(t - since, 1), b >> 10) for t, p, b in asked if p.startswith('/slow/')]}, and sent {sent.get('/slow/film.mkv', 0) >> 20} MB")
    # Somewhere it hasn't been yet: that takes as long as it takes, and it's loaded from there on.
    key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    kept = sh(f"run-as {PHONE} du -k cache/watching 2>/dev/null || du -k /data/data/{PHONE}/cache/watching").strip().replace("\n", " ")[-200:]; log(f"kept after leaving: {kept}")


def damaged():
    """One of the people who share a film sends something else now and then: its download is right all the same. And one that's damaged afterwards plays on, and is put right meanwhile."""
    if not shutil.which("aria2c"): return log("(no aria2c here)")
    with open(FILM, "rb") as f: right = hashlib.file_digest(f, "sha1").hexdigest()
    honest = subprocess.Popen(["aria2c", "--seed-ratio=0.0", "--check-integrity=true", "--enable-dht=false", "--enable-dht6=false", "--bt-enable-lpd=false", "--enable-peer-exchange=false", "--disable-ipv6=true",
                               f"--listen-port={PEER_PORT + 1}", "--max-overall-upload-limit=4M", f"--dir={os.path.dirname(FILM)}", FILM + ".big.torrent"], stdout=open("shots/aria2-big.txt", "w"), stderr=subprocess.STDOUT)
    liar = Liar(PEER_PORT + 2); liar.start()
    def item(): return next((d for d in json.loads(sh(f"cat /data/data/{PHONE}/files/offline_downloads.json") or "[]") if d.get("videoId") == WRONG["id"]), {})
    try:
        page(WRONG["id"], WRONG["name"]); download_button(); since = time.time()
        done = wait(lambda: item().get("status") == "COMPLETED", 240, 3); d = item(); at = d.get("filePath") or ""; now = sh(f"sha1sum '{at}'").split()[:1]
        said = [l.split("): ", 1)[-1][:200] for l in adb("logcat", "-d", "-v", "time").splitlines() if "DownloadEngine:" in l][-4:]
        check("the download is finished", bool(done), f"{d.get('status')} {d.get('error')} after {time.time() - since:.0f} s; {said}"); check("and all of it is right", now == [right], f"{liar.wrong} of the {liar.sent} blocks from one of them were wrong; {now}")
        if not done: return shot("not-finished")
        # Something else in the middle of the file, twenty seconds into the film (as downloads up to 1.32.0 can have).
        size = os.path.getsize(FILM); sh(f"dd if=/dev/urandom of='{at}' bs=4096 seek={size // 30 // 4096} count=40 conv=notrunc"); check("(it's damaged now)", sh(f"sha1sum '{at}'").split()[:1] != [right])
        icon(); time.sleep(3); page(WRONG["id"], WRONG["name"]); play_button()
        on = wait(lambda: playing() and where() > 32, 90, 0.5); check("the player goes on behind the damaged place", bool(on), f"{film()} {texts()[:200]}"); shot("behind-the-damaged-place")
        check("and it's repaired meanwhile", bool(wait(lambda: sh(f"sha1sum '{at}'").split()[:1] == [right], 90, 3)), f"{item().get('damaged')} {item().get('repair')} {item().get('error')}"); time.sleep(3); shot("repaired")
        # (As a download from before they were compared with their checksums.)
        def as_before():
            f = json.loads(sh(f"cat /data/data/{PHONE}/files/offline_downloads.json")); sh(f"am force-stop {PHONE}; rm -f '{os.path.dirname(at)}/checksums'"); time.sleep(1)
            for x in f: x.pop("damaged", None); x.pop("repair", None); x["positionMs"] = 0
            with open("list.json", "w") as o: json.dump(f, o)
            adb("push", "list.json", f"/data/data/{PHONE}/files/offline_downloads.json"); sh(f"chown $(stat -c %u:%g /data/data/{PHONE}/files) /data/data/{PHONE}/files/offline_downloads.json; restorecon /data/data/{PHONE}/files/offline_downloads.json")
        # Nothing but rubbish from half a minute into it to its end: that's not the end of the film. It's put right, and goes on by itself.
        key("KEYCODE_BACK"); time.sleep(2)
        if "PlayerActivity" in front(): key("KEYCODE_BACK"); time.sleep(2)
        as_before()
        sh(f"dd if=/dev/urandom of='{at}' bs=65536 seek={size // 20 // 65536} count={(size - size // 20) // 65536} conv=notrunc", 120)
        icon(); time.sleep(4); page(WRONG["id"], WRONG["name"]); play_button()
        # (It's repaired from the moment it's found, before the film gets there. Is that done in time it just goes on, else it says so, and goes on by itself.)
        said = []; began = time.time()
        def beyond():
            if not said and "This download is damaged" in texts(): said.append(round(time.time() - began)); shot("breaks-off")
            return playing() and where() > 45
        on = wait(beyond, 260, 1); check("where it breaks off isn't the end of it, it goes on by itself", bool(on), f"{film()} {front()}, said that it's being repaired after {said} s; {texts()[:200]}"); shot("goes-on")
        if not check("all of it is right again", bool(wait(lambda: sh(f"sha1sum '{at}'").split()[:1] == [right], 60, 3)), f"{item().get('damaged')} {item().get('repair')} {item().get('error')}"):
            log(sh(f"ls -laR '{os.path.dirname(at)}' /data/data/{PHONE}/files/stremio-server/torrents /data/data/{PHONE}/files/stremio-server/stremio-cache /data/data/{PHONE}/files/stremio-server/bin; tail -c 1500 /data/data/{PHONE}/files/problems.log"))
        # One wrong byte in the middle of a picture: no reader notices that. As a download from before they were compared, it's compared once it's on.
        key("KEYCODE_BACK"); time.sleep(2)
        if "PlayerActivity" in front(): key("KEYCODE_BACK"); time.sleep(2)
        as_before(); sh(f"printf x | dd of='{at}' bs=1 seek={size * 6 // 10} conv=notrunc"); check("(one byte of it is wrong now)", sh(f"sha1sum '{at}'").split()[:1] != [right]); adb("logcat", "-c")
        icon(); time.sleep(4); page(WRONG["id"], WRONG["name"]); play_button(); check("it plays", wait(lambda: playing() and where() > 2, 60, 0.5), f"{film()}")
        check("what nobody notices is found and put right, too", bool(wait(lambda: sh(f"sha1sum '{at}'").split()[:1] == [right], 90, 3)), f"{item().get('damaged')} {item().get('repair')} {item().get('error')}"); check("and it plays on", playing(), f"{film()}")
        # And by hand, from the list of downloads: it says how far that is and how long it still takes, and in the end what came of it.
        key("KEYCODE_BACK"); time.sleep(2)
        if "PlayerActivity" in front(): key("KEYCODE_BACK"); time.sleep(2)
        def a_third_wrong(): sh(f"dd if=/dev/urandom of='{at}' bs=65536 seek={size // 3 // 65536} count={size // 3 // 65536} conv=notrunc", 120); check("(a third of it is wrong now)", sh(f"sha1sum '{at}'").split()[:1] != [right])
        as_before(); a_third_wrong()
        def by_hand(): tap("More", 25, exact=True); time.sleep(1.5); shot("the-menu"); tap("Check for damage", exact=True)
        def long_press(): n = [x for x in nodes() if WRONG["name"] in x[0]][-1]; sh(f"input swipe {n[1]} {n[2]} {n[1]} {n[2]} 900"); time.sleep(1.5); tap("Check for damage", exact=True)
        icon(); time.sleep(4); tap("Downloads", 25, exact=True); tap(WRONG["name"], 25); time.sleep(2); by_hand(); began = time.time(); said = []; pictured = False
        while time.time() - began < 240 and (time.time() - began < 3 or item().get("repair")):
            for t in re.findall(r"android\.text=\S+ \(([^)]*)\)", sh("dumpsys notification --noredact")):
                if WRONG["name"] in t and t not in [x[1] for x in said]: said.append((round(time.time() - began), t))
            if not pictured and any("epairing" in t for _, t in said) and "left" in said[-1][1]: pictured = True; shot("repaired-by-hand")
            time.sleep(1)
        took = time.time() - began; check("checked by hand, it's put right", sh(f"sha1sum '{at}'").split()[:1] == [right], f"after {took:.0f} s; {item().get('damaged')} {item().get('repair')} {item().get('error')}")
        check("the notification says how long it takes", any(re.search(r"Repairing .* (under a minute|\d+ min) left", t) for _, t in said), f"{said}")
        check("and the list what came of it", wait(lambda: re.search(r"\d+ damaged parts repaired", texts()), 20, 1), texts()[:300]); shot("what-came-of-it")
        # Watched meanwhile: it plays, and under its title it says how long that takes. (For the eye: the controls aren't there for long enough to be read otherwise.)
        a_third_wrong(); by_hand(); wait(lambda: any("epairing" in t for t in re.findall(r"android\.text=\S+ \(([^)]*)\)", sh("dumpsys notification --noredact"))), 30, 1); tap("Play", 15, exact=True)
        check("it plays while it's repaired", wait(lambda: playing() and where() > 1, 40, 0.5), f"{film()} {front()}"); time.sleep(3); w, h = max(size_ := [int(v) for v in re.findall(r"\d+", sh("wm size").split(":")[-1])]), min(size_)
        sh(f"input tap {w * 45 // 100} {h * 30 // 100}"); time.sleep(0.4); shot("watched-while-its-repaired"); check("and it's right in the end", wait(lambda: not item().get("repair") and sh(f"sha1sum '{at}'").split()[:1] == [right], 120, 3), f"{item().get('damaged')} {item().get('repair')} {item().get('error')}")
        key("KEYCODE_BACK"); time.sleep(2)
        if "PlayerActivity" in front(): key("KEYCODE_BACK"); time.sleep(2)
        long_press(); time.sleep(2); check("a long press opens it as well, and nothing is played by that", "PlayerActivity" not in front(), front())
        check("a second time there's nothing to find", wait(lambda: "No damage found" in texts(), 120, 2), texts()[:300]); shot("no-damage")
    finally: honest.kill(); key("KEYCODE_BACK"); time.sleep(1)


def glances_tv():
    """The remote on the TV's seek bar: a press jumps, holding looks for a place, and the film goes there once."""
    tv_ready(); icon(TV, ".tv.TvActivity"); time.sleep(12)
    if not check("the remote gets to the film", go_to("Check film"), front()): return shot("tv-not-on-the-film")
    tv_play("film")
    # (It goes on from where the part before left it: it has to move, not only to be somewhere.)
    def moves(): was = where(TV); time.sleep(1); return playing(TV) and where(TV) > was + 0.5 and where(TV) > 3
    if not check("the film plays on the TV", wait(moves, 90), f"{film(TV)}"): return shot("tv-no-film")
    key("KEYCODE_MEDIA_PAUSE"); time.sleep(3); began = where(TV); shows = "Audio & subtitles" in texts(); key("KEYCODE_BACK"); time.sleep(2)
    check("the first Back takes the buttons away", shows and "Audio & subtitles" not in texts(), f"there before: {shows}")
    key("KEYCODE_DPAD_RIGHT"); check("a press goes ten seconds on", wait(lambda: abs(where(TV) - began - 10) < 1, 5, 0.2), f"{began:.1f} -> {where(TV):.1f}")
    time.sleep(3); key("KEYCODE_DPAD_UP"); time.sleep(1); key("KEYCODE_DPAD_UP"); time.sleep(2); d = dp(); before = picture("tv-bar"); began = where(TV); seen = []
    hold = threading.Thread(target=lambda: sh("end=$(($(date +%s) + 12)); while [ $(date +%s) -lt $end ]; do input keyevent KEYCODE_DPAD_RIGHT; done")); hold.start(); time.sleep(3)
    while hold.is_alive() and len(seen) < 3:
        at = where(TV); p = picture(f"tv-looking-{len(seen)}"); size = [int(v) for v in subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=width,height", "-of", "csv=p=0", p], capture_output=True, text=True).stdout.strip().split(",")[:2]]
        seen.append((round(changed(before, p, 0, size[1] - 320 * d, size[0], 110 * d), 2), at))
    hold.join(); check("holding shows what's there", any(s[0] > 0.12 for s in seen), f"{seen}"); check("the film waits for you to let go", len({round(s[1]) for s in seen}) == 1 and abs(seen[0][1] - began - 10) < 1, f"from {began:.1f}")  # (the first press jumps at once: this remote can't hold a button)
    check("and goes there", wait(lambda: where(TV) > began + 60, 8, 0.3), f"{began:.1f} -> {where(TV):.1f}"); time.sleep(3); shot("tv-there"); tv_leave()


def sound_tv():
    """Films that have only Dolby's sound, or DTS's, on the TV: is there any?"""
    import formats as f
    folder = os.path.join(os.path.dirname(FILM), "formats"); os.makedirs(folder, exist_ok=True)
    for n in ("eac3", "dts"): f.make(folder, n, 90)
    tv_ready(); icon(TV, ".tv.TvActivity"); time.sleep(12)
    if not check("the remote gets to the row", go_to("Check film"), front()): return shot("tv-not-on-the-film")
    for n in ("eac3", "dts"):
        if not check(f"the remote gets to {n}", go_to(f"Check {n}", "KEYCODE_DPAD_RIGHT", 40), front()): return shot("tv-not-on-the-film")
        tv_play("film"); plays = wait(lambda: playing(TV) and where(TV) > 1.5, 90, 0.2); time.sleep(3); heard = sounds(TV); shot(f"tv-{n}")
        check(f"{f.ALL[n][0]}: the TV plays it with its sound", plays and heard, f"{film(TV)}, sound: {heard}"); tv_leave()


def styled_tv():
    """The same on the TV."""
    import styled
    if not os.path.exists(STYLED_FILM): styled.make(STYLED_FILM)
    tv_ready(); icon(TV, ".tv.TvActivity"); time.sleep(12)
    if not check("the remote gets to the film", go_to("Check film") and go_to("Check styled", "KEYCODE_DPAD_RIGHT", 24), front()): return shot("tv-not-on-the-film")
    tv_play("film"); check("the film plays on the TV", wait(lambda: playing(TV) and where(TV) > 0.5, 90, 0.2), f"{film(TV)}")
    looks_right(TV, "on the TV")


def frozen():
    """The streaming server stops answering, in the middle of a film and of a download: both go on by themselves."""
    def servers(): return [p for p in sh("pgrep -f stremionode").split() if "T" not in sh(f"cut -d')' -f2 /proc/{p}/stat")]
    def freeze():
        was = servers(); sh(f"kill -STOP {' '.join(was)}"); log("frozen:", was, "answers:", answers()); return time.time()
    seed(); page("kscheck2", "Check torrent"); play_button()
    if check("the torrent plays", wait(lambda: playing() and where() > 2, 150), f"{film()}"):
        time.sleep(8); since = freeze()
        # Somewhere in the film that isn't there yet.
        for _ in range(12): key("KEYCODE_MEDIA_FAST_FORWARD"); time.sleep(0.15)
        time.sleep(1); to = where(); shot("frozen")
        new = wait(servers, 60, 1); there = time.time() - since
        check("the server's started afresh", bool(new), f"after {there:.0f} s: {new}")
        on = wait(lambda: playing() and where() > to + 3, 90, 1)
        check("the film goes on", bool(on), f"{time.time() - since:.0f} s after it froze, from {to:.0f} s of the film: {film()}; on screen: {texts()[:200]}"); shot("goes-on")
        time.sleep(15); check("and stays on", playing() and where() > to + 14, f"{film()}")
        key("KEYCODE_BACK"); time.sleep(1)
        if "PlayerActivity" in front(): key("KEYCODE_BACK")
    limited(); page("kscheck14", "Check torrent"); time.sleep(3); download_button()
    def far(): m = re.search(r"Downloading (\d+)%", texts()); return int(m[1]) if m else -1
    if not check("a download gets going", wait(lambda: far() >= 6, 90, 1), texts()[:200]): return
    had = far(); since = freeze(); seen = []
    def on(): seen.append((round(time.time() - since), far())); return seen[-1][1] >= had + 4
    check("the download goes on", bool(wait(on, 120, 2)), f"from {had}%: {seen}")


def torrents():
    """The same with the speed limit, again and again, each time with a new server: does it ever get stuck?"""
    limited(); stuck = 0; rounds = 16
    for n in range(rounds):
        sh(f"am force-stop {PHONE}"); sh(f"rm -rf /data/media/0/Android/data/{PHONE}/files/Movies/*; rm -f /data/data/{PHONE}/files/offline_downloads.json*"); icon(); time.sleep(5)
        page("kscheck14", "Check torrent"); time.sleep(3); download_button(); began = time.time(); ok = True
        # (When it does, it's within the first seconds.)
        while time.time() - began < 18 and ok: time.sleep(2); ok = answers() or answers()
        m = re.search(r"Downloading (\d+)%", texts()); log(f"round {n}: {m[0] if m else '?'} after {time.time() - began:.0f} s, the server answers: {ok}")
        if not ok: stuck += 1; server_look()
        if stuck == 3: break
    check("the streaming server never gets stuck", stuck == 0, f"stuck {stuck} times of {n + 1}")


def torrent_limited():
    """The same with a speed limit of 3 MB a second: what comes in faster than that has to wait somewhere."""
    limited(); torrent()


def limited():
    prefs = f"/data/data/{PHONE}/shared_prefs/downloads.xml"; sh(f"am force-stop {PHONE}"); time.sleep(1)
    old = sh(f"cat {prefs}"); log("settings of the downloads:", old.replace("\n", " ")[:300])
    line = '<long name="speed_limit" value="3145728" />'
    new = old.replace("</map>", line + "</map>") if "</map>" in old else f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?><map>{line}</map>"
    with open("downloads.xml", "w") as f: f.write(new)
    who = sh(f"stat -c %u /data/data/{PHONE}/files").strip(); adb("push", "downloads.xml", "/data/local/tmp/downloads.xml")
    sh(f"cp /data/local/tmp/downloads.xml {prefs} && chown {who}:{who} {prefs} && chmod 660 {prefs} && restorecon {prefs}"); icon(); time.sleep(8)


def torrent():
    """A real torrent is downloaded, from people all over the world: how fast, and does the streaming server find room for what comes in?"""
    page("kscheck14", "Check torrent"); time.sleep(6); download_button(); began = time.time(); seen = []
    def far():
        m = re.search(r"Downloading (\d+)%", texts()); seen.append((round(time.time() - began), int(m[1]) if m else texts()[-160:] if not seen else None))
        return "Downloaded" in texts()
    here = wait(far, 420, 2); took = time.time() - began
    server = sh("logcat -d -s StremioServer:I", timeout=60); full = server.count("circular buf is full")
    shot("torrent"); log("how far, by seconds:", [x for x in seen if x[1] is not None][:60])
    check("a torrent is downloaded", bool(here), f"{276134947 / took / 1e6:.1f} MB a second ({took:.0f} s)")
    check("the server had room for all that came in", full == 0, f"no room {full} times")
    if here:
        speed0 = sh(f"find /data/media/0/Android/data/{PHONE}/files -size +200M | head -1").strip(); log("its file:", speed0, sh(f"sha1sum '{speed0}'", 120).split()[0] if speed0 else "")


def frames(pkg):
    """The last frames it drew: how long its own main thread took for each, in ms (from the touch to handing it over to be drawn)."""
    out, took = sh(f"dumpsys gfxinfo {pkg} framestats", timeout=30), []
    for block in out.split("---PROFILEDATA---")[1::2]:
        lines = [l.strip().rstrip(",").split(",") for l in block.strip().splitlines()]
        head = lines[0]; at = {n: i for i, n in enumerate(head)}
        for l in lines[1:]:
            if len(l) < len(head) or l[at["Flags"]] != "0": continue  # (others are first frames of a window, which take their time)
            took.append((int(l[at["SyncQueued"]]) - int(l[at["HandleInputStart"]])) / 1e6)
    return took


def smooth(pkg, what, gestures, usual_most, most):
    """How long the app's main thread needs for each frame while [gestures] go on. (Drawing them is the emulator's own business.)"""
    all = []
    for g in gestures:
        sh(f"dumpsys gfxinfo {pkg} reset"); sh(g); time.sleep(1.3); all += frames(pkg); there()
    all.sort(); at = lambda q: all[min(len(all) - 1, int(len(all) * q))] if all else -1
    slow = sum(1 for x in all if x > 16)
    note = f"{len(all)} frames ({len(all) // len(gestures)} each): half under {at(.5):.1f} ms, 90% under {at(.9):.1f}, 99% under {at(.99):.1f}, the longest {at(1):.0f}; {slow} over 16 ms"
    check(f"{what}: it's smooth", len(all) > 30 and at(.9) < usual_most and at(.99) < most, note)


def moving(on=True):
    """Animations on (they're off for the other parts, which are quicker without)."""
    for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): sh(f"settings put global {scale} {int(on)}")


def small(w, h):
    """The same screen with a quarter of the dots. (All drawing is done by the processor here: with all of them it's a dozen frames a second, with no time between them.)"""
    d = int(re.findall(r"density: (\d+)", sh("wm density"))[-1])
    sh(f"wm size {w // 2}x{h // 2}; wm density {d // 2}"); time.sleep(5); log(f"{w // 2} x {h // 2} at {d // 2} dpi")


def scroll():
    """Home, thrown down and up, with a library and a history of years: every frame in time."""
    moving()
    for _ in range(2): sh(f"am force-stop {PHONE}"); doing("the icon", icon, rest=12)
    sh(f"am force-stop {PHONE}"); years(PHONE); small(720, 1600); icon(); time.sleep(15)
    down, up = "input swipe 180 650 180 175 120", "input swipe 180 175 180 650 120"
    smooth(PHONE, "Home for the first time", [down] * 8, 8, 40)
    smooth(PHONE, "Home again", [up] * 8 + [down] * 8, 6, 30)
    shot("thrown-down")
    # What takes the longest, for sampled.py.
    sh(f"rm -f /data/local/tmp/scroll.trace; am profile start --sampling 500 $(pidof -s {PHONE}) /data/local/tmp/scroll.trace")
    for g in [up] * 4 + [down] * 4: sh(g); time.sleep(0.8)
    sh(f"am profile stop $(pidof -s {PHONE})"); time.sleep(4); adb("pull", "/data/local/tmp/scroll.trace", "shots/scroll.trace")
    for _ in range(9): sh(up); time.sleep(0.5)
    smooth(PHONE, "a row, sideways", ["input swipe 325 650 40 650 120"] * 6 + ["input swipe 40 650 325 650 120"] * 6, 6, 30)
    if tap("Library", 6, exact=True, needed=False): time.sleep(4); smooth(PHONE, "Library", [down] * 6 + [up] * 6, 6, 40); shot("thrown-library")
    moving(False)


def scroll_tv():
    """The TV's Home, with the remote: down the rows, and along them."""
    moving(); tv_ready()
    for _ in range(2): sh(f"am force-stop {TV}"); doing("the icon", icon, TV, ".tv.TvActivity", rest=12)
    sh(f"am force-stop {TV}"); years(TV); small(1920, 1080); icon(TV, ".tv.TvActivity"); time.sleep(15)
    smooth(TV, "the TV's Home, down", ["input keyevent KEYCODE_DPAD_DOWN"] * 14, 9, 45)
    smooth(TV, "the TV's Home, along a row", ["input keyevent KEYCODE_DPAD_RIGHT"] * 14, 9, 45)
    sh(f"rm -f /data/local/tmp/scroll.trace; am profile start --sampling 500 $(pidof -s {TV}) /data/local/tmp/scroll.trace")
    for g in ["UP", "UP", "UP", "RIGHT", "RIGHT", "RIGHT", "DOWN", "DOWN", "DOWN"]: key("KEYCODE_DPAD_" + g); time.sleep(0.7)
    sh(f"am profile stop $(pidof -s {TV})"); time.sleep(4); adb("pull", "/data/local/tmp/scroll.trace", "shots/scroll-tv.trace"); shot("tv-scrolled")


def used():
    """The classes and methods an evening needs, from the tap on the icon on, for app/src/main/baseline-prof.txt."""
    sh(f"cmd package compile --reset {PHONE}")
    for _ in range(4): sh(f"am force-stop {PHONE}"); doing("the icon", icon, rest=7)
    for y1, y2 in ((1300, 400), (1300, 400), (400, 1300), (400, 1300)): doing("a swipe", sh, f"input swipe 360 {y1} 360 {y2} 250")
    doing("the film's page", page); doing("play", play_button); wait(playing, 40); time.sleep(6); there()
    for _ in range(2): doing("back", key, "KEYCODE_BACK", rest=3)
    used_methods(PHONE)
    for word in ("Library", "Downloads", "Groups", "Settings", "Home", "Discover"): doing(word, lambda: tap(word, 6, exact=True, needed=False), rest=3); shot("tab-" + word)
    used_methods(PHONE)


def used_tv():
    """The same for the TV app, for tv/src/main/baseline-prof.txt."""
    tv_ready(); sh(f"cmd package compile --reset {TV}")
    for _ in range(4): sh(f"am force-stop {TV}"); doing("the icon", icon, TV, ".tv.TvActivity", rest=8)
    for code in ["KEYCODE_DPAD_DOWN"] * 3 + ["KEYCODE_DPAD_RIGHT"] * 4 + ["KEYCODE_DPAD_UP"] * 2: doing(code, key, code, rest=0.8)
    sh(f"am force-stop {TV}"); doing("the icon", icon, TV, ".tv.TvActivity", rest=10)
    if go_to("Check film"): tv_play("film"); wait(lambda: playing(TV), 40); time.sleep(6)
    for _ in range(2): doing("back", key, "KEYCODE_BACK", rest=3)
    used_methods(TV)


def memory(pkg=PHONE):
    """How much of the phone's memory it holds, in MB, and in how many pictures."""
    out = sh(f"dumpsys meminfo {pkg}")
    n = {k: int(v) // 1024 for k, v in re.findall(r"(TOTAL PSS|Java Heap|Native Heap|Graphics|Code):\s+(\d+)", out)}
    return str(n)


def scrolled():
    """Home, scrolled slowly down and up again: the memory it takes, and that it holds."""
    sh(f"am force-stop {PHONE}"); icon(); time.sleep(12)
    log("at first: " + memory())
    with open("shots/bitmaps.txt", "w") as f: f.write(sh(f"dumpsys meminfo {PHONE}"))
    for n in range(12):
        doing(f"down {n + 1}", sh, "input swipe 360 1200 360 900 700", rest=2); log("   " + memory())
    shot("scrolled-down")
    with open("shots/bitmaps-down.txt", "w") as f: f.write(sh(f"dumpsys meminfo {PHONE}"))
    for n in range(4): doing(f"up {n + 1}", sh, "input swipe 360 600 360 1400 300", rest=2)
    log("at last: " + memory())
    for y1, y2 in ((1300, 400), (1300, 400), (1300, 400), (400, 1300), (400, 1300)): doing("a quick one", sh, f"input swipe 360 {y1} 360 {y2} 250")
    shot("scrolled")


def busy(pkg, secs=10):
    """How much of one of the processor's cores the app keeps busy (its streaming server is a process of its own)."""
    def used():
        out = sh(f"cat /proc/$(pidof -s {pkg})/stat").rsplit(")", 1)[-1].split()
        return (int(out[11]) + int(out[12])) / 100 if len(out) > 13 else 0.0
    a, t = used(), time.time(); time.sleep(secs); return (used() - a) / (time.time() - t)


def threads(pkg, secs=15):
    """Of each of the app's threads, how much of one of the processor's cores it keeps busy: {name: share}, the busiest first."""
    def used():
        t = {}
        for l in sh(f"cat /proc/$(pidof -s {pkg})/task/*/stat", timeout=30).splitlines():
            m = re.match(r"(\d+) \((.*)\) (.*)", l)
            if m: f = m[3].split(); t[m[1]] = (m[2], (int(f[11]) + int(f[12])) / 100)
        return t
    a, since = used(), time.time(); time.sleep(secs); b, took = used(), time.time() - since
    by = {}
    for id, (name, v) in b.items():
        n = re.sub(r"[-_ ]?\d+(:\d+)?$", "", name); by[n] = by.get(n, 0) + (v - a.get(id, (name, 0))[1]) / took
    return dict(sorted(((n, v) for n, v in by.items() if v > 0.001), key=lambda x: -x[1]))


def cost(pkg, what, main_most=0.06, all_most=0.35, server=True):
    """What the app's own threads do while [what] goes on. (The picture is unpacked by another process, and drawn by Android.)"""
    main = sh(f"cat /proc/$(pidof -s {pkg})/comm").strip()  # (its first thread has the app's name, cut off)
    t = threads(pkg); total = sum(t.values())
    log(f"COST {what}: {total:.1%} of a core: " + ", ".join(f"{'main' if n == main else n} {v:.1%}" for n, v in list(t.items())[:14]))
    if server:
        node = sh("ps -A -o PID,NAME,ARGS | grep -i node | grep -v grep | head -1").split()
        if node:
            def used(): f = sh(f"cat /proc/{node[0]}/stat").rsplit(")", 1)[-1].split(); return (int(f[11]) + int(f[12])) / 100 if len(f) > 13 else 0
            a, since = used(), time.time(); time.sleep(8); log(f"   the streaming server: {(used() - a) / (time.time() - since):.1%} of a core")
    check(f"{what}: the main thread has little to do", t.get(main, 0) < main_most, f"{t.get(main, 0):.1%} of a core")
    check(f"{what}: and the others, too", total < all_most, f"{total:.1%}")


def sampled(pkg, name, secs=10):
    """What its threads do for a while, a sample every millisecond (for sampled.py)."""
    file = f"/data/local/tmp/{name}.trace"; sh(f"rm -f {file}; am profile start --sampling 1000 $(pidof -s {pkg}) {file}"); time.sleep(secs)
    sh(f"am profile stop $(pidof -s {pkg})"); time.sleep(4); adb("pull", file, f"shots/{name}.trace")


def film_cost():
    """What a film costs that just plays: the controls gone, nobody touching anything."""
    seed(); page(); play_button(); check("the film plays", wait(lambda: playing() and where() > 2, 90), f"{film()}"); time.sleep(12); shot("just-playing")
    cost(PHONE, "a film"); sampled(PHONE, "film")
    check("it still plays", playing(), f"{film()}"); headset("pause"); time.sleep(8); cost(PHONE, "the film paused", 0.03, 0.1)
    key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    page("kscheck2", "Check torrent"); play_button(); check("the torrent plays", wait(lambda: playing() and where() > 2, 120), f"{film()}"); time.sleep(12)
    cost(PHONE, "a torrent"); shot("torrent-playing")


def film_cost_tv():
    """The same on the TV."""
    seed(); tv_ready(); icon(TV, ".tv.TvActivity"); time.sleep(12)
    if not check("the remote gets to the film", go_to("Check film"), front()): return shot("tv-not-on-the-film")
    tv_play("film"); check("the film plays on the TV", wait(lambda: playing(TV) and where(TV) > 2, 90), f"{film(TV)}"); time.sleep(12); shot("tv-just-playing")
    cost(TV, "a film on the TV"); sampled(TV, "film-tv")
    key("KEYCODE_MEDIA_PAUSE"); time.sleep(8); cost(TV, "the TV's film paused", 0.03, 0.1)


def download_cost():
    """What a download costs, with the app open and in the background."""
    global speed
    speed = 3_000_000  # (on each connection: it's still at it when this is over)
    page("kscheck13", "Check big"); download_button()
    time.sleep(12); log("on screen: " + texts()[:300]); cost(PHONE, "a download, on its title's page", 0.15, 1.2)
    tap("Downloads", 5, exact=True, needed=False); time.sleep(6); shot("downloading"); cost(PHONE, "a download, on the downloads page", 0.15, 1.2); sampled(PHONE, "download")
    key("KEYCODE_HOME"); time.sleep(8); cost(PHONE, "a download in the background", 0.06, 1.0)
    speed = 0


def at_rest(pkg, where, most, memory_most=330):
    share = busy(pkg); mb = memory(pkg)
    threads = sh(f"top -H -b -n 1 -m 4 -p $(pidof -s {pkg})", timeout=20).strip().splitlines()[-4:] if share > most else []
    check(f"{where}: it comes to rest", share < most, f"{share:.0%} of a core; {mb}" + "".join("\n          " + x.strip()[:110] for x in threads))
    total = int((re.search(r"'TOTAL PSS': (\d+)", mb) or [0, 0])[1])
    check(f"{where}: it needs little memory", 0 < total < memory_most, f"{total} MB")


def quiet():
    """Opened and left alone, it comes to rest: on Home, on a title's page, with a paused film, and in the background."""
    # (A list of all anime comes in once a week. Going through it once kept a phone busy for a quarter of an hour.)
    sh(f"am force-stop {PHONE}; rm -f /data/data/{PHONE}/files/anime_ids.txt"); icon(); since = time.time()
    there_now = wait(lambda: "anime_ids" in sh(f"ls /data/data/{PHONE}/files"), 900, 1)
    check("the list of all anime is there soon", there_now and time.time() - since < 60, f"after {time.time() - since:.0f} s, {sh(f'wc -l < /data/data/{PHONE}/files/anime_ids.txt').strip()} ids")
    time.sleep(12); at_rest(PHONE, "Home", 0.35)
    page(); time.sleep(8); at_rest(PHONE, "a title's page", 0.25)
    play_button(); wait(playing, 60); time.sleep(5); headset("pause"); wait(paused, 8); time.sleep(6); at_rest(PHONE, "a paused film", 0.25)
    key("KEYCODE_HOME"); time.sleep(15); at_rest(PHONE, "in the background", 0.08)
    shot("quiet")


def quiet_tv():
    """The same for the TV app."""
    tv_ready(); icon(TV, ".tv.TvActivity"); time.sleep(45); at_rest(TV, "the TV's Home", 0.35)
    key("KEYCODE_HOME"); time.sleep(15); at_rest(TV, "the TV app in the background", 0.08)


def heap():
    """Who asks for memory while the app opens and Home fills with pictures, and how much of it there is at most."""
    for _ in range(2): sh(f"am force-stop {PHONE}"); doing("the icon", icon, rest=12)
    sh(f"am force-stop {PHONE}"); time.sleep(2)
    with open("heap.cfg", "w") as f: f.write("""buffers { size_kb: 262144 fill_policy: DISCARD }
data_sources { config { name: "android.heapprofd" target_buffer: 0 heapprofd_config { sampling_interval_bytes: 32768 process_cmdline: "%s"
 continuous_dump_config { dump_phase_ms: 0 dump_interval_ms: 500 } shmem_size_bytes: 67108864 block_client: true } } }
duration_ms: 25000
""" % PHONE)
    adb("push", "heap.cfg", "/data/misc/perfetto-configs/heap.cfg")
    trace = subprocess.Popen(["adb", "shell", "perfetto --txt -c /data/misc/perfetto-configs/heap.cfg -o /data/misc/perfetto-traces/heap.pftrace"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    time.sleep(3); icon()
    for _ in range(16): time.sleep(0.6); log("   " + memory())
    shot("heap"); trace.wait(60); log(trace.stdout.read().decode(errors="replace")[-400:])
    adb("pull", "/data/misc/perfetto-traces/heap.pftrace", "shots/heap.pftrace", timeout=120)
    try: from perfetto.trace_processor import TraceProcessor
    except ImportError: return log("(no reader for it here)")
    tp = TraceProcessor(trace="shots/heap.pftrace")
    rows = list(tp.query("select ts, sum(size) as now, sum(max(size, 0)) as asked from heap_profile_allocation group by ts order by ts"))
    held = 0
    for q in rows: held += q.now; log(f"   {(q.ts - rows[0].ts) / 1e9:5.1f} s: holds {held >> 20} MB, asked for {q.asked >> 20} MB")
    log("Who asked for most:")
    for q in list(tp.query("select callsite_id as c, sum(max(size, 0)) as asked, sum(size) as kept, sum(max(count, 0)) as n from heap_profile_allocation group by callsite_id order by asked desc limit 24")):
        names = [f.name for f in tp.query(f"select f.name as name from experimental_annotated_callstack({q.c}) s join stack_profile_frame f on f.id = s.frame_id order by s.depth desc")]
        ours = [x for x in names if x and re.search(r"coil3|kinostash|compose|okhttp|okio|Bitmap|decode|Texture|upload|Gralloc|Skia|libGLES|vulkan", x)]
        log(f"   {q.asked >> 20} MB in {q.n}, kept {q.kept >> 20} MB: " + " < ".join(x[:70] for x in (names[:6] + ["…"] + ours[-7:])))


def traced(pkg=PHONE, activity=".ui.MainActivity"):
    """What it does while it opens: a sample every half millisecond (for sampled.py)."""
    if pkg == TV: tv_ready()
    for _ in range(2): sh(f"am force-stop {pkg}"); doing("the icon", icon, pkg, activity, rest=12)
    sh(f"am force-stop {pkg}"); years(pkg)
    log(sh("dumpsys package dexopt | grep -A6 '\\[" + pkg.replace(".", "\\.") + "\\]'")[:600])
    log(sh(f"cmd package compile -m speed-profile -f {pkg}", timeout=240).strip())
    for n in (1, 2, 3):
        sh(f"am force-stop {pkg}"); sh("sync; echo 3 > /proc/sys/vm/drop_caches"); time.sleep(3)
        file = f"/data/local/tmp/{pkg}-{n}.trace"
        log(sh(f"am start -W -S -P {file} --sampling 500 -n {pkg}/app.kinostash.android{activity}").strip().replace("\n", " ")[-200:]); time.sleep(9)
        adb("pull", file, f"shots/{pkg.split('.')[-1]}-{n}.trace")
    log(sh("ls -la /data/local/tmp/*.trace"))


def traced_tv():
    """The same for the TV app."""
    traced(TV, ".tv.TvActivity")


def used_methods(pkg):
    """Has Android write down what it has counted so far."""
    log(sh(f"am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE {pkg}/androidx.profileinstaller.ProfileInstallReceiver").strip().replace("\n", " ")[-200:]); time.sleep(3)
    log(sh(f"cmd package dump-profiles --dump-classes-and-methods {pkg}", timeout=120).strip()[:300])
    file = f"/data/misc/profman/{pkg}-primary.prof.txt"
    log(sh(f"ls -la /data/misc/profman/; wc -l {file}").strip()[:600])
    adb("pull", file, f"shots/{pkg}-prof.txt")


# --- The day ---------------------------------------------------------------------------------

def first_start():
    """Installed, opened for the first time, the addon added through a shared link."""
    log(adb("install", "-r", "-g", sys.argv[1], timeout=180).strip())
    icon()
    tap("Start watching", 90)
    time.sleep(3)
    shot("home")
    share(HOST + "/manifest.json")
    # (A phone that was only just switched on may not have its network yet.)
    for _ in range(3):
        if wait(lambda: find("Add", exact=True) or "Try again" in texts(), 40) and "Try again" in texts(): time.sleep(5); tap("Try again", 5)
        else: break
    tap("Add", 40, exact=True)
    check("the addon is asked for", wait(lambda: any(p == "/manifest.json" for _, p, _ in asked), 10))
    wait(lambda: any(p.startswith("/catalog/") for _, p, _ in asked), 20)  # (it's in: some parts close the app right away)


def upright(most=20):
    """Out of the player the screen turns back. (What's opened from outside in that very moment stays on its side: Android's own windows are slow here.)"""
    wait(lambda: "=ROTATION_0" in sh("dumpsys window displays | grep -m1 mCurrentRotation"), most, 0.5); time.sleep(2)


def page(id="kscheck1", name="Check film", type="movie"):
    log(sh(f"am start -a android.intent.action.VIEW -d 'stremio:///detail/{type}/{id}' -p {PHONE}").strip().replace("\n", " ")[:300])
    wait(lambda: "MainActivity" in front() and find(name), 40)


def open_film():
    """The film's page, from a link, and Play."""
    page()
    shot("the-films-page")
    since = time.time()
    play_button()
    check("the film plays", wait(lambda: playing() and where() > 2, 90), f"{film()} after {time.time() - since:.0f} s")
    shot("playing")


def play_again():
    """(Back to a film that plays, whatever the last part left behind.)"""
    if playing(): return
    if "PlayerActivity" not in front(): icon(); time.sleep(3)
    if "PlayerActivity" not in front(): open_film()
    headset("play")
    wait(playing, 20)


def calls():
    """The phone rings, and is answered."""
    play_again()
    at = where()
    log(adb("emu", "gsm", "call", "5551234").strip())
    check("a ringing phone holds the film", wait(paused, 45), f"{film()}")
    time.sleep(1)
    shot("ringing")
    log("on screen: " + texts()[:500])
    adb("emu", "gsm", "cancel", "5551234")
    check("it goes on once the ringing stops", wait(playing, 20), f"{film()}, before the call at {at:.0f} s")
    check("from the same moment", at - 2 < where() < at + 60, f"{at:.0f} -> {where():.0f}")
    time.sleep(3)
    adb("emu", "gsm", "call", "5551234"); wait(paused, 15)
    adb("emu", "gsm", "accept", "5551234"); time.sleep(5)
    shot("on-the-phone")
    log("on screen: " + texts()[:500])
    check("it waits during the call", paused(), f"{film()}")
    if "PlayerActivity" not in front(): icon(); time.sleep(3)
    # (Buttons on headphones belong to the call for now, so it's the one on screen.)
    controls()
    tap("Play/pause", 10)
    check("play plays it anyway, on the phone", wait(playing, 15), f"{film()}, {front()}")
    shot("playing-in-the-call")
    log("on screen: " + texts()[:500])
    adb("emu", "gsm", "cancel", "5551234"); time.sleep(4)
    check("and it plays on after the call", playing(), f"{film()}, {front()}")


def buttons():
    """Buttons on headphones, a keyboard or a remote."""
    play_again()
    headset("pause"); check("pause", wait(paused, 8), f"{film()}")
    headset("play"); check("play", wait(playing, 8), f"{film()}")
    headset("play-pause"); check("one button pauses", wait(paused, 8), f"{film()}")
    at = where()
    headset("next"); time.sleep(2)
    check("next jumps ahead", at + 5 < where() < at + 35, f"{at:.0f} -> {where():.0f}")
    headset("previous"); time.sleep(2)
    check("previous goes back", abs(where() - at) < 6, f"{at:.0f} -> {where():.0f}")
    key("KEYCODE_MEDIA_PLAY_PAUSE"); check("a keyboard's play key", wait(playing, 8), f"{film()}")
    key("KEYCODE_HEADSETHOOK"); check("the button on a cable", wait(paused, 8), f"{film()}")


def changes():
    """Dark mode, bigger text and a turned phone while the film plays."""
    play_again()
    since, at = time.time(), where()
    sh("cmd uimode night yes"); time.sleep(3)
    sh("settings put system font_scale 1.3"); time.sleep(3)
    sh("cmd uimode night no"); time.sleep(3)
    sh("settings put system font_scale 1.0"); time.sleep(3)
    check("the film plays through dark mode and bigger text", playing() and where() > at + 5 and from_the_start(since) == 0, f"{at:.0f} -> {where():.0f}, loaded anew {from_the_start(since)} times")


def leaving():
    """HOME, then the app's icon."""
    play_again()
    time.sleep(2)
    at = where()
    key("KEYCODE_HOME"); time.sleep(4)
    s = film()
    check("it's quiet once you leave", not (s and s[0]), f"{s}")
    icon(); time.sleep(4)
    check("the app's icon brings the film back", "PlayerActivity" in front(), front())
    check("paused, where you left it", paused() and abs(where() - at) < 8, f"{at:.0f} -> {where():.0f}, {film()}")
    shot("back-through-the-icon")
    key("KEYCODE_HOME"); time.sleep(3)
    key("KEYCODE_APP_SWITCH"); time.sleep(3)
    shot("recent-apps")
    size = re.search(r"(\d+)x(\d+)\s*$", sh("wm size").strip())
    w, h = (int(size[1]), int(size[2])) if size else (1080, 2400)
    if w > h: w, h = h, w
    sh(f"input tap {w // 2} {int(h * 0.42)}"); time.sleep(4)
    check("and so do the recent apps", "PlayerActivity" in front(), front())


def closed_by_android():
    """Android closes the app in the background."""
    play_again()
    sh("input keyevent KEYCODE_MEDIA_PLAY"); time.sleep(3)
    for _ in range(3): headset("next"); time.sleep(1)
    time.sleep(3)
    at = where()
    key("KEYCODE_HOME"); time.sleep(5)
    check("(the app is gone)", close_by_android())
    icon(); time.sleep(8)
    check("the film is still there", "PlayerActivity" in front(), front())
    check("at the same moment", wait(lambda: film() and abs(where() - at) < 10, 30), f"{at:.0f} -> {where():.0f}, {film()}")
    check("paused", paused(), f"{film()}")
    shot("back-after-android-closed-it")
    headset("play")
    check("and it plays", wait(lambda: playing() and where() > at + 1, 40), f"{film()}")
    key("KEYCODE_BACK"); time.sleep(3)
    shot("back-from-the-film")
    check("Back leads to the film's page", "MainActivity" in front() and bool(find("Check film")), front())
    check("and the film has ended", not playing(), f"{film()}")


def links_with_a_film_open():
    """A link from another app while a film is open."""
    open_film()
    key("KEYCODE_HOME"); time.sleep(3)
    share("https://www.imdb.com/title/tt0111161/")
    check("a shared link opens its title", bool(wait(lambda: find("Shawshank"), 45)), front())
    shot("a-shared-link")
    key("KEYCODE_BACK"); time.sleep(2)
    log("after Back: " + front() + " " + texts()[:200])
    log(sh(f"am start -a android.intent.action.PROCESS_TEXT -t text/plain --es android.intent.extra.PROCESS_TEXT 'Past Lives' -p {PHONE}").strip().replace("\n", " ")[:300])
    check("selected words are searched for", bool(wait(lambda: find("Past Lives", exact=False) and find("2023"), 45)), front())
    shot("selected-words")


def no_internet():
    """The internet drops out in the middle of the film."""
    play_again()
    at0 = where()
    sh("cmd connectivity airplane-mode enable"); time.sleep(2)
    for _ in range(8): headset("next"); time.sleep(0.4)  # past what's loaded already
    said = wait(lambda: find("No internet"), 120, 2)
    at = where()
    check("it says there's no internet", bool(said), f"{film()} | {texts()[:300]}")
    shot("no-internet")
    time.sleep(20)
    check("and keeps waiting", bool(find("No internet")), texts()[:300])
    sh("cmd connectivity airplane-mode disable")
    ok = wait(lambda: playing() and where() > at + 2, 90, 1)
    check("it carries on by itself", ok, f"{film()}, was at {at:.0f} (from {at0:.0f})")
    check("from the same moment", ok and where() < at + 60, f"{at:.0f} -> {where():.0f}")
    shot("back-online")


def another_quality():
    """Another quality while the film plays."""
    page("kscheck5", "Check qualities")
    play_button()
    check("the film with more qualities plays", wait(lambda: playing() and where() > 2, 90), f"{film()}")
    for _ in range(3): headset("next"); time.sleep(0.4)
    time.sleep(3)
    headset("pause"); wait(paused, 8)  # (the buttons stay)
    said = controls()
    check("the button says which quality is on", "1080p" in said, said[:300])
    tap("Quality and source", 8)
    check("every quality is a tap away", bool(wait(lambda: find("Playing now") and find("480p", exact=True), 20)), texts()[:400])
    shot("qualities")
    at, since = where(), time.time()
    tap("720p", 8, exact=True)
    ok = wait(lambda: playing() and any(t > since and "/720p/" in p for t, p, _ in asked) and where() > at + 1, 60)
    check("it goes on in 720p", ok, f"{film()} after {time.time() - since:.0f} s")
    check("in 720p from the same moment", ok and where() < at + 40, f"{at:.0f} -> {where():.0f}")
    said = controls()
    check("and the button says so", "720p" in said, said[:300])
    shot("another-quality")
    if not seed(): return log("(no aria2c here)")
    # One that comes as a torrent: the film plays on until it's ready, and then goes on in it.
    headset("pause"); wait(paused, 8)
    controls(); tap("Quality and source", 8); wait(lambda: find("480p", exact=True), 20)
    headset("play"); wait(playing, 8)
    at, since = where(), time.time()
    tap("480p", 8, exact=True)
    said = wait(lambda: find("480p is getting ready"), 10, 0.2)
    check("the film plays on while a torrent gets ready", bool(said) and playing() and where() > at, f"{film()} (was at {at:.0f}); {texts()[:200]}")
    shot("getting-ready")
    gone = wait(lambda: not find("is getting ready"), 100)
    check("and changes over by itself", bool(gone) and wait(playing, 20), f"{film()} after {time.time() - since:.0f} s; {texts()[:200]}")
    time.sleep(3)
    check("in the torrent from the same moment", playing() and at < where() < at + time.time() - since + 5, f"{at:.0f} -> {where():.0f}")
    headset("pause"); wait(paused, 8); said = controls()
    check("the button says 480p", "480p" in said, said[:300])


def guarded():
    """A film from a site that only answers when it's told certain headers."""
    page("kscheck6", "Check guarded")
    play_button()
    check("a film that wants headers plays", wait(lambda: playing() and where() > 2, 60), f"{film()}")
    for _ in range(4): headset("next"); time.sleep(0.5)
    at = where()
    check("and goes on after jumping ahead in it", wait(lambda: playing() and where() > at + 3, 40), f"{at:.0f} -> {where():.0f}")
    shot("guarded")


def sleeping():
    """The screen stays on during the film, and goes off by itself elsewhere."""
    awake = lambda: "mWakefulness=Awake" in sh("dumpsys power")
    play_again()
    stays = sh("settings get global stay_on_while_plugged_in").strip()  # (an emulator is always plugged in)
    sh("settings put global stay_on_while_plugged_in 0; settings put system screen_off_timeout 10000")
    try:
        time.sleep(30)
        check("the screen stays on during the film", awake() and playing(), f"{film()}")
        headset("pause"); time.sleep(25)
        check("and for a while after pausing", awake(), f"{film()}")
        key("KEYCODE_BACK"); time.sleep(2)
        check("on the film's page it goes off as usual", wait(lambda: not awake(), 60, 2), front())
        if awake(): log(sh("dumpsys power | grep -iE 'wakefulness|stay|screen off|SCREEN_BRIGHT|timeout|holding' | head -40"))
    finally:
        sh(f"settings put global stay_on_while_plugged_in {stays or 0}; settings put system screen_off_timeout 1800000; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
        time.sleep(2)


def server_log(): return adb("logcat", "-d", "-s", "StremioServer:I")


seeder = None


def seed():
    """This machine shares the film as a torrent, from the first part that needs it."""
    global seeder
    if seeder or not shutil.which("aria2c"): return seeder
    seeder = subprocess.Popen(["aria2c", "--seed-ratio=0.0", "--check-integrity=true", "--enable-dht=false", "--enable-dht6=false", "--bt-enable-lpd=false",
                      "--enable-peer-exchange=false", "--disable-ipv6=true", f"--listen-port={PEER_PORT}", f"--dir={os.path.dirname(FILM)}", FILM + ".torrent"],
                     stdout=open("shots/aria2.txt", "w"), stderr=subprocess.STDOUT)
    return seeder


def shared_film():
    """The film as a torrent: the streaming server starts, finds the one sharing it, and it plays."""
    if not seed(): return log("(no aria2c here)")
    page("kscheck2", "Check torrent")
    since = time.time()
    play_button()
    check("the torrent plays", wait(lambda: playing() and where() > 2, 150), f"{film()} after {time.time() - since:.0f} s")
    shot("the-torrent-plays")
    log("the streaming server said: " + " / ".join(l.split("): ", 1)[-1] for l in server_log().splitlines()[-12:])[:1500])
    for _ in range(6): headset("next"); time.sleep(0.5)
    at = where()
    check("and goes on after jumping ahead", wait(lambda: playing() and where() > at + 3, 60), f"{at:.0f} -> {where():.0f}")
    at = where()
    key("KEYCODE_HOME"); time.sleep(5)
    check("(the app is gone)", close_by_android())
    icon(); time.sleep(8)
    headset("play")
    check("it goes on after Android closed the app", wait(lambda: playing() and where() > at + 1, 120), f"{at:.0f} -> {where():.0f}, {film()}")
    shot("the-torrent-after-a-restart")
    key("KEYCODE_BACK"); time.sleep(2)


def in_pieces():
    """Copies that come in pieces (HLS): a film, and a channel that never ends."""
    page("kscheck3", "Check pieces")
    play_button()
    check("the film in pieces plays", wait(lambda: playing() and where() > 2, 60), f"{film()} {front()}")
    for _ in range(6): headset("next"); time.sleep(0.5)
    at = where()
    check("and goes on after jumping ahead", wait(lambda: playing() and where() > at + 3, 60) and at > 30, f"{at:.0f} -> {where():.0f}")
    headset("pause"); wait(paused, 10)
    said = controls()
    check("it has its length", "10:00" in said or "9:59" in said, said[:300])
    shot("the-film-in-pieces")
    key("KEYCODE_BACK"); time.sleep(3)
    page("kscheck4", "Check channel")
    play_button()
    check("the channel plays", wait(lambda: playing(), 60), f"{film()} {front()}")
    time.sleep(8)
    headset("pause"); wait(paused, 10)
    said = controls()
    check("it says it's live", "Live" in said.split(" | "), said[:300])
    shot("the-channel")
    time.sleep(40)
    headset("play")
    check("it goes on after a long pause", wait(lambda: playing(), 40), f"{film()}")
    time.sleep(6)
    check("and stays on", playing(), f"{film()}")
    key("KEYCODE_BACK"); time.sleep(3)
    page("kscheck4", "Check channel")
    wait(lambda: find("Play", exact=True) or find("Resume"), 30)
    check("there's nothing to resume", bool(find("Play", exact=True)) and not find("Resume"), texts()[:300])


def slow_start():
    """The copy that seems to be shared best is one that nobody has: the next one plays instead, long before the wait for it is over."""
    if not seed(): return log("(no aria2c here)")
    page("kscheck10", "Check nobody")
    since = time.time(); play_button()
    check("another copy plays", wait(lambda: playing() and where() > 1, 60), f"{film()} after {time.time() - since:.0f} s")
    check("soon enough", time.time() - since < 35, f"{time.time() - since:.0f} s")
    shot("another-copy-plays")
    key("KEYCODE_BACK"); time.sleep(2)


def metered(on):
    """The Wi-Fi is another phone's hotspot, or not. (The emulator has a SIM, but never any mobile data.) True once it's that."""
    said = sh(f"cmd netpolicy set metered-network AndroidWifi {'true' if on else 'false'}").strip()
    def now():
        out = sh("dumpsys connectivity"); m = re.search(r"Active default network: (\d+)", out)
        # What's said about that one: a line of its own, with all it can do.
        line = m and next((l for l in out.splitlines() if re.search(r"\b" + m[1] + r"\b", l) and "Capabilities:" in l), None)
        return ("NOT_METERED" not in line.split("Capabilities:")[1].split("]")[0]) if line else None
    ok = wait(lambda: now() is on, 30, 1)
    log(f"the connection is {({True: 'metered', False: 'free', None: 'not there'})[now()]} {said}")
    return bool(ok)


def mobile_data():
    """On a hotspot: it's asked once how much a film may take, a copy that fits plays, and of a torrent only the next minutes come in. Leaving free Wi-Fi changes over."""
    if not check("(the phone is on a hotspot)", metered(True)): return
    page("kscheck8", "Check data")
    since = time.time(); play_button()
    asks = wait(lambda: find("You're on"), 30)
    check("it asks how much it may take", bool(asks), texts()[:300]); shot("how-much")
    if asks: tap("Up to 1 GB an hour", 5)
    check("the copy that fits plays", wait(lambda: playing() and where() > 2, 60) and any(t > since and "/720p/" in p for t, p, _ in asked) and not any(t > since and "/1080p/" in p for t, p, _ in asked), f"{film()} {[p for t, p, _ in asked if t > since][:4]}")
    key("KEYCODE_BACK"); time.sleep(3)
    if seed():
        page("kscheck2", "Check torrent"); play_button()
        since = time.time()
        check("the torrent plays", wait(lambda: playing() and where() > 2, 150), f"{film()} after {time.time() - since:.0f} s")
        adb("forward", "tcp:21470", "tcp:11470")
        def fetched():
            try: return json.load(urllib.request.urlopen(f"http://127.0.0.1:21470/{HASH}/stats.json", timeout=5)).get("downloaded", 0) / 2**20
            except Exception as e: log(f"(stats: {e})"); return -1
        # It comes in until five minutes are there (that takes a while on this phone), and then not any more.
        all_ = os.path.getsize(FILM) / 2**20; seen = [fetched()]
        while time.time() - since < 240 and not (len(seen) > 1 and seen[-1] > 5 and seen[-1] - seen[-2] < 0.5): time.sleep(10); seen.append(fetched())
        five = all_ / 2 + all_ * where() / 600
        check("only a few minutes ahead come in", 5 < seen[-1] < min(five * 1.25, all_ * 0.93), f"at rest with {seen[-1]:.0f} MB after {where():.0f} s of the film (five minutes ahead would be {five:.0f}; all of it is {all_:.0f}); every ten seconds: {[round(x) for x in seen]}")
        check("and it plays on", playing(), f"{film()}")
        key("KEYCODE_BACK"); time.sleep(3)
    metered(False)
    page("kscheck9", "Check leaving"); since = time.time(); play_button()
    check("on Wi-Fi the big one plays, without a question", wait(lambda: playing() and where() > 2, 60) and any(t > since and "/1080p/" in p for t, p, _ in asked), f"{film()}")
    time.sleep(8); at, since = where(), time.time(); metered(True)
    check("leaving Wi-Fi: on with the small one", wait(lambda: any(t > since and "/720p/" in p for t, p, _ in asked) and playing() and where() > at + 2, 90), f"{at:.0f} -> {where():.0f}, {film()} {[p for t, p, _ in asked if t > since][:4]}")
    shot("left-wifi")
    key("KEYCODE_BACK"); time.sleep(2); metered(False)


def download_button():
    # The phone can still be on its side from the last film, with the button below the edge. (Turning it upright by hand crashes the emulator.)
    for _ in range(4):
        if wait(lambda: find("Download best quality"), 10): break
        size = [int(x) for x in re.findall(r"cur=(\d+)x(\d+)", sh("dumpsys window displays"))[0]]
        sh(f"input swipe {size[0] // 2} {size[1] * 7 // 10} {size[0] // 2} {size[1] * 3 // 10} 300"); time.sleep(1)
    # (The page may still move while it's tapped.)
    for _ in range(3):
        tap("Download best quality", 10)
        if wait(lambda: not find("Download best quality"), 8): break


def notices():
    """Android asks whether it may notify when there's something to tell, and what's ready plays from its notification."""
    told = lambda: sh("dumpsys notification --noredact").split("mArchive")[0]
    # (It was installed with everything allowed. This closes it, too.)
    sh(f"pm revoke {PHONE} android.permission.POST_NOTIFICATIONS; pm clear-permission-flags {PHONE} android.permission.POST_NOTIFICATIONS user-set user-fixed"); time.sleep(2)
    icon(); time.sleep(8)
    check("nothing is asked at the start", "kinostash" in front() and not find("Allow", exact=True), f"{front()} {texts()[:200]}")
    page("kscheck7", "Check ready")
    download_button()
    asks = wait(lambda: find("Allow", exact=True), 20)
    check("Android asks when a download starts", bool(asks), texts()[:200]); shot("android-asks")
    if asks: tap("Allow", 5, exact=True)
    time.sleep(1); key("KEYCODE_HOME")
    check("it says when it's ready", bool(wait(lambda: "Ready to watch: Check ready" in told(), 180, 2)), "; ".join(re.findall(r"android\.(?:title|text)=\S+ \(([^)]*)\)", told())[:8]))
    sh("cmd statusbar expand-notifications"); time.sleep(3)
    button = lambda: next((n for n in nodes() if re.fullmatch(r"Watch( Watch)?", n[0])), None)  # (what it says, and what it's called)
    if not button(): tap("Expand", 5, needed=False); time.sleep(2)
    shot("ready-to-watch")
    since, n = time.time(), button()
    if not check("it has a button to watch it", bool(n), texts()[:300]): return
    sh(f"input tap {n[1]} {n[2]}")
    check("Watch plays it", wait(lambda: playing() and where() > 1, 60), f"{film()} {front()}")
    check("the copy that's on the phone", not any(t > since and p.endswith(".mkv") for t, p, _ in asked))
    check("and it's not said any more", "Ready to watch" not in told())
    shot("watching-it")
    key("KEYCODE_BACK"); time.sleep(3)


def download():
    """A download goes on with the app closed, and finishes."""
    global speed
    speed = 700_000  # (on each of four connections: it mustn't be finished before the app is closed)
    size = os.path.getsize(FILM)
    log(f"the film has {size} bytes: about {size / speed:.0f} s on one connection")
    page()
    since = time.time()
    download_button()
    check("the download starts", bool(wait(lambda: any(t > since and p.endswith(".mkv") for t, p, _ in asked), 40)))
    time.sleep(8)
    key("KEYCODE_HOME"); time.sleep(4)
    note = sh("dumpsys notification --noredact")
    check("a notification shows it", PHONE in note and "ownload" in note, "; ".join(re.findall(r"android\.(?:title|text)=\S+ \(([^)]*)\)", note)[:8]))
    sh("cmd statusbar expand-notifications"); time.sleep(3); shot("the-downloads-notification"); sh("cmd statusbar collapse")
    old = pid()
    sh(f"kill -9 {old}")
    killed = time.time()
    log(f"killed {old}; now {pid() or 'none'}")
    again = wait(lambda: any(t > killed + 1 and p.endswith(".mkv") for t, p, _ in asked), 60, 1)
    check("it goes on by itself after Android closed the app", bool(again), f"process now {pid() or 'none'}")
    if again:
        wait(lambda: any(t > killed + 1 and p.endswith(".mkv") and b > 0 for t, p, b in asked), 15, 1)  # (the first is only a look at its size)
        first = [(round(t - killed), b) for t, p, b in asked if t > killed + 1 and p.endswith(".mkv")][:6]
        check("from where it was", any(b > 0 for _, b in first), f"{first}")
        shot("downloading-with-the-app-closed")
    else:
        for l in sh(f"dumpsys jobscheduler {PHONE}").splitlines():
            if re.search(r"JOB #|Minimum latency|Ready:|Required constraints|Unsatisfied", l): log("  " + l.strip()[:200])
    for l in adb("logcat", "-d", "-v", "time").splitlines():
        if "DownloadService" in l and ("ActivityManager" in l or "Foreground" in l): log("  " + l[:260])
    speed = 0
    icon(); time.sleep(4)
    tap("Downloads", 20, exact=True, needed=False)
    done = wait(lambda: find("Check film") and not find("%"), 150, 3)
    shot("the-downloads-page")
    check("it's finished", bool(done), texts()[:400])


def downloads_page():
    """(Pages of films opened before may lie under this one.)"""
    for _ in range(6):
        if find("Downloads", exact=True): break
        key("KEYCODE_BACK"); time.sleep(2)
    tap("Downloads", 20, exact=True, needed=False); time.sleep(2)


def memory_card():
    """Downloads on a FAT32 memory card: the ones there are move along, one goes on after the card was out, and one is too big for it."""
    global speed
    card = next((v for v in sh("ls /storage").split() if "-" in v), None)
    if not card: return log("(there's no memory card in this phone)")
    volume = sh("sm list-volumes public").split()[0]
    places = {"card": f"/mnt/media_rw/{card}/Android/data/{PHONE}/files/Movies", "phone": f"/data/media/0/Android/data/{PHONE}/files/Movies"}
    def files(place):  # name -> size
        out = sh(f"find {places[place]} -type f -exec stat -c '%s %n' {{}} + 2>/dev/null")
        return {l.split(" ", 1)[1].replace(places[place] + "/", ""): int(l.split(" ", 1)[0]) for l in out.splitlines() if l[:1].isdigit()}
    films = lambda place: [n for n, size in files(place).items() if n.endswith(".mkv") and size == os.path.getsize(FILM)]
    speed = 0
    page("kscheck7", "Check ready"); download_button()
    if not check("one is on the phone", bool(wait(lambda: films("phone"), 120, 2)), f"{files('phone')}"): return
    downloads_page()
    tap("Download options", 15); time.sleep(3); shot("where-to-save"); log(texts()[:300])
    name = next((n[0] for n in nodes() if re.search(r"SD ?card.* free", n[0], re.I)), None)
    if not check("the card is offered", bool(name), texts()[:300]): return
    tap(name, 10)
    check("it asks about the ones there are", bool(wait(lambda: find("Move your downloads there, too?"), 10)), texts()[:300]); shot("move-them-too")
    tap("Move them", 10, exact=True)
    check("it moves to the card", bool(wait(lambda: films("card") and not files("phone"), 90, 1)), f"card {files('card')}, phone {files('phone')}")
    since = time.time(); shot("moved")
    tap("Check ready", 15); time.sleep(1); tap("Play", 15, exact=True)
    check("it plays from the card", wait(lambda: playing() and where() > 1, 40), f"{film()}")
    check("(not from the internet)", not any(t > since and p.endswith(".mkv") for t, p, _ in asked))
    key("KEYCODE_BACK"); time.sleep(3)
    # The next one goes there straight away, from start to end; the card comes out halfway.
    speed = 1_200_000; page("kscheck12", "Check card"); since = time.time(); download_button()
    part = lambda: next((size for n, size in files("card").items() if n.endswith("download.part")), 0)
    check("the next one is written to the card", bool(wait(lambda: part() > 15_000_000, 90, 1)), f"{files('card')}")
    check("only as much as has come in", part() < os.path.getsize(FILM), f"{part()}"); check("over several connections", sum(1 for t, p, b in asked if t > since and p == "/card/film.mkv") > 4)
    old, had = pid(), part(); out = time.time()
    log("card out:", sh(f"sm unmount {volume}").strip()); time.sleep(7)
    log(f"the app: {old} -> {pid() or 'none'}, {had} bytes were there")
    check("nothing more is fetched", not any(t > out + 5 and p.endswith(".mkv") for t, p, _ in asked)); shot("card-out")
    icon(); time.sleep(5); downloads_page(); log(texts()[:500]); shot("the-list-without-the-card")
    check("it says that the card is out", "ard is out" in texts(), texts()[:400])
    speed = 0; back = time.time(); log("card in:", sh(f"sm mount {volume}").strip())
    check("it goes on by itself, and finishes", bool(wait(lambda: len(films("card")) == 2, 90, 2)), f"{files('card')}")
    first = [(round(t - back), b) for t, p, b in asked if t > back and p == "/card/film.mkv"][:6]
    check("from where it was", bool(first) and min(b for _, b in first if b > 0) > had / 2 and sum(1 for _, b in first if b == 0) <= 1, f"{first}")  # (0: only a look at its size)
    with open(FILM, "rb") as f: right = hashlib.sha1(f.read()).hexdigest()
    sums = [sh(f"sha1sum '{places['card']}/{n}'", 120).split()[0] for n in films("card")]
    check("byte for byte", sums == [right] * 2, f"{sums} {right}")
    # Five gigabytes: more than such a card takes in one file.
    page("kscheck11", "Check huge"); since = time.time(); download_button(); time.sleep(8)
    downloads_page()
    for _ in range(3):
        tap("Check huge", 15, needed=False); time.sleep(2)
        if "Check huge" in texts(): break
        key("KEYCODE_BACK"); time.sleep(2)  # (one that fails goes to another place in the list, maybe just as it's tapped)
    shot("too-big"); log(texts()[:500])
    huge = [n for n in files("card") if "/" in n and n not in films("card") and not n.endswith((".srt", ".json"))]
    check("one that's too big isn't begun on the card", not huge, f"{huge}")
    check("and it's said, or it's on the phone", "takes in one file" in texts() or bool(files("phone")), texts()[:400])
    key("KEYCODE_BACK"); time.sleep(1)


def go_to(text, way="KEYCODE_DPAD_DOWN", presses=12):
    """That way with the remote until it's on something called that. (This is a touch phone: the first key only brings the focus out, in the menu on the left.)"""
    for _ in range(presses):
        on = nodes(focused=True)
        if any(text in n[0] for n in on): return True
        key(way if any(n[1] > 300 for n in on) else "KEYCODE_DPAD_RIGHT"); time.sleep(0.8)
    log(f"!! the remote didn't get to '{text}'; it's on {nodes(focused=True)}")
    return False


def tv_play(name):
    """OK on a title, and OK on its page's Play."""
    key("KEYCODE_DPAD_CENTER")
    wait(lambda: any("Play" in n[0] for n in nodes(focused=True)), 20)
    log(f"on the page: {nodes(focused=True)}")
    shot("tv-page-" + name)
    key("KEYCODE_DPAD_CENTER")


def tv_leave():
    """Back out of the player, to Home's row. (The first Back only hides the player's buttons.)"""
    for _ in range(4):
        if "TvPlayerActivity" not in front(): break
        key("KEYCODE_BACK"); time.sleep(3)
    page = texts()
    key("KEYCODE_BACK"); time.sleep(3)
    return page


def tv():
    """The TV app: the same films, the remote's keys, HOME and the app's icon."""
    seed()
    tv_ready()
    icon(TV, ".tv.TvActivity"); time.sleep(12)
    if not check("the remote gets to the film", go_to("Check film"), front()): return shot("tv-not-on-the-film")
    shot("tv-on-the-film")
    check("the row's name is in sight", bool(find("New check films")), texts()[:300])
    tv_play("film")
    check("the film plays on the TV", wait(lambda: playing(TV) and where(TV) > 2, 90), f"{film(TV)} {front()}")
    shot("tv-playing")
    key("KEYCODE_MEDIA_PAUSE"); check("the remote's pause", wait(lambda: paused(TV), 8), f"{film(TV)}")
    shot("tv-paused")
    key("KEYCODE_MEDIA_PLAY"); check("the remote's play", wait(lambda: playing(TV), 8), f"{film(TV)}")
    key("KEYCODE_DPAD_CENTER"); check("OK pauses too", wait(lambda: paused(TV), 8), f"{film(TV)}")
    key("KEYCODE_DPAD_CENTER"); check("and plays", wait(lambda: playing(TV), 8), f"{film(TV)}")
    time.sleep(3)
    at = where(TV)
    key("KEYCODE_HOME"); time.sleep(4)
    check("it's quiet after HOME", not playing(TV), f"{film(TV)}")
    icon(TV, ".tv.TvActivity"); time.sleep(4)
    check("the TV's film is still there after HOME", "TvPlayerActivity" in front() and abs(where(TV) - at) < 8, f"{front()} {at:.0f} -> {where(TV):.0f}")
    shot("tv-back-through-the-icon")
    seen = tv_leave()
    check("Back leads to the film's page on the TV", "Check film" in seen and "TvActivity" in front(), f"{front()} {seen[:200]}")
    shot("tv-home-again")
    check("and then to the film on Home", go_to("Check film"), "")
    for name in ("Check torrent", "Check pieces", "Check channel"):
        if name == "Check torrent" and not shutil.which("aria2c"): continue
        if not check(f"the remote gets to {name}", go_to(name, "KEYCODE_DPAD_RIGHT"), ""): break
        since = time.time()
        tv_play(name[6:])
        check(f"{name} plays on the TV", wait(lambda: playing(TV) and (name == "Check channel" or where(TV) > 2), 120), f"{film(TV)} after {time.time() - since:.0f} s, {front()}")
        time.sleep(3)
        shot("tv-" + name[6:])
        tv_leave()


def icon_menu():
    """A long press on the app's icon: the film you left off in is there, and a tap goes on with it."""
    play_again()
    for _ in range(5): headset("next"); time.sleep(1.5)
    at = where(); key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    def kept(): return sh(f"cmd shortcut get-shortcuts --user 0 {PHONE}")
    log(f"left at {at:.0f} s, now in front: {front()}")
    if not check("the phone has it", wait(lambda: "title:kscheck1" in kept(), 30, 1), re.sub(r"\s+", " ", kept())[:400]):
        for f in ("watch_history.json", "going_on.json", "problems.log"): log(f"{f}: {sh(f'tail -c 1500 /data/data/{PHONE}/files/{f}').strip()}")
        log("Android's own list: " + re.sub(r"[ \t]+", " ", sh("dumpsys shortcut"))[:200])
        log("\n".join(l for l in sh("dumpsys shortcut").splitlines() if "kinostash" in l.lower())[:1500])
    key("KEYCODE_HOME"); time.sleep(2)
    size = [int(x) for x in re.findall(r"cur=(\d+)x(\d+)", sh("dumpsys window displays"))[0]]
    # (The launcher may have put it among its suggestions at the bottom, too: there it only explains what those are.)
    def in_all_apps(): return next((n for n in nodes() if "Kinostash" in n[0] and "Predicted" not in n[0]), None)
    for _ in range(3):
        sh(f"input swipe {size[0] // 2} {size[1] * 8 // 10} {size[0] // 2} {size[1] // 5} 250"); time.sleep(2)
        n = wait(in_all_apps, 5)
        if n: break
    shot("all-apps")
    if not check("(the icon is there)", n, texts()[:300]): return
    sh(f"input swipe {n[1]} {n[2]} {n[1]} {n[2]} 1200"); time.sleep(1.5); shot("holding-the-icon")
    if check("the film is in its menu", wait(lambda: find("Check film"), 8), texts()[:300]):
        tap("Check film", 5)
        check("and goes on where it was", wait(lambda: playing() and where() > at - 3, 60), f"{at:.0f} -> {where():.0f}, {film()}"); shot("gone-on-from-the-icon")
        headset("pause"); key("KEYCODE_BACK")


def tv_menu(name):
    """The TV app's menu on the left, and there down (or up) to that page. Then into the page."""
    for _ in range(5):
        if any(n[1] < 300 for n in nodes(focused=True)): break
        key("KEYCODE_DPAD_LEFT"); time.sleep(1)
    for way in ["KEYCODE_DPAD_DOWN"] * 4 + ["KEYCODE_DPAD_UP"] * 5:
        if any(name in n[0] for n in nodes(focused=True)): break
        key(way); time.sleep(1)
    else: return False
    key("KEYCODE_DPAD_RIGHT"); time.sleep(1.5)
    return True


def tv_addon():
    """The addon, as a person adds it on a TV: its link typed in Settings. (This TV's own data can't be written from outside.)"""
    ok = tv_menu("Settings") and go_to("Your addons", presses=25)
    if ok:
        key("KEYCODE_DPAD_CENTER"); time.sleep(2); shot("the-tvs-addons")
        # The big catalog's many rows aren't needed: only the films made for this are left on Home.
        if go_to("Cinemeta"): key("KEYCODE_DPAD_CENTER"); time.sleep(1); key("KEYCODE_DPAD_CENTER"); time.sleep(2)
        ok = go_to("Add an addon", "KEYCODE_DPAD_UP") or go_to("Add an addon")
    if ok:
        key("KEYCODE_DPAD_CENTER"); time.sleep(2)
        for _ in range(4):
            if find("Addon link") and any(n[3] > 300 and "Add an addon" not in n[0] for n in nodes(focused=True)): break
            key("KEYCODE_DPAD_DOWN"); time.sleep(1)
        sh(f"input text '{HOST}/manifest.json'"); time.sleep(2); shot("the-addons-link")
        # (While the TV's own keyboard is open, the remote moves around in that.)
        if "mInputShown=true" in sh("dumpsys input_method"): key("KEYCODE_BACK"); time.sleep(1.5)
        for _ in range(4):
            if any(n[0].strip() == "Add" for n in nodes(focused=True)): break
            key("KEYCODE_DPAD_DOWN"); time.sleep(1)
        key("KEYCODE_DPAD_CENTER"); time.sleep(6); shot("the-addon-is-added")
        key("KEYCODE_BACK"); time.sleep(1.5)
    return check("an addon is added with the remote", ok and tv_menu("Home") and wait(lambda: find("New check films"), 20, 1), f"{nodes(focused=True)} {texts()[:300]}")


def tv_home():
    """A TV with a home screen of its own: what you're watching is in its row for that, and a press goes on with it."""
    log(adb("install", "-r", "-g", "tv-any.apk", timeout=180).strip())
    icon(TV, ".tv.TvActivity"); time.sleep(20); shot("the-app-on-a-tv")
    if not tv_addon(): return shot("without-the-addon")
    if not check("the remote gets to the film", go_to("Check film"), front()): return shot("not-on-the-film")
    tv_play("film"); check("the film plays", wait(lambda: playing(TV) and where(TV) > 2, 90), f"{film(TV)} {front()}")
    for _ in range(5): headset("next"); time.sleep(1.5)
    at = where(TV); tv_leave()
    # On the TV's home screen: down to it, and OK.
    def there(): return any("Check film" in n[0] for n in nodes(focused=True))
    def row():
        key("KEYCODE_HOME"); time.sleep(6)
        for _ in range(4):
            if there(): return True
            key("KEYCODE_DPAD_DOWN"); time.sleep(1.5)
        return False
    if not check("it's in the TV's own row", row(), texts()[:400]): return shot("the-tvs-home-screen")
    shot("the-tvs-home-screen"); key("KEYCODE_DPAD_CENTER")
    check("a press goes on where it was", wait(lambda: playing(TV) and where(TV) > at - 3, 60), f"{at:.0f} -> {where(TV):.0f}, {film(TV)}"); shot("gone-on-from-the-tvs-row")
    tv_leave()
    # Taken off that row with the remote (holding OK shows a menu): it doesn't come back by itself.
    if not check("(back to the row)", row(), texts()[:300]): return
    sh("input keyevent --longpress KEYCODE_DPAD_CENTER"); time.sleep(2); shot("holding-ok-on-it")
    for _ in range(5):
        if any("Remove" in n[0] for n in nodes(focused=True)): break
        key("KEYCODE_DPAD_DOWN"); time.sleep(1)
    key("KEYCODE_DPAD_CENTER"); time.sleep(3)
    if not check("(it's taken off)", not find("Check film"), texts()[:300]): return shot("still-there")
    sh(f"am force-stop {TV}"); icon(TV, ".tv.TvActivity"); time.sleep(20)
    key("KEYCODE_HOME"); time.sleep(6)
    check("taken off by hand, it stays off", not find("Check film"), texts()[:300]); shot("the-tvs-home-screen-again")


def friend(what="state"):
    """What the friend does (friend.mjs), and how the party looks to them then."""
    return json.load(urllib.request.urlopen(f"http://127.0.0.1:8790/{what}", timeout=15))


def together(): return friend()["party"] or {}


def type_in(field, text):
    """(On a slow emulator the keyboard, still opening, swallows some of what's typed.)"""
    tap(field, 10, exact=True); time.sleep(1.5)
    for _ in range(3):
        sh(f"input text {text}")
        if wait(lambda: any(n[0] in (text, "\u2022" * len(text)) for n in nodes()), 5): return
        log(f"typed again: {texts()[:200]}"); sh("input keyevent KEYCODE_MOVE_END; " + "input keyevent KEYCODE_DEL; " * (len(text) + 3)); time.sleep(1)


def party():
    """A watch party with a friend: both start at once, and what one of them does happens to the other. Then the next episode, for both."""
    def apart(): f, p = film(), together(); return abs(f[1] / 1000 - p["at"]) if f and p else 999
    def in_step(): return playing() and together().get("playing") and apart() < 2.5
    def seconds(fn, most):
        since = time.time(); ok = wait(fn, most, 0.2)
        return ok, f"after {time.time() - since:.1f} s: {film()}, friend {together()}"

    icon(); time.sleep(2)
    tap("Groups", 20, exact=True); tap("Create a group", 20)
    for field, text in (("Group username", "check-party"), ("Password", "correct-horse"), ("Repeat password", "correct-horse")):
        type_in(field, text)
    shot("create-a-group"); key("KEYCODE_BACK"); time.sleep(1)  # (the keyboard covers the button)
    tap("Create", 10, exact=True)
    check("the group is there", wait(lambda: find("connected"), 30), texts()[:200])
    friend("join?group=check-party&password=correct-horse")
    check("the friend is in it", wait(lambda: find("Ben"), 15) is not None and friend()["members"] == 2, friend()); shot("the-group")

    page("ksshow1", "Check show", "series"); play_button()
    check("the episode plays", wait(lambda: playing() and where() > 2, 90), f"{film()}")
    headset("pause"); time.sleep(1); controls(); tap("Watch party", 5); tap("check-party", 10)
    check("the ready check, then both start", *seconds(lambda: in_step() and not together()["lobby"], 60)); shot("started-together")
    check("no Start over in a party", not find("Start over"))

    friend("pause"); check("the friend pauses", *seconds(paused, 6))
    friend("play"); check("the friend plays", *seconds(in_step, 8))
    friend("jump?to=300000"); check("the friend jumps", *seconds(lambda: where() > 299 and in_step(), 20))
    headset("pause"); check("you pause", *seconds(lambda: together()["playing"] is False, 6))
    headset("play"); check("you play", *seconds(in_step, 8))
    before = together()["at"]; headset("next")  # (ten seconds on. What's on screen can't be listed while it plays.)
    check("you jump", *seconds(lambda: together()["at"] > before + 9.5 and in_step(), 12))
    friend("stall?ms=7000"); check("everyone waits for the friend", *seconds(lambda: paused() and together()["hold"] == "Ben", 6)); shot("waiting-for-ben")
    check("and goes on", *seconds(in_step, 15))
    rev = together()["rev"]; time.sleep(10)
    check("nothing is said when nothing happens", together()["rev"] == rev and in_step(), f"{rev} -> {together()['rev']}, {apart():.1f} s apart")

    key("KEYCODE_HOME"); check("leaving the player pauses it for both", *seconds(lambda: together()["playing"] is False, 6))
    friend("play"); time.sleep(6); icon(); check("and coming back catches up", *seconds(in_step, 25))
    sh("svc wifi disable; svc data disable"); time.sleep(12); friend("jump?to=120000"); time.sleep(3); sh("svc wifi enable; svc data enable")
    check("no internet for a while: it finds the others again", *seconds(lambda: where() < 200 and in_step(), 60)); shot("back-again")

    # The next episode: the host's card, near the end, counts for both.
    old = together()["title"]; friend(f"jump?to={575_000}")
    time.sleep(2); shot("up-next")
    check("the next episode starts for both", *seconds(lambda: together().get("title") not in (None, old) and in_step() and not together()["lobby"], 90)); shot("the-next-episode")
    check("from its beginning", where() < 60, f"{old} -> {together().get('title')} at {where():.0f} s")
    key("KEYCODE_BACK"); time.sleep(1)
    if "PlayerActivity" in front(): key("KEYCODE_BACK")
    check("you leave, and the friend goes on", *seconds(lambda: together().get("mine") and together()["playing"], 10))


def on_wifi():
    """At home, on Wi-Fi. (The emulator's doesn't always come up by itself, and then it's on mobile data, where downloads wait.)"""
    def now():
        out = sh("dumpsys connectivity | grep -E 'Active default network|NetworkAgentInfo\\{'")
        m = re.search(r"default network: (\d+)", out)
        return bool(m and re.search(r"network\{" + m[1] + r"\}[^\n]*?ni\{WIFI", out))
    for n in range(5):
        if wait(now, 12, 1): return True
        log("(not on Wi-Fi yet: " + sh("cmd wifi status").strip().replace("\n", " ")[:160] + ")")
        sh("svc wifi disable"); time.sleep(2); sh("svc wifi enable; sleep 3; cmd wifi connect-network AndroidWifi open")
    log("!! no Wi-Fi: what waits for it will")


def crashes():
    """Nothing crashed."""
    out = adb("logcat", "-b", "crash", "-d")
    # (The TV that has a home screen of its own is another kind of computer: the streaming server isn't made for that.)
    ours = [c for c in re.split(r"\n(?=.*(?:FATAL EXCEPTION|CANNOT LINK|\*\*\* \*\*\*))", out) if (PHONE in c or TV in c) and not ("tv_home" in only and "UnsatisfiedLinkError" in c)]
    for c in ours[:5]: log(c[:3000])
    check("nothing crashed", not ours, f"{len(ours)} crashes")
    with open("shots/logcat.txt", "w") as f: f.write(adb("logcat", "-d", "-v", "time", timeout=120)[-3_000_000:])


log(sh("getprop ro.build.version.release; getprop ro.product.cpu.abilist; wm size").replace("\n", " "))
log(adb("root").strip()); time.sleep(4); adb("wait-for-device")
for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"): sh(f"settings put global {scale} 0")
sh("settings put system screen_off_timeout 1800000; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
sh("settings put secure immersive_mode_confirmations confirmed")  # else "Viewing full screen… Got it" covers the first film
on_wifi()
only = os.environ.get("ONLY", "").split()
# (As it goes along: if the emulator ends, its own log is gone with it.)
subprocess.Popen("while true; do adb wait-for-device; adb logcat -v time >> shots/logcat-live.txt; sleep 2; done", shell=True, start_new_session=True)
STEPS = (first_start, open_film, calls, buttons, changes, leaving, closed_by_android, links_with_a_film_open, no_internet, another_quality, guarded, sleeping, in_pieces, shared_film, notices, mobile_data, slow_start, party, icon_menu, memory_card, download, tv, tv_home, opening, opening_tv, used, used_tv, traced, traced_tv, scrolled, heap, quiet, quiet_tv, film_cost, film_cost_tv, download_cost, scroll, scroll_tv, torrent, torrent_limited, torrents, frozen, unfinished, styled_phone, styled_moving, styled_tv, sound_tv, formats, donghua, glances, glances_tv, any_tv, nowhere, readable, skips, damaged)
for name in only:
    if name not in [s.__name__ for s in STEPS]: failed.append(f"there's no part called {name}")
for step in STEPS:
    if step is tv and len(sys.argv) < 4 or step is party and not os.environ.get("RELAY") or step in (tv_home, opening, opening_tv, used, used_tv, traced, traced_tv, scrolled, heap, quiet, quiet_tv, film_cost, film_cost_tv, download_cost, scroll, scroll_tv, torrent, torrent_limited, torrents, frozen, styled_tv, styled_moving, sound_tv, formats, donghua, glances, glances_tv, any_tv, nowhere, readable, skips, damaged) and step.__name__ not in only: continue
    if only and step.__name__ not in only and step is not first_start or step is first_start and "tv_home" in only: continue
    if adb("get-state").strip() != "device":  # it crashes by itself now and then
        failed.append("the emulator went away (that's not the app)")
        break
    part(step)
part(crashes)
log(f"{len(failed)} failed" + "".join("\n  - " + f for f in failed))
sys.exit(1 if failed else 0)
