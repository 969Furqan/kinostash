#!/usr/bin/env python3
"""Serves a film in pieces and a live channel for the Windows check. Usage: pieces.py folder port

/film.m3u8 and its pieces come from the folder as they are; /channel is a list that never ends: the
last four pieces of the same film, over and over; /waiting.mkv comes slowly, in about 25 seconds.
"""
import http.server, os, re, sys, time

FOLDER, PORT = os.path.abspath(sys.argv[1]), int(sys.argv[2])
T0 = time.time()


def channel():
    lines = open(os.path.join(FOLDER, "film.m3u8")).read().splitlines()
    pieces = [(lines[i], lines[i + 1]) for i in range(len(lines) - 1) if lines[i].startswith("#EXTINF")]
    length = max(float(re.search(r"[\d.]+", p[0])[0]) for p in pieces)
    on = int((time.time() - T0) / length) + 4
    # Where the film begins again, the clock inside the pieces jumps, and the list says so.
    show = [x for i in range(on - 4, on) for x in (["#EXT-X-DISCONTINUITY"] if i and i % len(pieces) == 0 else []) + list(pieces[i % len(pieces)])]
    return "\n".join(["#EXTM3U", "#EXT-X-VERSION:3", f"#EXT-X-TARGETDURATION:{int(length + 1)}", f"#EXT-X-MEDIA-SEQUENCE:{on - 4}",
                      f"#EXT-X-DISCONTINUITY-SEQUENCE:{max(0, (on - 5) // len(pieces))}"] + show) + "\n"


class Server(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a): pass

    def do_HEAD(self): self.answer(False)
    def do_GET(self): self.answer(True)

    def answer(self, body):
        name = os.path.basename(self.path.split("?")[0])
        file = os.path.join(FOLDER, name)
        data = channel().encode() if name == "channel" else open(file, "rb").read() if os.path.isfile(file) else None
        self.send_response(404 if data is None else 200)
        self.send_header("Content-Type", "video/mp2t" if name.endswith(".ts") else "video/x-matroska" if name.endswith(".mkv") else "application/vnd.apple.mpegurl")
        self.send_header("Content-Length", str(len(data or b"")))
        self.end_headers()
        step = len(data or b"") // 100 + 1 if name == "waiting.mkv" else len(data or b"")
        for i in range(0, len(data or b"") if body else 0, step):
            self.wfile.write(data[i:i + step])
            if name == "waiting.mkv": time.sleep(0.25)


http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Server).serve_forever()
