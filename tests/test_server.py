import http.client
import json
import tempfile
import time
import unittest
from pathlib import Path

from camlab import netdetect
from camlab.config import Config
from camlab.server import App

TOKEN = "t" * 40
JPEG = b"\xff\xd8\xff\xe0" + b"0" * 100 + b"\xff\xd9"


class ServerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        conf = Config(token=TOKEN, port=0, log_dir=Path(cls.tmp.name), metrics_interval=2, gap_seconds=1)
        cls.app = App(conf)
        # port 0 -> pick a free port, then read it back
        cls.app.start(with_tailscale=False)
        cls.port = cls.app.servers["127.0.0.1"].server_address[1]

    @classmethod
    def tearDownClass(cls):
        cls.app.stop()
        cls.tmp.cleanup()

    def req(self, method, path, body=None, headers=None, auth=True):
        h = dict(headers or {})
        if auth:
            h["Authorization"] = "Bearer " + TOKEN
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.request(method, path, body=body, headers=h)
        r = c.getresponse()
        data = r.read()
        c.close()
        return r, data

    def post_frame(self, seq, vf, h="abc", session="s1"):
        return self.req("POST", "/api/frame", JPEG, {
            "Content-Type": "image/jpeg", "X-Session": session, "X-Seq": str(seq),
            "X-Client-Ts": str(int(time.time() * 1000)), "X-Video-Frames": str(vf), "X-Hash": h,
        })

    def test_01_rejects_without_token(self):
        r, _ = self.req("GET", "/api/status", auth=False)
        self.assertEqual(r.status, 401)
        r, _ = self.req("GET", "/api/status", auth=False, headers={"Authorization": "Bearer wrong"})
        self.assertEqual(r.status, 401)
        r, _ = self.req("POST", "/api/frame", JPEG, auth=False)
        self.assertEqual(r.status, 401)

    def test_02_token_in_url_sets_cookie(self):
        r, _ = self.req("GET", f"/viewer?token={TOKEN}", auth=False)
        self.assertEqual(r.status, 303)
        self.assertEqual(r.getheader("Location"), "/viewer")
        cookie = r.getheader("Set-Cookie").split(";")[0]
        self.assertNotIn(TOKEN, cookie)
        self.assertIn("HttpOnly", r.getheader("Set-Cookie"))
        r, body = self.req("GET", "/viewer", auth=False, headers={"Cookie": cookie})
        self.assertEqual(r.status, 200)
        self.assertIn(b"viewer.js", body)
        self.assertIn("default-src 'self'", r.getheader("Content-Security-Policy"))

    def test_03_frame_roundtrip(self):
        r, data = self.post_frame(1, 1)
        self.assertEqual(r.status, 200, data)
        seq = json.loads(data)["server_seq"]
        r, img = self.req("GET", f"/api/frame?after={seq - 1}")
        self.assertEqual(r.status, 200)
        self.assertEqual(img, JPEG)
        self.assertEqual(r.getheader("X-Client-Seq"), "1")
        self.assertIsNotNone(r.getheader("X-Age-Ms"))
        # nothing newer -> 204 after the wait
        r, _ = self.req("GET", f"/api/frame?after={seq}&wait=0.2")
        self.assertEqual(r.status, 204)

    def test_04_rejects_non_jpeg_and_huge(self):
        r, _ = self.req("POST", "/api/frame", b"hello", {"Content-Type": "image/jpeg"})
        self.assertEqual(r.status, 400)
        c = http.client.HTTPConnection("127.0.0.1", self.port, timeout=10)
        c.putrequest("POST", "/api/frame")
        c.putheader("Authorization", "Bearer " + TOKEN)
        c.putheader("Content-Length", "4000000")
        c.endheaders(b"\xff\xd8")
        self.assertEqual(c.getresponse().status, 413)
        c.close()

    def test_05_stall_detection_and_gap(self):
        for i in range(5):
            self.post_frame(10 + i, 99, h=f"h{i}", session="s2")
        r, data = self.req("GET", "/api/status")
        st = json.loads(data)
        self.assertTrue(st["camera"]["stalled"])
        time.sleep(2.5)
        r, data = self.req("GET", "/api/status")
        self.assertTrue(json.loads(data)["camera"]["in_gap"])
        self.post_frame(20, 100, session="s2")
        kinds = [e["kind"] for e in self.app.events.recent(100)]
        for k in ("camera_stalled", "camera_resumed", "gap_start", "gap_end", "auth_rejected"):
            self.assertIn(k, kinds)
        self.assertTrue((Path(self.tmp.name) / "events.jsonl").exists())

    def test_06_metrics_csv_written(self):
        time.sleep(2.5)
        self.assertTrue((Path(self.tmp.name) / "metrics.csv").exists())

    def test_07_static_traversal_blocked(self):
        r, _ = self.req("GET", "/static/../server.py")
        self.assertEqual(r.status, 404)


    def test_08_analisa_page_and_wasm_csp(self):
        r, data = self.req("GET", "/analisa")
        self.assertEqual(r.status, 200)
        self.assertIn(b"analisa.js", data)
        self.assertIn("'wasm-unsafe-eval'", r.getheader("Content-Security-Policy"))
        r, _ = self.req("GET", "/static/exercises.js")
        self.assertTrue(r.getheader("Content-Type").startswith("text/javascript"))
        r, data = self.req("GET", "/deteksi")
        self.assertEqual(r.status, 200)
        self.assertIn(b"deteksi.js", data)
        r, _ = self.req("GET", "/deteksi", auth=False)
        self.assertEqual(r.status, 401)
        r, _ = self.req("GET", "/analisa", auth=False)
        self.assertEqual(r.status, 401)

    def test_09_vendor_types_and_cache(self):
        vendor = Path(__file__).resolve().parent.parent / "camlab/static/vendor/mediapipe"
        if not (vendor / "vision_wasm_internal.wasm").exists():
            self.skipTest("model belum diunduh (bash bin/fetch-models.sh)")
        r, data = self.req("GET", "/static/vendor/mediapipe/vision_wasm_internal.wasm")
        self.assertEqual(r.getheader("Content-Type"), "application/wasm")
        self.assertIn("max-age", r.getheader("Cache-Control"))
        self.assertEqual(data[:4], b"\0asm")


class BindRulesTest(unittest.TestCase):
    def test_bind_rules(self):
        for bad in ("0.0.0.0", "::", "192.168.1.5", "10.0.0.2", "8.8.8.8", "100.100.100.100"):
            with self.assertRaises(ValueError, msg=bad):
                netdetect.check_bind_address(bad)
        for ok in ("127.0.0.1", "100.101.102.103", "100.64.0.1", "100.127.255.254"):
            self.assertEqual(netdetect.check_bind_address(ok), ok)

    def test_app_refuses_bad_tailscale_ip(self):
        tmp = tempfile.TemporaryDirectory()
        app = App(Config(token=TOKEN, port=0, tailscale_ip="192.168.1.9", log_dir=Path(tmp.name)))
        with self.assertRaises(ValueError):
            app._tailscale_candidate()
        tmp.cleanup()


class LockoutTest(unittest.TestCase):
    def test_lockout_after_repeated_failures(self):
        tmp = tempfile.TemporaryDirectory()
        app = App(Config(token=TOKEN, port=0, log_dir=Path(tmp.name)))
        app.start(with_tailscale=False)
        port = app.servers["127.0.0.1"].server_address[1]
        codes = []
        for _ in range(12):
            c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
            c.request("GET", "/api/status?token=nope")
            codes.append(c.getresponse().status)
            c.close()
        self.assertEqual(codes[0], 401)
        self.assertEqual(codes[-1], 429)
        # even the right token is refused while locked out
        c = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
        c.request("GET", "/api/status", headers={"Authorization": "Bearer " + TOKEN})
        self.assertEqual(c.getresponse().status, 429)
        c.close()
        app.stop()
        tmp.cleanup()


if __name__ == "__main__":
    unittest.main()
