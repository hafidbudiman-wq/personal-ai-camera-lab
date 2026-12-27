package id.camlab.camera

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import java.util.concurrent.Executors

/** Where the pictures come from. Everything after it (viewer, AI pages, recorder) is the same for every source. */
interface VideoSource {
    val kind: String
    /** What is wrong right now, in words for the user; null when all is well. */
    val problem: String?
    /** Main thread. Opens the source, or applies changed settings to an open one. */
    fun open()
    /** Main thread. */
    fun close()
    /** Once a second, from a background thread. [noFrames]: nothing arrived for a while. */
    fun check(noFrames: Boolean)

    companion object {
        const val FRAME_MS = 100L
    }
}

/** Passes on at most one picture per [VideoSource.FRAME_MS], without drifting when frames come slightly late. */
class Pace {
    private var next = 0L
    fun due(now: Long): Boolean {
        if (now < next) return false
        next = maxOf(next + VideoSource.FRAME_MS, now + VideoSource.FRAME_MS / 2)
        return true
    }
}

/** This phone's own camera, through CameraX. [deliver] gets upright, mutable pictures. */
class PhoneCamera(private val service: CameraService, private val event: (String, String) -> Unit, private val deliver: (Bitmap) -> Unit) : VideoSource {
    override val kind = "phone"
    @Volatile override var problem: String? = null; private set
    private val thread = Executors.newSingleThreadExecutor()
    private val pace = Pace()
    private var provider: ProcessCameraProvider? = null
    @Volatile private var closed = false
    @Volatile private var lastBind = 0L
    private var restarts = 0 // in a row, without a frame in between

    /** Main thread only (CameraX requirement). */
    override fun open() {
        lastBind = SystemClock.elapsedRealtime()
        val future = ProcessCameraProvider.getInstance(service)
        future.addListener({
            if (closed) return@addListener
            try {
                val p = future.get().also { provider = it }
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetRotation(Settings.rotation(service))
                    .build()
                analysis.setAnalyzer(thread, ::onImage)
                p.unbindAll()
                val front = Settings.front(service)
                p.bindToLifecycle(service, if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                problem = null
                event("camera_start", "Kamera ${if (front) "depan" else "belakang"} dibuka")
            } catch (e: Exception) {
                Log.e(CameraService.TAG, "bindCamera", e)
                problem = "Kamera gagal dibuka: ${e.message}"
                event("camera_error", problem!!)
            }
        }, service.mainExecutor)
    }

    override fun close() { closed = true; provider?.unbindAll(); thread.shutdown() }

    override fun check(noFrames: Boolean) {
        if (!noFrames) restarts = 0
        else if (SystemClock.elapsedRealtime() - lastBind > minOf(15_000L shl restarts, 120_000L)) {
            // Mark it here, not in open(): with a busy main thread every tick would queue another restart.
            lastBind = SystemClock.elapsedRealtime()
            restarts = minOf(restarts + 1, 3)
            event("camera_restart", "Tidak ada frame > 10 dtk, kamera dibuka ulang")
            service.mainExecutor.execute { if (!closed) open() }
        }
    }

    private fun onImage(image: ImageProxy) = image.use {
        if (!pace.due(SystemClock.elapsedRealtime())) return@use
        try { deliver(rotate(it.toBitmap(), it.imageInfo.rotationDegrees)) }
        catch (e: Exception) { Log.e(CameraService.TAG, "onImage", e) }
    }

    private fun rotate(b: Bitmap, deg: Int): Bitmap {
        val m = android.graphics.Matrix().apply { postRotate(deg.toFloat()) }
        val r = if (deg == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, false)
        return if (r.isMutable) r else r.copy(Bitmap.Config.ARGB_8888, true)
    }
}

/** A CCTV camera on the same Wi-Fi, through RTSP. Picture only: its sound is never requested. */
class IpCamera(service: CameraService, cam: IpCam, private val event: (String, String) -> Unit, deliver: (Bitmap) -> Unit) : VideoSource {
    override val kind = "ip"
    @Volatile override var problem: String? = "Menyambung ke CCTV…"; private set
    private val gl = GlFrames(deliver)
    private var last: IpPlayer.State? = null
    private var opened = false
    private val player = IpPlayer(service, cam, { gl.surface }, gl::size) { s, why ->
        problem = when (s) {
            IpPlayer.State.PLAYING -> null
            IpPlayer.State.CONNECTING -> why?.let { "$it Menyambung ulang…" } ?: "Menyambung ke CCTV…"
            IpPlayer.State.WAITING -> "$why Mencoba lagi…"
            IpPlayer.State.FAILED -> why
        }
        if (s != last && s != IpPlayer.State.CONNECTING) event("cctv_" + s.name.lowercase(), problem ?: "Gambar CCTV masuk")
        last = s
    }

    override fun open() { if (!opened) { opened = true; player.start() } }
    override fun close() { player.stop(); gl.release() }
    override fun check(noFrames: Boolean) {} // IpPlayer reconnects by itself
}
