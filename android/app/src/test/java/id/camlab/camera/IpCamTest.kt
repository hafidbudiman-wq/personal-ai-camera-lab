package id.camlab.camera

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class IpCamTest {
    private val sdp = "v=0\r\nm=audio 0 RTP/AVP 8\r\na=rtpmap:8 PCMA/8000\r\nm=video 0 RTP/AVP 96\r\na=control:track1\r\na=rtpmap:96 H264/90000\r\n"

    /** Answers each request with [answer]; an empty answer closes the connection. */
    private class Fake(val answer: (String) -> String) : AutoCloseable {
        val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val seen = CopyOnWriteArrayList<String>()
        init {
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { s ->
                        val r = s.getInputStream().bufferedReader()
                        while (true) {
                            val q = generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.joinToString("\n")
                            if (q.isEmpty()) break
                            seen += q
                            val a = answer(q)
                            if (a.isEmpty()) break
                            s.getOutputStream().write(a.toByteArray())
                        }
                    }
                }
            }
        }
        override fun close() = server.close()
    }
    private fun cam(port: Int, path: String = "/ch1/main") = IpCam("127.0.0.1", port, path, "admin", "p@ss:w/d")
    private fun ok(body: String = sdp) = "RTSP/1.0 200 OK\r\nCSeq: 2\r\nContent-Length: ${body.length}\r\n\r\n$body"
    private val basic = "RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"cam\"\r\n\r\n"

    @Test fun onlyLocalAddresses() {
        for (a in listOf("192.168.1.20", "10.0.0.5", "172.16.0.1", "172.31.255.1")) assertTrue(a, IpCam.isLocal(a))
        for (a in listOf("8.8.8.8", "172.32.0.1", "100.91.0.7", "192.168.1", "192.168.1.256", "192.168.1.1.1", "evil.example", "", "192.168.1.-1", "127.0.0.1")) assertFalse(a, IpCam.isLocal(a))
    }

    @Test fun formMistakes() {
        fun m(h: String = "192.168.1.2", port: String = "554", path: String = "/ch1/main", u: String = "admin", p: String = "x") = IpCam.mistake(h, port, path, u, p)
        assertNull(m())
        for (bad in listOf(m(h = "8.8.8.8"), m(port = "0"), m(port = "x"), m(path = "ch1"), m(path = "/a b"), m(path = "/a\r\nX: y"), m(u = ""), m(p = ""))) assertNotNull(bad)
    }

    @Test fun passwordIsEncodedAndNeverPrinted() {
        val c = IpCam("192.168.1.2", 554, "/ch1/main", "admin", "p@ss:w/d +ü")
        assertEquals("rtsp://admin:p%40ss%3Aw%2Fd%20%2B%C3%BC@192.168.1.2:554/ch1/main", c.uri)
        assertFalse("p@ss" in "$c" || "p@ss" in c.address)
    }

    @Test fun digestMatchesRfc2617Formula() {
        val c = IpCam("192.168.1.2", 554, "/ch1/main", "admin", "ABCDEF")
        val plain = RtspProbe.login(listOf("Basic realm=\"x\"", "Digest realm=\"IP Camera(C1)\", nonce=\"abc123\", stale=\"FALSE\""), c)!!
        // md5(md5(admin:IP Camera(C1):ABCDEF):abc123:md5(DESCRIBE:rtsp://192.168.1.2:554/ch1/main)), computed with Python
        assertTrue(plain, "response=\"44964a8f684c81d7c4c2a42b777c992e\"" in plain)
        val qop = RtspProbe.login(listOf("Digest realm=\"r\", nonce=\"n\", qop=\"auth,auth-int\", algorithm=MD5, opaque=\"o\""), c, "c0")!!
        assertTrue(qop, "response=\"f17c64f4255c797af8fc3101f2b592e8\"" in qop && "nc=00000001" in qop && "opaque=\"o\"" in qop)
        assertNull(RtspProbe.login(listOf("Digest realm=\"r\", nonce=\"n\", algorithm=SHA-256"), c))
    }

    @Test fun probeLogsInAndReadsCodec() = Fake { if ("Authorization: Basic" in it) ok() else basic }.use {
        val r = RtspProbe.run(cam(it.server.localPort))
        assertEquals(listOf(RtspProbe.Outcome.OK, "H264", "/ch1/main"), listOf(r.outcome, r.codec, r.path))
    }

    @Test fun probeSurvivesHangUpAfter401() {
        var n = 0
        Fake { if ("Authorization" in it) (if (n++ == 0) "" else ok()) else basic }.use { assertEquals(RtspProbe.Outcome.OK, RtspProbe.run(cam(it.server.localPort)).outcome) }
    }

    @Test fun wrongPasswordIsTriedOnlyOnce() = Fake { basic }.use {
        assertEquals(RtspProbe.Outcome.WRONG_LOGIN, RtspProbe.run(cam(it.server.localPort), IpCam.PATHS).outcome)
        assertEquals(1, it.seen.count { q -> "Authorization" in q })
    }

    @Test fun otherPathsAreTriedOnlyWhenMissing() = Fake { if ("Channels/101" in it) ok() else "RTSP/1.0 404 Not Found\r\n\r\n" }.use {
        val r = RtspProbe.run(cam(it.server.localPort), IpCam.PATHS)
        assertEquals("/Streaming/Channels/101", r.path)
        assertEquals(2, it.seen.size)
    }

    @Test fun otherFailuresAreTold() {
        fun probe(answer: String) = Fake { answer }.use { RtspProbe.run(cam(it.server.localPort), timeoutMs = 500).outcome }
        assertEquals(RtspProbe.Outcome.NO_STREAM, probe("RTSP/1.0 454 Session Not Found\r\n\r\n"))
        assertEquals(RtspProbe.Outcome.FORBIDDEN, probe("RTSP/1.0 403 Forbidden\r\n\r\n"))
        assertEquals(RtspProbe.Outcome.NOT_RTSP, probe("HTTP/1.1 400 Bad Request\r\n\r\n"))
        assertEquals(RtspProbe.Outcome.SILENT, probe("RTSP/1.0 200 OK\r\n"))
        assertEquals(RtspProbe.Outcome.NO_VIDEO, probe(ok("v=0\r\nm=audio 0 RTP/AVP 8\r\n")))
        val port = ServerSocket(0).use { it.localPort }
        assertEquals(RtspProbe.Outcome.REFUSED, RtspProbe.run(cam(port)).outcome)
        for (o in RtspProbe.Outcome.entries) assertTrue(IpCameraActivity.words(RtspProbe.Result(o)).isNotEmpty())
    }

    @Test fun retryBacksOffAndRespectsRefusedLogin() {
        val r = Retry()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 15_000L, 15_000L), List(6) { r.next(false) })
        assertNull(r.next(true)) // never worked: stop at once
        r.stable()
        assertEquals(1000L, r.next(false))
        assertEquals(listOf(60_000L, 60_000L, 60_000L, null), List(4) { r.next(true) })
    }

    @Test fun refusedLoginIsFoundInTheCauses() {
        assertTrue(IpPlayer.refused(IOException("x", IOException("DESCRIBE 401"))))
        assertFalse(IpPlayer.refused(IOException("DESCRIBE 404 port 4010")))
        assertFalse("192.168" in IpPlayer.explain(IOException("rtsp://admin:pw@192.168.1.2 failed")))
    }

    @Test fun liveStats() {
        val s = LiveStats()
        for (t in listOf(1000L, 1100L, 9100L, 9200L)) s.frame(t)
        assertEquals(listOf(4L, 8000L, 1000L, 9200L), listOf(s.frames, s.longestGapMs, s.firstAt, s.lastAt))
        assertEquals(2 / 3.0, s.fps(9200), 0.01)
    }

    @Test fun picturesFit720p() {
        assertEquals(1280 to 720, GlFrames.fit(1920, 1080))
        assertEquals(720 to 1280, GlFrames.fit(1080, 1920))
        assertEquals(960 to 720, GlFrames.fit(2560, 1920))
        assertEquals(640 to 360, GlFrames.fit(640, 360))
    }

    @Test fun paceIsTenPerSecond() {
        val p = Pace()
        assertEquals(10, (0L until 1000L step 40).count { p.due(it) })
    }
}
