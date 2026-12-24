"""A TV on this machine for the emulator to play on: says who it is, is told what to play, and fetches it from the phone.

It speaks what TVs of all makers do (UPnP AV / DLNA). The emulator's network ends at this machine: it's asked at 10.0.2.2, and what the
phone hands out is fetched through adb. What would be on its screen is taken out of the film with ffmpeg.
"python tv.py" is a TV for an app on this very machine (the Windows check): /state says what it does.
"""
import http.server, json, re, socket, subprocess, threading, time, urllib.parse, urllib.request
from html import escape, unescape

HOME = "10.0.2.2"  # this machine, as the emulator sees it


def service(kind): return f"<service><serviceType>urn:schemas-upnp-org:service:{kind}:1</serviceType><serviceId>urn:upnp-org:serviceId:{kind}</serviceId><SCPDURL>/{kind}.xml</SCPDURL><controlURL>/{kind}/control</controlURL><eventSubURL>/{kind}/event</eventSubURL></service>"
def clock(s): return f"{int(s) // 3600}:{int(s) // 60 % 60:02d}:{int(s) % 60:02d}"


class Tv:
    def __init__(self, name="Check TV", port=8767, at=HOME, direct=False):
        self.name, self.port, self.home, self.direct = name, port, at, direct
        self.state, self.url, self.about, self.volume, self.told, self.length, self.trouble = "NO_MEDIA_PRESENT", None, "", 20, [], 0.0, None
        self._at, self._since = 0.0, time.time()
        self.way, self.ways = None, 0
        tv = self

        class Web(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            def log_message(self, *a): pass
            def say(self, code, text):
                b = text.encode(); self.send_response(code); self.send_header("Content-Type", 'text/xml; charset="utf-8"'); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
            def do_GET(self):
                if self.path == "/state": return self.say(200, json.dumps({"state": tv.state, "at": tv.at, "length": tv.length, "told": tv.told, "volume": tv.volume, "trouble": tv.trouble}))
                if self.path != "/desc.xml": return self.say(404, "")
                self.say(200, f'<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>'
                              f"<friendlyName>{tv.name}</friendlyName><manufacturer>Nobody Electronics</manufacturer><modelName>Model 1</modelName><UDN>uuid:check-tv</UDN><serviceList>{service('RenderingControl')}{service('ConnectionManager')}{service('AVTransport')}</serviceList></device></root>")
            def do_POST(self):
                body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode(); kind, action = self.headers["SOAPACTION"].strip('"').split("#")
                code, said = tv.do(action, lambda n: unescape(m[1]) if (m := re.search(f"<{n}>(.*?)</{n}>", body, re.S)) else "")
                env = '<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>{}</s:Body></s:Envelope>'
                if code: return self.say(500, env.format(f'<s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0"><errorCode>{code}</errorCode><errorDescription>{said}</errorDescription></UPnPError></detail></s:Fault>'))
                self.say(200, env.format(f'<u:{action}Response xmlns:u="{kind}">' + "".join(f"<{k}>{escape(str(v))}</{k}>" for k, v in said.items()) + f"</u:{action}Response>"))

        web = http.server.ThreadingHTTPServer(("0.0.0.0", port), Web); web.daemon_threads = True
        threading.Thread(target=web.serve_forever, daemon=True).start(); threading.Thread(target=self.hear, daemon=True).start()

    def hear(self):
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("0.0.0.0", 1900))
        try: s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inet_aton("239.255.255.250") + socket.inet_aton("0.0.0.0"))
        except OSError: pass  # (then only who asks it by itself gets an answer)
        while True:
            q, who = s.recvfrom(4096); q = q.decode("latin-1"); kind = re.search(r"(?im)^ST:\s*(\S+)", q)
            if q.startswith("M-SEARCH") and kind: s.sendto(f"HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: http://{self.home}:{self.port}/desc.xml\r\nSERVER: Linux UPnP/1.0 CheckTv/1.0\r\nST: {kind[1]}\r\nUSN: uuid:check-tv::{kind[1]}\r\n\r\n".encode(), who)

    @property
    def at(self):
        now = time.time()
        if self.state == "PLAYING": self._at += now - self._since
        self._since = now
        if self.length and self._at >= self.length and self.state == "PLAYING": self.state, self._at = "STOPPED", 0.0
        return self._at

    def do(self, action, word):
        if action == "SetAVTransportURI": self.url, self.about, self.state, self._at = word("CurrentURI"), word("CurrentURIMetaData"), "STOPPED", 0.0; self.told.append("Load"); return 0, {}
        if action == "Play":
            self.told.append("Play")
            if not self.url: return 701, "Transition not available"
            if self.state == "PAUSED_PLAYBACK": self.at; self.state = "PLAYING"
            elif self.state != "PLAYING": self.state = "TRANSITIONING"; threading.Thread(target=self.open, daemon=True).start()
            return 0, {}
        if action == "Pause": self.told.append("Pause"); self.at; self.state = "PAUSED_PLAYBACK"; return 0, {}
        if action == "Stop": self.told.append("Stop"); self.state, self._at = "STOPPED", 0.0; return 0, {}
        if action == "Seek": h, m, s = word("Target").split(":"); self.told.append("Seek " + word("Target")); self.at; self._at = int(h) * 3600 + int(m) * 60 + float(s); return 0, {}
        if action == "GetTransportInfo": self.at; return 0, {"CurrentTransportState": self.state, "CurrentTransportStatus": "OK", "CurrentSpeed": 1}
        if action == "GetPositionInfo": at = self.at; return 0, {"Track": 1, "TrackDuration": clock(self.length), "TrackMetaData": "", "TrackURI": self.url or "", "RelTime": clock(at), "AbsTime": "NOT_IMPLEMENTED"}
        if action == "GetVolume": return 0, {"CurrentVolume": self.volume}
        if action == "SetVolume": self.volume = int(word("DesiredVolume")); self.told.append(f"Volume {self.volume}"); return 0, {}
        if action == "GetProtocolInfo": return 0, {"Source": "", "Sink": "http-get:*:video/mp4:*,http-get:*:video/x-matroska:*"}
        return 401, "Invalid Action"

    def here(self):
        """Where the film can be fetched from this machine."""
        if self.direct: return self.url
        u = urllib.parse.urlparse(self.url)
        if u.netloc != self.way:
            # (The phone hands it out at its address in the network only, and adb gets no further than inside the phone: somebody there passes it on.)
            self.way, self.ways = u.netloc, self.ways + 1; door = 8770 + self.ways
            subprocess.Popen(["adb", "shell", f"toybox nc -s 127.0.0.1 -p {door} -L toybox nc {u.hostname} {u.port}"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL); time.sleep(1.5)
            subprocess.run(["adb", "forward", "tcp:8768", f"tcp:{door}"], check=True, capture_output=True)
        return f"http://127.0.0.1:8768{u.path}"

    def open(self):
        url = self.url
        try:
            out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", self.here()], capture_output=True, text=True, timeout=60)
            self.length = float(out.stdout.strip() or 0)
            if not self.length: raise RuntimeError(out.stderr[:300] or "no length")
        except Exception as e:
            self.trouble = f"{type(e).__name__}: {e}"; self.state = "STOPPED"; return
        if self.url == url and self.state == "TRANSITIONING": self._at, self._since, self.state = 0.0, time.time(), "PLAYING"

    def screen(self, to):
        """What's on it now, as a picture; and how long it took to get it from the phone."""
        at = self.at; began = time.time()
        r = subprocess.run(["ffmpeg", "-v", "error", "-y", "-ss", f"{at:.2f}", "-i", self.here(), "-frames:v", "1", to], capture_output=True, text=True, timeout=60)
        return r.returncode == 0, time.time() - began, r.stderr[:200]

    def header(self, name):
        r = urllib.request.urlopen(urllib.request.Request(self.here(), method="HEAD"), timeout=20); return r.headers.get(name)


if __name__ == "__main__":
    # (Its address in the network: the one what's meant for elsewhere leaves from.)
    out = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); out.connect(("192.0.2.1", 9)); own = out.getsockname()[0]; out.close()
    Tv(at=own, direct=True); print("on", own, flush=True)
    while True: time.sleep(60)
