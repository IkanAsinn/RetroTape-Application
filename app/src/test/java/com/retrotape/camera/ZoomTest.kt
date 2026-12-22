package com.retrotape.camera

import com.retrotape.camera.camera.LensAligner
import com.retrotape.camera.camera.LensPlan
import com.retrotape.camera.camera.ZoomMotor
import com.retrotape.camera.gl.Pacer
import com.retrotape.camera.record.AudioProfile
import com.retrotape.camera.record.RetroAudio
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTest {
    private val dt = 1f / 30

    @Test fun startsAndStopsWithoutJerk() {
        val m = ZoomMotor(1f, 8f)
        val v = ArrayList<Float>()
        m.direction = 1; repeat(45) { m.step(dt); v += m.velocity }
        m.direction = 0; repeat(30) { m.step(dt); v += m.velocity }
        assertTrue("first frame must crawl: ${v[0]}", v[0] < 0.05f)
        for (i in 1 until v.size) assertTrue("speed step at $i", abs(v[i] - v[i - 1]) < 0.09f)
        assertTrue("coasts to a stop", abs(v.last()) < 0.003f)
        assertTrue("${m.zoom}", m.zoom in 1.4f..1.9f)
    }

    @Test fun easesIntoTheEndStop() {
        val m = ZoomMotor(1f, 8f)
        m.direction = 1
        var before = 1f; var lastStep = 0f
        repeat(400) { val z = m.step(dt); val s = ln(z / before); assertTrue(s >= -1e-5f); if (z > 7.9f) lastStep = maxOf(lastStep, s); before = z }
        assertEquals(8f, m.zoom, 0.02f)
        assertTrue("no bump at the end: $lastStep", lastStep < 0.006f)
    }

    @Test fun frameRateDoesNotChangeTheSpeed() {
        val a = ZoomMotor(); val b = ZoomMotor()
        a.direction = 1; b.direction = 1
        repeat(60) { a.step(1f / 30) }; repeat(20) { b.step(1f / 10) }
        assertEquals(a.zoom, b.zoom, 0.01f)
    }

    @Test fun lowerFrameRatesAreEvenAndExact() {
        for (cam in listOf(30, 60)) for (fps in RetroStyle.entries.flatMap { it.rates }.toSet().filter { it <= cam }) {
            val p = Pacer()
            val kept = (0 until cam * 20).map { 1_000_000_000L + it * 1_000_000_000L / cam }.filter { p.take(it, fps) }
            assertEquals("$fps of $cam", fps * 20.0, kept.size.toDouble(), 1.0)
            val gaps = kept.zipWithNext { a, b -> (b - a) / 1e9 }
            assertTrue("$fps of $cam: ${gaps.min()}..${gaps.max()}", gaps.all { abs(it - 1.0 / fps) < 1.01 / cam })
        }
    }

    @Test fun everyFormatOffersItsOwnRateAndLowerOnes() {
        for (s in RetroStyle.entries) { assertTrue(s.fps in s.rates); assertEquals(5, s.rates.last()); assertEquals(s.rates.sortedDescending(), s.rates) }
        assertTrue(RetroStyle.entries.all { (60 in it.rates) == (it.fps == 30) })
    }

    /** Simulates a phone whose lens change lands 6 frames after it was requested. */
    @Test fun lensChangesNeverBreakTheZoom() {
        for (speed in floatArrayOf(0.22f, 0.42f, 0.75f)) {
            val plan = LensPlan(listOf(0.6f, 1f, 3f))
            val m = ZoomMotor(0.6f, 20f).apply { maxSpeed = speed }
            var lens = 1f; var asked = 1f; var askedAt = 0; var changes = 0; var prev = 1f
            for (dir in intArrayOf(1, -1, 1)) for (f in 0 until 500) {
                m.direction = dir
                val z = m.step(dt)
                if (asked != lens && ++askedAt >= 6) { lens = asked; changes++ }
                assertTrue("wide lens too late: zoom $z on ${lens}x at speed $speed", z >= lens * 0.999f)
                assertTrue("jump $prev -> $z", abs(ln(z / prev)) < 0.03f)
                prev = z
                if (asked == lens) { val n = plan.next(z, m.velocity, asked); if (n != asked) { asked = n; askedAt = 0 } }
            }
            assertEquals("each boundary once per sweep", 5, changes)
        }
    }

    @Test fun alignerFindsParallaxAndColour() {
        val w = 160; val h = 120
        fun img(dx: Float, dy: Float, g: FloatArray) = ByteArray(w * h * 4).also {
            for (y in 0 until h) for (x in 0 until w) {
                val u = x - dx; val v = y - dy
                val l = 110 + 40 * sin(u * 0.21) + 30 * sin(v * 0.33 + u * 0.05) + 20 * sin(u * 0.63 + v * 0.4)
                for (c in 0..2) it[(y * w + x) * 4 + c] = (l * g[c]).toInt().coerceIn(0, 255).toByte()
            }
        }
        val m = LensAligner.match(img(0f, 0f, floatArrayOf(1f, 1f, 1f)), img(9f, -5f, floatArrayOf(0.8f, 0.9f, 1.05f)), w, h)
        assertEquals(9f / w, m.shiftX, 0.6f / w); assertEquals(-5f / h, m.shiftY, 0.6f / h)
        assertEquals(1.25f, m.gain[0], 0.05f); assertEquals(0.95f, m.gain[2], 0.05f)
    }

    @Test fun retroAudioStaysInRangeAndAudible() {
        for (p in AudioProfile.entries) {
            val d = RetroAudio(p, 44100).apply { wear = 1f }
            val b = ShortArray(44100) { (sin(it * 2 * Math.PI * 800 / 44100) * 12000).toInt().toShort() }
            d.process(b, b.size)
            val rms = kotlin.math.sqrt(b.drop(8000).map { it.toDouble() * it }.average())
            assertTrue("$p rms $rms", rms in 2000.0..30000.0)
        }
    }
}
