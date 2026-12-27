package id.camlab.camera

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Small HTTP server with the same routes and rules as the Termux version (camlab/server.py):
 * binds only to loopback and Tailscale addresses, and every request needs the token.
 */
class WebServer(
    private val port: Int,
    private val auth: Auth,
    private val frames: Frames,
    private val asset: (String) -> ByteArray?,
    private val statusJson: () -> String,
    private val eventsJson: () -> String,
    private val clientEvent: (String, String) -> Unit,
    private val event: (String, String) -> Unit,
    private val videos: Videos? = null,
    private val sound: Sound? = null,
) {
    interface Sound {
        /** Live 16-bit mono PCM until [write] throws; false when the microphone is off. [ready] runs before the first bytes. */
        fun listen(ready: () -> Unit, write: (ByteArray) -> Unit): Boolean
        fun talk(pcm: ByteArray)
    }

    interface Videos {
        fun set(on: Boolean): Boolean
        fun listJson(): String
        /** The open file and its length, or null when there is no such recording. */
        fun open(id: String): Pair<InputStream, Long>?
    }

    private val servers = ConcurrentHashMap<InetAddress, ServerSocket>()
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val pool = ThreadPoolExecutor(0, 32, 30, TimeUnit.SECONDS, SynchronousQueue())

    val listening: List<String> get() = servers.keys.mapNotNull { it.hostAddress }.sorted()
    fun localPort(a: InetAddress) = servers[a]?.localPort

    fun listen(address: InetAddress) {
        require(Net.mayBind(address)) { "Hanya boleh 127.0.0.1 atau IP Tailscale" }
        if (servers.containsKey(address)) return
        val s = ServerSocket()
        s.reuseAddress = true
        try { s.bind(InetSocketAddress(address, port), 32) } catch (e: Exception) { s.close(); throw e }
        servers[address] = s
        Thread({ acceptLoop(s) }, "camlab-accept").apply { isDaemon = true }.start()
        event("listen", "Mendengarkan di ${address.hostAddress}:${s.localPort}")
    }

    /** Drops every non-loopback listener except [keep] (Tailscale turned off, or its address changed). */
    fun dropOthers(keep: InetAddress?) {
        for (a in servers.keys) if (!a.isLoopbackAddress && a != keep) {
            servers.remove(a)?.close()
            event("listen_stop", "Berhenti mendengarkan di ${a.hostAddress}")
        }
    }

    fun stop() {
        servers.values.forEach { it.close() }
        servers.clear()
        clients.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (e: Exception) { if (s.isClosed) return; Thread.sleep(100); continue }
            clients.add(c)
            try { pool.execute { serve(c) } } catch (e: RejectedExecutionException) { clients.remove(c); runCatching { c.close() } }
        }
    }

    private class Request(val method: String, val path: String, val query: Map<String, String>,
                          val headers: Map<String, String>, val body: ByteArray)
    private class BadRequest(val code: Int) : Exception()

    private fun serve(c: Socket) {
        try {
            c.use {
                c.soTimeout = 30_000
                c.tcpNoDelay = true
                val input = BufferedInputStream(c.getInputStream())
                val out = c.getOutputStream()
                val ip = c.inetAddress.hostAddress ?: "?"
                while (true) {
                    val r = try { read(input) ?: return } catch (e: BadRequest) {
                        send(out, "GET", e.code, "Permintaan tidak valid\n".toByteArray(), close = true); return
                    }
                    if (!handle(r, ip, out) || r.headers["connection"].equals("close", true)) return
                }
            }
        } catch (_: java.io.IOException) { // client went away
        } finally { clients.remove(c) }
    }

    private fun line(i: InputStream, first: Boolean): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (first && sb.isEmpty()) null else throw BadRequest(400)
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= 8192) throw BadRequest(431)
            sb.append(b.toChar())
        }
    }

    private fun read(i: InputStream): Request? {
        val start = line(i, true) ?: return null
        val p = start.split(' ')
        if (p.size != 3 || !p[1].startsWith("/")) throw BadRequest(400)
        val headers = HashMap<String, String>()
        while (true) {
            val l = line(i, false)!!
            if (l.isEmpty()) break
            if (headers.size >= 64) throw BadRequest(431)
            headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':', "").trim()
        }
        if (headers.containsKey("transfer-encoding")) throw BadRequest(400)
        val len = headers["content-length"]?.let { it.toIntOrNull() ?: throw BadRequest(400) } ?: 0
        if (len < 0 || len > (if (p[1] == "/api/talk") MAX_TALK else 4096)) throw BadRequest(413)
        val body = ByteArray(len)
        var n = 0
        while (n < len) { val k = i.read(body, n, len - n); if (k < 0) throw BadRequest(400); n += k }
        val query = LinkedHashMap<String, String>()
        try {
            p[1].substringAfter('?', "").split('&').filter { it.isNotEmpty() }.forEach {
                query[URLDecoder.decode(it.substringBefore('='), "UTF-8")] = URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
            }
        } catch (e: IllegalArgumentException) { throw BadRequest(400) }
        return Request(p[0], p[1].substringBefore('?'), query, headers, body)
    }

    /** Returns false when the connection must be closed. */
    private fun handle(r: Request, ip: String, out: OutputStream): Boolean {
        fun text(code: Int, s: String, close: Boolean = false, extra: Map<String, String> = emptyMap()) =
            send(out, r.method, code, s.toByteArray(), headers = extra, close = close)
        fun json(s: String) = send(out, r.method, 200, s.toByteArray(), "application/json; charset=utf-8")

        if (r.path == "/favicon.ico") { text(204, ""); return true }
        if (auth.blocked(ip)) { text(429, "Terlalu banyak percobaan gagal. Coba lagi nanti.\n", true); return false }
        val cookie = (r.headers["cookie"] ?: "").split(';').map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=')
        val bearer = r.headers["authorization"]?.takeIf { it.startsWith("Bearer ") }?.substring(7)?.trim()
        val viaUrl = auth.tokenOk(r.query["token"])
        if (viaUrl && r.method == "GET") {
            // Move the token from the URL into an HttpOnly cookie.
            text(303, "", extra = mapOf("Location" to r.path,
                "Set-Cookie" to "$COOKIE=${auth.cookie}; Path=/; HttpOnly; SameSite=Lax; Max-Age=2592000"))
            return true
        }
        if (!viaUrl && !auth.tokenOk(bearer) && !auth.cookieOk(cookie)) {
            auth.fail(ip)
            event("auth_rejected", "Akses ditolak dari $ip ke ${r.path.take(80)}")
            text(401, "401 - Akses ditolak. Scan ulang QR dari aplikasi CamLab.\n", true)
            return false
        }
        if (r.method == "POST") {
            if (r.path == "/api/talk" && sound != null) { sound.talk(r.body); json("{\"ok\":true}"); return true }
            if (r.path == "/api/record" && videos != null) {
                val on = try { org.json.JSONObject(String(r.body)).getBoolean("on") } catch (e: org.json.JSONException) { text(400, "JSON tidak valid\n"); return true }
                json("{\"ok\":${videos.set(on)}}")
                return true
            }
            if (r.path != "/api/client-event") { text(404, "404\n"); return true }
            val o = try { org.json.JSONObject(String(r.body)) } catch (e: org.json.JSONException) { text(400, "JSON tidak valid\n"); return true }
            clientEvent("client_" + o.optString("kind", "client").take(40), o.optString("detail").take(300))
            json("{\"ok\":true}")
            return true
        }
        if (r.method != "GET" && r.method != "HEAD") { text(405, "405\n"); return true }
        when (r.path) {
            "/" -> text(302, "", extra = mapOf("Location" to "/viewer"))
            "/viewer", "/analisa", "/deteksi" -> static(r, out, r.path.drop(1) + ".html")
            "/api/status" -> json(statusJson())
            "/api/events" -> json(eventsJson())
            "/api/frame" -> frame(r, out)
            "/api/audio" -> return audio(r, out)
            "/api/recordings" -> json(videos?.listJson() ?: "{\"recordings\":[]}")
            else -> if (r.path.startsWith("/rec/")) video(r, out, r.path.substring(5).removeSuffix(".mp4")) else if (r.path.startsWith("/static/")) static(r, out, r.path.substring(8)) else text(404, "404\n")
        }
        return true
    }

    private fun frame(r: Request, out: OutputStream) {
        val after = r.query["after"]?.toLongOrNull() ?: 0
        val wait = ((r.query["wait"]?.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 5.0) * 1000).toLong()
        val f = frames.waitNewer(after, wait) ?: return send(out, r.method, 204, ByteArray(0))
        send(out, r.method, 200, f.jpeg, "image/jpeg", mapOf(
            "X-Server-Seq" to "${f.seq}", "X-Client-Seq" to "${f.seq}", "X-Client-Ts" to "${f.tsMs}",
            "X-Server-Ts" to "${f.tsMs}", "X-Age-Ms" to "${System.currentTimeMillis() - f.tsMs}",
            "X-Stalled" to "0", "X-Static" to if (f.static) "1" else "0"))
    }

    /** An endless response, so the connection always closes afterwards. */
    private fun audio(r: Request, out: OutputStream): Boolean {
        val head = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nX-Sample-Rate: ${Mic.LIVE_RATE}\r\n" +
            "Cache-Control: no-store\r\n${SECURITY}Connection: close\r\n\r\n"
        val ok = r.method == "GET" && sound?.listen({ out.write(head.toByteArray(Charsets.ISO_8859_1)); out.flush() }) { out.write(it); out.flush() } == true
        if (!ok) send(out, r.method, 503, "Mikrofon mati\n".toByteArray(), close = true)
        return false
    }

    /** Supports one byte range, which browsers need to play and seek a video. */
    private fun video(r: Request, out: OutputStream, id: String) {
        val (input, size) = videos?.open(id) ?: return send(out, r.method, 404, "404\n".toByteArray())
        input.use {
            val range = r.headers["range"]?.let { h -> parseRange(h, size) ?: return send(out, r.method, 416, ByteArray(0), headers = mapOf("Content-Range" to "bytes */$size")) }
            val from = range?.first ?: 0
            var left = if (range != null) range.last - range.first + 1 else size
            val h = StringBuilder("HTTP/1.1 ${if (range != null) "206 Partial Content" else "200 OK"}\r\nContent-Type: video/mp4\r\n")
            h.append("Content-Length: $left\r\nAccept-Ranges: bytes\r\nCache-Control: private, no-store\r\n").append(SECURITY)
            if (range != null) h.append("Content-Range: bytes ${range.first}-${range.last}/$size\r\n")
            out.write(h.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
            if (r.method != "HEAD") {
                var skip = from
                while (skip > 0) { val n = it.skip(skip); if (n <= 0) throw java.io.EOFException(); skip -= n }
                val buf = ByteArray(64 * 1024)
                while (left > 0) {
                    val n = it.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw java.io.EOFException() // close the connection: fewer bytes than promised
                    out.write(buf, 0, n); left -= n
                }
            }
            out.flush()
        }
    }

    private fun static(r: Request, out: OutputStream, name: String) {
        val data = if (NAME.matches(name) && ".." !in name) asset(name) else null
        if (data == null) return send(out, r.method, 404, "404\n".toByteArray())
        val type = TYPES[name.substringAfterLast('.')] ?: "application/octet-stream"
        val cache = if (name.startsWith("vendor/")) "private, max-age=604800" else "no-store"
        send(out, r.method, 200, data, type, cache = cache)
    }

    private fun send(out: OutputStream, method: String, code: Int, body: ByteArray, type: String = "text/plain; charset=utf-8",
                     headers: Map<String, String> = emptyMap(), cache: String = "no-store", close: Boolean = false) {
        val h = StringBuilder("HTTP/1.1 $code ${REASONS[code] ?: "Status"}\r\n")
        h.append("Content-Type: $type\r\n")
        if (code != 204) h.append("Content-Length: ${body.size}\r\n")
        h.append("Cache-Control: $cache\r\n").append(SECURITY)
        headers.forEach { (k, v) -> h.append("$k: $v\r\n") }
        if (close) h.append("Connection: close\r\n")
        h.append("\r\n")
        out.write(h.toString().toByteArray(Charsets.ISO_8859_1))
        if (method != "HEAD" && code != 204) out.write(body)
        out.flush()
    }

    companion object {
        val COOKIE = if (BuildConfig.PORT == 8090) "camlab_app" else "camlab_app_${BuildConfig.PORT}" // browsers share cookies between ports
        const val MAX_TALK = 32 * 1024 // one second of speech
        fun parseRange(header: String, size: Long): LongRange? {
            val m = Regex("bytes=(\\d*)-(\\d*)").matchEntire(header.trim()) ?: return null
            val (a, b) = m.destructured
            val first: Long; val last: Long
            if (a.isEmpty()) { val n = b.toLongOrNull() ?: return null; if (n == 0L) return null; first = maxOf(0, size - n); last = size - 1 }
            else { first = a.toLongOrNull() ?: return null; last = if (b.isEmpty()) size - 1 else minOf(b.toLongOrNull() ?: return null, size - 1) }
            return if (first in 0..last) first..last else null
        }
        private val NAME = Regex("[A-Za-z0-9_./-]+")
        private val REASONS = mapOf(200 to "OK", 204 to "No Content", 302 to "Found", 303 to "See Other", 400 to "Bad Request",
            401 to "Unauthorized", 404 to "Not Found", 405 to "Method Not Allowed", 413 to "Payload Too Large", 416 to "Range Not Satisfiable",
            429 to "Too Many Requests", 431 to "Header Too Large", 503 to "Service Unavailable")
        private val TYPES = mapOf("html" to "text/html; charset=utf-8", "css" to "text/css; charset=utf-8",
            "js" to "text/javascript; charset=utf-8", "mjs" to "text/javascript; charset=utf-8",
            "wasm" to "application/wasm", "txt" to "text/plain; charset=utf-8")
        private const val SECURITY = "X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\n" +
            "X-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'self'; img-src 'self' blob:; " +
            "style-src 'self'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self' blob:; " +
            "connect-src 'self'; frame-ancestors 'none'\r\n"
    }
}
