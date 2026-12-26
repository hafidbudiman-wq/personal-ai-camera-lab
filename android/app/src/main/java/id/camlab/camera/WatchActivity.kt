package id.camlab.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import org.json.JSONObject
import java.util.Locale
import kotlin.concurrent.thread

/** Watches another phone: picture, sound, talking back, recording, and the analysis pages. */
class WatchActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var ai: AiView
    private var camera: Camera? = null
    private var page: String? = null
    private var listener: Listener? = null
    private var talker: Talker? = null
    private var recording = false
    private var hasMic: Boolean? = null // null: the camera phone runs a version without sound
    private var shownRecordings = -1
    /** Changes whenever the running loops must end (paused, other camera, other page). */
    @Volatile private var session = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.watch)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ai = AiView(this, findViewById(R.id.ai))
        view(R.id.preview_card).clipToOutline = true
        view(R.id.nav_watch).isSelected = true
        tap(R.id.nav_camera) { toCameraScreen() }
        tap(R.id.update_hint) { toCameraScreen() } // the update card is there
        tap(R.id.scan_first) { scan() }
        tap(R.id.tab_camera) { select(null) }
        tap(R.id.tab_analisa) { select("analisa") }
        tap(R.id.tab_deteksi) { select("deteksi") }
        tap(R.id.record) { toggleRecord() }
        tap(R.id.listen) { toggleListen() }
        tap(R.id.forget) { confirmForget() }
        setUpTalk()
        text(R.id.listen_text).text = "Dengar suara"
        if (Update.available) thread {
            val u = runCatching { Update.latest() }.getOrNull() ?: return@thread
            if (u.versionCode > BuildConfig.VERSION_CODE) ui.post { if (!isDestroyed) text(R.id.update_hint).apply { text = "Versi ${u.versionName} tersedia · Update"; showIf(true) } }
        }
    }

    private fun toCameraScreen() { Settings.setWatching(this, false); finish() }

    override fun onResume() {
        super.onResume()
        val all = Cameras.list(this)
        camera = all.firstOrNull { it.host == Cameras.selected(this) } ?: all.firstOrNull()
        chips(all)
        view(R.id.empty).showIf(camera == null)
        view(R.id.watch).showIf(camera != null)
        view(R.id.connection).showIf(camera != null)
        connect()
    }

    override fun onPause() { session++; stopTalk(); stopListen(); ai.close(); super.onPause() }
    override fun onDestroy() { ai.destroy(); super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (page != null) select(null) else finishAffinity()
    }

    private fun chips(all: List<Camera>) {
        val box = findViewById<ViewGroup>(R.id.cameras)
        box.removeAllViews()
        fun chip(label: String, on: Boolean, action: () -> Unit) {
            val c = layoutInflater.inflate(R.layout.camera_chip, box, false) as TextView
            c.text = label; c.isSelected = on; c.tap(action)
            box.addView(c)
        }
        for (c in all) chip(c.name, c.host == camera?.host) { Cameras.select(this, c.host); stopTalk(); stopListen(); camera = c; chips(all); connect() }
        chip("+ Tambah", false) { scan() }
    }

    // ---- connection

    private fun connect() {
        val mine = ++session
        showPicture(null)
        view(R.id.off).showIf(true)
        view(R.id.live).showIf(false)
        text(R.id.off_title).text = "Menyambung…"
        text(R.id.off_note).text = "Kedua HP harus Tailscale Connected."
        shownRecordings = -1
        findViewById<ViewGroup>(R.id.recordings).removeAllViews()
        view(R.id.recordings).showIf(false)
        text(R.id.recordings_note).text = ""
        showTabs()
        val c = camera ?: return
        status(R.id.connection, "Menyambung…", R.color.warn)
        thread { statusLoop(c, mine) }
        val p = page
        if (p == null) thread { frameLoop(c, mine) } else ai.open(p, c.origin, c.token)
    }

    private fun select(next: String?) {
        if (next == page) return
        page = next
        ai.close()
        connect()
    }

    private fun showTabs() {
        for ((id, p) in listOf(R.id.tab_camera to null, R.id.tab_analisa to "analisa", R.id.tab_deteksi to "deteksi")) view(id).isSelected = p == page
        view(R.id.ai).showIf(page != null)
        view(R.id.preview_card).showIf(page == null)
    }

    private fun post(mine: Int, action: () -> Unit) = ui.post { if (mine == session && !isDestroyed) action() }

    private fun frameLoop(c: Camera, mine: Int) {
        var seq = 0L
        val shown = ArrayDeque<Long>()
        while (mine == session) {
            try {
                val f = c.frame(seq) ?: continue
                seq = f.seq
                val b = BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size) ?: continue
                val now = System.currentTimeMillis()
                shown.addLast(now)
                while (now - shown.first() > 3000) shown.removeFirst()
                val fps = shown.size / 3.0
                post(mine) {
                    view(R.id.off).showIf(false)
                    view(R.id.live).showIf(true)
                    showPicture(b)
                    val old = f.ageMs > 5000
                    status(R.id.live, if (old) "Gambar lama · ${f.ageMs / 1000} dtk" else String.format(Locale.US, "Langsung · %.0f FPS", fps), if (old) R.color.warn else R.color.accent)
                }
            } catch (e: Exception) { Thread.sleep(1000) } // statusLoop tells what is wrong
        }
    }

    private fun statusLoop(c: Camera, mine: Int) {
        while (mine == session) {
            try {
                val s = c.status()
                post(mine) { showStatus(c, s) }
                Thread.sleep(1000)
            } catch (e: Exception) {
                post(mine) {
                    status(R.id.connection, "Tidak tersambung", R.color.danger)
                    view(R.id.live).showIf(false)
                    view(R.id.off).showIf(true)
                    text(R.id.off_title).text = "Tidak tersambung"
                    text(R.id.off_note).text = if (e is Camera.Rejected) e.message else "Cek Tailscale di kedua HP, dan kamera di HP satunya harus menyala. Mencoba lagi…"
                }
                Thread.sleep(3000)
            }
        }
    }

    private fun showStatus(c: Camera, s: JSONObject) {
        val name = s.optString("device")
        if (c.name == c.host && name.isNotEmpty()) { // first contact: use the phone's own name
            val named = Camera(name, c.host, c.port, c.token)
            Cameras.put(this, named); camera = named; chips(Cameras.list(this))
        }
        val battery = s.optJSONObject("system")?.optJSONObject("battery")?.optInt("percent", -1) ?: -1
        status(R.id.connection, if (battery >= 0) "Tersambung · baterai $battery%" else "Tersambung", R.color.accent)
        if (s.optJSONObject("source")?.let { it.optString("kind") == "ip" && !it.isNull("problem") } == true) status(R.id.connection, "HP tersambung, CCTV putus", R.color.warn)
        hasMic = s.optJSONObject("audio")?.optBoolean("mic")
        val r = s.optJSONObject("recording")
        view(R.id.record).showIf(r != null)
        if (r == null) return
        recording = r.optBoolean("on")
        view(R.id.record).isSelected = recording
        text(R.id.record_text).text = if (recording) "Stop · ${clock(r.optLong("seconds"))}" else "Rekam"
        val finished = r.optInt("finished")
        if (finished != shownRecordings) { shownRecordings = finished; loadRecordings(c, session) }
    }

    // ---- recordings

    private fun toggleRecord() {
        val c = camera ?: return
        val on = !recording
        thread { try { c.record(on) } catch (e: Exception) { ui.post { if (!isDestroyed) toast("Gagal: ${e.message}") } } }
    }

    private fun loadRecordings(c: Camera, mine: Int) = thread {
        val list = try { c.recordings() } catch (e: Exception) { post(mine) { shownRecordings = -1 }; return@thread }
        post(mine) {
            val box = findViewById<ViewGroup>(R.id.recordings)
            box.removeAllViews()
            box.showIf(list.length() > 0)
            text(R.id.recordings_note).text = if (list.length() == 0) "Belum ada rekaman." else "Tersimpan di Galeri HP kamera."
            for (i in 0 until minOf(list.length(), 10)) {
                val v = list.getJSONObject(i)
                recordingRow(box, v.getLong("time_ms"), v.getLong("duration_ms"), v.getLong("size")) {
                    startActivity(Intent(this, PlayActivity::class.java).putExtra("host", c.host).putExtra("id", v.getString("id")))
                }
            }
        }
    }

    // ---- sound

    private fun toggleListen() {
        if (listener != null) return stopListen()
        val c = camera ?: return
        when (hasMic) {
            null -> return toast("HP kamera belum tersambung, atau CamLab di sana perlu di-update dulu.")
            false -> return toast("Mikrofon di HP kamera mati. Nyalakan di sana: Pengaturan → Mikrofon.")
            else -> {}
        }
        listener = Listener(c) { e -> ui.post { if (!isDestroyed && listener != null) toast("Suara terputus: ${e.message}. Mencoba lagi…") } }
        view(R.id.listen).isSelected = true
        text(R.id.listen_text).text = "Suara nyala"
    }

    private fun stopListen() {
        listener?.stop()
        listener = null
        view(R.id.listen).isSelected = false
        text(R.id.listen_text).text = "Dengar suara"
    }

    @SuppressLint("ClickableViewAccessibility") // push to talk has no click equivalent
    private fun setUpTalk() = view(R.id.talk).setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { v.parent.requestDisallowInterceptTouchEvent(true); startTalk() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopTalk()
        }
        true
    }

    private fun startTalk() {
        val c = camera ?: return
        if (hasMic == null) return toast("HP kamera belum tersambung, atau CamLab di sana perlu di-update dulu.")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), ASK_MIC)
        listener?.muted = true
        view(R.id.talk).isSelected = true
        text(R.id.talk_text).text = "Bicara sekarang…"
        talker = Talker(c) { e -> ui.post { if (!isDestroyed) { stopTalk(); toast("Gagal mengirim suara: ${e.message}") } } }
    }

    private fun stopTalk() {
        val t = talker ?: return
        talker = null
        t.stop()
        view(R.id.talk).isSelected = false
        text(R.id.talk_text).text = "Tahan untuk bicara"
        // The last words still sound at the camera for a moment.
        ui.postDelayed({ if (talker == null) listener?.muted = false }, 800)
    }

    // ---- cameras

    private fun scan() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startActivity(Intent(this, ScanActivity::class.java))
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), ASK_CAMERA)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        val ok = results.firstOrNull() == PackageManager.PERMISSION_GRANTED
        if (code == ASK_CAMERA) { if (ok) scan() else toast("Izin kamera dibutuhkan untuk scan QR.") }
        if (code == ASK_MIC) toast(if (ok) "Siap. Tahan tombolnya untuk bicara." else "Izin mikrofon dibutuhkan untuk bicara.")
    }

    private fun confirmForget() {
        val c = camera ?: return
        AlertDialog.Builder(this).setTitle("Hapus ${c.name}?").setMessage("Hanya dihapus dari daftar di HP ini. Untuk melihatnya lagi, scan QR lagi.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> Cameras.remove(this, c.host); recreate() }
            .show()
    }

    private companion object {
        const val ASK_CAMERA = 1
        const val ASK_MIC = 2
    }
}
