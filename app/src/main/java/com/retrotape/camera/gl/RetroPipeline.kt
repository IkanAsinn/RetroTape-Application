package com.retrotape.camera.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.opengl.GLES11Ext
import android.opengl.GLES30 as G
import com.retrotape.camera.Look
import com.retrotape.camera.RetroStyle
import java.nio.ByteBuffer
import java.util.Date

/** How to read the external texture for this frame. */
class SourceView {
    /** counter-clockwise quarter turns are folded into this 2x2, column-major */
    val rot = floatArrayOf(1f, 0f, 0f, 1f)
    /** width / height of the upright picture */
    var aspect = 4f / 3
    var zoom = 1f
    var mirrorX = false
    /** Rotates sampling coordinates by [deg] counter-clockwise (y up). */
    fun rotate(deg: Int) {
        val (c, s) = when (((deg % 360) + 360) % 360) { 90 -> 0f to 1f; 180 -> -1f to 0f; 270 -> 0f to -1f; else -> 1f to 0f }
        rot[0] = c; rot[1] = s; rot[2] = -s; rot[3] = c
    }
}

class Dissolve(val old: Int, val amount: Float, val oldScale: Float, val shiftX: Float, val shiftY: Float, val gain: FloatArray)

/** External texture -> retro picture. Shared by the live camera and the importer. GL thread only. */
class RetroPipeline(ctx: Context) {
    private val shaders = Shaders(ctx.assets)
    private val osd = OsdRenderer(ctx)
    private val camera = shaders.camera()
    private val overlay = shaders.effect("overlay.frag")
    private val blit = shaders.effect("plain2.frag")
    private val effects = HashMap<String, Program>()
    private val quad = Quad()

    private var style: RetroStyle? = null
    private var wide = false
    private val clean = arrayOfNulls<Fbo>(2)      // camera at tape resolution, this and last frame
    private val taped = arrayOfNulls<Fbo>(2)      // the same with the date burnt in
    private val first = arrayOfNulls<Fbo>(2)      // output of pass 1
    private var out: Fbo? = null
    private var frame = 0
    private var fresh = true

    /** the picture shown last, before any retro processing */
    val newestClean: Fbo? get() = if (fresh) null else clean[0]
    val width get() = out?.w ?: 0
    val height get() = out?.h ?: 0

    fun configure(s: RetroStyle, w: Boolean) {
        if (s == style && w == wide && out != null) return
        releaseTargets()
        style = s; wide = w
        val sw = s.srcWidth(w)
        for (i in 0..1) { clean[i] = Fbo(sw, s.srcH); first[i] = Fbo(sw, s.srcH); if (s.osdOnTape) taped[i] = Fbo(sw, s.srcH) }
        out = Fbo(s.outWidth(w), s.outH)
        fresh = true; frame = 0
    }

    fun drawCamera(tex: ExternalTexture, v: SourceView, dst: Fbo, d: Dissolve?) {
        dst.bind()
        G.glDisable(G.GL_BLEND)
        val p = camera
        p.use()
        p.texture(0, "uCam", tex.id, GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        p.texture(1, "uOld", d?.old ?: 0)
        G.glUniformMatrix4fv(p.u("uSt"), 1, false, tex.matrix, 0)
        G.glUniformMatrix2fv(p.u("uRot"), 1, false, v.rot, 0)
        val want = dst.w.toFloat() / dst.h
        if (want > v.aspect) p.set("uFit", 1f, v.aspect / want) else p.set("uFit", want / v.aspect, 1f)
        p.set("uZoom", v.zoom)
        p.set("uMirror", if (v.mirrorX) -1f else 1f, 1f)
        p.set("uStep", 1f / dst.w, 1f / dst.h)
        p.set("uDissolve", d?.amount ?: 1f)
        p.set("uOldScale", d?.oldScale ?: 1f)
        p.set("uShift", d?.shiftX ?: 0f, d?.shiftY ?: 0f)
        p.set("uGain", d?.gain ?: ONE)
        drawQuad()
    }

    fun process(tex: ExternalTexture, v: SourceView, d: Dissolve?, look: Look, glitch: Float, seconds: Double, now: Date) {
        val s = style ?: return
        val target = out ?: return
        swap(clean); swap(first); swap(taped)
        val c = clean[0]!!
        drawCamera(tex, v, c, d)
        val osdTex = osd.update(look, if (s.osdOnTape) c.w else target.w, if (s.osdOnTape) c.h else target.h, now, seconds)
        var signal = clean
        if (s.osdOnTape) {
            val t = taped[0]!!
            t.bind()
            blit.use(); blit.texture(0, "uTex", c.tex); drawQuad()
            if (osdTex != 0) drawOverlay(osdTex)
            signal = taped
        }
        G.glDisable(G.GL_BLEND)
        val f = first[0]!!
        // interlace combs belong to neighbouring fields; at slide-show rates they would be a double exposure
        val prev = if (fresh || (!s.feedback && look.fps < 24)) signal[0]!!.tex else if (s.feedback) first[1]!!.tex else signal[1]!!.tex
        effect(s.pass1, signal[0]!!, prev, f, s.a, look, glitch, seconds)
        effect(s.pass2, f, first[1]!!.tex, target, s.b, look, glitch, seconds)
        if (!s.osdOnTape && osdTex != 0) { target.bind(); drawOverlay(osdTex) }
        fresh = false
        frame = (frame + 1) and 4095
    }

    private fun drawOverlay(id: Int) {
        G.glEnable(G.GL_BLEND)
        G.glBlendFunc(G.GL_ONE, G.GL_ONE_MINUS_SRC_ALPHA)
        overlay.use(); overlay.texture(0, "uTex", id); drawQuad()
        G.glDisable(G.GL_BLEND)
    }

    private fun effect(name: String, src: Fbo, prev: Int, dst: Fbo, param: FloatArray, l: Look, glitch: Float, t: Double) {
        val p = effects.getOrPut(name) { shaders.effect(name) }
        dst.bind()
        p.use()
        p.texture(0, "uTex", src.tex); p.texture(1, "uPrev", prev)
        p.set("uSrc", src.w.toFloat(), src.h.toFloat())
        p.set("uOut", dst.w.toFloat(), dst.h.toFloat())
        p.set("uTime", (t % 900.0).toFloat())
        p.set("uFrame", if (fresh) 0f else frame.toFloat())
        p.set("uGlitch", glitch); p.set("uWear", l.wear); p.set("uTracking", l.tracking)
        p.set("uAdj", floatArrayOf(l.bright, l.contrast, l.color, l.tint))
        p.set("uSharp", l.sharp); p.set("uFilter", l.filter); p.set("uParam", param)
        drawQuad()
    }

    /** Copies the finished picture to the currently bound window surface. */
    fun present(w: Int, h: Int) {
        val o = out ?: return
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, 0)
        G.glViewport(0, 0, w, h)
        G.glDisable(G.GL_BLEND)
        blit.use(); blit.texture(0, "uTex", o.tex); drawQuad()
    }

    /** The finished picture, upright. */
    fun snapshot(): Bitmap? {
        val o = out?.takeIf { !fresh } ?: return null
        val b = ByteBuffer.allocateDirect(o.w * o.h * 4)
        o.bind()
        G.glReadPixels(0, 0, o.w, o.h, G.GL_RGBA, G.GL_UNSIGNED_BYTE, b)
        b.rewind()
        val raw = Bitmap.createBitmap(o.w, o.h, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
        return Bitmap.createBitmap(raw, 0, 0, o.w, o.h, Matrix().apply { setScale(1f, -1f) }, false).also { raw.recycle() }
    }

    private fun <T> swap(a: Array<T>) { val t = a[0]; a[0] = a[1]; a[1] = t }

    private fun releaseTargets() {
        for (set in listOf(clean, taped, first)) for (i in 0..1) { set[i]?.release(); set[i] = null }
        out?.release(); out = null
    }

    fun release() {
        releaseTargets(); osd.release()
        effects.values.forEach { it.release() }
        camera.release(); overlay.release(); blit.release()
        quad.release()
    }

    private companion object { val ONE = floatArrayOf(1f, 1f, 1f) }
}
