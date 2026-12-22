package com.retrotape.camera

import android.content.Context
import android.content.SharedPreferences
import java.util.Calendar
import java.util.Date

data class Title(
    val on: Boolean, val text: String, val font: Int, val color: Int, val size: Float,
    val x: Float, val y: Float, val motion: Int,
)

/** Immutable snapshot handed to the render thread. */
data class Look(
    val style: RetroStyle, val wide: Boolean,
    val wear: Float, val tracking: Float,
    val bright: Float, val contrast: Float, val color: Float, val tint: Float, val sharp: Float, val filter: Int,
    val title: Title, val showDate: Boolean, val dateMode: Int, val dateBase: Long, val dateAnchor: Long,
    val mirrorSelfie: Boolean, val fps: Int,
) {
    /** What the camera believes the time is. */
    fun fakeNow(now: Long = System.currentTimeMillis()): Date = when (dateMode) {
        DATE_REAL -> Date(now)
        DATE_CUSTOM -> Date(dateBase + (now - dateAnchor))
        else -> Calendar.getInstance().run { timeInMillis = now; set(Calendar.YEAR, style.year); time }
    }
    companion object { const val DATE_ERA = 0; const val DATE_REAL = 1; const val DATE_CUSTOM = 2 }
}

class Prefs(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("retrotape", Context.MODE_PRIVATE)

    fun f(k: String, d: Float) = sp.getFloat(k, d)
    fun i(k: String, d: Int) = sp.getInt(k, d)
    fun b(k: String, d: Boolean) = sp.getBoolean(k, d)
    fun s(k: String, d: String) = sp.getString(k, d) ?: d
    fun put(k: String, v: Any) = sp.edit().run {
        when (v) {
            is Float -> putFloat(k, v); is Int -> putInt(k, v); is Boolean -> putBoolean(k, v)
            is Long -> putLong(k, v); else -> putString(k, v.toString())
        }
        apply()
    }

    var style: RetroStyle
        get() = RetroStyle.of(sp.getString("style", null))
        set(v) = put("style", v.id)

    /** Picture settings are remembered per format. */
    fun pic(name: String) = "${style.id}.$name"

    fun look(st: RetroStyle = style): Look {
        fun p(n: String, d: Float) = f("${st.id}.$n", d)
        return Look(
            st, b("wide", false) && st.srcWideW != st.srcW,
            p("wear", st.wear), p("tracking", 0f), p("bright", 0f), p("contrast", 0f), p("color", 0f), p("tint", 0f),
            p("sharp", 0f), i("${st.id}.filter", 0),
            title(), b("showDate", true), i("dateMode", Look.DATE_REAL), sp.getLong("dateBase", 0), sp.getLong("dateAnchor", 0),
            b("mirror", true), fps(st),
        )
    }

    /** Remembered per format. "fps60" is the global switch that 0.1.0 had. */
    fun fps(st: RetroStyle = style): Int {
        val v = i("${st.id}.fps", if (b("fps60", false)) 60 else st.fps)
        return if (v in st.rates) v else st.fps
    }

    fun title() = Title(
        b("title.on", false), s("title.text", "RETROTAPE"), i("title.font", 0), i("title.color", 0),
        f("title.size", 1f), f("title.x", 0.5f), f("title.y", 0.45f), i("title.motion", 0),
    )

    fun resetPicture() = sp.edit().run {
        for (n in listOf("wear", "tracking", "bright", "contrast", "color", "tint", "sharp", "filter")) remove(pic(n))
        apply()
    }
}
