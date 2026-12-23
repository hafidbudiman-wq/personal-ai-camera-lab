package id.camlab.camera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlin.concurrent.thread

/** Microphone to AAC for one file, on its own thread. Times count from [fileStart], the same zero as the video. */
class AudioCapture(private val writer: Mp4Writer, private val fileStart: Long, private val failed: () -> Unit) {
    @Volatile private var running = true
    private val worker = thread(name = "camlab-audio") { run() }

    fun finish() { running = false; worker.join(3000) }

    @SuppressLint("MissingPermission") // CameraService only creates this when the permission is granted
    private fun run() {
        var mic: AudioRecord? = null
        var codec: MediaCodec? = null
        try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, RATE))
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "mikrofon tidak siap" }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2)
                }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            mic.startRecording()
            check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "mikrofon dipakai aplikasi lain" }
            val pcm = ByteArray(CHUNK * 2)
            var base = -1L
            var samples = 0L
            while (running) {
                val n = mic.read(pcm, 0, pcm.size)
                if (n < 0) throw IllegalStateException("mikrofon berhenti ($n)")
                if (n == 0) continue
                if (base < 0) base = maxOf(0, (SystemClock.elapsedRealtime() - fileStart) * 1000 - us(n / 2L))
                val i = codec.dequeueInputBuffer(100_000)
                if (i >= 0) {
                    codec.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, n) }
                    codec.queueInputBuffer(i, 0, n, base + us(samples), 0)
                }
                samples += n / 2 // also when skipped, so sound stays in step with the picture
                drain(codec, 0)
            }
            val i = codec.dequeueInputBuffer(500_000)
            if (i >= 0) {
                codec.queueInputBuffer(i, 0, 0, maxOf(base, 0) + us(samples), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                val until = SystemClock.elapsedRealtime() + 1500
                while (!drain(codec, 50_000) && SystemClock.elapsedRealtime() < until) Unit
            }
        } catch (e: Exception) {
            Log.e(CameraService.TAG, "audio", e)
            writer.giveUpAudio()
            failed()
        } finally {
            runCatching { mic?.stop() }
            mic?.release()
            runCatching { codec?.stop() }
            codec?.release()
        }
    }

    private fun us(samples: Long) = samples * 1_000_000 / RATE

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

    companion object {
        private const val RATE = 44_100
        private const val CHUNK = 2048
    }
}
