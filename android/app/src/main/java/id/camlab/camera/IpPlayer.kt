package id.camlab.camera

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException

/** Decides how long to wait before connecting again. Not thread safe. */
class Retry {
    private var tries = 0
    private var refusals = 0
    var worked = false; private set

    /** Pictures have been arriving for a while. */
    fun stable() { worked = true; tries = 0; refusals = 0 }

    /** Milliseconds to wait, or null to give up. A refused login is hardly repeated: the camera could lock this phone out. */
    fun next(refused: Boolean): Long? {
        if (refused) return if (worked && ++refusals <= 3) 60_000L else null
        return minOf(1000L shl minOf(tries++, 4), 15_000L)
    }
}

/** What a run of live video looked like; times come from the caller. */
class LiveStats {
    @Volatile var frames = 0L; private set
    @Volatile var drops = 0; private set
    @Volatile var longestGapMs = 0L; private set
    @Volatile var firstAt = 0L; private set
    @Volatile var lastAt = 0L; private set
    private val recent = ArrayDeque<Long>()

    @Synchronized fun frame(now: Long) {
        if (frames++ == 0L) firstAt = now else longestGapMs = maxOf(longestGapMs, now - lastAt)
        lastAt = now
        recent.addLast(now)
        while (now - recent.first() > 3000) recent.removeFirst()
    }
    fun dropped() { drops++ }
    @Synchronized fun fps(now: Long) = recent.count { now - it <= 3000 } / 3.0
}

/**
 * Plays one RTSP camera into a surface, without sound, and keeps reconnecting. Main thread only.
 * RTP always runs inside the RTSP connection (TCP), which gets through Wi-Fi with fewer broken pictures than UDP.
 */
@OptIn(UnstableApi::class)
class IpPlayer(private val context: Context, private val cam: IpCam, private val surface: () -> Surface?,
               private val onSize: (Int, Int) -> Unit, private val onState: (State, String?) -> Unit) {
    enum class State { CONNECTING, PLAYING, WAITING, FAILED }

    private val main = Handler(Looper.getMainLooper())
    private val retry = Retry()
    val stats = LiveStats()
    var state = State.CONNECTING; private set
    private var why: String? = null
    private var player: ExoPlayer? = null
    private var connectedAt = 0L
    private var framesBefore = 0L
    private var playingSince = 0L
    private var running = false

    fun start() { if (!running) { running = true; connect(); main.postDelayed(watch, 1000) } }
    fun stop() { running = false; main.removeCallbacksAndMessages(null); drop() }

    private fun set(s: State, reason: String?) { state = s; why = reason; onState(s, reason) }

    private fun connect() {
        if (!running) return
        drop()
        set(State.CONNECTING, why)
        connectedAt = now()
        framesBefore = stats.frames
        player = ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            // Live pictures: start early and keep the delay short.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(2000, 10_000, 250, 500).build())
            .build().apply {
                trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
                val mine = this
                addListener(object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) { if (player === mine) failed(explain(e), refused(e)) }
                    override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_ENDED && player === mine) failed("CCTV menghentikan siaran.", false) }
                    override fun onVideoSizeChanged(v: VideoSize) { if (v.width > 0 && v.height > 0) onSize(v.width, v.height) }
                })
                setVideoFrameMetadataListener { _, _, _, _ -> stats.frame(now()) } // playback thread
                setVideoSurface(surface())
                setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(TIMEOUT_MS).setUserAgent("CamLab")
                    .createMediaSource(MediaItem.fromUri(cam.uri)))
                playWhenReady = true
                prepare()
            }
    }

    private fun drop() { val p = player; player = null; p?.release() }

    private fun failed(reason: String, refused: Boolean) {
        if (state == State.PLAYING) stats.dropped()
        drop()
        val wait = retry.next(refused)
        if (wait == null) return set(State.FAILED, reason)
        set(State.WAITING, reason)
        main.postDelayed(::connect, wait)
    }

    /** A TCP connection over dead Wi-Fi reports no error for minutes, so the pictures themselves are watched. */
    private val watch = object : Runnable {
        override fun run() {
            val now = now()
            val fresh = stats.frames > framesBefore
            when (state) {
                State.CONNECTING ->
                    if (fresh) { why = null; playingSince = now; set(State.PLAYING, null) }
                    else if (now - connectedAt > FIRST_PICTURE_MS) failed("Tersambung ke CCTV, tapi gambarnya tidak muncul.", false)
                State.PLAYING ->
                    if (now - stats.lastAt > STALL_MS) failed("Gambar CCTV berhenti.", false)
                    else { if (now - playingSince > 10_000) retry.stable(); catchUp() }
                else -> {}
            }
            if (running) main.postDelayed(this, 1000)
        }
    }

    /** After a hiccup the missed video arrives at once; play slightly faster until the picture is current again. */
    private fun catchUp() {
        val p = player ?: return
        val speed = when { p.totalBufferedDuration > 1500 -> 1.25f; p.totalBufferedDuration < 600 -> 1f; else -> return }
        if (p.playbackParameters.speed != speed) p.setPlaybackSpeed(speed)
    }

    private fun now() = SystemClock.elapsedRealtime()

    companion object {
        const val TIMEOUT_MS = 8000L
        const val FIRST_PICTURE_MS = 20_000L
        const val STALL_MS = 6000L

        private fun causes(e: Throwable) = generateSequence(e) { it.cause }.take(10)
        private val REFUSED = Regex("\\b401\\b")
        fun refused(e: Throwable) = causes(e).any { REFUSED.containsMatchIn(it.message.orEmpty()) }

        /** Never passes on the player's own text, which could contain the camera's address. */
        fun explain(e: Throwable): String = when {
            refused(e) -> "Username atau password ditolak CCTV."
            causes(e).any { it is ConnectException || it is NoRouteToHostException || it is SocketTimeoutException } -> "CCTV tidak bisa dihubungi. Cek Wi-Fi HP dan CCTV."
            e is PlaybackException && e.errorCode in 4000..4999 -> "Video dari CCTV tidak bisa dibaca HP ini. Coba matikan Image Encryption di aplikasi EZVIZ."
            else -> "Sambungan ke CCTV putus."
        }
    }
}
