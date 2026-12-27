package com.platecam

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Hands the camera's newest picture to Workbench and this phone's own preview, and knows who wants it.
 * Slow viewers never block the camera: they simply skip to the newest picture.
 */
object FrameHub {
    class Frame(val jpeg: ByteArray, val width: Int, val height: Int, val seq: Long, val time: Long)

    private val lock = ReentrantLock()
    private val newFrame = lock.newCondition()
    private var seq = 0L

    @Volatile var latest: Frame? = null
        private set

    fun publish(jpeg: ByteArray, width: Int, height: Int) = lock.withLock {
        latest = Frame(jpeg, width, height, ++seq, System.currentTimeMillis())
        newFrame.signalAll()
    }

    /** Blocks until a frame newer than [after] exists, or the timeout passes (returns null). */
    fun awaitNewer(after: Long, timeoutMs: Long): Frame? {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        lock.withLock {
            while (true) {
                val f = latest
                if (f != null && f.seq > after) return f
                if (left <= 0L) return null
                left = newFrame.awaitNanos(left)
            }
        }
    }

    /** Blocks until a frame no older than [maxAgeMs] exists. */
    fun awaitFresh(maxAgeMs: Long, timeoutMs: Long): Frame? {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        lock.withLock {
            while (true) {
                val f = latest
                if (f != null && System.currentTimeMillis() - f.time <= maxAgeMs) return f
                if (left <= 0L) return null
                left = newFrame.awaitNanos(left)
            }
        }
    }

    fun clear() = lock.withLock {
        latest = null
        newFrame.signalAll()
    }

    val previewWatchers = AtomicInteger()
    val bytesSent = AtomicLong()
    /** When each open Workbench connection began. */
    val viewers = ConcurrentHashMap<Any, Long>()

    @Volatile private var burstUntil = 0L

    /** Called (from any thread) when someone starts wanting frames. */
    @Volatile var demandListener: (() -> Unit)? = null

    /** Workbench is watching, or asked for a picture a moment ago. */
    fun isWatched(): Boolean = viewers.isNotEmpty() || SystemClock.elapsedRealtime() < burstUntil

    fun hasDemand(): Boolean = isWatched() || previewWatchers.get() > 0

    /** Temporary demand, e.g. a snapshot request. */
    fun poke(ms: Long = 5000) {
        burstUntil = maxOf(burstUntil, SystemClock.elapsedRealtime() + ms)
        demandListener?.invoke()
    }

    fun viewerJoined(key: Any) { viewers[key] = System.currentTimeMillis(); demandListener?.invoke() }
    fun viewerLeft(key: Any) { viewers.remove(key) }
    fun previewStarted() { previewWatchers.incrementAndGet(); demandListener?.invoke() }
    fun previewStopped() { previewWatchers.decrementAndGet() }
}
