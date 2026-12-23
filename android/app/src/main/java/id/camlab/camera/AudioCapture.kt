package id.camlab.camera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

/** Microphone to AAC for one file, on its own thread. Times count from [fileStart], the same zero as the video. */
class AudioCapture(private val mic: Mic, private val feed: Mic.Feed, private val writer: Mp4Writer, private val fileStart: Long, private val failed: () -> Unit) {
    @Volatile private var running = true
    private val worker = thread(name = "camlab-audio") { run() }

    fun finish() { running = false; worker.join(3000) }

    private fun run() {
        var codec: MediaCodec? = null
        try {
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, Mic.RATE, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Mic.CHUNK * 2)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            var base = -1L
            var first = 0L
            var end = 0L
            while (running) {
                val chunk = feed.next(200)
                if (chunk == null) { check(!feed.failed) { "mikrofon tidak bisa dipakai" }; continue }
                val n = chunk.pcm.size
                if (base < 0) { first = chunk.index; base = maxOf(0, (chunk.endMs - fileStart) * 1000 - us(n / 2L)) }
                end = chunk.index - first + n / 2
                val i = codec.dequeueInputBuffer(100_000)
                if (i >= 0) { // a skipped chunk leaves a hole, so sound stays in step with the picture
                    codec.getInputBuffer(i)!!.apply { clear(); put(chunk.pcm) }
                    codec.queueInputBuffer(i, 0, n, base + us(chunk.index - first), 0)
                }
                drain(codec, 0)
            }
            val i = codec.dequeueInputBuffer(500_000)
            if (i >= 0) {
                codec.queueInputBuffer(i, 0, 0, maxOf(base, 0) + us(end), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                val until = SystemClock.elapsedRealtime() + 1500
                while (!drain(codec, 50_000) && SystemClock.elapsedRealtime() < until) Unit
            }
        } catch (e: Exception) {
            Log.e(CameraService.TAG, "audio", e)
            writer.giveUpAudio()
            failed()
        } finally {
            mic.close(feed)
            runCatching { codec?.stop() }
            codec?.release()
        }
    }

    private fun us(samples: Long) = samples * 1_000_000 / Mic.RATE

    private val info = MediaCodec.BufferInfo()
    private fun drain(c: MediaCodec, timeoutUs: Long): Boolean {
        while (true) {
            val i = c.dequeueOutputBuffer(info, timeoutUs)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { writer.add(Mp4Writer.Track.AUDIO, c.outputFormat); continue }
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (i < 0) continue
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) writer.write(Mp4Writer.Track.AUDIO, c.getOutputBuffer(i)!!, info)
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }
}
