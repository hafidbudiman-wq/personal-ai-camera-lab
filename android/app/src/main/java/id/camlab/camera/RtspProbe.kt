package id.camlab.camera

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * "Test connection": asks the camera to describe its stream (RTSP DESCRIBE) and explains the answer. It only reads and never
 * changes a setting. A wrong password is tried once, because Hikvision-type cameras lock out an address after several failures.
 */
object RtspProbe {
    enum class Outcome { OK, UNREACHABLE, REFUSED, SILENT, NOT_RTSP, WRONG_LOGIN, UNKNOWN_LOGIN, FORBIDDEN, NO_STREAM, NO_VIDEO }
    /** [path] and [codec] are only set for OK. [status] is the camera's last RTSP status code. */
    class Result(val outcome: Outcome, val path: String? = null, val codec: String? = null, val status: Int = 0)

    /** Blocking. Tries [cam]'s own path first and then [others], but only as long as the camera merely says "no such stream". */
    fun run(cam: IpCam, others: List<String> = emptyList(), timeoutMs: Int = 6000): Result {
        var result = Result(Outcome.NO_STREAM)
        for (path in (listOf(cam.path) + others).distinct()) {
            result = try { describe(cam.at(path), timeoutMs) }
            catch (e: ConnectException) { return Result(if (e.message.orEmpty().contains("refused", true)) Outcome.REFUSED else Outcome.UNREACHABLE) }
            catch (e: NoRouteToHostException) { return Result(Outcome.UNREACHABLE) }
            catch (e: Unreachable) { return Result(Outcome.UNREACHABLE) }
            catch (e: SocketTimeoutException) { return Result(Outcome.SILENT) }
            catch (e: IOException) { return Result(Outcome.NOT_RTSP) }
            if (result.outcome != Outcome.NO_STREAM) return result
        }
        return result
    }

    private class Unreachable : IOException()
    private class Reply(val status: Int, val headers: List<Pair<String, String>>, val body: String) {
        fun all(name: String) = headers.filter { it.first == name }.map { it.second }
    }

    private class Link(cam: IpCam, timeoutMs: Int) : AutoCloseable {
        private val socket = Socket()
        private val input: InputStream
        init {
            try {
                try { socket.connect(InetSocketAddress(cam.host, cam.port), timeoutMs) } catch (e: SocketTimeoutException) { throw Unreachable() }
                socket.soTimeout = timeoutMs
                input = BufferedInputStream(socket.getInputStream())
            } catch (e: Throwable) { socket.close(); throw e }
        }
        fun describe(cam: IpCam, seq: Int, login: String?): Reply {
            val s = "DESCRIBE ${cam.address} RTSP/1.0\r\nCSeq: $seq\r\nUser-Agent: CamLab\r\nAccept: application/sdp\r\n" + (login?.let { "Authorization: $it\r\n" } ?: "") + "\r\n"
            socket.getOutputStream().apply { write(s.toByteArray()); flush() }
            return read(input)
        }
        override fun close() = socket.close()
    }

    private fun describe(cam: IpCam, timeoutMs: Int): Result {
        var link = Link(cam, timeoutMs)
        try {
            var r = link.describe(cam, 1, null)
            if (r.status == 401) {
                val login = login(r.all("www-authenticate"), cam) ?: return Result(Outcome.UNKNOWN_LOGIN, status = 401)
                r = try { link.describe(cam, 2, login) } catch (e: SocketTimeoutException) { throw e } catch (e: IOException) {
                    // Some cameras hang up after the first 401.
                    link.close(); link = Link(cam, timeoutMs); link.describe(cam, 2, login)
                }
                if (r.status == 401) return Result(Outcome.WRONG_LOGIN, status = 401)
            }
            return when (r.status) {
                200 -> video(r.body)?.let { Result(Outcome.OK, cam.path, it, 200) } ?: Result(Outcome.NO_VIDEO, status = 200)
                403 -> Result(Outcome.FORBIDDEN, status = 403)
                else -> Result(Outcome.NO_STREAM, status = r.status)
            }
        } finally { link.close() }
    }

    private fun read(i: InputStream): Reply {
        val first = line(i)
        if (!first.startsWith("RTSP/")) throw IOException("bukan RTSP")
        val status = first.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("status")
        val headers = ArrayList<Pair<String, String>>()
        while (true) {
            val l = line(i)
            if (l.isEmpty()) break
            if (headers.size >= 64) throw IOException("header")
            headers += l.substringBefore(':').trim().lowercase() to l.substringAfter(':', "").trim()
        }
        val size = headers.firstOrNull { it.first == "content-length" }?.second?.toIntOrNull() ?: 0
        if (size !in 0..100_000) throw IOException("isi")
        val body = ByteArray(size)
        var n = 0
        while (n < size) { val k = i.read(body, n, size - n); if (k < 0) throw EOFException(); n += k }
        return Reply(status, headers, String(body))
    }

    private fun line(i: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) throw EOFException()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= 4096) throw IOException("baris")
            sb.append(b.toChar())
        }
    }

    /** Codec name of the first video track in an SDP text, or null. */
    fun video(sdp: String): String? {
        val lines = sdp.lines().map { it.trim() }
        val start = lines.indexOfFirst { it.startsWith("m=video") }
        if (start < 0) return null
        return lines.drop(start + 1).takeWhile { !it.startsWith("m=") }.firstOrNull { it.startsWith("a=rtpmap:") }
            ?.substringAfter(' ', "")?.substringBefore('/')?.uppercase()?.ifEmpty { null } ?: "?"
    }

    /** The Authorization header for one of the [offers], Digest (MD5) before Basic; null when neither is offered. */
    fun login(offers: List<String>, cam: IpCam, cnonce: String = hex(ByteArray(8).also { SecureRandom().nextBytes(it) })): String? {
        for (o in offers.filter { it.startsWith("Digest", true) }) {
            val p = PARAM.findAll(o.substring(6)).associate { m -> m.groupValues[1].lowercase() to m.groupValues[2].ifEmpty { m.groupValues[3] } }
            if (!p["algorithm"].let { it == null || it.equals("MD5", true) }) continue
            val realm = p["realm"] ?: continue
            val nonce = p["nonce"] ?: continue
            val a = md5("${cam.user}:$realm:${cam.password}")
            val b = md5("DESCRIBE:${cam.address}")
            val qop = p["qop"]?.split(',')?.any { it.trim().equals("auth", true) } == true
            val response = if (qop) md5("$a:$nonce:00000001:$cnonce:auth:$b") else md5("$a:$nonce:$b")
            return "Digest username=\"${cam.user}\", realm=\"$realm\", nonce=\"$nonce\", uri=\"${cam.address}\", response=\"$response\"" +
                (if (qop) ", qop=auth, nc=00000001, cnonce=\"$cnonce\"" else "") + (p["opaque"]?.let { ", opaque=\"$it\"" } ?: "")
        }
        if (offers.any { it.startsWith("Basic", true) }) return "Basic " + Base64.getEncoder().encodeToString("${cam.user}:${cam.password}".toByteArray())
        return null
    }

    private val PARAM = Regex("(\\w+)\\s*=\\s*(?:\"([^\"]*)\"|([^\\s,]+))")
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun md5(s: String) = hex(MessageDigest.getInstance("MD5").digest(s.toByteArray()))
}
