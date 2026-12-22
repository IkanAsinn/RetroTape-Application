package com.retrotape.camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.retrotape.camera.R
import com.retrotape.camera.RetroStyle

/** Which physical parts a camera body is made of. */
class Skin(
    val material: Int, val label: Int, val accent: Int,
    val rec: String, val menu: String, val small: String, val titler: String, val format: String, val key: String,
    val glyph: Int, val glyphLight: Boolean, val model: String, val tagline: String,
    /** bezel is polished metal instead of black plastic */
    val chromeBezel: Boolean = false,
) {
    companion object {
        private const val WHITE = 0xFFEDEDEA.toInt()
        private const val INK = 0xFF2B2D31.toInt()
        fun of(s: RetroStyle): Skin = when (s) {
            RetroStyle.VHS -> Skin(R.drawable.mat_pebble, WHITE, 0xFFF2C81C.toInt(), "rec_black", "sq_blue", "rect_black", "rect_yellow", "rect_gray", "sq_gray", 0xFFE4E4E0.toInt(), false, "RT-880", "VHS  AUTO FOCUS")
            RetroStyle.HI8 -> Skin(R.drawable.mat_fine, 0xFFD9DEE8.toInt(), 0xFFE36BB0.toInt(), "rec_chrome", "sq_violet", "rect_black", "rect_teal", "rect_gray", "sq_black", 0xFFD9DEE8.toInt(), false, "RT-V94", "Hi8  STEADY")
            RetroStyle.MINIDV -> Skin(R.drawable.mat_satin, INK, 0xFF1C4F9C.toInt(), "rec_chrome", "round_black", "rect_silver", "rect_silver", "rect_black", "round_silver", INK, true, "RT-DV20", "DIGITAL VIDEO", true)
            RetroStyle.CCD -> Skin(R.drawable.mat_brushed, INK, INK, "shutter", "round_silver", "rect_silver", "rect_silver", "rect_silver", "round_silver", INK, true, "RT-C300", "3.2 MEGA PIXELS", true)
            RetroStyle.SUPER8 -> Skin(R.drawable.mat_leather, 0xFFE8DCC0.toInt(), 0xFFE9A531.toInt(), "rec_chrome", "round_silver", "rect_silver", "rect_red", "rect_silver", "round_silver", INK, true, "RT-818", "SUPER 8 REFLEX", true)
            RetroStyle.CCTV -> Skin(R.drawable.mat_enamel, 0xFF23241F.toInt(), 0xFF7A1A14.toInt(), "rec_black", "sq_green", "rect_ivory", "rect_ivory", "rect_gray", "sq_ivory", INK, true, "RT-M9", "SECURITY MONITOR")
            RetroStyle.PHONE -> Skin(R.drawable.mat_phone, WHITE, 0xFFB9D0EC.toInt(), "", "", "", "", "", "", 0xFF1C2430.toInt(), true, "RT-3650", "")
        }
    }
}

class Sprites(private val ctx: Context) {
    private val cache = HashMap<Int, Bitmap>()
    private val ids = mapOf(
        "rec_black" to (R.drawable.btn_rec_black_up to R.drawable.btn_rec_black_down),
        "rec_chrome" to (R.drawable.btn_rec_chrome_up to R.drawable.btn_rec_chrome_down),
        "shutter" to (R.drawable.btn_shutter_up to R.drawable.btn_shutter_down),
        "sq_gray" to (R.drawable.btn_sq_gray_up to R.drawable.btn_sq_gray_down),
        "sq_blue" to (R.drawable.btn_sq_blue_up to R.drawable.btn_sq_blue_down),
        "sq_black" to (R.drawable.btn_sq_black_up to R.drawable.btn_sq_black_down),
        "sq_ivory" to (R.drawable.btn_sq_ivory_up to R.drawable.btn_sq_ivory_down),
        "sq_violet" to (R.drawable.btn_sq_violet_up to R.drawable.btn_sq_violet_down),
        "sq_green" to (R.drawable.btn_sq_green_up to R.drawable.btn_sq_green_down),
        "rect_black" to (R.drawable.btn_rect_black_up to R.drawable.btn_rect_black_down),
        "rect_yellow" to (R.drawable.btn_rect_yellow_up to R.drawable.btn_rect_yellow_down),
        "rect_silver" to (R.drawable.btn_rect_silver_up to R.drawable.btn_rect_silver_down),
        "rect_ivory" to (R.drawable.btn_rect_ivory_up to R.drawable.btn_rect_ivory_down),
        "rect_gray" to (R.drawable.btn_rect_gray_up to R.drawable.btn_rect_gray_down),
        "rect_teal" to (R.drawable.btn_rect_teal_up to R.drawable.btn_rect_teal_down),
        "rect_red" to (R.drawable.btn_rect_red_up to R.drawable.btn_rect_red_down),
        "round_silver" to (R.drawable.btn_round_silver_up to R.drawable.btn_round_silver_down),
        "round_black" to (R.drawable.btn_round_black_up to R.drawable.btn_round_black_down),
        "key" to (R.drawable.btn_key_up to R.drawable.btn_key_down),
        "dpad" to (R.drawable.btn_dpad_up to R.drawable.btn_dpad_down),
    )
    fun raw(id: Int): Bitmap = cache.getOrPut(id) { BitmapFactory.decodeResource(ctx.resources, id, BitmapFactory.Options().apply { inScaled = false }) }
    fun button(name: String, down: Boolean): Bitmap = ids.getValue(name).let { raw(if (down) it.second else it.first) }
}
