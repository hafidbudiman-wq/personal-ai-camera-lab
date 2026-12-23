"""V0.1 HTTP server: receives JPEG frames from the browser camera page, serves them to viewers.

Python standard library only (no pip install needed on Termux).
"""

import collections
import csv
import hashlib
import hmac
import json
import logging
import logging.handlers
import mimetypes
import threading
import time
import urllib.parse
from datetime import datetime
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from . import __version__, netdetect, sysinfo

STATIC_DIR = Path(__file__).resolve().parent / "static"
# mimetypes di Termux/Python lama belum tentu kenal .mjs/.wasm (browser wajib tipe yang benar)
STATIC_TYPES = {".js": "text/javascript", ".mjs": "text/javascript", ".wasm": "application/wasm",
                ".task": "application/octet-stream"}
COOKIE_NAME = "camlab_session"
FAIL_WINDOW_S = 600
FAIL_LIMIT = 10

log = logging.getLogger("camlab")


def now_iso():
    return datetime.now().astimezone().isoformat(timespec="milliseconds")


# --------------------------------------------------------------------------- events


class EventLog:
    """Important events for the physical test, kept in memory and in logs/events.jsonl."""

    def __init__(self, log_dir, keep=200):
        self.path = Path(log_dir) / "events.jsonl"
        self.items = collections.deque(maxlen=keep)
        self.lock = threading.Lock()

    def add(self, kind, message, level=logging.INFO, **data):
        item = {"time": now_iso(), "ts_ms": int(time.time() * 1000), "kind": kind,
                "message": message}
        item.update(data)
        log.log(level, "[%s] %s %s", kind, message, json.dumps(data, ensure_ascii=False) if data else "")
        with self.lock:
            self.items.append(item)
            try:
                with open(self.path, "a", encoding="utf-8") as f:
                    f.write(json.dumps(item, ensure_ascii=False) + "\n")
            except OSError:
                log.exception("gagal menulis events.jsonl")

    def recent(self, n=50):
        with self.lock:
            return list(self.items)[-n:]


# --------------------------------------------------------------------------- frames


class FrameStore:
    """Latest frame + timing/sequence bookkeeping so a frozen camera is detectable."""

    STALL_POSTS = 3          # same video-frame counter on N posts -> camera stalled
    STATIC_FRAMES = 30       # identical content hash on N frames -> "maybe frozen"

    def __init__(self, events, gap_seconds):
        self.events = events
        self.gap_seconds = gap_seconds
        self.cond = threading.Condition()
        self.jpeg = None
        self.meta = {}
        self.seq = 0               # server-side counter (monotonic, used by viewers)
        self.total = 0
        self.arrivals = collections.deque(maxlen=120)
        self.session = None
        self.last_client_seq = None
        self.last_video_frames = None
        self.same_video_count = 0
        self.last_hash = None
        self.same_hash_count = 0
        self.in_gap = False
        self.gap_started = None
        self.last_arrival = None
        self.stalled = False
        self.static = False

    def put(self, jpeg, client):
        now = time.time()
        with self.cond:
            session = client.get("session") or "?"
            cseq = client.get("seq")
            if session != self.session:
                self.events.add("camera_session", "Sesi kamera baru tersambung",
                                session=session, previous=self.session)
                self.session = session
                self.last_client_seq = None
                self.last_video_frames = None
                self.same_video_count = 0
                self.same_hash_count = 0
            elif cseq is not None and self.last_client_seq is not None:
                if cseq <= self.last_client_seq:
                    self.events.add("seq_regression", "Nomor urut frame mundur/duplikat",
                                    logging.WARNING, seq=cseq, previous=self.last_client_seq)
                elif cseq > self.last_client_seq + 1:
                    log.debug("seq skip %s -> %s", self.last_client_seq, cseq)
            self.last_client_seq = cseq

            vf = client.get("video_frames")
            if vf is not None and vf == self.last_video_frames:
                self.same_video_count += 1
            else:
                self.same_video_count = 0
            self.last_video_frames = vf
            stalled = self.same_video_count >= self.STALL_POSTS
            if stalled != self.stalled:
                self.stalled = stalled
                if stalled:
                    self.events.add("camera_stalled",
                                    "Kamera tidak menghasilkan frame baru (frame beku)",
                                    logging.WARNING, video_frames=vf)
                else:
                    self.events.add("camera_resumed", "Kamera kembali menghasilkan frame baru")

            h = client.get("hash")
            if h and h == self.last_hash:
                self.same_hash_count += 1
            else:
                self.same_hash_count = 0
            self.last_hash = h
            static = self.same_hash_count >= self.STATIC_FRAMES
            if static != self.static:
                self.static = static
                if static:
                    self.events.add("content_static",
                                    "Isi gambar identik terus (mungkin beku, atau memang diam)",
                                    logging.WARNING, frames=self.same_hash_count)

            if self.in_gap:
                dur = now - (self.gap_started or now)
                self.events.add("gap_end", f"Frame kembali masuk setelah putus {dur:.1f} dtk",
                                gap_seconds=round(dur, 1))
                self.in_gap = False
                self.gap_started = None

            self.seq += 1
            self.total += 1
            self.jpeg = jpeg
            self.last_arrival = now
            self.arrivals.append(now)
            self.meta = {
                "server_seq": self.seq,
                "client_seq": cseq,
                "client_ts_ms": client.get("ts_ms"),
                "server_ts_ms": int(now * 1000),
                "session": session,
                "video_frames": vf,
                "width": client.get("width"),
                "height": client.get("height"),
                "bytes": len(jpeg),
                "visibility": client.get("visibility"),
                "stalled": self.stalled,
                "static": self.static,
            }
            self.cond.notify_all()
            return dict(self.meta)

    def wait_newer(self, after_seq, timeout):
        deadline = time.monotonic() + timeout
        with self.cond:
            while self.jpeg is None or self.seq <= after_seq:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return None, None
                self.cond.wait(remaining)
            return self.jpeg, dict(self.meta)

    def fps(self, window=5.0):
        now = time.time()
        with self.cond:
            n = sum(1 for t in self.arrivals if now - t <= window)
        return round(n / window, 2)

    def check_gap(self):
        """Called periodically; opens a gap event when frames stop arriving."""
        now = time.time()
        with self.cond:
            if self.last_arrival is None or self.in_gap:
                return
            if now - self.last_arrival > self.gap_seconds:
                self.in_gap = True
                self.gap_started = self.last_arrival
                self.events.add("gap_start",
                                f"Tidak ada frame baru > {self.gap_seconds:g} dtk", logging.WARNING)

    def summary(self):
        now = time.time()
        with self.cond:
            age = None if self.last_arrival is None else round(now - self.last_arrival, 2)
            return {
                "frames_total": self.total,
                "fps_in_5s": None,  # filled by caller (avoid nested lock)
                "last_frame_age_s": age,
                "in_gap": self.in_gap,
                "stalled": self.stalled,
                "static": self.static,
                "last": dict(self.meta),
            }


# --------------------------------------------------------------------------- auth


class Auth:
    def __init__(self, token, events):
        self.token = token
        self.cookie_value = hmac.new(token.encode(), b"camlab-cookie-v1", hashlib.sha256).hexdigest()
        self.events = events
        self.fails = collections.defaultdict(collections.deque)
        self.lock = threading.Lock()

    def token_ok(self, candidate):
        return bool(candidate) and hmac.compare_digest(candidate.encode(), self.token.encode())

    def cookie_ok(self, candidate):
        return bool(candidate) and hmac.compare_digest(candidate.encode(), self.cookie_value.encode())

    def blocked(self, ip):
        now = time.time()
        with self.lock:
            q = self.fails[ip]
            while q and now - q[0] > FAIL_WINDOW_S:
                q.popleft()
            return len(q) >= FAIL_LIMIT

    def record_fail(self, ip, path, reason):
        with self.lock:
            self.fails[ip].append(time.time())
            count = len(self.fails[ip])
        self.events.add("auth_rejected", "Akses ditolak", logging.WARNING,
                        ip=ip, path=path, reason=reason, fails_10min=count)


# --------------------------------------------------------------------------- HTTP


class Handler(BaseHTTPRequestHandler):
    server_version = "CamLab/" + __version__
    sys_version = ""
    protocol_version = "HTTP/1.1"
    app = None  # set by App

    def log_message(self, fmt, *args):
        log.debug("%s %s", self.client_address[0], fmt % args)

    # ---- helpers
    def _security_headers(self, cache="no-store"):
        self.send_header("Cache-Control", cache)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("X-Frame-Options", "DENY")
        self.send_header("Permissions-Policy", "camera=(self), microphone=()")
        self.send_header(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' blob:; media-src 'self' blob:; "
            # wasm-unsafe-eval: WebAssembly untuk model pose (MediaPipe) di halaman Analisa
            "style-src 'self'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; "
            "connect-src 'self'; frame-ancestors 'none'",
        )

    def _send(self, status, body=b"", ctype="text/plain; charset=utf-8", headers=None, cache="no-store"):
        if isinstance(body, str):
            body = body.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self._security_headers(cache)
        for k, v in (headers or {}).items():
            self.send_header(k, str(v))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _json(self, obj, status=HTTPStatus.OK):
        self._send(status, json.dumps(obj, ensure_ascii=False), "application/json; charset=utf-8")

    def _cookies(self):
        out = {}
        for part in (self.headers.get("Cookie") or "").split(";"):
            k, _, v = part.strip().partition("=")
            if k:
                out[k] = v
        return out

    def _authorized(self, query):
        """Return 'ok', 'token' (valid token in URL) or None."""
        auth = self.app.auth
        header = self.headers.get("Authorization") or ""
        if header.startswith("Bearer ") and auth.token_ok(header[7:].strip()):
            return "ok"
        if auth.cookie_ok(self._cookies().get(COOKIE_NAME, "")):
            return "ok"
        if auth.token_ok((query.get("token") or [""])[0]):
            return "token"
        return None

    # ---- dispatch
    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        self._dispatch("GET")

    def do_POST(self):
        self._dispatch("POST")

    def _dispatch(self, method):
        parsed = urllib.parse.urlsplit(self.path)
        path = parsed.path
        query = urllib.parse.parse_qs(parsed.query)
        ip = self.client_address[0]
        auth = self.app.auth

        if path == "/favicon.ico":
            # Browsers fetch this on their own; never count it as a failed login.
            self._send(HTTPStatus.NO_CONTENT, "")
            return

        if auth.blocked(ip):
            self._send(HTTPStatus.TOO_MANY_REQUESTS, "Terlalu banyak percobaan gagal. Coba lagi nanti.\n")
            return

        status = self._authorized(query)
        if status is None:
            # Read and discard a small body so the connection stays sane.
            reason = "token salah" if query.get("token") or self.headers.get("Authorization") else "tanpa token"
            auth.record_fail(ip, path, reason)
            self._send(HTTPStatus.UNAUTHORIZED,
                       "401 - Akses ditolak. Buka link lengkap yang berisi ?token=... dari bin/url.sh\n",
                       headers={"Connection": "close"})
            self.close_connection = True
            return

        if status == "token" and method == "GET":
            # Swap the URL token for an HttpOnly cookie, then drop the token from the URL.
            rest = {k: v for k, v in query.items() if k != "token"}
            target = path + ("?" + urllib.parse.urlencode(rest, doseq=True) if rest else "")
            cookie = (f"{COOKIE_NAME}={auth.cookie_value}; Path=/; HttpOnly; SameSite=Lax; "
                      f"Max-Age={60 * 60 * 24 * 30}")
            self._send(HTTPStatus.SEE_OTHER, "", headers={"Location": target, "Set-Cookie": cookie})
            return

        routes = {
            ("GET", "/"): self.r_index,
            ("GET", "/viewer"): self.r_viewer,
            ("GET", "/camera"): self.r_camera,
            ("GET", "/analisa"): self.r_analisa,
            ("GET", "/deteksi"): self.r_deteksi,
            ("POST", "/api/frame"): self.r_post_frame,
            ("GET", "/api/frame"): self.r_get_frame,
            ("GET", "/api/status"): self.r_status,
            ("GET", "/api/events"): self.r_events,
            ("POST", "/api/client-event"): self.r_client_event,
        }
        fn = routes.get((method, path))
        if fn:
            fn(query)
        elif method == "GET" and path.startswith("/static/"):
            self.r_static(path[len("/static/"):])
        else:
            self._send(HTTPStatus.NOT_FOUND, "404\n")

    # ---- routes
    def r_index(self, query):
        self._send(HTTPStatus.FOUND, "", headers={"Location": "/viewer"})

    def r_viewer(self, query):
        self.r_static("viewer.html")

    def r_camera(self, query):
        self.r_static("camera.html")

    def r_analisa(self, query):
        self.r_static("analisa.html")

    def r_deteksi(self, query):
        self.r_static("deteksi.html")

    def r_static(self, name):
        target = (STATIC_DIR / name).resolve()
        if STATIC_DIR not in target.parents or not target.is_file():
            self._send(HTTPStatus.NOT_FOUND, "404\n")
            return
        ctype = STATIC_TYPES.get(target.suffix) or mimetypes.guess_type(target.name)[0] or "application/octet-stream"
        if ctype.startswith("text/") or ctype in ("application/javascript",):
            ctype += "; charset=utf-8"
        # File model AI besar (~20 MB) dan berversi: boleh di-cache browser supaya tidak diunduh ulang.
        cache = "private, max-age=604800" if name.startswith("vendor/") else "no-store"
        self._send(HTTPStatus.OK, target.read_bytes(), ctype, cache=cache)

    def _read_body(self, limit):
        try:
            length = int(self.headers.get("Content-Length") or 0)
        except ValueError:
            length = -1
        if length < 0 or length > limit:
            self._send(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, "Body terlalu besar\n",
                       headers={"Connection": "close"})
            self.close_connection = True
            return None
        return self.rfile.read(length)

    def r_post_frame(self, query):
        body = self._read_body(self.app.config.max_frame_bytes)
        if body is None:
            return
        if not body.startswith(b"\xff\xd8"):
            self._send(HTTPStatus.BAD_REQUEST, "Bukan JPEG\n")
            return

        def num(name):
            v = self.headers.get(name)
            try:
                return int(v) if v not in (None, "") else None
            except ValueError:
                return None

        meta = self.app.frames.put(body, {
            "session": (self.headers.get("X-Session") or "")[:64],
            "seq": num("X-Seq"),
            "ts_ms": num("X-Client-Ts"),
            "video_frames": num("X-Video-Frames"),
            "hash": (self.headers.get("X-Hash") or "")[:64],
            "width": num("X-Width"),
            "height": num("X-Height"),
            "visibility": (self.headers.get("X-Visibility") or "")[:16],
        })
        self._json({"ok": True, "server_seq": meta["server_seq"], "server_ts_ms": meta["server_ts_ms"],
                    "stalled": meta["stalled"]})

    def r_get_frame(self, query):
        try:
            after = int((query.get("after") or ["0"])[0])
            wait = min(5.0, max(0.0, float((query.get("wait") or ["0"])[0])))
        except ValueError:
            self._send(HTTPStatus.BAD_REQUEST, "after/wait harus angka\n")
            return
        jpeg, meta = self.app.frames.wait_newer(after, wait)
        if jpeg is None:
            self._send(HTTPStatus.NO_CONTENT, "")
            return
        now_ms = int(time.time() * 1000)
        self._send(HTTPStatus.OK, jpeg, "image/jpeg", headers={
            "X-Server-Seq": meta["server_seq"],
            "X-Client-Seq": meta["client_seq"] if meta["client_seq"] is not None else "",
            "X-Client-Ts": meta["client_ts_ms"] if meta["client_ts_ms"] is not None else "",
            "X-Server-Ts": meta["server_ts_ms"],
            "X-Age-Ms": now_ms - meta["server_ts_ms"],
            "X-Stalled": int(meta["stalled"]),
            "X-Static": int(meta["static"]),
        })

    def r_status(self, query):
        self._json(self.app.status(self.app.status_cpu))

    def r_events(self, query):
        self._json({"events": self.app.events.recent(50)})

    def r_client_event(self, query):
        body = self._read_body(4096)
        if body is None:
            return
        try:
            data = json.loads(body or b"{}")
            kind = str(data.get("kind", "client"))[:40]
            detail = str(data.get("detail", ""))[:300]
        except (ValueError, AttributeError):
            self._send(HTTPStatus.BAD_REQUEST, "JSON tidak valid\n")
            return
        self.app.events.add("client_" + kind, detail or kind, ip=self.client_address[0])
        self._json({"ok": True})


class _Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 32


# --------------------------------------------------------------------------- app


class App:
    def __init__(self, config):
        self.config = config
        config.log_dir.mkdir(parents=True, exist_ok=True)
        self.started = time.time()
        self.events = EventLog(config.log_dir)
        self.frames = FrameStore(self.events, config.gap_seconds)
        self.auth = Auth(config.token, self.events)
        self.status_cpu = sysinfo.CpuMeter()
        self.metrics_cpu = sysinfo.CpuMeter()
        self.servers = {}
        self.stop_event = threading.Event()
        self.tailscale_ip = None
        handler = type("BoundHandler", (Handler,), {"app": self})
        self.handler = handler

    # ---- listeners
    def _serve(self, ip):
        netdetect.check_bind_address(ip)  # hard safety check, raises on 0.0.0.0/LAN
        srv = _Server((ip, self.config.port), self.handler)
        self.servers[ip] = srv
        threading.Thread(target=srv.serve_forever, name=f"http-{ip}", daemon=True).start()
        return srv

    def _tailscale_candidate(self):
        ip = self.config.tailscale_ip
        if ip:
            if not netdetect.is_tailscale_range(ip):
                raise ValueError(f"CAMLAB_TAILSCALE_IP={ip} bukan alamat Tailscale (100.64.0.0/10)")
            # Make sure the tailnet is really up (carrier CGNAT may also use 100.x).
            return ip if netdetect.quad100_answers() else None
        return netdetect.detect_tailscale_ip()

    def _tailscale_loop(self):
        announced_wait = False
        while not self.stop_event.is_set():
            if self.tailscale_ip is None:
                try:
                    ip = self._tailscale_candidate()
                except ValueError as exc:
                    self.events.add("config_error", str(exc), logging.ERROR)
                    return
                if ip:
                    try:
                        self._serve(ip)
                        self.tailscale_ip = ip
                        self.events.add("listen", f"Server aktif di Tailscale http://{ip}:{self.config.port}",
                                        ip=ip)
                    except OSError as exc:
                        if not announced_wait:
                            self.events.add("tailscale_wait", f"Belum bisa bind ke {ip}: {exc}",
                                            logging.WARNING)
                            announced_wait = True
                elif not announced_wait:
                    self.events.add("tailscale_wait",
                                    "Tailscale belum terdeteksi; server hanya di 127.0.0.1, coba lagi tiap 15 dtk",
                                    logging.WARNING)
                    announced_wait = True
            self.stop_event.wait(15)

    # ---- periodic
    def status(self, cpu_meter):
        s = self.frames.summary()
        s["fps_in_5s"] = self.frames.fps()
        return {
            "version": __version__,
            "device": self.config.device_name,
            "time": now_iso(),
            "server_ts_ms": int(time.time() * 1000),
            "uptime_s": round(time.time() - self.started),
            "listen": sorted(self.servers.keys()),
            "port": self.config.port,
            "camera": s,
            "system": sysinfo.snapshot(cpu_meter),
        }

    def _metrics_loop(self):
        path = self.config.log_dir / "metrics.csv"
        fields = ["time", "ts_ms", "uptime_s", "frames_total", "fps_in_5s", "last_frame_age_s",
                  "in_gap", "stalled", "static", "visibility", "battery_percent", "battery_status",
                  "battery_temp_c", "thermal_max_c", "mem_available_mb", "server_rss_mb",
                  "server_cpu_percent", "loadavg_1m", "tailscale_listening"]
        while not self.stop_event.wait(self.config.metrics_interval):
            st = self.status(self.metrics_cpu)
            cam, sysd = st["camera"], st["system"]
            bat = sysd.get("battery") or {}
            mem = sysd.get("memory") or {}
            row = {
                "time": st["time"], "ts_ms": st["server_ts_ms"], "uptime_s": st["uptime_s"],
                "frames_total": cam["frames_total"], "fps_in_5s": cam["fps_in_5s"],
                "last_frame_age_s": cam["last_frame_age_s"], "in_gap": int(cam["in_gap"]),
                "stalled": int(cam["stalled"]), "static": int(cam["static"]),
                "visibility": cam["last"].get("visibility", ""),
                "battery_percent": bat.get("percent"), "battery_status": bat.get("status"),
                "battery_temp_c": bat.get("temperature_c"), "thermal_max_c": sysd.get("thermal_max_c"),
                "mem_available_mb": mem.get("available_mb"), "server_rss_mb": sysd.get("server_rss_mb"),
                "server_cpu_percent": sysd.get("server_cpu_percent"), "loadavg_1m": sysd.get("loadavg_1m"),
                "tailscale_listening": int(self.tailscale_ip is not None),
            }
            try:
                new = not path.exists()
                with open(path, "a", newline="", encoding="utf-8") as f:
                    w = csv.DictWriter(f, fieldnames=fields)
                    if new:
                        w.writeheader()
                    w.writerow(row)
            except OSError:
                log.exception("gagal menulis metrics.csv")

    def _gap_loop(self):
        while not self.stop_event.wait(1.0):
            self.frames.check_gap()

    # ---- lifecycle
    def start(self, with_tailscale=True):
        self._serve(netdetect.LOOPBACK)
        self.events.add("start", f"CamLab {__version__} mulai di http://127.0.0.1:{self.config.port}",
                        device=self.config.device_name)
        for target, name in ((self._metrics_loop, "metrics"), (self._gap_loop, "gap")):
            threading.Thread(target=target, name=name, daemon=True).start()
        if with_tailscale:
            threading.Thread(target=self._tailscale_loop, name="tailscale", daemon=True).start()

    def stop(self):
        self.stop_event.set()
        for srv in self.servers.values():
            srv.shutdown()
            srv.server_close()
        self.events.add("stop", "Server berhenti")


def setup_logging(log_dir, verbose=False):
    Path(log_dir).mkdir(parents=True, exist_ok=True)
    fmt = logging.Formatter("%(asctime)s %(levelname)s %(message)s")
    fh = logging.handlers.RotatingFileHandler(Path(log_dir) / "camlab.log", maxBytes=5_000_000,
                                              backupCount=5, encoding="utf-8")
    fh.setFormatter(fmt)
    sh = logging.StreamHandler()
    sh.setFormatter(fmt)
    root = logging.getLogger("camlab")
    root.handlers[:] = [fh, sh]
    root.setLevel(logging.DEBUG if verbose else logging.INFO)
