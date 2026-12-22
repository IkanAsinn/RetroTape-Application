package com.retrotape.camera.gl

import kotlin.math.abs

/** Thins a stream of frames down to a lower rate by dropping, never blending. Times in ns. */
class Pacer {
    private var next = 0L
    private var last = 0L

    fun reset() { next = 0L; last = 0L }

    /** true if the frame taken at [ts] belongs to a [fps] stream */
    fun take(ts: Long, fps: Int): Boolean {
        val step = 1_000_000_000L / fps
        // of the source frames around the due time, take the nearest
        val slack = if (last == 0L) step / 3 else (ts - last).coerceIn(0L, step) / 2
        last = ts
        if (next != 0L && ts < next - slack && ts > next - 3 * step) return false
        next = if (next == 0L || abs(ts - next) > 2 * step) ts + step else next + step
        return true
    }
}
