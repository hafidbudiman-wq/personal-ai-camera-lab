package id.camlab.camera

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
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
import android.os.SystemClock
import android.text.format.Formatter
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var shownSeq = 0L
    private lateinit var ai: AiView
    private var page: String? = null // "analisa", "deteksi", or null for the plain camera
    private var openWhenReady = false
    private var shownRecordings = -1
    private var update: Update.Info? = null
    private var updateBusy = false
    private var checkedAt = 0L
    private val refresh = object : Runnable { override fun run() { show(); ui.postDelayed(this, 200) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.main)
        ai = AiView(this, findViewById(R.id.ai))
        findViewById<View>(R.id.preview_card).clipToOutline = true
        text(R.id.version).text = "Versi ${BuildConfig.VERSION_NAME}"
        tap(R.id.start_stop) { if (CameraService.instance == null) begin() else { select(null); CameraService.stop(this) } }
        tap(R.id.record) { record() }
        tap(R.id.sound) {
            if (Settings.sound(this) && micGranted()) Settings.setSound(this, false)
            else { Settings.setSound(this, true); if (!micGranted()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK_MIC) }
            labels()
        }
        tap(R.id.tab_camera) { select(null) }
        tap(R.id.tab_analisa) { select("analisa") }
        tap(R.id.tab_deteksi) { select("deteksi") }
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
        tap(R.id.update) { installUpdate() }
        tap(R.id.check_update) { checkUpdate(manual = true) }
        select(null)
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

    override fun onResume() { super.onResume(); shownRecordings = -1; labels(); ai.resume(); ui.post(refresh); checkUpdate(manual = false) }
    override fun onPause() { ui.removeCallbacks(refresh); ai.pause(); super.onPause() }
    override fun onDestroy() { ai.destroy(); super.onDestroy() }

    /** Switches what the top of the screen shows. Starts the camera when it is off; show() loads the page once the server listens. */
    private fun select(next: String?) {
        if (next != null && next == page) return
        page = next
        ai.close()
        openWhenReady = next != null
        for ((id, p) in listOf(R.id.tab_camera to null, R.id.tab_analisa to "analisa", R.id.tab_deteksi to "deteksi")) findViewById<View>(id).isSelected = p == next
        findViewById<View>(R.id.ai).visibility = if (next == null) View.GONE else View.VISIBLE
        findViewById<View>(R.id.preview_card).visibility = if (next == null) View.VISIBLE else View.GONE
        if (next == null) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (CameraService.instance == null) begin()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (page != null) select(null) else super.onBackPressed()
    }


    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun record() {
        val r = CameraService.instance?.recorder ?: return
        if (!r.wanted && Settings.sound(this) && !micGranted()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK_MIC_AND_RECORD)
        else r.set(!r.wanted)
    }

    private fun begin() {
        val want = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        val missing = want.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) CameraService.start(this) else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == ASK_MIC || code == ASK_MIC_AND_RECORD) {
            if (micGranted()) { if (CameraService.instance != null) CameraService.start(this) } // restart the service type with the microphone
            else {
                Settings.setSound(this, false)
                toast("Izin mikrofon ditolak, jadi rekaman tanpa suara. Bisa diubah di Pengaturan → Suara rekaman.")
            }
            labels()
            if (code == ASK_MIC_AND_RECORD) ui.postDelayed({ CameraService.instance?.recorder?.set(true) }, 700)
            return
        }
        // Notifications are optional; the camera is not.
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) CameraService.start(this)
        else { select(null); toast("Izin kamera wajib. Buka Settings → Apps → CamLab → Permissions → Camera.") }
    }

    private fun restartCamera() { labels(); if (CameraService.instance != null) CameraService.start(this) }

    private fun labels() {
        text(R.id.lens_value).text = if (Settings.front(this)) "Depan" else "Belakang"
        text(R.id.orientation_value).text = when (Settings.rotation(this)) {
            Surface.ROTATION_90 -> "Tidur, miring kiri"; Surface.ROTATION_270 -> "Tidur, miring kanan"; else -> "Berdiri"
        }
        text(R.id.sound_value).text = if (Settings.sound(this) && micGranted()) "Nyala" else "Mati"
        text(R.id.battery_value).text = if (batteryAllowed()) "Diizinkan" else "Belum diizinkan"
    }

    private fun show() {
        val s = CameraService.instance
        val on = s != null
        text(R.id.start_stop).apply {
            text = if (on) "Matikan" else "Nyalakan kamera"
            setTextColor(getColor(if (on) R.color.danger else R.color.on_accent))
            if (tag != on) { tag = on; setBackgroundResource(if (on) R.drawable.card_tap else R.drawable.primary) }
        }
        val rec = s?.recorder
        findViewById<View>(R.id.record).run {
            visibility = if (on) View.VISIBLE else View.GONE
            isSelected = rec?.wanted == true
        }
        text(R.id.record_text).text = if (rec?.wanted == true) "Stop · ${rec.seconds / 60}:%02d".format(rec.seconds % 60) else "Rekam"
        showRecordings(rec?.finished ?: 0)
        findViewById<View>(R.id.off).visibility = if (on) View.GONE else View.VISIBLE
        text(R.id.live).visibility = if (on) View.VISIBLE else View.GONE
        val problem = s?.error ?: rec?.error
        text(R.id.error).apply { text = problem; visibility = if (problem == null) View.GONE else View.VISIBLE }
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
        page?.let {
            if (openWhenReady && s.listening.isNotEmpty()) { openWhenReady = false; ai.open(it) }
            return
        }
        val f = x.last()
        if (f != null && f.seq != shownSeq) {
            shownSeq = f.seq
            showFrame(BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size, BitmapFactory.Options().apply { inSampleSize = 2 }))
        }
    }

    /** Reloads the list when the screen opens and whenever a file is finished. */
    private fun showRecordings(finished: Int) {
        if (finished == shownRecordings) return
        shownRecordings = finished
        val app = applicationContext
        thread {
            val items = runCatching { Recordings.list(app, 5) }.getOrDefault(emptyList())
            ui.post {
                if (isDestroyed) return@post
                val box = findViewById<ViewGroup>(R.id.recordings)
                box.removeAllViews()
                box.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                text(R.id.recordings_note).text = when {
                    items.isEmpty() -> "Belum ada rekaman. Nyalakan kamera, lalu tekan Rekam."
                    items[0].uri != null -> "Semua video ada di Galeri, folder CamLab."
                    else -> "Tonton lewat Lihat saja di HP lain."
                }
                for (item in items) {
                    val row = layoutInflater.inflate(R.layout.recording, box, false)
                    row.findViewById<TextView>(R.id.time).text = SimpleDateFormat("d MMM, HH.mm", Locale.forLanguageTag("id-ID")).format(Date(item.timeMs))
                    row.findViewById<TextView>(R.id.size).text = listOfNotNull(
                        item.durationMs.takeIf { it > 0 }?.let { "${it / 60000}:%02d".format(it / 1000 % 60) }, Formatter.formatShortFileSize(this, item.size)).joinToString(" · ")
                    row.setOnClickListener { play(item) }
                    box.addView(row)
                }
            }
        }
    }

    private fun play(item: Recordings.Item) {
        val uri = item.uri ?: return toast("Tonton lewat Lihat saja di HP lain.")
        try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        catch (e: ActivityNotFoundException) { toast("Tidak ada aplikasi pemutar video. Buka lewat Galeri.") }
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
            .setPositiveButton("Ganti") { _, _ -> select(null); CameraService.stop(this); Settings.rotateToken(this); toast("Token baru dibuat. Nyalakan kamera lagi.") }
            .show()
    }

    /** Quiet check at most every 30 minutes; [manual] also reports "up to date" and errors. */
    private fun checkUpdate(manual: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (updateBusy || (!manual && checkedAt != 0L && now - checkedAt < 30 * 60_000)) return
        updateBusy = true
        if (manual) text(R.id.check_update_value).text = "Mengecek…"
        thread {
            val r = runCatching { Update.latest() }
            ui.post {
                updateBusy = false
                if (isDestroyed) return@post
                val found = r.getOrNull()
                if (found != null) checkedAt = now
                update = found?.takeIf { it.versionCode > BuildConfig.VERSION_CODE } ?: update
                showUpdate()
                text(R.id.check_update_value).text = when {
                    update != null -> "Ada ${update?.versionName}"
                    found != null -> "Sudah terbaru"
                    else -> ""
                }
                if (manual && found == null) toast("Tidak bisa cek update. Pastikan HP ada internet.")
            }
        }
    }

    private fun showUpdate() {
        val u = update ?: return
        findViewById<View>(R.id.update).visibility = View.VISIBLE
        text(R.id.update_title).text = "Versi ${u.versionName} tersedia"
        text(R.id.update_notes).apply { text = u.notes; visibility = if (u.notes.isEmpty()) View.GONE else View.VISIBLE }
        text(R.id.update_action).text = "Update"
    }

    private fun installUpdate() {
        val u = update ?: return
        if (updateBusy) return
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Izinkan CamLab memasang aplikasi, lalu kembali dan tekan Update lagi.")
            startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        updateBusy = true
        val app = applicationContext
        thread {
            val r = runCatching { Update.install(app, u) { p -> ui.post { if (!isDestroyed) text(R.id.update_action).text = "$p%" } } }
            ui.post {
                updateBusy = false
                if (isDestroyed) return@post
                showUpdate()
                r.exceptionOrNull()?.let { toast("Update gagal: ${it.message ?: "tidak ada koneksi"}") }
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private companion object {
        const val ASK_MIC = 2
        const val ASK_MIC_AND_RECORD = 3
    }
}
