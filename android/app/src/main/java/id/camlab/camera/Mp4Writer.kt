package id.camlab.camera

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * One MP4 file fed by the video thread and the audio thread. A muxer only starts once it knows every track,
 * so samples that arrive earlier wait in memory (losing the first video key frame would spoil the start).
 */
class Mp4Writer(fd: FileDescriptor, private var expectAudio: Boolean) {
    enum class Track { VIDEO, AUDIO }
    private class Sample(val track: Track, val data: ByteBuffer, val ptsUs: Long, val flags: Int)

    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val ids = HashMap<Track, Int>()
    private val waiting = ArrayDeque<Sample>()
    private val lastPts = HashMap<Track, Long>()
    private var started = false
    private var closed = false
    private var videoSamples = 0
    private val info = MediaCodec.BufferInfo()

    @Synchronized fun add(track: Track, format: MediaFormat) {
        if (closed || started) return
        ids[track] = muxer.addTrack(format)
        startIfReady()
    }

    /** The microphone could not be used: go on with video only. */
    @Synchronized fun giveUpAudio() { expectAudio = false; if (!closed) startIfReady() }

    @Synchronized fun write(track: Track, data: ByteBuffer, i: MediaCodec.BufferInfo) {
        if (closed) return
        data.position(i.offset); data.limit(i.offset + i.size)
        if (started) return put(track, data, i.presentationTimeUs, i.flags)
        val copy = ByteBuffer.allocateDirect(i.size).put(data).also { it.flip() }
        waiting.add(Sample(track, copy, i.presentationTimeUs, i.flags))
    }

    private fun startIfReady() {
        if (started || Track.VIDEO !in ids || (expectAudio && Track.AUDIO !in ids)) return
        muxer.start()
        started = true
        while (waiting.isNotEmpty()) waiting.removeFirst().let { put(it.track, it.data, it.ptsUs, it.flags) }
    }

    private fun put(track: Track, data: ByteBuffer, ptsUs: Long, flags: Int) {
        val id = ids[track] ?: return
        val pts = maxOf(ptsUs, (lastPts[track] ?: -1) + 1) // must always grow
        lastPts[track] = pts
        info.set(0, data.remaining(), pts, flags and MediaCodec.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(id, data.slice(), info)
        if (track == Track.VIDEO) videoSamples++
    }

    /** Returns true when the file holds playable video. */
    @Synchronized fun close(): Boolean {
        if (closed) return false
        try {
            giveUpAudio()
            closed = true
            if (!started || videoSamples == 0) return false
            muxer.stop()
            return true
        } finally { closed = true; muxer.release() }
    }
}
