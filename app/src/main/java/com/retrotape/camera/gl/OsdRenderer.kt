package com.retrotape.camera.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import com.retrotape.camera.Look
import com.retrotape.camera.Osd
import com.retrotape.camera.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Draws date, time and title the way the character generator of each format did. */
class OsdRenderer(ctx: Context) {
    private val vcr = ctx.resources.getFont(R.font.vt323)
    private val blocky = ctx.resources.getFont(R.font.silkscreen)
    private val mono = ctx.resources.getFont(R.font.share_tech_mono)
    val fonts = listOf(vcr, blocky, mono)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var bmp: Bitmap? = null
    private var key: Any? = null
    private var tex: BitmapTexture? = null
    private var titleKey: Any? = null
    private var titleSince = 0.0

    private fun fmt(p: String, d: Date) = SimpleDateFormat(p, Locale.US).format(d).uppercase(Locale.US)

    /** Returns the texture id, or 0 if there is nothing to draw. */
    fun update(look: Look, w: Int, h: Int, now: Date, seconds: Double): Int {
        val t = look.title
        val showTitle = t.on && t.text.isNotBlank()
        val showDate = look.showDate && look.style.osd != Osd.NONE
        if (!showTitle && !showDate) { key = null; return 0 }
        val tk = Triple(t.text, t.motion, t.on)
        if (tk != titleKey) { titleKey = tk; titleSince = seconds }
        val age = (seconds - titleSince).toFloat()
        val tick = if (showTitle && t.motion != 0 && age < ANIM) (age * 30).toInt() else -1
        val k = listOf(look.style, w, h, if (showDate) now.time / 1000 else 0, if (showTitle) t else null, tick)
        if (k == key) return tex!!.id
        key = k
        val b = bmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp = it }
        val c = Canvas(b)
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (showDate) date(c, look, now, w.toFloat(), h.toFloat())
        if (showTitle) title(c, look, w.toFloat(), h.toFloat(), age)
        val tx = tex ?: BitmapTexture().also { tex = it }
        tx.upload(b)
        return tx.id
    }

    private fun line(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, shadow: Float = 0.055f) {
        paint.textSize = size
        paint.textAlign = align
        if (shadow > 0) {
            paint.color = 0xD0000000.toInt()
            c.drawText(s, x + size * shadow, y + size * shadow, paint)
        }
        paint.color = color
        c.drawText(s, x, y, paint)
    }

    private fun date(c: Canvas, look: Look, d: Date, w: Float, h: Float) {
        paint.typeface = vcr
        val u = h / 480f
        when (look.style.osd) {
            Osd.TAPE -> {
                line(c, fmt("a", d) + "  " + fmt("h:mm", d).padStart(5), 58 * u, h - 92 * u, 46 * u, WHITE)
                line(c, fmt("MMM.dd yyyy", d), 58 * u, h - 54 * u, 46 * u, WHITE)
            }
            Osd.DV -> {
                line(c, fmt("h:mm:ss a", d), w - 34 * u, h - 66 * u, 34 * u, WHITE, Paint.Align.RIGHT)
                line(c, fmt("MMM. d yyyy", d), w - 34 * u, h - 36 * u, 34 * u, WHITE, Paint.Align.RIGHT)
            }
            Osd.STAMP -> {
                val s = "'" + fmt("yy M d", d).split(" ").joinToString(" ") { it.padStart(2) }
                paint.setShadowLayer(5 * u, 0f, 0f, 0xB0FF5A00.toInt())
                line(c, s, w - 44 * u, h - 40 * u, 40 * u, 0xFFFFA040.toInt(), Paint.Align.RIGHT, 0f)
                paint.clearShadowLayer()
            }
            Osd.CCTV -> {
                line(c, "CAM 01", 26 * u, 46 * u, 32 * u, WHITE)
                line(c, fmt("yyyy-MM-dd  HH:mm:ss", d), w - 26 * u, 46 * u, 32 * u, WHITE, Paint.Align.RIGHT)
            }
            Osd.NONE -> Unit
        }
    }

    private fun title(c: Canvas, look: Look, w: Float, h: Float, age: Float) {
        val t = look.title
        paint.typeface = fonts[t.font.coerceIn(fonts.indices)]
        val size = h / 480f * SIZE * t.size * (if (t.font == 1) 0.72f else 1f)
        paint.textSize = size
        var lines = t.text.uppercase().split("\n")
        val p = min(1f, max(0f, age / ANIM))
        var dx = 0f; var dy = 0f
        when (t.motion) {
            1 -> dy = (1 - p) * h * 1.05f                                   // roll up
            2 -> dx = (1 - p) * w * 1.05f                                   // crawl in
            3 -> {                                                          // typewriter
                var n = (t.text.length * p + 0.001f).toInt()
                lines = lines.map { l -> l.take(n).also { n = max(0, n - l.length) } }
            }
        }
        val lead = size * 0.86f
        var y = t.y * h - (lines.size - 1) * lead / 2 + size * 0.28f + dy
        for (l in lines) {
            line(c, l, t.x * w + dx, y, size, COLORS[t.color.coerceIn(COLORS.indices)], Paint.Align.CENTER)
            y += lead
        }
    }

    fun release() { tex?.release(); tex = null; key = null }

    companion object {
        const val WHITE = 0xFFF2F2F0.toInt()
        const val SIZE = 58f
        const val ANIM = 2.2f
        val COLORS = intArrayOf(WHITE, 0xFFF5D90A.toInt(), 0xFF36E0E8.toInt(), 0xFF4BE36A.toInt(), 0xFFF25BC8.toInt(), 0xFFF0402F.toInt(), 0xFF4C7DF5.toInt())
    }
}
