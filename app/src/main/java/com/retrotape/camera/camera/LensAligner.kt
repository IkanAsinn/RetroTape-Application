package com.retrotape.camera.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Two lenses sit a centimetre apart and never agree on colour, which is what makes a lens switch
 * jump. Given the last frame of the old lens and the first of the new one at the same zoom, finds
 * the shift and the RGB gain that make them match. The renderer then fades both out.
 */
object LensAligner {
    /** shift: added to the new lens' sampling position, in uv. */
    class Match(val shiftX: Float, val shiftY: Float, val gain: FloatArray)

    val NONE = Match(0f, 0f, floatArrayOf(1f, 1f, 1f))

    fun match(old: ByteArray, new: ByteArray, w: Int, h: Int): Match {
        val sumA = FloatArray(3); val sumB = FloatArray(3)
        val a = FloatArray(w * h); val b = FloatArray(w * h)
        for (i in 0 until w * h) {
            for (c in 0..2) {
                sumA[c] += (old[i * 4 + c].toInt() and 255).toFloat()
                sumB[c] += (new[i * 4 + c].toInt() and 255).toFloat()
            }
            a[i] = luma(old, i); b[i] = luma(new, i)
        }
        val gain = FloatArray(3) { (sumA[it] / max(sumB[it], 1f)).coerceIn(0.6f, 1.7f) }
        val mean = (a.average() / max(b.average(), 1.0)).toFloat()
        for (i in b.indices) b[i] *= mean

        // coarse on a half-size grid, then refine
        val reachX = w / 9; val reachY = h / 9
        var bx = 0; var by = 0
        val zero = cost(a, b, w, h, 0, 0, 2)
        var best = zero
        for (dy in -reachY..reachY step 2) for (dx in -reachX..reachX step 2) {
            val c = cost(a, b, w, h, dx, dy, 2)
            if (c < best) { best = c; bx = dx; by = dy }
        }
        val cx = bx; val cy = by
        best = Float.MAX_VALUE
        for (dy in cy - 2..cy + 2) for (dx in cx - 2..cx + 2) {
            val c = cost(a, b, w, h, dx, dy, 1)
            if (c < best) { best = c; bx = dx; by = dy }
        }
        if (best > zero * 0.88f) return Match(0f, 0f, gain)      // no clear winner: do not nudge
        val fx = parabola(cost(a, b, w, h, bx - 1, by, 1), best, cost(a, b, w, h, bx + 1, by, 1))
        val fy = parabola(cost(a, b, w, h, bx, by - 1, 1), best, cost(a, b, w, h, bx, by + 1, 1))
        return Match((bx + fx) / w, (by + fy) / h, gain)
    }

    private fun luma(p: ByteArray, i: Int) =
        0.3f * (p[i * 4].toInt() and 255) + 0.59f * (p[i * 4 + 1].toInt() and 255) + 0.11f * (p[i * 4 + 2].toInt() and 255)

    private fun cost(a: FloatArray, b: FloatArray, w: Int, h: Int, dx: Int, dy: Int, step: Int): Float {
        var s = 0f; var n = 0
        var y = max(0, -dy)
        val yEnd = min(h, h - dy); val xEnd = min(w, w - dx)
        while (y < yEnd) {
            var x = max(0, -dx)
            while (x < xEnd) { s += abs(a[y * w + x] - b[(y + dy) * w + x + dx]); n++; x += step }
            y += step
        }
        return if (n == 0) Float.MAX_VALUE else s / n
    }

    private fun parabola(l: Float, c: Float, r: Float): Float {
        val d = l - 2 * c + r
        return if (d <= 1e-4f) 0f else (0.5f * (l - r) / d).coerceIn(-0.5f, 0.5f)
    }
}
