package id.camlab.camera

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.LifecycleService
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Picture source (this phone's camera or a CCTV) + web server in a foreground service, so both keep running with the screen off. */
class CameraService : LifecycleService() {
    private val log = ArrayDeque<JSONObject>()
    val frames = Frames { k, m -> event(k, m) }
    private lateinit var web: WebServer
    private lateinit var power: PowerManager
    private lateinit var wake: PowerManager.WakeLock
    private var wifi: WifiManager.WifiLock? = null
    private val mic = Mic(::soundOn)
    private val speaker by lazy { Speaker(this, ::event) }
    val recorder = Recorder(this, mic) { k, m -> event(k, m); if (k == "record_start" || k == "record_stop") notifyState() }
    private val ticker = Executors.newSingleThreadScheduledExecutor()
    /** Chosen when the service starts and kept until it stops; null before that. */
    @Volatile private var source: VideoSource? = null
    private val fromCctv by lazy { Settings.cctv(this) }
    private var ticks = 0
    private var cpuPercent = 0.0
    private var cpuAt = 0L
    private var cpuUsed = 0L
    private val startedAt = SystemClock.elapsedRealtime()
    val error get() = source?.problem
    val kind get() = source?.kind
    @Volatile var tailscaleIp: String? = null; private set
    val listening get() = if (::web.isInitialized) web.listening else emptyList()

    override fun onCreate() {
        super.onCreate()
        power = getSystemService(PowerManager::class.java)
        wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "camlab:camera")
        trimLogs()
        web = WebServer(PORT, Auth(Settings.token(this)), frames, ::asset,
            { status().toString() }, { synchronized(log) { JSONObject().put("events", JSONArray(log.takeLast(50))) }.toString() },
            ::event, ::event, object : WebServer.Videos {
                override fun set(on: Boolean): Boolean { recorder.set(on); return true }
                override fun listJson() = JSONObject().put("recordings", JSONArray(Recordings.list(this@CameraService).map {
                    JSONObject().put("id", it.id).put("name", it.name).put("time_ms", it.timeMs).put("duration_ms", it.durationMs).put("size", it.size)
                })).toString()
                override fun open(id: String) = Recordings.open(this@CameraService, id)?.let {
                    ParcelFileDescriptor.AutoCloseInputStream(it) to it.statSize
                }
            }, object : WebServer.Sound {
                override fun talk(pcm: ByteArray) = speaker.play(pcm)
                override fun listen(ready: () -> Unit, write: (ByteArray) -> Unit): Boolean {
                    val feed = mic.open() ?: return false
                    try {
                        var chunk = feed.next(3000) ?: return false
                        ready()
                        event("listen_audio", "Ada yang mendengarkan suara")
                        // The setting can change while somebody listens.
                        while (instance === this@CameraService && soundOn()) {
                            write(Mic.halve(chunk.pcm))
                            chunk = feed.next(3000) ?: break
                        }
                    } finally { mic.close(feed) }
                    return true
                }
            })
    }

    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        try {
            // A CCTV needs neither this phone's camera nor its microphone.
            if (fromCctv && Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else if (Build.VERSION.SDK_INT >= 30) startForeground(1, notification(),
                // Android only lets a background service use the microphone when it was started with this type.
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or if (micGranted()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
            else startForeground(1, notification())
        } catch (e: Exception) { // e.g. camera permission revoked
            Log.e(TAG, "startForeground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (instance == null) {
            instance = this
            wake.acquire()
            @Suppress("DEPRECATION")
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "camlab:wifi").apply { runCatching { acquire() } }
            event("start", "CamLab APK ${BuildConfig.VERSION_NAME} mulai")
            ticker.scheduleWithFixedDelay(::tick, 0, 1, TimeUnit.SECONDS)
        }
        val s = source ?: newSource()
        if (s == null) { event("cctv_missing", "Data CCTV belum diisi"); stopSelf(); return START_NOT_STICKY }
        source = s
        s.open()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        event("stop", "CamLab berhenti")
        ticker.shutdownNow()
        source?.close()
        web.stop()
        speaker.closeIfIdle(force = true)
        recorder.shutdown()
        if (wake.isHeld) wake.release()
        wifi?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    // ---- pictures

    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.MONOSPACE }
    private val labelBg = Paint().apply { color = 0x99000000.toInt() }
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Every picture of every source comes through here, one at a time. [picture] is upright and mutable. */
    private fun onPicture(picture: Bitmap) {
        val hash = hash(picture)
        val now = System.currentTimeMillis()
        val text = "#${frames.nextSeq()}  ${clock.format(Date(now))}"
        label.textSize = picture.height / 40f
        Canvas(picture).apply {
            val y = picture.height - 14f
            drawRect(8f, y - label.textSize - 4, 24f + label.measureText(text), y + 8, labelBg)
            drawText(text, 16f, y, label)
        }
        val out = ByteArrayOutputStream(100_000)
        picture.compress(Bitmap.CompressFormat.JPEG, 70, out)
        frames.put(out.toByteArray(), hash, power.isInteractive, now)
        recorder.feed(picture)
    }

    /** 16x9 average hash of the picture, before the clock is drawn on it. */
    private fun hash(b: Bitmap): String {
        val px = IntArray(144)
        Bitmap.createScaledBitmap(b, 16, 9, true).getPixels(px, 0, 16, 0, 0, 16, 9)
        val g = px.map { (Color.red(it) * 3 + Color.green(it) * 6 + Color.blue(it)) / 10 }
        val avg = g.average()
        return g.joinToString("") { if (it > avg) "1" else "0" }
    }

    // ---- once a second

    private fun tick() {
        try {
            val ts = Net.tailscaleAddress()
            web.dropOthers(ts)
            for (a in listOfNotNull(InetAddress.getByName("127.0.0.1"), ts)) {
                try { web.listen(a) } catch (e: Exception) {
                    if (ticks % 30 == 0) event("listen_error", "Gagal mendengarkan di ${a.hostAddress}:$PORT: ${e.message}")
                }
            }
            tailscaleIp = ts?.hostAddress?.takeIf { it in web.listening }
            speaker.closeIfIdle()
            val age = frames.checkGap()
            source?.check(noFrames = age > 10_000 || frames.total == 0L)
            measureCpu()
            if (ticks++ % 10 == 0) metrics()
        } catch (e: Exception) { Log.e(TAG, "tick", e) }
    }

    private fun measureCpu() {
        val t = SystemClock.elapsedRealtime(); val used = Process.getElapsedCpuTime()
        if (cpuAt > 0 && t > cpuAt) cpuPercent = (used - cpuUsed) * 100.0 / (t - cpuAt)
        cpuAt = t; cpuUsed = used
    }

    // ---- status, log

    private fun battery() = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.let {
        JSONObject().put("percent", it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / maxOf(1, it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)))
            .put("status", if (it.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) "CHARGING" else "DISCHARGING")
            .put("temperature_c", it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
    }

    private fun memory() = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }

    fun status(): JSONObject {
        val m = memory()
        val f = frames.last()
        return JSONObject().put("device", Build.MODEL).put("version", BuildConfig.VERSION_NAME + "-apk")
            .put("uptime_s", (SystemClock.elapsedRealtime() - startedAt) / 1000).put("listen", JSONArray(web.listening)).put("port", PORT)
            .put("camera", JSONObject().put("fps_in_5s", frames.fps()).put("frames_total", frames.total)
                .put("gaps", frames.gaps).put("longest_gap_ms", frames.longestGapMs)
                .put("screen_off_ms", frames.offMs).put("screen_off_frames", frames.offFrames)
                .put("screen_off_longest_gap_ms", frames.offLongestGapMs)
                .put("last", JSONObject().put("visibility", f?.let { if (it.screenOn) "visible" else "hidden" })))
            .put("recording", JSONObject().put("on", recorder.wanted).put("seconds", recorder.seconds).put("finished", recorder.finished)
                .put("error", recorder.error))
            .put("source", JSONObject().put("kind", kind).put("problem", error))
            .put("audio", JSONObject().put("mic", soundOn()))
            .put("system", JSONObject().put("battery", battery())
                .put("memory", JSONObject().put("available_mb", m.availMem shr 20).put("total_mb", m.totalMem shr 20))
                .put("server_cpu_percent", Math.round(cpuPercent * 10) / 10.0))
    }

    private fun event(kind: String, message: String) {
        val now = System.currentTimeMillis()
        val e = JSONObject().put("time", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(Date(now)))
            .put("ts_ms", now).put("kind", kind).put("message", message)
        synchronized(log) {
            log.addLast(e)
            if (log.size > 200) log.removeFirst()
            runCatching { File(filesDir, "events.jsonl").appendText("$e\n") }
        }
    }

    private fun metrics() {
        val b = battery()
        val file = File(filesDir, "metrics.csv")
        if (!file.exists()) file.writeText("ts_ms,screen_on,fps,frames_total,gaps,longest_gap_ms,battery_percent,battery_temp_c,mem_available_mb,cpu_percent\n")
        file.appendText("${System.currentTimeMillis()},${if (power.isInteractive) 1 else 0},${frames.fps()},${frames.total},${frames.gaps}," +
            "${frames.longestGapMs},${b?.opt("percent")},${b?.opt("temperature_c")},${memory().availMem shr 20},${"%.1f".format(Locale.US, cpuPercent)}\n")
    }

    /** Keep logs small: start fresh when a file passes 5 MB. */
    private fun trimLogs() = listOf("events.jsonl", "metrics.csv").map { File(filesDir, it) }.filter { it.length() > 5_000_000 }.forEach { it.delete() }

    private fun asset(name: String) = try { assets.open("web/$name").use { it.readBytes() } } catch (e: java.io.IOException) { null }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("camera", "Kamera aktif", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CameraService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, "camera").setSmallIcon(R.drawable.ic_stat).setContentTitle(if (recorder.wanted) "CamLab: sedang merekam" else if (fromCctv) "CamLab: CCTV aktif" else "CamLab: kamera aktif")
            .setContentText("Tetap jalan walau layar mati").setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
    }

    private fun newSource(): VideoSource? =
        if (fromCctv) IpCam.load(this)?.let { IpCamera(this, it, ::event, ::onPicture) } else PhoneCamera(this, ::event, ::onPicture)

    /** Never with a CCTV: this phone's microphone hears another room than the picture shows. */
    private fun soundOn() = !fromCctv && Settings.sound(this) && micGranted()

    private fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun notifyState() {
        if (instance === this) getSystemService(NotificationManager::class.java).notify(1, notification())
    }

    companion object {
        const val TAG = "CamLab"
        const val PORT = BuildConfig.PORT
        const val ACTION_STOP = "id.camlab.camera.STOP"
        @Volatile var instance: CameraService? = null; private set

        fun start(c: Context) = c.startForegroundService(Intent(c, CameraService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, CameraService::class.java))
    }
}
