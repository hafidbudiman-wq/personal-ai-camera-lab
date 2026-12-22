package id.camlab.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Locale

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var preview: ImageView
    private lateinit var info: TextView
    private lateinit var startStop: Button
    private lateinit var lens: Button
    private lateinit var orientation: Button
    private var shownSeq = 0L
    private val refresh = object : Runnable { override fun run() { show(); ui.postDelayed(this, 200) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val dp = resources.displayMetrics.density
        val pad = (12 * dp).toInt()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        col.addView(TextView(this).apply { text = "📷 CamLab ${BuildConfig.VERSION_NAME}"; textSize = 20f; setTextColor(Color.WHITE) })
        preview = ImageView(this).apply { setBackgroundColor(0xFF111315.toInt()); scaleType = ImageView.ScaleType.FIT_CENTER }
        col.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, (300 * dp).toInt()).apply { topMargin = pad })
        info = TextView(this).apply { textSize = 15f; setTextColor(0xFFE8E8E8.toInt()); setPadding(0, pad, 0, pad) }
        col.addView(info)
        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false; setOnClickListener { action() }
            col.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        startStop = button("") { if (CameraService.instance == null) begin() else CameraService.stop(this) }
        button("🏋️ QR Analisa gerakan (HP lain)") { qr("analisa") }
        button("🛰️ QR Viewer (HP lain)") { qr("viewer") }
        lens = button("") { Settings.setFront(this, !Settings.front(this)); restartCamera() }
        orientation = button("") {
            val order = listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_270)
            Settings.setRotation(this, order[(order.indexOf(Settings.rotation(this)) + 1) % order.size]); restartCamera()
        }
        button("🔋 Izinkan jalan terus (baterai)") { askBattery() }
        button("🔑 Ganti token") { confirmRotate() }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(col) })
        labels()
    }

    override fun onResume() { super.onResume(); ui.post(refresh) }
    override fun onPause() { ui.removeCallbacks(refresh); super.onPause() }

    private fun begin() {
        val want = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) CameraService.start(this) else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        // Notifications are optional; the camera is not.
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) CameraService.start(this)
        else toast("Izin kamera wajib. Buka Settings → Apps → CamLab → Permissions → Camera.")
    }

    private fun restartCamera() { labels(); if (CameraService.instance != null) CameraService.start(this) }

    private fun labels() {
        lens.text = if (Settings.front(this)) "🔄 Kamera: depan" else "🔄 Kamera: belakang"
        orientation.text = "📐 Posisi HP: " + when (Settings.rotation(this)) {
            Surface.ROTATION_90 -> "tidur (miring kiri)"; Surface.ROTATION_270 -> "tidur (miring kanan)"; else -> "berdiri"
        }
    }

    private fun show() {
        val s = CameraService.instance
        startStop.text = if (s == null) "▶ Mulai" else "■ Stop"
        if (s == null) { info.text = "Belum jalan. Tekan ▶ Mulai."; preview.setImageDrawable(null); shownSeq = 0; return }
        val f = s.frames.last()
        if (f != null && f.seq != shownSeq) {
            shownSeq = f.seq
            val o = BitmapFactory.Options().apply { inSampleSize = 2 }
            preview.setImageBitmap(BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, o))
        }
        val x = s.frames
        info.text = buildString {
            append(s.error?.let { "⚠️ $it\n" } ?: "● Kamera jalan · ${"%.1f".format(x.fps())} FPS · frame ${x.total}\n")
            append(s.tailscaleIp?.let { "● Tailscale siap ($it)\n" } ?: "○ Tailscale belum Connected di HP ini\n")
            append("Putus: ${x.gaps} kali · jeda terlama ${sec(x.longestGapMs)}\n")
            append(if (x.offFrames == 0L) "Tes layar mati: belum ada. Tekan tombol power, tunggu, lalu buka lagi."
                   else "Tes layar mati: ${x.offMs / 60000}m ${x.offMs / 1000 % 60}d · ${x.offFrames} frame · jeda terlama ${sec(x.offLongestGapMs)}")
        }
    }

    private fun sec(ms: Long) = String.format(Locale.US, "%.1f dtk", ms / 1000.0)

    private fun qr(page: String) {
        val ip = CameraService.instance?.tailscaleIp
        if (ip == null) {
            toast(if (CameraService.instance == null) "Tekan ▶ Mulai dulu." else "Nyalakan Tailscale di HP ini dulu sampai Connected."); return
        }
        val m = QRCodeWriter().encode("http://$ip:${CameraService.PORT}/$page?token=${Settings.token(this)}", BarcodeFormat.QR_CODE, 640, 640)
        val px = IntArray(m.width * m.height) { if (m.get(it % m.width, it / m.width)) Color.BLACK else Color.WHITE }
        val image = ImageView(this).apply { setImageBitmap(Bitmap.createBitmap(px, m.width, m.height, Bitmap.Config.ARGB_8888)); adjustViewBounds = true }
        AlertDialog.Builder(this).setTitle("Scan dari HP lain").setView(image)
            .setMessage("HP lain harus Tailscale Connected (akun sama). QR ini berisi token rahasia, jangan dibagikan.")
            .setPositiveButton("Tutup", null).show()
            .window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // the token must not end up in a screenshot
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        if (getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) toast("Sudah diizinkan ✅")
        else startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            .also { toast("Pilih Battery → Unrestricted") }
    }

    private fun confirmRotate() {
        AlertDialog.Builder(this).setTitle("Ganti token?").setMessage("Semua HP lain harus scan QR lagi. Kamera akan berhenti sebentar.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Ganti") { _, _ -> CameraService.stop(this); Settings.rotateToken(this); toast("Token baru dibuat. Tekan ▶ Mulai lagi.") }
            .show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
