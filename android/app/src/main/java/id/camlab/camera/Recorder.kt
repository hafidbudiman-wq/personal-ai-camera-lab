package id.camlab.camera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records the same frames the viewers see (10 FPS, with the clock printed on them), with sound when [mic] is allowed, to H.264 MP4 files.
 * It does not touch the camera, so starting or stopping never interrupts viewers, and all codec work runs on its own
 * thread: when that falls behind, the recording skips a frame but the live picture does not.
 */
class Recorder(private val context: Context, private val mic: Mic, private val event: (String, String) -> Unit) {
    private val thread = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()
    @Volatile var wanted = false; private set
    @Volatile var startedAt = 0L; private set
    @Volatile var error: String? = null; private set
    /** Grows whenever a file is finished, so lists know when to reload. */
    @Volatile var finished = 0; private set

    private var file: Recordings.Pending? = null
    private var codec: MediaCodec? = null
    private var writer: Mp4Writer? = null
    private var audio: AudioCapture? = null
    private var width = 0
    private var height = 0
    private var fileStart = 0L
    private var spaceCheckedAt = 0L
    private var pixels = IntArray(0)
    private val info = MediaCodec.BufferInfo()

    val seconds get() = if (wanted) (SystemClock.elapsedRealtime() - startedAt) / 1000 else 0

    @Synchronized fun set(on: Boolean) {
        if (on == wanted) return
        if (on) {
            error = null
            startedAt = SystemClock.elapsedRealtime()
            wanted = true
            event("record_start", "Mulai merekam")
        } else stop("Berhenti merekam")
    }

    @Synchronized private fun stop(message: String) {
        if (!wanted) return
        wanted = false
        event("record_stop", message)
        thread.execute(::closeFile)
    }

    /** Finishes the current file, then ends for good. */
    fun shutdown() { set(false); thread.shutdown() }

    /** For every frame; returns at once. [frame] must not be changed afterwards. */
    fun feed(frame: Bitmap) {
        if (!wanted || !busy.compareAndSet(false, true)) return
        val now = SystemClock.elapsedRealtime()
        try { thread.execute { try { add(frame, now) } finally { busy.set(false) } } }
        catch (e: RejectedExecutionException) { busy.set(false) } // shut down
    }

    private fun add(frame: Bitmap, now: Long) {
        if (!wanted) return
        try {
            if (now - spaceCheckedAt > 10_000 || codec == null) {
                spaceCheckedAt = now
                if (Recordings.freeBytes(context) < MIN_FREE) return fail("Memori HP hampir penuh, rekaman dihentikan")
            }
            // Encoders want sizes that are a multiple of 16.
            val w = frame.width and 15.inv()
            val h = frame.height and 15.inv()
            if (codec != null && (w != width || h != height || now - fileStart > FILE_MS)) closeFile()
            if (codec == null) openFile(w, h, now)
            encode(frame, (now - fileStart) * 1000)
        } catch (e: Exception) {
            Log.e(CameraService.TAG, "record", e)
            fail("Gagal merekam: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fail(message: String) { error = message; stop(message) }

    private fun openFile(w: Int, h: Int, now: Long) {
        width = w; height = h; fileStart = now
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, 10)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also {
            it.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            it.start()
        }
        val sound = mic.open()
        val out = Recordings.create(context).let { file = it; Mp4Writer(it.fd.fileDescriptor, sound != null) }
        writer = out
        if (sound != null) audio = AudioCapture(mic, sound, out, now) { event("record_no_sound", "Mikrofon tidak bisa dipakai, rekaman tanpa suara") }
    }

    private fun encode(frame: Bitmap, ptsUs: Long) {
        val c = codec ?: return
        drain(c, 0)
        val i = c.dequeueInputBuffer(50_000)
        if (i < 0) return // encoder is busy: skip this frame
        if (pixels.size != width * height) pixels = IntArray(width * height)
        frame.getPixels(pixels, 0, width, 0, 0, width, height)
        val image = c.getInputImage(i) ?: throw IllegalStateException("encoder tanpa YUV")
        val (y, u, v) = image.planes
        Yuv.fromArgb(pixels, width, height, y.buffer, y.rowStride, y.pixelStride, u.buffer, u.rowStride, u.pixelStride, v.buffer, v.rowStride, v.pixelStride)
        c.queueInputBuffer(i, 0, width * height * 3 / 2, ptsUs, 0)
        drain(c, 0)
    }

    /** Moves finished video data to the file. Returns true once the end-of-stream marker came out. */
    private fun drain(c: MediaCodec, timeoutUs: Long): Boolean {
        val out = writer ?: return true
        while (true) {
            val i = c.dequeueOutputBuffer(info, timeoutUs)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { out.add(Mp4Writer.Track.VIDEO, c.outputFormat); continue }
            if (i == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (i < 0) continue
            val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
            if (info.size > 0 && !config) out.write(Mp4Writer.Track.VIDEO, c.getOutputBuffer(i)!!, info)
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    /** An MP4 is only playable after this, which is why long recordings are split into files. */
    private fun closeFile() {
        val f = file
        val c = codec
        var ok = false
        try {
            if (c != null) {
                val i = c.dequeueInputBuffer(1_000_000)
                if (i >= 0) {
                    c.queueInputBuffer(i, 0, 0, (SystemClock.elapsedRealtime() - fileStart) * 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    val until = SystemClock.elapsedRealtime() + 3000
                    while (!drain(c, 100_000) && SystemClock.elapsedRealtime() < until) Unit
                }
            }
            audio?.finish()
            ok = writer?.close() == true
        } catch (e: Exception) {
            Log.e(CameraService.TAG, "closeFile", e)
        } finally {
            runCatching { c?.stop() }
            runCatching { c?.release() }
            runCatching { writer?.close() }
            codec = null; writer = null; audio = null; file = null
            if (f != null) runCatching { f.finish(ok) }.onFailure { Log.e(CameraService.TAG, "finish", it) }
            if (f != null) event(if (ok) "record_saved" else "record_lost", if (ok) "Rekaman tersimpan: ${f.name}" else "Rekaman gagal disimpan: ${f.name}")
            finished++
        }
    }

    companion object {
        const val BIT_RATE = 1_500_000 // about 675 MB per hour
        const val FILE_MS = 10 * 60_000L
        const val MIN_FREE = 1L shl 30
    }
}

object Yuv {
    /** ARGB pixels to YUV 4:2:0, BT.601 limited range. Colour is averaged over each 2x2 block. Sizes must be even. */
    fun fromArgb(px: IntArray, w: Int, h: Int, y: ByteBuffer, yRow: Int, yPix: Int,
                 u: ByteBuffer, uRow: Int, uPix: Int, v: ByteBuffer, vRow: Int, vPix: Int) {
        for (j in 0 until h) {
            var o = j * yRow
            val base = j * w
            for (i in 0 until w) {
                val p = px[base + i]
                y.put(o, (((66 * (p shr 16 and 255) + 129 * (p shr 8 and 255) + 25 * (p and 255) + 128) shr 8) + 16).toByte())
                o += yPix
            }
        }
        for (j in 0 until h / 2) {
            var uo = j * uRow
            var vo = j * vRow
            var a = 2 * j * w
            for (i in 0 until w / 2) {
                val p0 = px[a]; val p1 = px[a + 1]; val p2 = px[a + w]; val p3 = px[a + w + 1]
                val r = ((p0 shr 16 and 255) + (p1 shr 16 and 255) + (p2 shr 16 and 255) + (p3 shr 16 and 255) + 2) shr 2
                val g = ((p0 shr 8 and 255) + (p1 shr 8 and 255) + (p2 shr 8 and 255) + (p3 shr 8 and 255) + 2) shr 2
                val b = ((p0 and 255) + (p1 and 255) + (p2 and 255) + (p3 and 255) + 2) shr 2
                u.put(uo, (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte())
                v.put(vo, (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte())
                uo += uPix; vo += vPix; a += 2
            }
        }
    }
}
