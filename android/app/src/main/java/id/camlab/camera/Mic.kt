package id.camlab.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One microphone shared by the recorder and by everyone listening live. It is only on while somebody uses it. */
class Mic(private val allowed: () -> Boolean) {
    /** 16-bit mono PCM. [index] is the number of samples captured before it, so a reader can see what it missed. */
    class Chunk(val pcm: ByteArray, val index: Long, val endMs: Long)

    class Feed {
        private val queue = ArrayBlockingQueue<Chunk>(200) // about 9 seconds
        @Volatile var failed = false; internal set
        internal fun offer(c: Chunk) { if (!queue.offer(c)) { queue.clear(); queue.offer(c) } }
        /** Null when nothing arrived in time; check [failed]. */
        fun next(waitMs: Long = 500): Chunk? = queue.poll(waitMs, TimeUnit.MILLISECONDS)
    }

    private val feeds = CopyOnWriteArrayList<Feed>()
    private var worker: Thread? = null

    @Synchronized fun open(): Feed? {
        if (!allowed()) return null
        val f = Feed()
        feeds.add(f)
        if (worker == null) worker = thread(name = "camlab-mic") { run() }
        return f
    }

    fun close(f: Feed) { feeds.remove(f) }

    /** True when the thread may end: decided under the same lock as [open], so no feed is left without a thread. */
    @Synchronized private fun idle(): Boolean { if (feeds.isNotEmpty()) return false; worker = null; return true }
    @Synchronized private fun fail() { feeds.forEach { it.failed = true }; feeds.clear(); worker = null }

    @SuppressLint("MissingPermission") // [allowed] checks it
    private fun run() {
        var mic: AudioRecord? = null
        try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, RATE))
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "mikrofon tidak siap" }
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "mikrofon dipakai aplikasi lain" }
            var index = 0L
            while (!idle()) {
                val pcm = ByteArray(CHUNK * 2)
                var n = 0
                while (n < pcm.size) { val k = mic.read(pcm, n, pcm.size - n); check(k > 0) { "mikrofon berhenti ($k)" }; n += k }
                val c = Chunk(pcm, index, SystemClock.elapsedRealtime())
                index += CHUNK
                feeds.forEach { it.offer(c) }
            }
        } catch (e: Exception) {
            Log.e(CameraService.TAG, "mic", e)
            fail()
        } finally {
            runCatching { mic?.stop() }
            mic?.release()
        }
    }

    companion object {
        const val RATE = 44_100
        const val CHUNK = 2048
        /** What live listeners get. */
        const val LIVE_RATE = RATE / 2

        /** Halves the sample rate by averaging neighbours. */
        fun halve(pcm: ByteArray): ByteArray {
            val out = ByteArray(pcm.size / 2)
            fun at(i: Int) = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
            for (i in 0 until out.size / 2) {
                val v = (at(i * 4) + at(i * 4 + 2)) / 2
                out[i * 2] = v.toByte(); out[i * 2 + 1] = (v shr 8).toByte()
            }
            return out
        }
    }
}
