package id.camlab.camera

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Access token, the cookie derived from it, and a lockout after repeated failures. */
class Auth(private val token: String, private val now: () -> Long = System::currentTimeMillis) {
    init { require(token.length >= 24) { "token too short" } }

    val cookie: String = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
        doFinal("camlab-cookie-v1".toByteArray()).joinToString("") { "%02x".format(it) }
    }
    private val failures = HashMap<String, ArrayDeque<Long>>()

    fun tokenOk(v: String?) = v != null && same(v, token)
    fun cookieOk(v: String?) = v != null && same(v, cookie)
    private fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    @Synchronized fun fail(ip: String) {
        if (failures.size > 1000) failures.clear()
        failures.getOrPut(ip) { ArrayDeque() }.addLast(now())
    }

    @Synchronized fun blocked(ip: String): Boolean {
        val q = failures[ip] ?: return false
        while (q.isNotEmpty() && now() - q.first() > WINDOW_MS) q.removeFirst()
        return q.size >= MAX_FAILURES
    }

    companion object {
        const val MAX_FAILURES = 10
        const val WINDOW_MS = 600_000L
        fun newToken(): String {
            val b = ByteArray(32).also { SecureRandom().nextBytes(it) }
            return b.joinToString("") { "%02x".format(it) }
        }
    }
}
