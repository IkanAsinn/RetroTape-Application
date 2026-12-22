package com.retrotape.camera.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.retrotape.camera.Look
import com.retrotape.camera.Osd
import com.retrotape.camera.Prefs
import com.retrotape.camera.R
import com.retrotape.camera.RetroStyle
import com.retrotape.camera.gl.OsdRenderer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

const val OSD_WHITE = 0xFFF2F2F0.toInt()
const val OSD_YELLOW = 0xFFF5D90A.toInt()
const val OSD_CYAN = 0xFF7FD6EA.toInt()

fun Activity.dp(v: Float) = v * resources.displayMetrics.density
fun Activity.dpi(v: Float) = dp(v).roundToInt()
fun Activity.osdText(s: CharSequence, sp: Float = 20f, color: Int = OSD_WHITE) = TextView(this).apply {
    text = s; typeface = resources.getFont(R.font.vt323); setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setShadowLayer(0.01f, dp(1.2f), dp(1.2f), 0xC0000000.toInt())
    includeFontPadding = false
}

/** -1..1 or 0..1 value as a row of blocks, the way camcorder menus did it. */
@SuppressLint("ViewConstructor")
class BlockSlider(private val act: Activity, private val lo: Float, private val hi: Float, value: Float, private val onChange: (Float) -> Unit) : View(act) {
    var value = value; set(v) { field = v.coerceIn(lo, hi); invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val n = 21
    private var downX = 0f; private var active = false
    private fun x0() = act.dp(6f)
    private fun span() = width - act.dp(12f)
    override fun onDraw(c: Canvas) {
        val step = span() / n
        val at = ((value - lo) / (hi - lo) * (n - 1)).roundToInt()
        val mid = if (lo < 0) (n - 1) / 2 else 0
        for (i in 0 until n) {
            val on = if (at >= mid) i in mid..at else i in at..mid
            val hh = height * (if (i == at) 0.62f else 0.40f)
            p.color = if (i == at) OSD_YELLOW else if (on) OSD_WHITE else 0x50FFFFFF
            val x = x0() + i * step
            c.drawRect(x + step * 0.14f, (height - hh) / 2, x + step * 0.86f, (height + hh) / 2, p)
        }
    }
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; active = false }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (!active && kotlin.math.abs(e.x - downX) < act.dp(5f) && e.actionMasked == MotionEvent.ACTION_MOVE) return true
                active = true
                parent.requestDisallowInterceptTouchEvent(true)
                var v = lo + (hi - lo) * ((e.x - x0()) / span()).coerceIn(0f, 1f)
                if (lo < 0 && kotlin.math.abs(v) < 0.05f) v = 0f
                value = v; onChange(value)
            }
        }
        return true
    }
}

/** Arrow of a stepper. Drawn, not typed: a glyph from a fallback font sits lower than the text beside it. */
@SuppressLint("ViewConstructor")
class StepArrow(private val act: Activity, val by: Int, private val beside: TextView) : View(act) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val digit = Rect()
    override fun onDraw(c: Canvas) {
        // level with the middle of the digits, which is not the middle of their line
        val fm = beside.paint.fontMetricsInt
        beside.paint.getTextBounds("0", 0, 1, digit)
        val y = height / 2f + digit.exactCenterY() - (fm.ascent + fm.descent) / 2f
        val w = act.dp(11f); val h = act.dp(7f)
        val tip = if (by > 0) width - act.dp(4f) else act.dp(4f)
        for (shadow in listOf(true, false)) {
            val d = if (shadow) act.dp(1.2f) else 0f
            path.rewind(); path.moveTo(tip + d, y + d); path.lineTo(tip - by * w + d, y - h + d); path.lineTo(tip - by * w + d, y + h + d); path.close()
            p.color = if (shadow) 0xC0000000.toInt() else OSD_YELLOW
            c.drawPath(path, p)
        }
    }
}

/** On-screen menu. Translucent on purpose: picture settings are judged on the live picture. */
@SuppressLint("ViewConstructor")
abstract class OsdPanel(protected val act: Activity, title: String, private val onClose: () -> Unit) : LinearLayout(act) {
    protected val list = LinearLayout(act).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply { setColor(0xA00C1656.toInt()); setStroke(act.dpi(1.5f), 0x90FFFFFF.toInt()) }
        isClickable = true
        val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(16f), act.dpi(4f), act.dpi(4f), 0) }
        head.addView(act.osdText(title, 25f, OSD_YELLOW), LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(act.osdText(act.getString(R.string.close), 21f).apply { setPadding(act.dpi(16f), act.dpi(12f), act.dpi(16f), act.dpi(12f)); setOnClickListener { onClose() } })
        addView(head, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(ScrollView(act).apply { isScrollbarFadingEnabled = false; addView(list) }, LayoutParams(MATCH_PARENT, 0, 1f))
        list.setPadding(act.dpi(16f), 0, act.dpi(12f), act.dpi(16f))
    }

    protected fun section(s: Int) = list.addView(act.osdText(act.getString(s), 18f, OSD_CYAN).apply { setPadding(0, act.dpi(14f), 0, act.dpi(2f)) })

    protected fun row(label: String, right: View, note: String? = null): LinearLayout {
        val r = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; minimumHeight = act.dpi(46f) }
        val l = LinearLayout(act).apply { orientation = VERTICAL }
        l.addView(act.osdText(label, 21f))
        if (note != null) l.addView(act.osdText(note, 16f, 0xB8FFFFFF.toInt()).apply { setPadding(0, 0, act.dpi(8f), act.dpi(3f)) })
        r.addView(l, LayoutParams(0, WRAP_CONTENT, 1f))
        r.addView(right)
        list.addView(r, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return r
    }

    protected fun slider(label: Int, lo: Float, value: Float, onChange: (Float) -> Unit): BlockSlider {
        val s = BlockSlider(act, lo, 1f, value, onChange)
        s.layoutParams = LayoutParams(0, act.dpi(46f), 1.5f)
        row(act.getString(label), s)
        return s
    }

    protected fun choice(label: Int, options: List<String>, current: Int, note: Int? = null, onPick: (Int) -> Unit) {
        var at = current.coerceIn(options.indices)
        val t = act.osdText(options[at], 21f, OSD_YELLOW).apply { gravity = Gravity.END; setPadding(act.dpi(8f), 0, act.dpi(4f), 0) }
        val r = row(act.getString(label), t, note?.let { act.getString(it) })
        r.setOnClickListener { at = (at + 1) % options.size; t.text = options[at]; onPick(at) }
    }

    /** Long lists: arrows go both ways and stop at the ends, so the neighbour is always one tap away. */
    protected fun stepper(label: Int, options: List<String>, current: Int, note: Int? = null, onPick: (Int) -> Unit) {
        var at = current.coerceIn(options.indices)
        val box = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL }
        val t = act.osdText(options[at], 21f, OSD_YELLOW).apply { gravity = Gravity.CENTER }
        val less = StepArrow(act, -1, t).apply { contentDescription = act.getString(R.string.step_back, act.getString(label)) }
        val more = StepArrow(act, 1, t).apply { contentDescription = act.getString(R.string.step_on, act.getString(label)) }
        fun show() {
            t.text = options[at]
            less.alpha = if (at == 0) 0.25f else 1f; more.alpha = if (at == options.lastIndex) 0.25f else 1f
        }
        for (a in listOf(less, more)) a.setOnClickListener {
            val to = at + a.by
            if (to in options.indices) { at = to; show(); onPick(at) }
        }
        box.addView(less, LayoutParams(act.dpi(48f), act.dpi(46f)))
        // as wide as the longest option: the arrows must not move under the finger
        box.addView(t, LayoutParams(options.maxOf { t.paint.measureText(it) }.roundToInt() + act.dpi(6f), WRAP_CONTENT))
        box.addView(more, LayoutParams(act.dpi(48f), act.dpi(46f)))
        show()
        row(act.getString(label), box, note?.let { act.getString(it) })
    }

    protected fun toggle(label: Int, on: Boolean, note: Int? = null, f: (Boolean) -> Unit) =
        choice(label, listOf(act.getString(R.string.off), act.getString(R.string.on)), if (on) 1 else 0, note) { f(it == 1) }

    protected fun action(label: Int, f: () -> Unit) {
        list.addView(act.osdText("\u25B8 " + act.getString(label), 21f, OSD_YELLOW).apply {
            minHeight = act.dpi(46f); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { f() }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
}

@SuppressLint("ViewConstructor")
class MenuPanel(act: Activity, private val prefs: Prefs, close: () -> Unit, private val changed: (String) -> Unit) :
    OsdPanel(act, act.getString(R.string.menu) + "  " + prefs.style.title.uppercase(), close) {

    init { fill() }

    private fun fill() {
        list.removeAllViews()
        val look = prefs.look()
        fun pic(label: Int, name: String, lo: Float, v: Float) = slider(label, lo, v) { prefs.put(prefs.pic(name), it); changed("look") }
        section(R.string.sec_picture)
        pic(R.string.wear, "wear", 0f, look.wear)
        if (look.style == RetroStyle.VHS || look.style == RetroStyle.HI8) pic(R.string.tracking, "tracking", 0f, look.tracking)
        pic(R.string.brightness, "bright", -1f, look.bright)
        pic(R.string.contrast, "contrast", -1f, look.contrast)
        pic(R.string.color, "color", -1f, look.color)
        pic(R.string.tint, "tint", -1f, look.tint)
        pic(R.string.sharpness, "sharp", -1f, look.sharp)
        stepper(R.string.filter, act.resources.getStringArray(R.array.filters).toList(), look.filter) { prefs.put(prefs.pic("filter"), it); changed("look") }
        action(R.string.reset_picture) { prefs.resetPicture(); fill(); changed("look") }

        section(R.string.sec_date)
        toggle(R.string.show_date, look.showDate, if (look.style.osd == Osd.NONE) R.string.no_date_here else null) { prefs.put("showDate", it); changed("look") }
        choice(R.string.date_mode, listOf(act.getString(R.string.date_era, look.style.year.toString()), act.getString(R.string.date_real), act.getString(R.string.date_custom)), look.dateMode) {
            if (it == Look.DATE_CUSTOM && prefs.sp.getLong("dateAnchor", 0) == 0L) setDate(look.fakeNow().time)
            prefs.put("dateMode", it); changed("look"); post { fill() }
        }
        if (look.dateMode == Look.DATE_CUSTOM) {
            val now = look.fakeNow()
            val t = act.osdText(SimpleDateFormat("dd MMM yyyy  HH:mm", Locale.getDefault()).format(now), 21f, OSD_YELLOW)
            row(act.getString(R.string.date_set), t).setOnClickListener { pickDate(now.time) }
        }

        section(R.string.sec_zoom)
        choice(R.string.zoom_lens, listOf(act.getString(R.string.zoom_single), act.getString(R.string.zoom_multi)), if (prefs.b("singleLens", true)) 0 else 1, R.string.zoom_lens_note) {
            prefs.put("singleLens", it == 0); changed("camera")
        }
        choice(R.string.zoom_speed, act.resources.getStringArray(R.array.speeds).toList(), prefs.i("zoomSpeed", 1)) { prefs.put("zoomSpeed", it); changed("speed") }

        section(R.string.sec_glitch)
        toggle(R.string.touch_glitch, prefs.b("touchGlitch", true), R.string.touch_glitch_note) { prefs.put("touchGlitch", it) }
        toggle(R.string.shake_glitch, prefs.b("shakeGlitch", false), R.string.shake_glitch_note) { prefs.put("shakeGlitch", it) }

        section(R.string.sec_video)
        if (look.style.srcWideW != look.style.srcW) toggle(R.string.widescreen, prefs.b("wide", false)) { prefs.put("wide", it); changed("shape") }
        val rates = look.style.rates.sorted()
        stepper(R.string.fps, rates.map { if (it == look.style.fps) act.getString(R.string.fps_native, it) else "$it" }, rates.indexOf(look.fps),
            if (60 in rates) R.string.fps_note60 else R.string.fps_note) { prefs.put(prefs.pic("fps"), rates[it]); changed("fps") }
        toggle(R.string.stabilize, prefs.b("eis", false)) { prefs.put("eis", it); changed("camera") }
        toggle(R.string.mirror_selfie, look.mirrorSelfie) { prefs.put("mirror", it); changed("look") }
        toggle(R.string.finder_info, prefs.b("info", true), R.string.finder_info_note) { prefs.put("info", it); changed("info") }

        section(R.string.sec_audio)
        toggle(R.string.mic, prefs.b("mic", true)) { prefs.put("mic", it) }
        toggle(R.string.shutter_sound, prefs.b("shutterSound", true), R.string.shutter_sound_note) { prefs.put("shutterSound", it) }
        toggle(R.string.retro_audio, prefs.b("retroAudio", true), R.string.retro_audio_note) { prefs.put("retroAudio", it) }
    }

    private fun setDate(ms: Long) = prefs.sp.edit().putLong("dateBase", ms).putLong("dateAnchor", System.currentTimeMillis()).apply()

    private fun pickDate(ms: Long) {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        DatePickerDialog(act, { _, y, m, d ->
            c.set(y, m, d)
            TimePickerDialog(act, { _, h, min -> c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, min); setDate(c.timeInMillis); changed("look"); fill() },
                c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), true).show()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }
}

@SuppressLint("ViewConstructor")
class TitlePanel(act: Activity, private val prefs: Prefs, close: () -> Unit, private val changed: (String) -> Unit) :
    OsdPanel(act, act.getString(R.string.titler), close) {
    init {
        val t = prefs.title()
        toggle(R.string.title_show, t.on) { prefs.put("title.on", it); changed("look") }
        val edit = EditText(act).apply {
            setText(t.text); typeface = resources.getFont(R.font.vt323); setTextColor(OSD_WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); background = ColorDrawable(0x50000000)
            setPadding(act.dpi(12f), act.dpi(8f), act.dpi(12f), act.dpi(8f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(InputFilter.LengthFilter(90)); maxLines = 4; hint = act.getString(R.string.title_hint); setHintTextColor(0x70FFFFFF)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable) { prefs.put("title.text", s.toString()); changed("look") }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
        }
        list.addView(edit, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = act.dpi(4f); bottomMargin = act.dpi(4f) })
        choice(R.string.title_font, listOf("VCR", "8-BIT", "MONO"), t.font) { prefs.put("title.font", it); changed("look") }
        val colors = LinearLayout(act)
        OsdRenderer.COLORS.forEachIndexed { i, col ->
            colors.addView(View(act).apply {
                background = GradientDrawable().apply { setColor(col); setStroke(act.dpi(1f), Color.BLACK) }
                contentDescription = "color $i"
                setOnClickListener { prefs.put("title.color", i); changed("look") }
            }, LayoutParams(act.dpi(30f), act.dpi(30f)).apply { marginStart = act.dpi(7f) })
        }
        row(act.getString(R.string.title_color), colors)
        val size = BlockSlider(act, 0f, 1f, (t.size - 0.5f) / 1.7f) { prefs.put("title.size", 0.5f + it * 1.7f); changed("look") }
        size.layoutParams = LayoutParams(0, act.dpi(46f), 1.5f)
        row(act.getString(R.string.title_size), size)
        choice(R.string.title_motion, act.resources.getStringArray(R.array.motions).toList(), t.motion) { prefs.put("title.motion", it); changed("look") }
        list.addView(act.osdText(act.getString(R.string.title_drag), 17f, 0xC0FFFFFF.toInt()).apply { setPadding(0, act.dpi(8f), 0, 0) })
    }
}

/** Shelf of recording formats. */
@SuppressLint("ViewConstructor")
class FormatShelf(act: Activity, sprites: Sprites, current: RetroStyle, onPick: (RetroStyle) -> Unit, onClose: () -> Unit) : FrameLayout(act) {
    init {
        val portrait = act.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF524211E.toInt(), 0xF5141210.toInt(), 0xF50A0908.toInt()))
        isClickable = true
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(act).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(act.dpi(28f), act.dpi(8f), act.dpi(16f), 0) }
        head.addView(act.osdText(act.getString(R.string.pick_format), 26f, OSD_YELLOW), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        head.addView(act.osdText(act.getString(R.string.close), 21f).apply { setPadding(act.dpi(14f), act.dpi(12f), act.dpi(14f), act.dpi(12f)); setOnClickListener { onClose() } })
        col.addView(head)
        val shelf = LinearLayout(act).apply { orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(act.dpi(20f), 0, act.dpi(20f), act.dpi(8f)) }
        var chosen: View? = null
        for (s in RetroStyle.entries) {
            val on = s == current
            val card = LinearLayout(act).apply {
                orientation = if (portrait) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(act.dpi(10f), act.dpi(8f), act.dpi(10f), act.dpi(8f))
                if (on) background = GradientDrawable().apply { setColor(0x22FFFFFF); setStroke(act.dpi(1.5f), OSD_YELLOW); cornerRadius = act.dp(6f) }
                contentDescription = s.title
                setOnClickListener { onPick(s) }
            }
            card.addView(ImageView(act).apply { setImageBitmap(sprites.raw(s.media)); scaleType = ImageView.ScaleType.FIT_CENTER },
                if (portrait) LinearLayout.LayoutParams(act.dpi(130f), act.dpi(84f)) else LinearLayout.LayoutParams(act.dpi(236f), 0, 1f))
            val words = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; if (portrait) setPadding(act.dpi(10f), 0, 0, 0) }
            words.addView(act.osdText("${s.title}  ${s.era}", 25f, if (on) OSD_YELLOW else OSD_WHITE).apply { if (!portrait) gravity = Gravity.CENTER })
            words.addView(act.osdText(act.getString(s.about), 17f, 0xC8FFFFFF.toInt()).apply { if (!portrait) { gravity = Gravity.CENTER_HORIZONTAL; setLines(3) } })
            card.addView(words, if (portrait) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f) else LinearLayout.LayoutParams(act.dpi(226f), WRAP_CONTENT))
            shelf.addView(card, if (portrait) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT) else LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = act.dpi(8f) })
            if (on) chosen = card
        }
        val scroll = if (portrait) ScrollView(act).apply { addView(shelf) } else HorizontalScrollView(act).apply { isFillViewport = true; addView(shelf, LayoutParams(WRAP_CONTENT, MATCH_PARENT)) }
        col.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(col, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        scroll.post { chosen?.let { if (portrait) scroll.scrollTo(0, it.top - scroll.height / 3) else scroll.scrollTo(it.left - (scroll.width - it.width) / 2, 0) } }
    }
}
