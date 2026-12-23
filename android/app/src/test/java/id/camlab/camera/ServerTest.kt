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
    private val video = ByteArray(200_000) { (it % 251).toByte() }

    @Before fun up() {
        val root = File("../../camlab/static")
        web = WebServer(System.getProperty("camlab.port")?.toInt() ?: 0, Auth(token), frames,
            { File(root, it).takeIf(File::isFile)?.readBytes() }, { "{\"device\":\"test\"}" }, { "{\"events\":[]}" },
            { k, _ -> events.add(k) }, { k, _ -> events.add(k) }, object : WebServer.Videos {
                override fun set(on: Boolean): Boolean { events.add("rec_$on"); return true }
                override fun listJson() = "{\"recordings\":[{\"id\":\"7\"}]}"
                override fun open(id: String) = if (id == "7") video.inputStream() to video.size.toLong() else null
            })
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

    @Test fun recordingControlAndVideoRanges() {
        assertEquals(401, get("/api/record", false, body = "{\"on\":true}").responseCode)
        assertEquals(401, get("/rec/7.mp4", false).responseCode)
        assertEquals(200, get("/api/record", body = "{\"on\":true}").responseCode)
        assertEquals(400, get("/api/record", body = "{}").responseCode)
        assertTrue("rec_true" in events)
        assertEquals(404, get("/rec/8.mp4").responseCode)
        assertArrayEquals(video, get("/rec/7.mp4").inputStream.readBytes())
        val part = get("/rec/7.mp4").apply { setRequestProperty("Range", "bytes=100000-") }
        assertEquals(206, part.responseCode)
        assertEquals("bytes 100000-199999/200000", part.getHeaderField("Content-Range"))
        assertArrayEquals(video.copyOfRange(100_000, 200_000), part.inputStream.readBytes())
        assertEquals(416, get("/rec/7.mp4").apply { setRequestProperty("Range", "bytes=200000-") }.responseCode)
        assertEquals(0L..9L, WebServer.parseRange("bytes=0-9", 100))
        assertEquals(90L..99L, WebServer.parseRange("bytes=-10", 100))
        assertEquals(50L..99L, WebServer.parseRange("bytes=50-500", 100))
        for (bad in listOf("bytes=-0", "bytes=9-1", "bytes=0-1,3-4", "items=0-1", "bytes=-")) assertNull(bad, WebServer.parseRange(bad, 100))
    }

    @Test fun yuvConversionWithStrides() {
        val red = 0xFFFF0000.toInt(); val white = -1; val black = 0xFF000000.toInt()
        val px = intArrayOf(red, red, white, white, red, red, white, white, black, black, black, black, black, black, black, black)
        val y = java.nio.ByteBuffer.allocate(6 * 4); val uv = java.nio.ByteBuffer.allocate(6 * 2 + 1)
        val v = (uv.duplicate().position(1) as java.nio.ByteBuffer).slice()
        Yuv.fromArgb(px, 4, 4, y, 6, 1, uv, 6, 2, v, 6, 2)
        fun at(b: java.nio.ByteBuffer, i: Int) = b.get(i).toInt() and 255
        assertEquals(listOf(82, 82, 235, 235), (0..3).map { at(y, it) }); assertEquals(16, at(y, 12))
        assertEquals(listOf(90, 240, 128, 128), (0..3).map { at(uv, it) })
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
        assertEquals(3, f.offFrames); assertEquals(6400, f.offMs); assertEquals(6000, f.offLongestGapMs); assertEquals(1, f.gaps)
        assertTrue(events.containsAll(listOf("gap_start", "gap_end")))
    }
}
