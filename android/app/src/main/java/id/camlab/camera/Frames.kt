package id.camlab.camera

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class Frame(val seq: Long, val tsMs: Long, val jpeg: ByteArray, val static: Boolean, val screenOn: Boolean)

/** Keeps only the newest frame, plus the numbers needed to judge the screen-off test. */
class Frames(private val gapMs: Long = 3000, private val event: (String, String) -> Unit) {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private var latest: Frame? = null
    private val recent = ArrayDeque<Long>()
    private var hash = ""
    private var sameHash = 0
    private var gapOpen = false
    private var offSince = 0L

    var total = 0L; private set
    var gaps = 0; private set
    var longestGapMs = 0L; private set
    var offFrames = 0L; private set
    var offMs = 0L; private set
    var offLongestGapMs = 0L; private set

    fun nextSeq() = lock.withLock { total + 1 }

    fun put(jpeg: ByteArray, h: String, screenOn: Boolean, now: Long = System.currentTimeMillis()) = lock.withLock {
        val prev = latest
        if (prev != null) {
            val gap = now - prev.tsMs
            longestGapMs = maxOf(longestGapMs, gap)
            // A pause that starts or ends with the screen off counts too, or the switch itself would hide it.
            if (!screenOn || !prev.screenOn) {
                offMs += gap
                offLongestGapMs = maxOf(offLongestGapMs, gap)
            }
            if (gapOpen) { gapOpen = false; event("gap_end", "Frame masuk lagi setelah putus %.1f dtk".format(gap / 1000.0)) }
        }
        if (!screenOn) offFrames++
        sameHash = if (h == hash) sameHash + 1 else 0
        hash = h
        total++
        recent.addLast(now)
        while (now - recent.first() > 5000) recent.removeFirst()
        latest = Frame(total, now, jpeg, sameHash >= 30, screenOn)
        arrived.signalAll()
    }

    /** Called once a second: reports a gap while it is happening, not only after it ends. */
    fun checkGap(now: Long = System.currentTimeMillis()): Long = lock.withLock {
        val f = latest ?: return 0
        val age = now - f.tsMs
        if (age > gapMs && !gapOpen) { gapOpen = true; gaps++; event("gap_start", "Tidak ada frame baru > ${gapMs / 1000} dtk") }
        age
    }

    fun fps(now: Long = System.currentTimeMillis()) = lock.withLock { recent.count { now - it <= 5000 } / 5.0 }
    fun last() = lock.withLock { latest }

    fun waitNewer(after: Long, waitMs: Long): Frame? {
        lock.withLock {
            var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
            while (true) {
                val f = latest
                // seq starts again at 1 after an app restart: a viewer holding a higher number must not wait forever
                if (f != null && (f.seq > after || after > total)) return f
                if (left <= 0) return null
                left = arrived.awaitNanos(left)
            }
        }
    }
}
