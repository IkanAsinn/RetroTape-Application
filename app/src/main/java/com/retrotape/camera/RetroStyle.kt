package com.retrotape.camera

import com.retrotape.camera.record.AudioProfile

enum class Osd { TAPE, DV, STAMP, CCTV, NONE }

/**
 * A recording format. [srcH] lines are what the "device" can resolve, [outH] is the file.
 * [pass1]/[pass2] are fragment shaders in assets/shaders, [a]/[b] their uParam.
 */
enum class RetroStyle(
    val id: String,
    val title: String,
    val era: String,
    val about: Int,
    val media: Int,
    val srcW: Int, val srcH: Int, val srcWideW: Int,
    val outW: Int, val outH: Int, val outWideW: Int,
    val fps: Int,
    val pass1: String, val pass2: String,
    val a: FloatArray, val b: FloatArray,
    val osd: Osd,
    val osdOnTape: Boolean,
    /** uPrev is this pass' previous output instead of the previous input */
    val feedback: Boolean,
    val year: Int,
    val wear: Float,
    val audio: AudioProfile,
    val bitrate: Int,
) {
    VHS(
        "vhs", "VHS", "1988", R.string.about_vhs, R.drawable.media_vhs, 640, 480, 854, 960, 720, 1280, 30,
        "tape1.frag", "tape2.frag", floatArrayOf(1.35f, 9f, 0.95f, 0.85f), floatArrayOf(1f, 1f, 0f, 0.016f),
        Osd.TAPE, true, false, 1988, 0.35f, AudioProfile.VHS, 10_000_000,
    ),
    HI8(
        "hi8", "Hi8", "1994", R.string.about_hi8, R.drawable.media_hi8, 640, 480, 854, 960, 720, 1280, 30,
        "tape1.frag", "tape2.frag", floatArrayOf(0.95f, 5f, 0.8f, 0.85f), floatArrayOf(0.7f, 0.35f, 1f, 0f),
        Osd.TAPE, true, false, 1994, 0.20f, AudioProfile.HI8, 10_000_000,
    ),
    MINIDV(
        "dv", "MiniDV", "2001", R.string.about_dv, R.drawable.media_dv, 720, 540, 960, 960, 720, 1280, 30,
        "dv1.frag", "plain2.frag", FloatArray(4), FloatArray(4),
        Osd.DV, false, false, 2001, 0.15f, AudioProfile.DV, 10_000_000,
    ),
    PHONE(
        "phone", "3GP Phone", "2004", R.string.about_phone, R.drawable.media_phone, 176, 144, 176, 704, 576, 704, 15,
        "phone1.frag", "phone2.frag", FloatArray(4), FloatArray(4),
        Osd.NONE, false, true, 2004, 0.25f, AudioProfile.AMR, 3_000_000,
    ),
    CCD(
        "ccd", "CCD Digicam", "2003", R.string.about_ccd, R.drawable.media_ccd, 640, 480, 854, 960, 720, 1280, 30,
        "ccd1.frag", "plain2.frag", FloatArray(4), FloatArray(4),
        Osd.STAMP, false, false, 2003, 0.25f, AudioProfile.CCD, 10_000_000,
    ),
    SUPER8(
        "film", "Super 8", "1974", R.string.about_film, R.drawable.media_film, 720, 540, 960, 960, 720, 1280, 18,
        "film1.frag", "film2.frag", FloatArray(4), FloatArray(4),
        Osd.NONE, false, false, 1974, 0.35f, AudioProfile.FILM, 12_000_000,
    ),
    CCTV(
        "cctv", "CCTV", "1996", R.string.about_cctv, R.drawable.media_cctv, 480, 360, 640, 960, 720, 1280, 10,
        "cctv1.frag", "cctv2.frag", FloatArray(4), FloatArray(4),
        Osd.CCTV, false, true, 1996, 0.35f, AudioProfile.CCTV, 6_000_000,
    );

    fun srcWidth(wide: Boolean) = if (wide) srcWideW else srcW
    fun outWidth(wide: Boolean) = if (wide) outWideW else outW
    val portraitBody get() = this == PHONE

    /** Selectable frame rates: the authentic one, choppier ones, and 60 for the smooth formats. */
    val rates: List<Int> get() = (if (fps >= 30) listOf(60) else emptyList()) + fps + listOf(24, 18, 15, 12, 8, 5).filter { it < fps }

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: VHS }
}
