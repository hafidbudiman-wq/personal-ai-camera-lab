package id.camlab.camera

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Locale

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var shownSeq = 0L
    private var openWhenReady: String? = null
    private val refresh = object : Runnable { override fun run() { show(); ui.postDelayed(this, 200) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        findViewById<View>(R.id.preview_card).clipToOutline = true
        text(R.id.version).text = "Versi ${BuildConfig.VERSION_NAME}"
        tap(R.id.start_stop) { if (CameraService.instance == null) begin() else CameraService.stop(this) }
        tap(R.id.here_analisa) { openHere("analisa") }
        tap(R.id.here_deteksi) { openHere("deteksi") }
        tap(R.id.qr_analisa) { qr("analisa") }
        tap(R.id.qr_deteksi) { qr("deteksi") }
        tap(R.id.qr_viewer) { qr("viewer") }
        tap(R.id.lens) { Settings.setFront(this, !Settings.front(this)); restartCamera() }
        tap(R.id.orientation) {
            val order = listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270)
            Settings.setRotation(this, order[(order.indexOf(Settings.rotation(this)) + 1) % order.size]); restartCamera()
        }
        tap(R.id.battery) { askBattery() }
        tap(R.id.token) { confirmRotate() }
        labels()
    }

    private fun text(id: Int) = findViewById<TextView>(id)

    private fun tap(id: Int, action: () -> Unit) = findViewById<View>(id).run {
        setOnClickListener { action() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }

    override fun onResume() { super.onResume(); labels(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    /** Starts the camera first when it is off; show() opens the page once the server listens. */
    private fun openHere(page: String) {
        openWhenReady = page
        if (CameraService.instance == null) begin()
    }

    private fun begin() {
        val want = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) CameraService.start(this) else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // Notifications are optional; the camera is not.
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) CameraService.start(this)
        else { openWhenReady = null; toast("Izin kamera wajib. Buka Settings → Apps → CamLab → Permissions → Camera.") }
    }

    private fun restartCamera() { labels(); if (CameraService.instance != null) CameraService.start(this) }

    private fun labels() {
        text(R.id.lens_value).text = if (Settings.front(this)) "Depan" else "Belakang"
        text(R.id.orientation_value).text = when (Settings.rotation(this)) {
            Surface.ROTATION_90 -> "Tidur, miring kiri"; Surface.ROTATION_270 -> "Tidur, miring kanan"; else -> "Berdiri"
        }
        text(R.id.battery_value).text = if (batteryAllowed()) "Diizinkan" else "Belum diizinkan"
    }

    private fun show() {
        val s = CameraService.instance
        val on = s != null
        text(R.id.start_stop).apply {
            text = if (on) "Hentikan kamera" else "Nyalakan kamera"
            setTextColor(getColor(if (on) R.color.danger else R.color.on_accent))
            if (tag != on) { tag = on; setBackgroundResource(if (on) R.drawable.card_tap else R.drawable.primary) }
        }
        findViewById<View>(R.id.off).visibility = if (on) View.GONE else View.VISIBLE
        text(R.id.live).visibility = if (on) View.VISIBLE else View.GONE
        text(R.id.error).apply { text = s?.error; visibility = if (s?.error == null) View.GONE else View.VISIBLE }
        status(R.id.tailscale, when { !on -> "Mati"; s?.tailscaleIp != null -> "Tailscale siap"; else -> "Tailscale belum Connected" },
            when { !on -> R.color.muted; s?.tailscaleIp != null -> R.color.accent; else -> R.color.warn })
        val x = s?.frames
        text(R.id.stat_gaps).text = x?.let { "${it.gaps} kali" } ?: "-"
        text(R.id.stat_longest).text = x?.let { sec(it.longestGapMs) } ?: "-"
        text(R.id.stat_off).text = when {
            x == null -> "-"
            x.offFrames == 0L -> "Belum ada"
            else -> "${x.offMs / 60000}m ${x.offMs / 1000 % 60}d · ${x.offFrames} frame"
        }
        text(R.id.stat_off_gap).text = x?.takeIf { it.offFrames > 0 }?.let { sec(it.offLongestGapMs) } ?: "-"
        if (s == null || x == null) { showFrame(null); shownSeq = 0; return }
        status(R.id.live, String.format(Locale.US, "Langsung · %.0f FPS", x.fps()), if (x.fps() > 0) R.color.accent else R.color.warn)
        openWhenReady?.takeIf { s.listening.isNotEmpty() }?.let {
            openWhenReady = null
            startActivity(Intent(this, AiActivity::class.java).putExtra(AiActivity.EXTRA_PAGE, it))
        }
        val f = x.last()
        if (f != null && f.seq != shownSeq) {
            shownSeq = f.seq
            showFrame(BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, BitmapFactory.Options().apply { inSampleSize = 2 }))
        }
    }

    private fun status(id: Int, label: String, color: Int) = text(id).run {
        text = label
        compoundDrawableTintList = ColorStateList.valueOf(getColor(color))
    }

    /** The frame keeps its real shape; a tiny blurred copy fills the space beside it. */
    private fun showFrame(b: Bitmap?) {
        findViewById<ImageView>(R.id.preview).setImageBitmap(b)
        findViewById<ImageView>(R.id.backdrop).setImageBitmap(b?.let { Bitmap.createScaledBitmap(it, 9, 9 * it.height / it.width, true) })
    }

    private fun sec(ms: Long) = String.format(Locale.US, "%.1f dtk", ms / 1000.0)

    private fun qr(page: String) {
        val ip = CameraService.instance?.tailscaleIp
        if (ip == null) {
            toast(if (CameraService.instance == null) "Nyalakan kamera dulu." else "Nyalakan Tailscale di HP ini dulu sampai Connected."); return
        }
        val m = QRCodeWriter().encode("http://$ip:${CameraService.PORT}/$page?token=${Settings.token(this)}", BarcodeFormat.QR_CODE, 640, 640)
        val px = IntArray(m.width * m.height) { if (m.get(it % m.width, it / m.width)) Color.BLACK else Color.WHITE }
        val image = ImageView(this).apply { setImageBitmap(Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)); adjustViewBounds = true }
        AlertDialog.Builder(this).setTitle("Scan dari HP lain").setView(image)
            .setMessage("HP lain harus Tailscale Connected (akun sama). QR ini berisi token rahasia, jangan dibagikan.")
            .setPositiveButton("Tutup", null).show()
            .window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // the token must not end up in a screenshot
    }

    private fun batteryAllowed() = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun askBattery() {
        if (batteryAllowed()) toast("Sudah diizinkan")
        else startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            .also { toast("Pilih Battery → Unrestricted") }
    }

    private fun confirmRotate() {
        AlertDialog.Builder(this).setTitle("Ganti token?").setMessage("Semua HP lain harus scan QR lagi. Kamera akan berhenti sebentar.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Ganti") { _, _ -> CameraService.stop(this); Settings.rotateToken(this); toast("Token baru dibuat. Nyalakan kamera lagi.") }
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
