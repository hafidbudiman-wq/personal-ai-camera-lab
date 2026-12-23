package id.camlab.camera

import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

class ServerTest {
    private val token = "t".repeat(40)
    private val lo = InetAddress.getByName("127.0.0.1")
    private val events = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val frames = Frames { k, _ -> events.add(k) }
    private lateinit var web: WebServer
    private var port = 0

    @Before fun up() {
        val root = File("../../camlab/static")
        web = WebServer(System.getProperty("camlab.port")?.toInt() ?: 0, Auth(token), frames,
            { File(root, it).takeIf(File::isFile)?.readBytes() }, { "{\"device\":\"test\"}" }, { "{\"events\":[]}" },
            { k, _ -> events.add(k) }, { k, _ -> events.add(k) })
        web.listen(lo)
        port = web.localPort(lo)!!
    }
    @After fun down() = web.stop()

    private fun get(path: String, auth: Boolean = true, cookie: String? = null, body: String? = null) =
        (URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            if (auth) setRequestProperty("Authorization", "Bearer $token")
            cookie?.let { setRequestProperty("Cookie", it) }
            body?.let { requestMethod = "POST"; doOutput = true; outputStream.write(it.toByteArray()) }
        }

    @Test fun refusesWithoutToken() {
        for (p in listOf("/", "/viewer", "/analisa", "/deteksi", "/api/frame", "/api/status", "/static/style.css")) assertEquals(401, get(p, false).responseCode)
        assertEquals(401, get("/viewer?token=wrong", false).responseCode)
        assertTrue("auth_rejected" in events)
    }

    @Test fun urlTokenBecomesCookie() {
        val r = get("/analisa?token=$token", false)
        assertEquals(303, r.responseCode)
        assertEquals("/analisa", r.getHeaderField("Location"))
        val c = r.getHeaderField("Set-Cookie")
        assertTrue("HttpOnly" in c && token !in c)
        assertEquals(200, get("/analisa", false, c.substringBefore(';')).responseCode)
    }

    @Test fun lockoutAfterTenFailures() {
        val codes = (1..12).map { get("/viewer", false).responseCode }
        assertEquals(List(10) { 401 } + List(2) { 429 }, codes)
    }

    @Test fun longPollReturnsNewFrameAndOldSeqDoesNotHang() {
        assertEquals(204, get("/api/frame?after=0&wait=0").responseCode)
        thread { Thread.sleep(200); frames.put(byteArrayOf(1, 2, 3), "h", false) }
        val r = get("/api/frame?after=0&wait=3")
        assertEquals(200, r.responseCode)
        assertEquals("1", r.getHeaderField("X-Server-Seq"))
        assertArrayEquals(byteArrayOf(1, 2, 3), r.inputStream.readBytes())
        assertEquals(204, get("/api/frame?after=1&wait=0").responseCode)
        assertEquals(200, get("/api/frame?after=999&wait=0").responseCode)
    }

    @Test fun staticFilesTypesAndTraversal() {
        assertEquals(200, get("/deteksi").responseCode)
        assertTrue(get("/static/exercises.js").contentType.startsWith("text/javascript"))
        assertEquals(404, get("/static/../server.py").responseCode)
        assertEquals(404, get("/static/%2e%2e/server.py").responseCode)
    }

    @Test fun clientEventsAndBadInput() {
        assertEquals(200, get("/api/client-event", body = "{\"kind\":\"train_set\",\"detail\":\"Squat\"}").responseCode)
        assertTrue("client_train_set" in events)
        assertEquals(400, get("/api/client-event", body = "nope").responseCode)
        assertEquals(413, get("/api/client-event", body = "x".repeat(5000)).responseCode)
        Socket(lo, port).use { it.getOutputStream().write("garbage\r\n\r\n".toByteArray()); assertTrue(String(it.getInputStream().readBytes()).startsWith("HTTP/1.1 400")) }
    }

    @Test fun bindsOnlyLoopbackAndTailscale() {
        for (bad in listOf("0.0.0.0", "192.168.1.5", "10.0.0.2", "100.128.0.1", "8.8.8.8"))
            assertThrows(bad, IllegalArgumentException::class.java) { web.listen(InetAddress.getByName(bad)) }
        assertTrue(Net.mayBind(InetAddress.getByName("100.64.0.1")))
        assertTrue(Net.mayBind(InetAddress.getByName("100.127.255.254")))
    }

    @Test fun screenOffNumbersAndGaps() {
        val f = Frames { k, _ -> events.add(k) }
        val j = byteArrayOf(1)
        f.put(j, "a", true, 0); f.put(j, "b", false, 100); f.put(j, "c", false, 300); f.checkGap(5000); f.put(j, "d", false, 6300); f.put(j, "e", true, 6400)
        assertEquals(3, f.offFrames); assertEquals(6200, f.offMs); assertEquals(6000, f.offLongestGapMs); assertEquals(1, f.gaps)
        assertTrue(events.containsAll(listOf("gap_start", "gap_end")))
    }
}
