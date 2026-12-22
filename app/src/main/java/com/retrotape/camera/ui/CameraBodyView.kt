package com.retrotape.camera.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.retrotape.camera.R
import com.retrotape.camera.RetroStyle
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.min

/**
 * The camera you hold: housing, buttons and the information the viewfinder shows but does not
 * record. The picture itself is a SurfaceView behind the hole at [finder].
 */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class CameraBodyView(ctx: Context, private val sprites: Sprites) : View(ctx) {
    interface Host {
        fun onPress(id: String)
        fun onRelease(id: String)
        fun onLongPress(id: String)
        fun onFinderTap(x: Float, y: Float)
        fun onFinderHold(x: Float, y: Float, active: Boolean)
        /** true if the title was grabbed at this point */
        fun onTitleGrab(x: Float, y: Float): Boolean
        fun onTitleDrag(dx: Float, dy: Float)
        fun onFinderRect(r: RectF)
    }

    class State {
        var recording = false; var paused = false; var busy = false
        var elapsedMs = 0L; var zoom = 1f; var zoomMin = 1f; var zoomMax = 8f; var zoomShown = false
        var light = false; var title = false; var selfie = false; var battery = 1f
        var message: String? = null; var info = true
    }

    private class Btn(
        val id: String, val sprite: String, val cx: Float, val cy: Float, val w: Float, val h: Float,
        val label: String? = null, val accent: Boolean = false, val glyph: String? = null, val caption: String? = null, val glyphColor: Int? = null,
    ) {
        fun box(grow: Float = 0f) = RectF(cx - w / 2 - grow, cy - h / 2 - grow, cx + w / 2 + grow, cy + h / 2 + grow)
    }

    var host: Host? = null
    val state = State()
    var style = RetroStyle.VHS; private set
    private var wide = false
    private var skin = Skin.of(style)
    val finder = RectF()
    private var u = 1f
    private var insetL = 0f; private var insetR = 0f; private var insetT = 0f
    private var btns = listOf<Btn>()
    private val held = HashMap<Int, String>()
    private var body: Bitmap? = null
    private val halos = HashMap<String, Bitmap>()
    private val bold: Typeface = resources.getFont(R.font.barlow_bold)
    private val semi: Typeface = resources.getFont(R.font.barlow_semibold)
    private val osd: Typeface = resources.getFont(R.font.vt323)
    private val pixel: Typeface = resources.getFont(R.font.silkscreen)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var blinkAt = 0L
    /** shutter closes for a moment */
    fun blink() { blinkAt = System.currentTimeMillis(); invalidate(); postInvalidateDelayed(BLINK + 5) }
    private var focusAt = 0L; private var focusX = 0f; private var focusY = 0f
    private var longFired = false

    fun setStyle(s: RetroStyle, w: Boolean) {
        if (s == style && w == wide && body != null) return
        style = s; wide = w; skin = Skin.of(s); held.clear(); build()
    }

    fun setInsets(l: Int, t: Int, r: Int) {
        if (l.toFloat() == insetL && t.toFloat() == insetT && r.toFloat() == insetR) return
        insetL = l.toFloat(); insetT = t.toFloat(); insetR = r.toFloat(); build()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { build() }

    // ---------------------------------------------------------------- layout ---
    private fun build() {
        // the activity rotates a moment after the format changes: wait for the matching shape
        if (width == 0 || height == 0 || (height > width) != style.portraitBody) return
        if (style.portraitBody) layoutPhone() else layoutCamcorder()
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        paintBody(Canvas(b))
        body = b; halos.clear()
        host?.onFinderRect(RectF(finder))
        invalidate()
    }

    private fun layoutCamcorder() {
        val w = width.toFloat(); val h = height.toFloat()
        u = h / 360f
        val ratio = style.outWidth(wide).toFloat() / style.outH
        val minPanel = 92 * u
        val sideL = minPanel + insetL; val sideR = minPanel + insetR
        val margin = 7 * u
        var fh = h - 2 * margin; var fw = fh * ratio
        val room = w - sideL - sideR
        if (fw > room) { fw = room; fh = fw / ratio }
        val left = ((w - fw) / 2).coerceIn(sideL, w - sideR - fw)
        finder.set(left, (h - fh) / 2, left + fw, (h + fh) / 2)
        val lx = (insetL + finder.left - margin) / 2; val rx = (finder.right + margin + w - insetR) / 2
        val s = skin
        btns = listOf(
            Btn("selfie", s.small, lx, 38 * u, 80 * u, 42.7f * u, "SELFIE"),
            Btn("format", s.format, lx, 97 * u, 80 * u, 42.7f * u, "FORMAT"),
            Btn("menu", s.menu, lx, 165 * u, 66 * u, 66 * u, "MENU"),
            Btn("tele", s.key, lx, 246 * u, 66 * u, 66 * u, "ZOOM", glyph = "T"),
            Btn("wide", s.key, lx, 311 * u, 66 * u, 66 * u, glyph = "W"),
            Btn("light", s.small, rx, 38 * u, 80 * u, 42.7f * u, "LIGHT", true),
            Btn("titler", s.titler, rx, 95 * u, 80 * u, 42.7f * u, "TITLER", true),
            Btn("rec", s.rec, rx, 173 * u, 86 * u, 86 * u, "REC", true),
            Btn("photo", s.small, rx, 251 * u, 80 * u, 42.7f * u, "PHOTO", true),
            Btn("play", s.key, rx, 317 * u, 60 * u, 60 * u, "PLAY", true, glyph = "\u25B6"),
        )
    }

    private fun layoutPhone() {
        val top = insetT * 0.6f
        u = min(width / 360f, (height - top) / 768f)
        val cx = width / 2f
        fun x(v: Float) = cx + (v - 180) * u
        fun y(v: Float) = top + (height - top - 768 * u) * 0.45f + v * u
        finder.set(x(36f), y(98f), x(324f), y(98f) + 288 * u * style.outH / style.outW)
        val keys = listOf("1" to "SELFIE", "2" to "LIGHT", "3" to "TITLE", "4" to "PHOTO", "5" to "FORMAT", "6" to "", "7" to "", "8" to "", "9" to "", "*" to "", "0" to "", "#" to "")
        val act = mapOf("1" to "selfie", "2" to "light", "3" to "titler", "4" to "photo", "5" to "format")
        btns = listOf(
            Btn("menu", "key", x(56f), y(422f), 88 * u, 44 * u, glyph = "\u2014"),
            Btn("play", "key", x(304f), y(422f), 88 * u, 44 * u, glyph = "\u2014"),
            Btn("light", "key", x(56f), y(516f), 88 * u, 44 * u, glyph = "\u25CF", glyphColor = 0xFF1E9A48.toInt()),
            Btn("format", "key", x(304f), y(516f), 88 * u, 44 * u, glyph = "\u25CF", glyphColor = 0xFFC22A22.toInt()),
            Btn("dpad", "dpad", x(180f), y(470f), 176 * u, 145 * u),
        ) + keys.mapIndexed { i, (k, c) ->
            Btn(act[k] ?: "dtmf$k", "key", x(180f + (i % 3 - 1) * 106), y(580f + (i / 3) * 48 - (if (i % 3 == 1) 0 else 4)), 98 * u, 49 * u, glyph = k, caption = c)
        }
    }

    // ---------------------------------------------------------------- housing ---
    private fun paintBody(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        p.reset(); p.isAntiAlias = true; p.isFilterBitmap = true
        val tile = sprites.raw(skin.material)
        p.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            val k = resources.displayMetrics.density / 2.9f
            setLocalMatrix(Matrix().apply { setScale(k, k) })
        }
        c.drawRect(0f, 0f, w, h, p)
        p.shader = null
        if (style.portraitBody) phoneShell(c, w, h) else camcorderShell(c, w, h)
        for (b in btns) decorate(c, b)
        bezel(c)
    }

    private fun shade(c: Canvas, r: RectF, x0: Float, y0: Float, x1: Float, y1: Float, colors: IntArray, stops: FloatArray?) {
        p.shader = LinearGradient(x0, y0, x1, y1, colors, stops, Shader.TileMode.CLAMP)
        c.drawRect(r, p); p.shader = null
    }

    private fun camcorderShell(c: Canvas, w: Float, h: Float) {
        val all = RectF(0f, 0f, w, h)
        shade(c, all, 0f, 0f, 0f, h, intArrayOf(0x30FFFFFF, 0x0AFFFFFF, 0x00000000, 0x50000000), floatArrayOf(0f, 0.05f, 0.45f, 1f))
        // the housing curves away at both ends
        shade(c, all, 0f, 0f, w, 0f, intArrayOf(0x90000000.toInt(), 0x00000000, 0x00000000, 0x90000000.toInt()), floatArrayOf(0f, 0.045f, 0.955f, 1f))
        // part lines between grip, monitor and control panel
        for (x in floatArrayOf(finder.left - 14 * u, finder.right + 14 * u)) groove(c, x, 0f, x, h)
        p.textAlign = Paint.Align.CENTER
        // only where it clears the REC button
        if (btns.first { it.id == "rec" }.box().left > finder.right + 33 * u) p.save(c) {
            c.rotate(90f, finder.right + 25 * u, h / 2)
            engraved(c, "RETROTAPE  ${skin.model}", finder.right + 25 * u, h / 2 + 3 * u, 9.5f * u, semi, skin.label, 0.18f)
        }
        val room = finder.left - insetL
        if (room > 122 * u) {
            p.save(c) {
                c.rotate(-90f, finder.left - 25 * u, h / 2)
                engraved(c, skin.tagline, finder.left - 25 * u, h / 2 + 3 * u, 9.5f * u, semi, skin.label, 0.18f)
            }
            for (y in floatArrayOf(14 * u, h - 14 * u)) { screw(c, insetL + 14 * u, y); screw(c, w - insetR - 14 * u, y) }
        }
    }

    private inline fun Paint.save(c: Canvas, f: () -> Unit) { val n = c.save(); f(); c.restoreToCount(n) }

    private fun phoneShell(c: Canvas, w: Float, h: Float) {
        val all = RectF(0f, 0f, w, h)
        shade(c, all, 0f, 0f, w, 0f, intArrayOf(0xC0000000.toInt(), 0x30FFFFFF, 0x18FFFFFF, 0x00000000, 0xB0000000.toInt()), floatArrayOf(0f, 0.05f, 0.14f, 0.86f, 1f))
        shade(c, all, 0f, 0f, 0f, h, intArrayOf(0x46FFFFFF, 0x10FFFFFF, 0x00000000, 0x66000000), floatArrayOf(0f, 0.08f, 0.55f, 1f))
        // earpiece
        val ey = finder.top - 64 * u
        val slot = RectF(w / 2 - 30 * u, ey - 4 * u, w / 2 + 30 * u, ey + 4 * u)
        p.color = 0x50FFFFFF; c.drawRoundRect(RectF(slot).apply { offset(0f, 1.2f * u) }, 4 * u, 4 * u, p)
        p.color = 0xFF07080A.toInt(); c.drawRoundRect(slot, 4 * u, 4 * u, p)
        p.color = 0xFF3A3F46.toInt()
        for (i in -8..8) for (j in -1..1) c.drawCircle(w / 2 + i * 3.2f * u, ey + j * 2.4f * u, 0.7f * u, p)
        // glossy front window
        val g = RectF(finder.left - 20 * u, finder.top - 48 * u, finder.right + 20 * u, finder.bottom + 38 * u)
        p.color = 0x70FFFFFF; c.drawRoundRect(RectF(g).apply { inset(-1.6f * u, -1.6f * u); offset(0f, 1f * u) }, 23 * u, 23 * u, p)
        p.color = 0xB0000000.toInt(); c.drawRoundRect(RectF(g).apply { inset(-1.4f * u, -1.4f * u) }, 22 * u, 22 * u, p)
        p.shader = LinearGradient(0f, g.top, 0f, g.bottom, intArrayOf(0xFF24272C.toInt(), 0xFF0C0D10.toInt(), 0xFF050607.toInt()), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(g, 21 * u, 21 * u, p); p.shader = null
        val gloss = Path().apply { moveTo(g.left, g.top); lineTo(g.right, g.top); lineTo(g.right, g.top + 26 * u); lineTo(g.left, g.top + 170 * u); close() }
        p.save(c) {
            c.clipPath(Path().apply { addRoundRect(g, 21 * u, 21 * u, Path.Direction.CW) })
            p.shader = LinearGradient(g.left, g.top, g.left + 80 * u, g.top + 170 * u, 0x2CFFFFFF, 0x04FFFFFF, Shader.TileMode.CLAMP)
            c.drawPath(gloss, p); p.shader = null
        }
        p.textAlign = Paint.Align.CENTER; p.typeface = bold; p.textSize = 15 * u; p.letterSpacing = 0.14f; p.color = 0xFFD5DCE4.toInt()
        c.drawText("RETROTAPE", w / 2, g.top + 21 * u, p); p.letterSpacing = 0f
        // status and soft-key bars belong to the LCD
        p.color = 0xFF1B2733.toInt()
        c.drawRect(finder.left, finder.top - 20 * u, finder.right, finder.top, p)
        c.drawRect(finder.left, finder.bottom, finder.right, finder.bottom + 24 * u, p)
    }

    private fun groove(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
        p.strokeWidth = 1.6f * u; p.color = 0xB0000000.toInt(); c.drawLine(x0, y0, x1, y1, p)
        p.strokeWidth = 0.8f * u; p.color = 0x38FFFFFF; c.drawLine(x0 + 1.4f * u, y0, x1 + 1.4f * u, y1, p)
    }

    private fun screw(c: Canvas, x: Float, y: Float) {
        val r = 4.6f * u
        p.color = 0x90000000.toInt(); c.drawCircle(x, y, r * 1.3f, p)
        p.color = 0x40FFFFFF; c.drawArc(x - r * 1.3f, y - r * 1.3f, x + r * 1.3f, y + r * 1.3f, 20f, 140f, false, p.apply { style = Paint.Style.STROKE; strokeWidth = 0.7f * u })
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(x - r, y - r, x + r, y + r, intArrayOf(0xFFB9BCC0.toInt(), 0xFF5B5E62.toInt(), 0xFF8C8F93.toInt()), null, Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null
        p.color = 0xD0101113.toInt(); p.strokeWidth = 1.3f * u
        val a = (x * 0.7f + y).toDouble(); val dx = (Math.cos(a) * r * 0.7).toFloat(); val dy = (Math.sin(a) * r * 0.7).toFloat()
        c.drawLine(x - dx, y - dy, x + dx, y + dy, p); c.drawLine(x + dy, y - dx, x - dy, y + dx, p)
    }

    private fun engraved(c: Canvas, s: String, x: Float, y: Float, size: Float, f: Typeface, color: Int, spacing: Float = 0.04f) {
        p.typeface = f; p.textSize = size; p.letterSpacing = spacing
        val dark = (color shr 8 and 255) < 128
        p.color = if (dark) 0x60FFFFFF else 0xA0000000.toInt()
        c.drawText(s, x, y + (if (dark) 0.8f else -0.7f) * u, p)
        p.color = color; c.drawText(s, x, y, p)
        p.letterSpacing = 0f
    }

    /** printed label above a button */
    private fun decorate(c: Canvas, b: Btn) {
        if (b.label == null) return
        p.textAlign = Paint.Align.CENTER
        engraved(c, b.label, b.cx, b.cy - b.h / 2 - 0.5f * u, 12.5f * u, bold, if (b.accent) skin.accent else skin.label)
    }

    private fun bezel(c: Canvas) {
        if (!style.portraitBody) {
            val r = RectF(finder).apply { inset(-9 * u, -9 * u) }
            val rad = 13 * u
            p.color = 0x48FFFFFF; c.drawRoundRect(RectF(r).apply { inset(-1.2f * u, -1.2f * u); offset(0f, 1.2f * u) }, rad, rad, p)
            p.color = 0xE0000000.toInt(); c.drawRoundRect(RectF(r).apply { inset(-1.3f * u, -1.3f * u) }, rad, rad, p)
            p.shader = if (skin.chromeBezel)
                LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(0xFFF0F1F2.toInt(), 0xFF8E9297.toInt(), 0xFFC9CCD0.toInt(), 0xFF5C6066.toInt()), floatArrayOf(0f, 0.35f, 0.62f, 1f), Shader.TileMode.CLAMP)
            else LinearGradient(0f, r.top, 0f, r.bottom, intArrayOf(0xFF35373B.toInt(), 0xFF18191B.toInt(), 0xFF0E0F10.toInt()), null, Shader.TileMode.CLAMP)
            c.drawRoundRect(r, rad, rad, p); p.shader = null
            p.color = 0xFF050505.toInt()
            c.drawRoundRect(RectF(finder).apply { inset(-4 * u, -4 * u) }, 8 * u, 8 * u, p)
        }
    }

    // ---------------------------------------------------------------- drawing ---
    override fun onDraw(c: Canvas) {
        val b = body
        if (b == null || b.width != width || b.height != height) { c.drawColor(0xFF111214.toInt()); return }
        val n = c.save()
        c.clipOutRect(finder)
        c.drawBitmap(b, 0f, 0f, null)
        // glow first: it must not wash over the next key or the print beside it
        val on = btns.filter { lit(it) }
        if (on.isNotEmpty()) {
            for (k in on) halo(k).let { c.drawBitmap(it, k.cx - it.width / 2f, k.cy - it.height / 2f, null) }
            for (k in btns) decorate(c, k)
        }
        for (k in btns) drawButton(c, k)
        if (style.portraitBody) phoneBars(c)
        c.restoreToCount(n)
        drawFinder(c)
        if (state.recording || state.busy) postInvalidateDelayed(100)
        else if (System.currentTimeMillis() - focusAt < 900) postInvalidateDelayed(40)
    }

    private fun drawButton(c: Canvas, b: Btn) {
        val down = held.containsValue(b.id) || (b.id == "dpad" && held.values.any { it in DPAD })
        p.color = -1; p.shader = null
        c.drawBitmap(sprites.button(b.sprite, down), null, b.box(), p)
        if (lit(b)) backlight(c, b)
        if (state.recording && (b.id == "rec" || b.id == "dpad")) stopKey(c, b, down)
        var g = b.glyph ?: return
        if (b.id == "play" && !style.portraitBody && state.recording) g = if (state.paused) "\u25B6" else "II"
        val dy = if (down) 0.8f * u else 0f
        p.typeface = bold; p.textAlign = Paint.Align.CENTER
        val phone = style.portraitBody
        val size = if (!phone) (if (g == "\u25B6") 19 else if (g == "II") 22 else 32) * u else (if (b.glyphColor != null) 15 else 21) * u
        p.textSize = size
        val hasCap = !b.caption.isNullOrEmpty()
        val x = if (hasCap) b.cx - 21 * u else b.cx
        val y = b.cy + size * 0.35f + dy
        p.color = if (skin.glyphLight) 0x80FFFFFF.toInt() else 0xB0000000.toInt()
        c.drawText(g, x, y + (if (skin.glyphLight) 0.9f else -0.9f) * u, p)
        p.color = b.glyphColor ?: skin.glyph
        c.drawText(g, x, y, p)
        if (hasCap) {
            p.typeface = semi; p.textSize = 10.5f * u; p.color = 0xFF9A2A20.toInt(); p.textAlign = Paint.Align.LEFT
            c.drawText(b.caption!!, b.cx - 10 * u, b.cy + 3.8f * u + dy, p)
        }
    }

    private fun lit(b: Btn) = (b.id == "light" && state.light) || (b.id == "titler" && state.title) || (b.id == "selfie" && state.selfie)
    /** lamp behind the key: tungsten on the camcorders, the blue of an old handset on the phone */
    private fun lamp(b: Btn) = if (!style.portraitBody) 0xFF9A1E else if (b.glyphColor != null) 0x35D65E else 0x3FB4FF

    /** the moving part of the key, without the frame around it */
    private fun face(b: Btn): RectF {
        val r = b.box()
        return if (style.portraitBody) RectF(r.left + b.w * 0.065f, r.top + b.h * 0.12f, r.right - b.w * 0.065f, r.bottom - b.h * 0.14f)
        else RectF(r.left + b.w * 0.09f, r.top + b.h * 0.16f, r.right - b.w * 0.09f, r.bottom - b.h * 0.18f)
    }
    private fun corner(f: RectF) = if (style.portraitBody) f.height() / 2 else 4 * u

    /** Light spilling onto the housing. Blurred once, the blur is too slow for every frame. */
    private fun halo(b: Btn): Bitmap = halos.getOrPut(b.id + b.w) {
        val m = 20 * u
        Bitmap.createBitmap((b.w + 2 * m).toInt(), (b.h + 2 * m).toInt(), Bitmap.Config.ARGB_8888).also {
            val q = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE0000000.toInt() or lamp(b); maskFilter = BlurMaskFilter(9 * u, BlurMaskFilter.Blur.NORMAL) }
            val r = RectF(0f, 0f, it.width.toFloat(), it.height.toFloat()).apply { inset(m - 1 * u, m - 1 * u) }
            Canvas(it).drawRoundRect(r, 9 * u, 9 * u, q)
        }
    }

    private fun backlight(c: Canvas, b: Btn) {
        val f = face(b); val r = corner(f)
        p.shader = RadialGradient(0f, 0f, 1f, intArrayOf(0xFFFFFFF4.toInt(), 0xF8000000.toInt() or mix(lamp(b), 0xFFFFFF, 0.62f), 0xF0000000.toInt() or lamp(b)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            .apply { setLocalMatrix(Matrix().apply { setScale(f.width() * 0.56f, f.height() * 0.95f); postTranslate(f.centerX(), f.centerY()) }) }
        c.drawRoundRect(f, r, r, p)
        // still a moulded cap: light edge above, shade below
        p.shader = LinearGradient(0f, f.top, 0f, f.bottom, intArrayOf(0x90FFFFFF.toInt(), 0, 0, 0x50101010), floatArrayOf(0f, 0.16f, 0.78f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(f, r, r, p); p.shader = null
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(s: Int) = ((a shr s and 255) + ((b shr s and 255) - (a shr s and 255)) * t).toInt() shl s
        return ch(16) or ch(8) or ch(0)
    }

    /** While recording the button is a square stop key glowing in a dark well. */
    private fun stopKey(c: Canvas, b: Btn, down: Boolean) {
        val phone = style.portraitBody
        val rx = if (phone) b.w * 0.185f else b.w * 0.405f; val ry = if (phone) b.h * 0.165f else rx
        val well = RectF(b.cx - rx, b.cy - ry, b.cx + rx, b.cy + ry)
        p.shader = LinearGradient(0f, well.top, 0f, well.bottom, 0xFF060607.toInt(), 0xFF2C2D30.toInt(), Shader.TileMode.CLAMP)
        c.drawOval(well, p); p.shader = null
        // breathes once in 1.2 s, steady and dim in pause
        val glow = if (state.paused) 0.25f else 0.65f + 0.35f * Math.sin(state.elapsedMs / 1200.0 * 2 * Math.PI).toFloat()
        p.shader = RadialGradient(0f, 0f, 1f, intArrayOf((255 * glow).toInt() shl 24 or 0xFF3A2C, (120 * glow).toInt() shl 24 or 0xFF2018, 0x00FF2018), floatArrayOf(0.2f, 0.6f, 1f), Shader.TileMode.CLAMP)
            .apply { setLocalMatrix(Matrix().apply { setScale(rx, ry); postTranslate(b.cx, b.cy) }) }
        c.drawOval(well, p); p.shader = null
        val h = min(rx, ry) * (if (phone) 0.6f else 0.54f) * (if (down) 0.92f else 1f)
        val k = RectF(b.cx - h, b.cy - h, b.cx + h, b.cy + h); val r = h * 0.2f
        p.color = 0xB0000000.toInt(); c.drawRoundRect(RectF(k).apply { inset(-0.9f * u, -0.9f * u); offset(0f, 0.8f * u) }, r, r, p)
        p.color = -1
        p.shader = LinearGradient(0f, k.top, 0f, k.bottom, intArrayOf(0xFFFF8A7C.toInt(), 0xFFFA3B32.toInt(), 0xFFC81A1C.toInt()), floatArrayOf(0f, 0.22f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(k, r, r, p); p.shader = null
    }

    private fun phoneBars(c: Canvas) {
        p.typeface = pixel; p.textSize = 10 * u; p.color = 0xFFE8F0F6.toInt()
        val y = finder.top - 7 * u
        for (i in 0..4) c.drawRect(finder.left + (6 + i * 4) * u, y - (2 + i * 1.6f) * u, finder.left + (8.5f + i * 4) * u, y, p)
        var ix = finder.left + 34 * u
        for ((on, icon) in listOf(state.light to ICON_LIGHT, state.title to ICON_TITLE, state.selfie to ICON_SELFIE)) if (on) {
            val d = 1.4f * u
            icon.forEachIndexed { j, line -> line.forEachIndexed { i, ch -> if (ch == '#') c.drawRect(ix + i * d, y - (icon.size - j) * d, ix + (i + 1) * d, y - (icon.size - j - 1) * d, p) } }
            ix += 15 * u
        }
        p.textAlign = Paint.Align.CENTER
        c.drawText(if (state.recording) clock(state.elapsedMs) else context.getString(R.string.phone_video), finder.centerX(), y, p)
        val bx = finder.right - 28 * u
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.2f * u; c.drawRect(bx, y - 8 * u, bx + 20 * u, y, p)
        p.style = Paint.Style.FILL; c.drawRect(bx + 20 * u, y - 6 * u, bx + 22.5f * u, y - 2 * u, p)
        c.drawRect(bx + 2 * u, y - 6 * u, bx + (2 + 16 * state.battery) * u, y - 2 * u, p)
        val by = finder.bottom + 16 * u
        p.textSize = 11 * u
        p.textAlign = Paint.Align.LEFT; c.drawText(context.getString(R.string.phone_menu), finder.left + 7 * u, by, p)
        p.textAlign = Paint.Align.CENTER
        c.drawText(context.getString(if (state.recording) R.string.phone_stop else R.string.phone_rec), finder.centerX(), by, p)
        p.textAlign = Paint.Align.RIGHT
        c.drawText(context.getString(if (!state.recording) R.string.phone_clips else if (state.paused) R.string.phone_go else R.string.phone_pause), finder.right - 7 * u, by, p)
    }

    private fun drawFinder(c: Canvas) {
        val f = finder
        val n = c.save(); c.clipRect(f)
        // recessed glass: shadow under the frame, one soft reflection
        val d = 9 * u
        p.color = -1
        for ((x0, y0, x1, y1) in listOf(listOf(f.left, f.top, f.left, f.top + d), listOf(f.left, f.top, f.left + d, f.top), listOf(f.right, f.top, f.right - d, f.top), listOf(f.left, f.bottom, f.left, f.bottom - d))) {
            p.shader = LinearGradient(x0, y0, x1, y1, 0x8C000000.toInt(), 0, Shader.TileMode.CLAMP); c.drawRect(f, p)
        }
        p.shader = LinearGradient(f.left, f.top, f.left + f.width() * 0.45f, f.top + f.height() * 0.6f, intArrayOf(0x14FFFFFF, 0x08FFFFFF, 0), floatArrayOf(0f, 0.55f, 0.56f), Shader.TileMode.CLAMP)
        c.drawRect(f, p); p.shader = null
        if (System.currentTimeMillis() - blinkAt < BLINK) c.drawColor(0xFF000000.toInt())
        else {
            if (state.info) drawInfo(c)
            // results and errors are shown even with the viewfinder info switched off
            state.message?.let {
                p.typeface = osd; p.textSize = 24 * u * (if (style.portraitBody) 0.72f else 1f)
                text(c, it, f.centerX(), f.centerY() + 6 * u, 0xFFF4F4F2.toInt(), Paint.Align.CENTER)
            }
        }
        c.restoreToCount(n)
    }

    private fun text(c: Canvas, s: String, x: Float, y: Float, color: Int, align: Paint.Align) {
        p.textAlign = align
        p.color = 0xB0000000.toInt(); c.drawText(s, x + 1.4f * u, y + 1.4f * u, p)
        p.color = color; c.drawText(s, x, y, p)
    }

    private fun drawInfo(c: Canvas) {
        val f = finder
        val phone = style.portraitBody
        val k = if (phone) 0.72f else 1f
        p.typeface = osd; p.textSize = 24 * u * k
        val white = 0xFFF4F4F2.toInt()
        val blink = System.currentTimeMillis() / 500 % 2 == 0L
        val yTop = f.top + (if (style == RetroStyle.CCTV) 58 else 27) * u * k
        val x0 = f.left + 20 * u * k; val x1 = f.right - 20 * u * k
        when {
            state.busy -> text(c, context.getString(R.string.saving), x0, yTop, white, Paint.Align.LEFT)
            state.recording -> {
                text(c, if (state.paused) "PAUSE" else "REC", x0, yTop, white, Paint.Align.LEFT)
                if (!state.paused && blink) { p.color = 0xFFF0281E.toInt(); c.drawCircle(x0 + 40 * u * k, yTop - 6.5f * u * k, 5 * u * k, p) }
                if (!phone) text(c, clock(state.elapsedMs), x1, yTop, white, Paint.Align.RIGHT)
            }
            !phone -> {
                text(c, "STBY", x0, yTop, white, Paint.Align.LEFT)
                val bx = x1 - 26 * u; val by = yTop - 13 * u
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u
                p.color = 0xB0000000.toInt(); c.drawRect(bx + 1.4f * u, by + 1.4f * u, bx + 24.4f * u, by + 13.4f * u, p)
                p.color = white; c.drawRect(bx, by, bx + 23 * u, by + 12 * u, p); p.style = Paint.Style.FILL
                c.drawRect(bx + 23 * u, by + 3.5f * u, bx + 26 * u, by + 8.5f * u, p)
                p.color = if (state.battery < 0.2f) 0xFFF0281E.toInt() else white
                c.drawRect(bx + 2.5f * u, by + 2.5f * u, bx + (2.5f + 18 * state.battery) * u, by + 9.5f * u, p)
            }
        }
        if (state.zoomShown) {
            val w = 132 * u * k; val x = f.centerX() - w / 2; val y = f.top + (if (style == RetroStyle.CCTV) 74 else 44) * u * k
            val t = if (state.zoomMax > state.zoomMin) (ln(state.zoom / state.zoomMin) / ln(state.zoomMax / state.zoomMin)).coerceIn(0f, 1f) else 0f
            text(c, "W", x - 10 * u * k, y + 4 * u * k, white, Paint.Align.RIGHT); text(c, "T", x + w + 10 * u * k, y + 4 * u * k, white, Paint.Align.LEFT)
            p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * u; p.color = white
            c.drawRect(x, y - 8 * u * k, x + w, y + 3 * u * k, p); p.style = Paint.Style.FILL
            c.drawRect(x + w * t - 3 * u, y - 11 * u * k, x + w * t + 3 * u, y + 6 * u * k, p)
            text(c, String.format(java.util.Locale.US, "%.1fx", state.zoom), f.centerX(), y + 25 * u * k, white, Paint.Align.CENTER)
        }
        val age = System.currentTimeMillis() - focusAt
        if (age < 850) {
            val s = (30 - 9 * min(1f, age / 180f)) * u * k
            p.color = white; p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f * u; p.alpha = if (age > 600) 120 else 255
            for (sx in intArrayOf(-1, 1)) for (sy in intArrayOf(-1, 1)) {
                val x = focusX + sx * s * 1.3f; val y = focusY + sy * s
                c.drawLine(x, y, x - sx * s * 0.45f, y, p); c.drawLine(x, y, x, y - sy * s * 0.45f, p)
            }
            p.style = Paint.Style.FILL; p.alpha = 255
        }
    }

    private fun clock(ms: Long): String { val s = ms / 1000; return String.format(java.util.Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) }

    // ------------------------------------------------------------------ touch ---
    private var finderPointer = -1
    private var fx = 0f; private var fy = 0f; private var moved = false; private var dragging = false
    private val holdFinder = Runnable { if (finderPointer >= 0 && !dragging) { moved = true; report(true) } }
    private val longPress = Runnable { held.values.firstOrNull { it == "titler" }?.let { longFired = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); host?.onLongPress(it) } }

    private fun report(on: Boolean) = host?.onFinderHold(((fx - finder.left) / finder.width()).coerceIn(0f, 1f), ((fy - finder.top) / finder.height()).coerceIn(0f, 1f), on)

    /** where a button sits, for tests */
    fun centre(id: String): Pair<Float, Float>? = btns.firstOrNull { it.id == id }?.let { it.cx to it.cy }

    private fun hit(x: Float, y: Float): String? {
        val b = btns.filter { it.box(5 * u).contains(x, y) }.minByOrNull { hypot((x - it.cx) / it.w, (y - it.cy) / it.h) } ?: return null
        if (b.id != "dpad") return b.id
        val dx = (x - b.cx) / (b.w / 2); val dy = (y - b.cy) / (b.h / 2)
        val r = hypot(dx, dy)
        if (r > 1.08f) return null
        if (r < 0.45f) return "rec"
        val a = atan2(dy, dx) * 57.3f
        return if (abs(a) < 45) "next" else if (abs(a) > 135) "prev" else if (a < 0) "tele" else "wide"
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex; val id = e.getPointerId(i); val x = e.getX(i); val y = e.getY(i)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (finder.contains(x, y)) {
                    if (finderPointer < 0) {
                        finderPointer = id; fx = x; fy = y; moved = false
                        dragging = host?.onTitleGrab((x - finder.left) / finder.width(), (y - finder.top) / finder.height()) == true
                        if (!dragging) postDelayed(holdFinder, 190)
                    }
                } else hit(x, y)?.let {
                    held[id] = it; longFired = false
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    if (it == "titler") postDelayed(longPress, 480)
                    host?.onPress(it); invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> if (finderPointer >= 0) {
                val k = e.findPointerIndex(finderPointer)
                if (k >= 0) {
                    val nx = e.getX(k); val ny = e.getY(k)
                    if (dragging) { host?.onTitleDrag((nx - fx) / finder.width(), (ny - fy) / finder.height()); fx = nx; fy = ny; moved = true }
                    else if (moved || hypot(nx - fx, ny - fy) > 12 * u) { fx = nx; fy = ny; moved = true; removeCallbacks(holdFinder); report(true) }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val all = e.actionMasked == MotionEvent.ACTION_CANCEL
                if (finderPointer == id || (all && finderPointer >= 0)) {
                    removeCallbacks(holdFinder)
                    if (!moved && !dragging && !all) {
                        focusX = x; focusY = y; focusAt = System.currentTimeMillis(); invalidate()
                        host?.onFinderTap((x - finder.left) / finder.width(), (y - finder.top) / finder.height())
                    } else if (!dragging) report(false)
                    finderPointer = -1; dragging = false
                }
                val gone = if (all) held.values.toList() else listOfNotNull(held[id])
                if (all) held.clear() else held.remove(id)
                removeCallbacks(longPress)
                gone.forEach { if (all) host?.onRelease("cancel:$it") else if (!(it == "titler" && longFired)) host?.onRelease(it) }
                invalidate()
            }
        }
        return true
    }

    private companion object {
        // status icons of the phone, one character is one LCD pixel
        private val ICON_LIGHT = listOf("...##.", "..##..", ".##...", "#####.", "..##..", ".##...", "#.....")
        private val ICON_TITLE = listOf("#######", "#..#..#", "...#...", "...#...", "...#...", "...#...", "..###..")
        private val ICON_SELFIE = listOf(".#####.", "#.....#", "#.#.#.#", "#.....#", "#.###.#", "#.....#", ".#####.")
        const val BLINK = 110L
        val DPAD = setOf("rec", "tele", "wide", "next", "prev")
    }
}
