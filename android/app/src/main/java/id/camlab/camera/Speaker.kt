package id.camlab.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock

/** Plays the voice of a viewer on this phone's loudspeaker. */
class Speaker(context: Context, private val event: (String, String) -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var track: AudioTrack? = null
    private var lastAt = 0L
    private var volumeBefore = -1

    /** 16-bit mono PCM at [RATE]. Never blocks: when the buffer is full the rest is dropped, so the delay cannot grow. */
    @Synchronized fun play(pcm: ByteArray) {
        lastAt = SystemClock.elapsedRealtime()
        val t = track ?: open().also { track = it }
        t.write(pcm, 0, pcm.size and 1.inv(), AudioTrack.WRITE_NON_BLOCKING)
    }

    private fun open(): AudioTrack {
        event("talk", "Ada yang bicara lewat kamera ini")
        val max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val now = manager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val loud = max * 7 / 10
        volumeBefore = if (now < loud) now else -1
        if (now < loud) runCatching { manager.setStreamVolume(AudioManager.STREAM_MUSIC, loud, 0) }
        return AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(RATE * 2) // one second
            .build().apply {
                write(ByteArray(RATE * 2 / 4), 0, RATE * 2 / 4, AudioTrack.WRITE_NON_BLOCKING) // 0.25 s head start against network jitter
                play()
            }
    }

    /** Called once a second. Frees the loudspeaker after the last words and puts the volume back. */
    @Synchronized fun closeIfIdle(force: Boolean = false) {
        val t = track ?: return
        if (!force && SystemClock.elapsedRealtime() - lastAt < 2000) return
        track = null
        runCatching { t.stop() }
        t.release()
        if (volumeBefore >= 0) runCatching { manager.setStreamVolume(AudioManager.STREAM_MUSIC, volumeBefore, 0) }
    }

    companion object { const val RATE = 16_000 }
}
