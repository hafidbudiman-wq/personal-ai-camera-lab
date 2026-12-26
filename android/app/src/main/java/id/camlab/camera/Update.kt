package id.camlab.camera

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Looks for a newer APK on the repo's `apk` branch and hands it to Android's own installer. */
object Update {
    private const val BASE = "https://raw.githubusercontent.com/hafidbudiman-wq/personal-ai-camera-lab/apk"
    private const val MAX_APK = 200L * 1024 * 1024

    class Info(val versionCode: Int, val versionName: String, val sha256: String, val notes: String)

    fun parse(json: String): Info {
        val o = JSONObject(json)
        val sha = o.getString("sha256").lowercase()
        require(Regex("[0-9a-f]{64}").matches(sha)) { "sha256 tidak valid" }
        return Info(o.getInt("versionCode"), o.getString("versionName").take(20), sha, o.optString("notes").take(300))
    }

    /** A preview build is installed next to the real app, which these updates belong to. */
    val available get() = BuildConfig.BUILD_TYPE != "preview"

    /** Blocking. The latest published version, whether or not it is newer than this one. */
    fun latest(): Info = open("version.json") { c, i -> if (c.contentLengthLong > 10_000) throw IOException("version.json") else parse(String(i.readBytes())) }

    /** Blocking. Downloads into an install session; the session is dropped unless the checksum matches. */
    fun install(context: Context, info: Info, progress: (Int) -> Unit) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val sha = open("CamLab.apk") { c, i ->
                    val size = c.contentLengthLong
                    session.openWrite("camlab", 0, -1).use { out -> copy(i, out, size, progress).also { session.fsync(out) } }
                }
                if (sha != info.sha256) throw IOException("File update tidak cocok, coba lagi beberapa menit lagi")
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java), flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** Copies everything and returns the SHA-256 of what was copied. */
    fun copy(i: InputStream, out: OutputStream, size: Long, progress: (Int) -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
            val n = i.read(buf)
            if (n < 0) break
            done += n
            if (done > MAX_APK) throw IOException("File update terlalu besar")
            digest.update(buf, 0, n)
            out.write(buf, 0, n)
            if (size > 0) progress((done * 100 / size).toInt())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun <T> open(file: String, use: (HttpURLConnection, InputStream) -> T): T {
        val c = URL("$BASE/$file").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 30_000
        c.useCaches = false
        try {
            if (c.responseCode != 200) throw IOException("GitHub menjawab ${c.responseCode}")
            return c.inputStream.use { use(c, it) }
        } finally { c.disconnect() }
    }
}

/** Not exported: only the system answers the PendingIntent from [Update.install]. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> Toast.makeText(context, "Update gagal: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG).show()
        }
    }
}
