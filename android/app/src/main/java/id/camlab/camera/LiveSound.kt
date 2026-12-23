package id.camlab.camera

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import java.net.HttpURLConnection
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Plays the microphone of [camera] until [stop]. Reconnects by itself; [failed] gets the reason each time it cannot. */
class Listener(private val camera: Camera, private val failed: (Exception) -> Unit) {
    @Volatile private var running = true
    @Volatile private var connection: HttpURLConnection? = null
    /** Silent while this phone talks, otherwise the voice would go round in circles. */
    @Volatile var muted = false

    init { thread(name = "camlab-listen") { while (running) { try { play() } catch (e: Exception) { if (running) { failed(e); Thread.sleep(2000) } } } } }

    fun stop() { running = false; thread { connection?.disconnect() } }

    private fun play() {
        val (c, input) = camera.audio()
        connection = c
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Mic.LIVE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(Mic.LIVE_RATE) // half a second
            .build()
        try {
            track.play()
            val buf = ByteArray(Mic.CHUNK)
            input.use {
                while (running) {
                    var n = 0
                    while (n < buf.size) { val k = it.read(buf, n, buf.size - n); if (k < 0) throw java.io.IOException("suara terputus"); n += k }
                    // Dropping what does not fit keeps the sound live after a slow moment on the network.
                    if (!muted) track.write(buf, 0, buf.size, AudioTrack.WRITE_NON_BLOCKING)
                }
            }
        } finally { runCatching { track.stop() }; track.release(); c.disconnect() }
    }
}

/** Sends this phone's microphone to the loudspeaker of [camera] while the talk button is held. */
class Talker(private val camera: Camera, private val failed: (Exception) -> Unit) {
    @Volatile private var running = true
    private val queue = LinkedBlockingQueue<ByteArray>()

    init { thread(name = "camlab-talk-mic") { capture() }; thread(name = "camlab-talk-send") { send() } }

    fun stop() { running = false }

    @SuppressLint("MissingPermission") // WatchActivity asks before creating this
    private fun capture() {
        var mic: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(Speaker.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, Speaker.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, Speaker.RATE))
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "mikrofon HP ini tidak bisa dipakai" }
            mic.startRecording()
            while (running) {
                val b = ByteArray(Speaker.RATE * 2 / 10) // 0.1 s
                val n = mic.read(b, 0, b.size)
                check(n >= 0) { "mikrofon HP ini berhenti" }
                queue.add(if (n == b.size) b else b.copyOf(n))
            }
        } catch (e: Exception) { running = false; failed(e) } finally { runCatching { mic?.stop() }; mic?.release() }
    }

    /** Joins whatever piled up during the previous request, so a slow network does not add delay. */
    private fun send() {
        try {
            while (running || queue.isNotEmpty()) {
                val out = java.io.ByteArrayOutputStream()
                out.write(queue.poll(200, TimeUnit.MILLISECONDS) ?: continue)
                while (queue.peek()?.let { out.size() + it.size <= WebServer.MAX_TALK } == true) out.write(queue.poll()!!)
                camera.talk(out.toByteArray())
            }
        } catch (e: Exception) { running = false; failed(e) }
    }
}
