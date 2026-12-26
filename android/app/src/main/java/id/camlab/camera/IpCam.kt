package id.camlab.camera

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Address and login of one CCTV camera. Never log [uri] or [password]. */
class IpCam(val host: String, val port: Int, val path: String, val user: String, val password: String) {
    /** Without the login; this is also what the login is computed over. */
    val address get() = "rtsp://$host:$port$path"
    /** With the login, percent-encoded because a password may contain characters such as @ or :. */
    val uri get() = if (user.isEmpty()) address else "rtsp://${enc(user)}:${enc(password)}@$host:$port$path"

    fun at(other: String) = IpCam(host, port, other, user, password)
    override fun toString() = "IpCam" // so that it cannot end up in a log by accident

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    companion object {
        /** EZVIZ paths reported to work: the first two are the main stream, 102 is the lighter sub stream. */
        val PATHS = listOf("/ch1/main", "/Streaming/Channels/101", "/Streaming/Channels/102", "/h264_stream")

        /** A CCTV must be on the local network. Anything else would send the password and picture over the internet unencrypted. */
        fun isLocal(host: String): Boolean {
            val b = host.split('.').map { p -> p.takeIf { it.length in 1..3 && it.all { c -> c in '0'..'9' } }?.toInt() ?: return false }
            if (b.size != 4 || b.any { it > 255 }) return false
            return b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168)
        }

        /** What is wrong with the form, or null. */
        fun mistake(host: String, port: String, path: String, user: String, password: String): String? = when {
            host.isEmpty() -> "Isi dulu alamat IP kameranya."
            !isLocal(host) -> "Alamat IP harus alamat Wi-Fi rumah, misalnya 192.168.1.20."
            (port.toIntOrNull() ?: 0) !in 1..65535 -> "Port harus angka, biasanya 554."
            !path.startsWith("/") || path.any { it <= ' ' || it > '~' } -> "Path harus diawali garis miring, misalnya /ch1/main."
            user.isEmpty() -> "Isi username. Untuk EZVIZ biasanya admin."
            ':' in user -> "Username tidak boleh berisi titik dua."
            password.isEmpty() -> "Isi password. Untuk EZVIZ biasanya verification code di stiker kamera."
            else -> null
        }

        private fun prefs(c: Context) = c.getSharedPreferences("ipcam", Context.MODE_PRIVATE)

        /** Null when nothing is saved, or when the password can no longer be decrypted. */
        fun load(c: Context): IpCam? {
            val p = prefs(c)
            val host = p.getString("host", null) ?: return null
            val password = p.getString("secret", null)?.let { runCatching { Secret.open(it) }.getOrNull() } ?: return null
            return IpCam(host, p.getInt("port", 554), p.getString("path", PATHS[0])!!, p.getString("user", "admin")!!, password)
        }

        fun save(c: Context, cam: IpCam) = prefs(c).edit().putString("host", cam.host).putInt("port", cam.port).putString("path", cam.path)
            .putString("user", cam.user).putString("secret", Secret.seal(cam.password)).apply()

        fun forget(c: Context) = prefs(c).edit().clear().apply()
    }
}

/** Encrypts with a key that stays inside Android's keystore, so a copied settings file is useless elsewhere. */
private object Secret {
    private const val KEY = "camlab-ipcam"

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    fun seal(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun open(sealed: String): String {
        val b = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
}
