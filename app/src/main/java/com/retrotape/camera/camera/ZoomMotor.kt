package com.retrotape.camera.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * A servo zoom. Holding the rocker does not set a zoom value, it drives a motor: speed ramps up,
 * coasts to a stop on release, and eases out before the end stops. It works on ln(zoom), so the
 * picture grows at a visually constant rate at 1x as well as at 8x.
 */
class ZoomMotor(min: Float = 1f, max: Float = 8f) {
    var min = min; private set
    var max = max; private set
    /** ln units per second at full speed. */
    var maxSpeed = 0.42f
    private var pos = 0f
    private var drive = 0f            // first low-pass stage: gives a jerk-free start
    var velocity = 0f; private set
    private var held = 0f
    private var target: Float? = null

    /** -1 wide, 0 released, +1 tele. */
    @Volatile var direction = 0
        set(v) { field = v; if (v != 0) target = null }

    val zoom: Float get() = exp(pos)
    val moving: Boolean get() = abs(velocity) > 0.002f || direction != 0 || target != null

    fun setRange(lo: Float, hi: Float) {
        min = lo; max = hi
        pos = pos.coerceIn(ln(lo), ln(hi))
    }
    fun jumpTo(z: Float) { pos = ln(z.coerceIn(min, max)); velocity = 0f; drive = 0f; target = null }
    /** Eased travel, used by double tap. */
    fun glideTo(z: Float) { target = ln(z.coerceIn(min, max)) }

    fun step(dtSeconds: Float): Float {
        var left = dtSeconds.coerceIn(0f, 0.1f)
        while (left > 0f) { val dt = min(left, 0.004f); tick(dt); left -= dt }
        return zoom
    }

    private fun tick(dt: Float) {
        val lo = ln(min); val hi = ln(max)
        val t = target
        var want = when {
            t != null -> ((t - pos) * 2.1f).coerceIn(-1.6f * maxSpeed, 1.6f * maxSpeed)
            direction != 0 -> {
                held += dt
                // like a real rocker: starts at a crawl, reaches full speed after about a second
                direction * maxSpeed * (0.55f + 0.45f * min(held / 1.1f, 1f))
            }
            else -> { held = 0f; 0f }
        }
        // ease into the end stops
        val room = if (want > 0) hi - pos else pos - lo
        want = want.coerceIn(-room * 1.9f, room * 1.9f)
        drive += (want - drive) * (1f - exp(-dt / 0.085f))
        velocity += (drive - velocity) * (1f - exp(-dt / 0.085f))
        pos += velocity * dt
        if (pos <= lo || pos >= hi) { pos = pos.coerceIn(lo, hi); velocity = 0f; drive = 0f }
        if (t != null && abs(t - pos) < 0.0015f && abs(velocity) < 0.01f) { target = null }
    }
}
