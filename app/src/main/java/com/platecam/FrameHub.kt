package com.platecam

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Single-slot, latest-frame-wins exchange between the encoder and its consumers.
 * Slow clients never block the camera: they simply skip to the newest frame.
 */
open class FrameSlot {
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
}

/** PlateCam's own feed (web viewer, OctoPrint, in-app preview), plus who currently wants frames. */
object FrameHub : FrameSlot() {
    /** Frames for "Share to Workbench": 720p at most, about 10 fps. */
    val share = FrameSlot()

    val streamClients = AtomicInteger()
    val previewWatchers = AtomicInteger()
    val shareClients = AtomicInteger()
    val bytesSent = AtomicLong()
    /** Everyone receiving video, keyed by connection. */
    val viewers = ConcurrentHashMap<Any, Viewer>()

    @Volatile private var burstUntil = 0L
    @Volatile private var shareBurstUntil = 0L

    /** Called (from any thread) when someone starts wanting frames. */
    @Volatile var demandListener: (() -> Unit)? = null

    fun hasMainDemand(): Boolean =
        streamClients.get() > 0 || previewWatchers.get() > 0 || SystemClock.elapsedRealtime() < burstUntil

    fun hasShareDemand(): Boolean =
        shareClients.get() > 0 || SystemClock.elapsedRealtime() < shareBurstUntil

    fun hasDemand(): Boolean = hasMainDemand() || hasShareDemand()

    /** Temporary demand, e.g. a snapshot request. */
    fun poke(ms: Long = 4000) {
        burstUntil = maxOf(burstUntil, SystemClock.elapsedRealtime() + ms)
        demandListener?.invoke()
    }

    fun pokeShare(ms: Long = 5000) {
        shareBurstUntil = maxOf(shareBurstUntil, SystemClock.elapsedRealtime() + ms)
        demandListener?.invoke()
    }

    fun clientJoined() { streamClients.incrementAndGet(); demandListener?.invoke() }
    fun clientLeft() { streamClients.decrementAndGet() }
    fun previewStarted() { previewWatchers.incrementAndGet(); demandListener?.invoke() }
    fun previewStopped() { previewWatchers.decrementAndGet() }
    fun shareJoined() { shareClients.incrementAndGet(); demandListener?.invoke() }
    fun shareLeft() { shareClients.decrementAndGet() }
}
