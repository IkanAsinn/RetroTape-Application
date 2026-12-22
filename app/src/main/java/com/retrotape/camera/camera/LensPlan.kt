package com.retrotape.camera.camera

import kotlin.math.exp

/**
 * Decides which lens should be under the digital zoom. The digital part (zoom / stop) never drops
 * below 1, so when zooming out the wider lens is requested early enough to be streaming by the time
 * the current one runs out of picture.
 */
class LensPlan(stops: List<Float>) {
    val stops: List<Float> = stops.sorted().ifEmpty { listOf(1f) }

    fun initial(zoom: Float): Float = stops.lastOrNull { it <= zoom } ?: stops.first()

    fun next(zoom: Float, velocity: Float, current: Float): Float {
        if (velocity > 0f) {
            val up = stops.lastOrNull { it > current * 1.02f && zoom >= it * UP_MARGIN }
            if (up != null) return up
        } else if (velocity < 0f) {
            val reach = current * exp(-velocity * SWITCH_LATENCY) * 1.04f
            if (zoom <= reach) return stops.lastOrNull { it < current * 0.98f } ?: current
        }
        return current
    }

    companion object {
        /** Overlap kept as margin for parallax correction and to avoid flip-flopping. */
        const val UP_MARGIN = 1.22f
        const val SWITCH_LATENCY = 0.45f
    }
}
