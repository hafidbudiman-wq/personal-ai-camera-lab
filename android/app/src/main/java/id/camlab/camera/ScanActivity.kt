package id.camlab.camera

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.os.Bundle
import android.util.Size
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.util.concurrent.Executors

/** Scans the QR code of a camera phone and stores that camera. Needs the camera permission (WatchActivity asks). */
class ScanActivity : Activity(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var picture: ImageView
    private lateinit var hint: TextView
    @Volatile private var done = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // the QR code holds a token
        picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; contentDescription = "Gambar kamera untuk scan" }
        val pad = (20 * resources.displayMetrics.density).toInt()
        hint = TextView(this).apply {
            text = "Di HP kamera: buka CamLab, pencet Lihat saja.\nArahkan kamera ke QR-nya."
            textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setBackgroundColor(getColor(R.color.scrim)); setPadding(pad, pad, pad, pad)
        }
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(hint, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        })
        registry.currentState = Lifecycle.State.CREATED
        val service = CameraService.instance
        if (service != null) fromService(service) else fromCamera()
    }

    /** This phone is a camera itself: read the pictures it already takes, because the camera cannot be opened twice. */
    private fun fromService(s: CameraService) = worker.execute {
        var seq = 0L
        while (!done && CameraService.instance === s) {
            val f = s.frames.waitNewer(seq, 1000) ?: continue
            seq = f.seq
            look(BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size))
        }
    }

    private fun fromCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (isDestroyed) return@addListener
            try {
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(worker) { image ->
                    image.use {
                        val b = it.toBitmap()
                        val m = Matrix().apply { postRotate(it.imageInfo.rotationDegrees.toFloat()) }
                        look(Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true))
                    }
                }
                future.get().bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
            } catch (e: Exception) { hint.text = "Kamera tidak bisa dibuka: ${e.message}" }
        }, mainExecutor)
    }

    private fun look(b: Bitmap) {
        if (done) return
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val found = Qr.read(px, b.width, b.height)
        val camera = found?.let(Cameras::parse)
        if (camera != null) done = true
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            picture.setImageBitmap(b)
            if (camera != null) { Cameras.put(this, camera); Cameras.select(this, camera.host); setResult(RESULT_OK); finish() }
            else if (found != null) hint.text = "Ini bukan QR CamLab.\nPakai QR dari Lihat saja di HP kamera."
        }
    }

    override fun onResume() { super.onResume(); registry.currentState = Lifecycle.State.RESUMED }
    override fun onPause() { registry.currentState = Lifecycle.State.STARTED; super.onPause() }
    override fun onStop() { registry.currentState = Lifecycle.State.CREATED; super.onStop() }
    override fun onDestroy() { done = true; registry.currentState = Lifecycle.State.DESTROYED; worker.shutdown(); super.onDestroy() }
}
