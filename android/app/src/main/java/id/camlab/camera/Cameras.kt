package id.camlab.camera

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

/** Another phone's CamLab server. The token is as secret as this phone's own and stays in private storage. */
class Camera(val name: String, val host: String, val port: Int, val token: String) {
    val origin get() = "http://$host:$port"

    private fun connect(path: String, timeoutMs: Int) = (URL(origin + path).openConnection() as HttpURLConnection).apply {
        connectTimeout = 6000
        readTimeout = timeoutMs
        useCaches = false
        instanceFollowRedirects = false
        setRequestProperty("Authorization", "Bearer $token")
    }

    private fun check(c: HttpURLConnection) {
        when (val code = c.responseCode) {
            200, 204 -> {}
            401 -> throw Rejected()
            else -> { c.errorStream?.use { it.readBytes() }; throw IOException("HTTP $code") }
        }
    }

    class Rejected : IOException("Token berubah. Scan ulang QR dari HP kamera.")
    class Picture(val seq: Long, val ageMs: Long, val jpeg: ByteArray)

    /** Waits up to two seconds for a frame newer than [after]; null when there is none. */
    fun frame(after: Long): Picture? {
        val c = connect("/api/frame?after=$after&wait=2", 10_000)
        check(c)
        if (c.responseCode == 204) return null
        val data = c.inputStream.use { it.readBytes() }
        return Picture(c.getHeaderField("X-Server-Seq").toLong(), c.getHeaderField("X-Age-Ms").toLong(), data)
    }

    private fun json(path: String): JSONObject { val c = connect(path, 10_000); check(c); return JSONObject(c.inputStream.use { String(it.readBytes()) }) }
    fun status() = json("/api/status")
    fun recordings(): JSONArray = json("/api/recordings").getJSONArray("recordings")
    fun record(on: Boolean) = post("/api/record", "{\"on\":$on}".toByteArray())
    fun talk(pcm: ByteArray) = post("/api/talk", pcm)

    private fun post(path: String, body: ByteArray) {
        val c = connect(path, 10_000)
        c.requestMethod = "POST"
        c.doOutput = true
        c.setFixedLengthStreamingMode(body.size)
        c.outputStream.use { it.write(body) }
        check(c)
        c.inputStream.use { it.readBytes() } // read to the end so the connection is reused
    }

    /** Live sound; close the connection to stop. */
    fun audio(): Pair<HttpURLConnection, InputStream> { val c = connect("/api/audio", 8000); check(c); return c to c.inputStream }
}

object Cameras {
    private fun prefs(c: Context) = c.getSharedPreferences("cameras", Context.MODE_PRIVATE)

    fun list(c: Context): List<Camera> = JSONArray(prefs(c).getString("list", "[]")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Camera(it.getString("name"), it.getString("host"), it.getInt("port"), it.getString("token")) }
    }

    private fun save(c: Context, all: List<Camera>) = prefs(c).edit().putString("list", JSONArray(all.map {
        JSONObject().put("name", it.name).put("host", it.host).put("port", it.port).put("token", it.token)
    }).toString()).apply()

    /** Scanning the same phone again replaces its old token. */
    fun put(c: Context, camera: Camera) = save(c, list(c).let { all ->
        if (all.any { it.host == camera.host }) all.map { if (it.host == camera.host) camera else it } else all + camera
    })
    fun remove(c: Context, host: String) = save(c, list(c).filter { it.host != host })

    fun selected(c: Context) = prefs(c).getString("selected", null)
    fun select(c: Context, host: String) = prefs(c).edit().putString("selected", host).apply()

    private val LINK = Regex("http://(\\d{1,3}(?:\\.\\d{1,3}){3}):(\\d{2,5})/[a-z]*\\?token=([0-9a-f]{24,128})")

    /** Reads the link in a camera phone's QR code. Only Tailscale addresses are accepted, never the open internet. */
    fun parse(link: String): Camera? {
        val (host, port, token) = LINK.matchEntire(link.trim())?.destructured ?: return null
        if (host.split('.').any { it.toInt() > 255 } || port.toInt() > 65535) return null
        if (!Net.isTailscaleRange(InetAddress.getByName(host))) return null
        return Camera(host, host, port.toInt(), token)
    }
}
