package id.camlab.camera

import android.content.Context
import android.view.Surface

/** App-private settings. The token is generated on this phone and never leaves it except through the QR code. */
object Settings {
    private fun prefs(c: Context) = c.getSharedPreferences("camlab", Context.MODE_PRIVATE)

    @Synchronized fun token(c: Context): String = prefs(c).getString("token", null) ?: rotateToken(c)
    @Synchronized fun rotateToken(c: Context): String = Auth.newToken().also { prefs(c).edit().putString("token", it).commit() }

    fun front(c: Context) = prefs(c).getBoolean("front", false)
    fun setFront(c: Context, v: Boolean) = prefs(c).edit().putBoolean("front", v).apply()

    /** Pictures come from the CCTV in [IpCam] instead of this phone's camera. */
    fun cctv(c: Context) = prefs(c).getBoolean("cctv", false)
    fun setCctv(c: Context, v: Boolean) = prefs(c).edit().putBoolean("cctv", v).apply()

    /** The app opens on the watch screen when that was used last. */
    fun watching(c: Context) = prefs(c).getBoolean("watching", false)
    fun setWatching(c: Context, v: Boolean) = prefs(c).edit().putBoolean("watching", v).apply()

    /** Sound in recordings and for live listeners (also needs the microphone permission). */
    fun sound(c: Context) = prefs(c).getBoolean("sound", true)
    fun setSound(c: Context, v: Boolean) = prefs(c).edit().putBoolean("sound", v).apply()

    /** Surface.ROTATION_*: how the phone stands. The service has no screen to read this from while it is off. */
    fun rotation(c: Context) = prefs(c).getInt("rotation", Surface.ROTATION_0)
    fun setRotation(c: Context, v: Int) = prefs(c).edit().putInt("rotation", v).apply()
}
