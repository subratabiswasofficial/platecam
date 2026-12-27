package com.platecam

import kotlin.math.abs

/**
 * Picks frames on a fixed beat, so the speed is right even when the sensor can only run faster:
 * 20 stays 20 with a sensor at 24 or 30.
 * Times and steps are in milliseconds. Use it from one thread.
 */
class Pace {
    private var next = 0L

    /** A frame may come a little early. A beat set at a much slower speed is ignored. */
    fun isDue(now: Long, step: Long) = now >= next - step * 2 / 5 || next - now > step * 2

    /** Call when the frame was used. After a gap the beat starts again instead of catching up. */
    fun used(now: Long, step: Long) {
        next = if (abs(now - next) > step) now + step else next + step
    }
}
