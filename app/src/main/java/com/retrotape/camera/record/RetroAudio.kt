package com.retrotape.camera.record

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/**
 * What the sound path of each format does.
 * @param rate internal sample rate (AMR phones: 8 kHz), 0 = full
 * @param wow slow pitch drift, @param flutter fast pitch drift (relative)
 */
enum class AudioProfile(
    val low: Float, val high: Float, val drive: Float, val hiss: Float, val wow: Float, val flutter: Float,
    val rate: Int, val hum: Float, val clatter: Float,
) {
    VHS(90f, 7200f, 1.7f, 0.0075f, 0.0016f, 0.0006f, 0, 0.0016f, 0f),
    HI8(60f, 11500f, 1.4f, 0.0035f, 0.0006f, 0.0003f, 0, 0f, 0f),
    DV(50f, 14500f, 1.2f, 0.0014f, 0f, 0f, 0, 0f, 0f),
    AMR(220f, 3300f, 2.2f, 0.0030f, 0f, 0f, 8000, 0f, 0f),
    CCD(160f, 5200f, 1.9f, 0.0045f, 0f, 0f, 11025, 0f, 0f),
    FILM(180f, 4600f, 1.8f, 0.0060f, 0.0022f, 0.0011f, 0, 0.0010f, 0.050f),
    CCTV(260f, 3600f, 2.4f, 0.0120f, 0f, 0f, 11025, 0.0060f, 0f),
}

/** Mono, streaming, allocation free after construction. */
class RetroAudio(private val p: AudioProfile, private val sampleRate: Int, seed: Int = 1) {
    @Volatile var wear = 0.3f
    @Volatile var glitch = 0f
    private val rnd = Random(seed)

    private class Biquad(private val b0: Float, private val b1: Float, private val b2: Float, private val a1: Float, private val a2: Float) {
        private var z1 = 0f; private var z2 = 0f
        fun run(x: Float): Float { val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y }
    }
    private fun filter(freq: Float, high: Boolean): Biquad {
        val w = 2 * PI * freq.coerceAtMost(sampleRate * 0.45f) / sampleRate
        val a = sin(w) / (2 * 0.707); val c = cos(w); val a0 = 1 + a
        val m = if (high) (1 + c) else (1 - c)
        return Biquad((m / 2 / a0).toFloat(), ((if (high) -m else m) / a0).toFloat(), (m / 2 / a0).toFloat(), (-2 * c / a0).toFloat(), ((1 - a) / a0).toFloat())
    }
    private val hp = filter(p.low, true)
    private val lp1 = filter(p.high, false)
    private val lp2 = filter(p.high, false)
    private val post = filter(p.high * 1.15f, false)
    private val hissTone = filter(900f, true)
    private val clack = filter(1400f, true)

    private val delay = FloatArray(4096)
    private var w = 0
    private var n = 0L
    private var held = 0f
    private var phase = 0f
    private var drop = 1f
    private var dropTo = 1f
    private var wobble = 0f
    private var env = 0f
    private var tick = 0f
    private var tickAge = 1e9f

    fun process(buf: ShortArray, count: Int) {
        for (i in 0 until count) buf[i] = (one(buf[i] / 32768f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
    }

    private fun one(input: Float): Float {
        val t = n.toDouble() / sampleRate
        n++
        var x = lp2.run(lp1.run(hp.run(input)))
        // automatic level control: quiet scenes pump up, loud ones squash
        env += (abs(x) - env) * (if (abs(x) > env) 0.004f else 0.00006f)
        x *= 1f + 0.7f / (1f + env * 14f)
        x = tanh(x * p.drive) / tanh(p.drive)

        // transport: a delay line read at an unsteady speed
        delay[w] = x
        val depth = p.wow * (0.6f + 2.2f * wear)
        wobble += (rnd.nextFloat() - 0.5f) * 0.02f; wobble *= 0.9997f
        if (p.wow > 0f || glitch > 0.01f) {
            val d = 900.0 +
                depth * sampleRate * 0.14 * sin(2 * PI * 0.55 * t) +
                p.flutter * sampleRate * 0.02 * sin(2 * PI * 9.2 * t) +
                (glitch * 520.0 * sin(2 * PI * 2.3 * t)) + wobble * depth * 4000
            x = tap(d.coerceIn(2.0, 4000.0))
        }
        w = (w + 1) and 4095

        // dropouts
        if (n % (sampleRate / 50) == 0L) {
            val risk = 0.002f + 0.03f * wear * wear + 0.45f * glitch
            dropTo = if (p.wow > 0f || glitch > 0.01f) (if (rnd.nextFloat() < risk) rnd.nextFloat() * 0.4f else 1f) else 1f
        }
        drop += (dropTo - drop) * 0.01f
        x *= drop

        val white = rnd.nextFloat() * 2f - 1f
        x += hissTone.run(white) * p.hiss * (0.5f + 1.6f * wear + 7f * glitch)
        if (p.hum > 0f) x += p.hum * (sin(2 * PI * 50 * t) + 0.5 * sin(2 * PI * 150 * t)).toFloat()
        if (p.clatter > 0f) {                     // 18 fps projector: claw, then shutter
            val f = (t * 18.0) % 1.0
            if (f < 0.5 && tick != 1f) { tick = 1f; tickAge = 0f } else if (f >= 0.5 && tick != 2f) { tick = 2f; tickAge = 0f }
            tickAge += 1f
            x += clack.run(white * exp(-tickAge / (sampleRate * 0.006f))) * p.clatter * (if (tick == 1f) 1f else 0.5f)
        }

        if (p.rate > 0) {                         // telephone-grade converter
            phase += p.rate.toFloat() / sampleRate
            if (phase >= 1f) { phase -= 1f; held = companded(x) }
            x = post.run(held)
        }
        return (x * 0.92f).coerceIn(-1f, 1f)
    }

    private fun companded(x: Float): Float {      // ~6 bit log quantiser
        val s = if (x < 0) -1f else 1f
        val m = (kotlin.math.ln(1 + 255 * abs(x).coerceAtMost(1f)) / LN256 * 48f).toInt() / 48f
        return s * (256f.pow(m) - 1f) / 255f
    }

    private fun tap(d: Double): Float {
        val r = w - d; val i = kotlin.math.floor(r).toInt(); val f = (r - i).toFloat()
        return delay[i and 4095] * (1 - f) + delay[(i + 1) and 4095] * f
    }

    private companion object { val LN256 = kotlin.math.ln(256f) }
}
