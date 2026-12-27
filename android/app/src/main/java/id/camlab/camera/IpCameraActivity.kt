package id.camlab.camera

import android.app.Activity
import android.app.AlertDialog
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import java.util.Locale
import kotlin.concurrent.thread

/** Set up one CCTV, test the connection, and watch it directly on this phone. */
class IpCameraActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var saved: IpCam? = null
    private var player: IpPlayer? = null
    private var surface: Surface? = null
    private var watching = false
    private var testing = false
    private var videoSize: Pair<Int, Int>? = null
    private val refresh = object : Runnable { override fun run() { numbers(); ui.postDelayed(this, 500) } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.ipcamera)
        view(R.id.live_card).clipToOutline = true
        text(R.id.password).typeface = text(R.id.user).typeface // password fields default to a typewriter font
        text(R.id.user).text = "admin"
        text(R.id.port).text = "554"
        text(R.id.path).text = IpCam.PATHS[0]
        IpCam.load(this)?.let { c ->
            saved = c
            text(R.id.host).text = c.host; text(R.id.port).text = "${c.port}"; text(R.id.user).text = c.user; text(R.id.path).text = c.path
        }
        findViewById<TextureView>(R.id.video).surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { surface = Surface(t); if (watching) play() }
            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { halt(); surface?.release(); surface = null; return true }
        }
        view(R.id.live_card).addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) ui.post(::shape) }
        tap(R.id.test) { test() }
        tap(R.id.watch) { if (watching) endWatch() else beginWatch() }
        tap(R.id.use) { use() }
        tap(R.id.forget) { confirmForget() }
        labels()
    }

    override fun onStart() { super.onStart(); if (watching && surface != null) play(); ui.post(refresh) }
    override fun onStop() { ui.removeCallbacks(refresh); if (player != null) { endWatch(); result("Tayangan berhenti karena layar ditutup. Angka di atas hasil tes terakhir.", R.color.muted) }; super.onStop() }
    override fun onDestroy() { halt(); super.onDestroy() }

    private fun labels() {
        val used = Settings.cctv(this)
        text(R.id.password).hint = if (saved == null) "Verification code di stiker" else "Tersimpan. Isi hanya kalau mau diganti."
        text(R.id.use).text = if (used) "Kembali ke kamera HP" else "Jadikan CCTV sumber gambar"
        text(R.id.use_note).text = if (used) "CamLab sekarang memakai CCTV. Tekan Sambungkan CCTV di layar utama, lalu buka dari HP lain lewat QR seperti biasa."
            else "HP ini mengambil gambar CCTV lalu meneruskannya ke HP lain lewat Tailscale. Port CCTV tidak dibuka ke internet."
        view(R.id.forget).showIf(saved != null)
        view(R.id.form).showIf(!watching) // keeps the Stop button next to the picture
        text(R.id.watch).apply {
            text = if (watching) "Stop" else "Lihat langsung"
            setBackgroundResource(if (watching) R.drawable.card_tap else R.drawable.primary)
            setTextColor(getColor(if (watching) R.color.danger else R.color.on_accent))
        }
    }

    /** What is in the form, saved; null (with an explanation on screen) when something is missing. */
    private fun read(): IpCam? {
        fun field(id: Int) = text(id).text.toString().trim()
        field(R.id.path).let { if (it.isNotEmpty() && !it.startsWith("/")) text(R.id.path).text = "/$it" }
        val typed = text(R.id.password).text.toString()
        val old = saved
        // A saved password belongs to one camera and must not be sent to another address.
        val password = typed.ifEmpty { old?.takeIf { it.host == field(R.id.host) && it.port == field(R.id.port).toIntOrNull() && it.user == field(R.id.user) }?.password.orEmpty() }
        val wrong = IpCam.mistake(field(R.id.host), field(R.id.port), field(R.id.path), field(R.id.user), password)
        if (wrong != null) { result(wrong, R.color.warn); return null }
        val cam = IpCam(field(R.id.host), field(R.id.port).toInt(), field(R.id.path), field(R.id.user), password)
        try { IpCam.save(this, cam) } catch (e: Exception) { result("Password tidak bisa disimpan dengan aman di HP ini.", R.color.warn); return null }
        saved = cam
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view(R.id.password).windowToken, 0)
        text(R.id.password).text = ""
        labels()
        return cam
    }

    private fun result(s: String, color: Int) = text(R.id.result).run { text = s; setTextColor(getColor(color)); visibility = View.VISIBLE }

    private fun onWifi(): Boolean {
        val m = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") // the replacement is a callback; this is a one-time look
        return m.allNetworks.any { n -> m.getNetworkCapabilities(n)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true }
    }

    // ---- test

    private fun test() {
        if (testing) return
        val cam = read() ?: return
        testing = true
        result("Mengetes…", R.color.muted)
        thread {
            val r = RtspProbe.run(cam, IpCam.PATHS)
            ui.post {
                testing = false
                if (isDestroyed) return@post
                if (r.path != null && r.path != cam.path && saved === cam) {
                    text(R.id.path).text = r.path
                    saved = cam.at(r.path).also { IpCam.save(this, it) }
                }
                // Only a hint after a failure: a phone that is itself the hotspot has no Wi-Fi connection either.
                val hint = if (r.outcome == RtspProbe.Outcome.UNREACHABLE && !onWifi()) "HP ini tidak tersambung ke Wi-Fi. Sambungkan dulu ke Wi-Fi yang sama dengan CCTV." else null
                result(hint ?: words(r), if (r.outcome == RtspProbe.Outcome.OK) R.color.accent else R.color.warn)
            }
        }
    }

    // ---- live

    private fun beginWatch() {
        if (CameraService.instance?.kind == "ip") return result("CCTV ini sedang dipakai di layar utama. Lihat di sana, atau matikan dulu.", R.color.warn)
        read() ?: return
        view(R.id.result).showIf(false)
        watching = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view(R.id.live_card).showIf(true) // the video surface appears after this, which starts the player
        view(R.id.numbers).showIf(true)
        labels()
        if (surface != null) play()
        findViewById<View>(R.id.scroll).scrollTo(0, 0)
    }

    private fun play() {
        if (player != null) return
        val cam = saved ?: return
        videoSize = null
        player = IpPlayer(this, cam, { surface }, { w, h -> videoSize = w to h; shape() }) { s, why ->
            when (s) {
                IpPlayer.State.PLAYING -> view(R.id.result).showIf(false)
                IpPlayer.State.WAITING -> result("$why Mencoba lagi…", R.color.warn)
                IpPlayer.State.FAILED -> ui.post { if (player != null) { endWatch(); result("$why Cek lagi, lalu tekan Tes koneksi.", R.color.warn) } } // back to the form
                IpPlayer.State.CONNECTING -> {}
            }
        }.also { it.start() }
    }

    private fun halt() { player?.stop(); player = null }

    private fun endWatch() {
        numbers()
        halt()
        watching = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view(R.id.live_card).showIf(false)
        labels()
    }

    /** Fits the video inside the card without stretching it. */
    private fun shape() {
        val (w, h) = videoSize ?: return
        val card = view(R.id.live_card)
        if (card.width == 0) return
        val s = minOf(card.width.toDouble() / w, card.height.toDouble() / h)
        val v = view(R.id.video)
        v.layoutParams = (v.layoutParams as FrameLayout.LayoutParams).also { it.width = (w * s).toInt(); it.height = (h * s).toInt() }
    }

    private fun numbers() {
        val p = player ?: return
        val now = SystemClock.elapsedRealtime()
        val x = p.stats
        val fps = String.format(Locale.US, "%.0f FPS", x.fps(now))
        when (p.state) {
            IpPlayer.State.PLAYING -> status(R.id.live, "Langsung · $fps", R.color.accent)
            else -> status(R.id.live, "Menyambung…", R.color.warn)
        }
        if (x.frames == 0L) return
        text(R.id.stat_time).text = clock((now - x.firstAt) / 1000)
        text(R.id.stat_picture).text = (videoSize?.let { "${it.first}×${it.second} · " } ?: "") + "${x.frames} frame"
        text(R.id.stat_drops).text = "${x.drops} kali"
        // While it is down, the gap that is still growing counts as well.
        text(R.id.stat_longest).text = String.format(Locale.US, "%.1f dtk", maxOf(x.longestGapMs, now - x.lastAt) / 1000.0)
    }

    // ---- source for the other phones

    private fun use() {
        val on = !Settings.cctv(this)
        if (on && read() == null) return
        if (watching) endWatch()
        val running = CameraService.instance != null
        if (running) CameraService.stop(this)
        Settings.setCctv(this, on)
        labels()
        toast(when { on -> "CCTV jadi sumber gambar. Tekan Sambungkan CCTV."; running -> "Kembali ke kamera HP. Nyalakan kamera lagi."; else -> "Kembali ke kamera HP." })
        finish()
    }

    private fun confirmForget() {
        AlertDialog.Builder(this).setTitle("Hapus data CCTV?").setMessage("Alamat dan password dihapus dari HP ini. Pengaturan di CCTV tidak berubah.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ ->
                if (watching) endWatch()
                if (Settings.cctv(this)) { CameraService.stop(this); Settings.setCctv(this, false) }
                IpCam.forget(this)
                recreate()
            }.show()
    }

    companion object {
        internal fun words(r: RtspProbe.Result): String = when (r.outcome) {
            RtspProbe.Outcome.OK -> "CCTV menjawab dan login diterima.\nPath: ${r.path}\nVideo: ${when (r.codec) { "H264" -> "H.264"; "H265" -> "H.265"; else -> r.codec }}\n" + when (r.codec) {
                "H264" -> "Lanjut tekan Lihat langsung."
                "H265" -> "H.265 lebih berat dan belum tentu jalan di semua HP. Coba Lihat langsung."
                else -> "Format ini kemungkinan tidak didukung."
            }
            RtspProbe.Outcome.UNREACHABLE -> "CCTV tidak ditemukan di alamat ini. Cek IP-nya, dan pastikan HP satu Wi-Fi dengan CCTV (bukan Wi-Fi tamu)."
            RtspProbe.Outcome.REFUSED -> "Alamatnya ada, tapi port RTSP tertutup. Kemungkinan RTSP belum dinyalakan: aplikasi EZVIZ → Settings → LAN Live View → pilih kamera → ikon gerigi → Local Service Settings → RTSP."
            RtspProbe.Outcome.SILENT -> "CCTV tersambung tapi tidak menjawab. Tunggu sebentar lalu coba lagi."
            RtspProbe.Outcome.NOT_RTSP -> "Alamat ini menjawab, tapi bukan dengan RTSP. Cek IP dan port-nya."
            RtspProbe.Outcome.WRONG_LOGIN -> "Username atau password ditolak. Jangan dicoba berkali-kali, karena CCTV bisa mengunci HP ini sementara. Untuk EZVIZ: username admin, password verification code (huruf besar). Kalau password enkripsi pernah diganti di aplikasi EZVIZ, pakai yang baru."
            RtspProbe.Outcome.UNKNOWN_LOGIN -> "CCTV memakai cara login yang belum didukung CamLab."
            RtspProbe.Outcome.FORBIDDEN -> "Login dikenali, tapi CCTV menolak memberi video (403). Bisa jadi HP ini sedang dikunci sementara, atau akun ini tidak punya izin."
            RtspProbe.Outcome.NO_STREAM -> "Login tidak ditolak, tapi path video tidak ditemukan (kode ${r.status}). Semua path EZVIZ yang dikenal sudah dicoba."
            RtspProbe.Outcome.NO_VIDEO -> "CCTV menjawab, tapi tidak menawarkan video di path ini."
        }
    }
}
