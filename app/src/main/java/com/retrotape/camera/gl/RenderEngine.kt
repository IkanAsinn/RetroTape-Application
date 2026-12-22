package com.retrotape.camera.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES30 as G
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.retrotape.camera.BuildConfig
import com.retrotape.camera.Look
import com.retrotape.camera.camera.CameraInfo
import com.retrotape.camera.camera.LensAligner
import com.retrotape.camera.camera.LensPlan
import com.retrotape.camera.camera.ZoomMotor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Live path: camera -> zoom -> retro shaders -> viewfinder + encoder, all on one GL thread and all
 * paced by camera timestamps.
 *
 * Zoom is continuous by construction. Total zoom comes from [ZoomMotor]; every frame is scaled by
 * `total / hardware zoom of exactly that frame`, so it does not matter when the phone decides to
 * change lens. The remaining differences between lenses (parallax, colour) are measured on the
 * first frame of the new lens and dissolved away.
 */
class RenderEngine(private val ctx: Context, private var look: Look) {
    interface Host {
        fun onTextureReady(texture: SurfaceTexture)
        fun requestLens(ratio: Float)
        fun onZoom(zoom: Float, min: Float, max: Float, moving: Boolean)
        fun onRenderError(message: String)
    }

    private val thread = HandlerThread("gl", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    var host: Host? = null

    private var egl: Egl? = null
    private var pipe: RetroPipeline? = null
    private var cam: ExternalTexture? = null
    private var preview: EGLSurface? = null
    private var previewW = 0
    private var previewH = 0
    private var encoder: EGLSurface? = null
    @Volatile private var encoderPts: ((Long) -> Long)? = null

    private var info: CameraInfo? = null
    private var displayRotation = 0
    val motor = ZoomMotor()
    private var plan = LensPlan(listOf(1f))
    private var singleLens = true
    private var lens = 1f                 // hardware ratio of the frame being drawn
    private var wantedLens = 1f           // what the camera was asked for
    private var wantedAt = 0L
    private var lastZoom = 1f
    private var moveTold = false

    private val zoomTs = LongArray(64)
    private val zoomOf = FloatArray(64)
    private var zoomHead = 0

    private var lastTs = 0L
    private var motorTs = 0L
    private val pacer = Pacer()
    private val photos = ArrayDeque<(Bitmap?) -> Unit>()
    private var waiting = 0L              // timestamp of a latched frame whose zoom is still unknown

    private var small: Fbo? = null
    private var oldFrame: Fbo? = null
    private var blendAge = Float.MAX_VALUE
    private var blendZoom = 1f
    private var match = LensAligner.NONE

    @Volatile var touchGlitch = 0f
    @Volatile var shakeGlitch = 0f
    private var glitch = 0f
    private val view = SourceView()

    init {
        post {
            egl = Egl()
            pipe = RetroPipeline(ctx).also { it.configure(look.style, look.wide) }
        }
    }

    private fun post(f: () -> Unit) = handler.post {
        try { f() } catch (e: Exception) { Log.e(TAG, "render", e); host?.onRenderError(e.message ?: e.toString()) }
    }

    // ---- control -------------------------------------------------------------
    fun setLook(l: Look) = post { look = l; pipe?.configure(l.style, l.wide) }

    fun setPreview(surface: Surface?, w: Int, h: Int) {
        val job = Runnable {
            val e = egl ?: return@Runnable
            preview?.let { e.destroy(it) }
            preview = null
            if (surface != null && surface.isValid) try {
                preview = e.window(surface); previewW = w; previewH = h
            } catch (x: Exception) { Log.w(TAG, "preview", x) }
        }
        // the surface dies when surfaceDestroyed returns, so removal must be synchronous
        if (surface == null) runSync(job) else handler.post(job)
    }

    private fun runSync(r: Runnable) {
        val lock = java.util.concurrent.CountDownLatch(1)
        if (handler.post { try { r.run() } finally { lock.countDown() } }) lock.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** Creates a fresh SurfaceTexture for a camera that is about to open. */
    fun prepareCamera() = post {
        cam?.release()
        waiting = 0L; lastTs = 0L; motorTs = 0L; pacer.reset(); dropPhotos()
        cam = ExternalTexture().also { c ->
            c.surfaceTexture.setOnFrameAvailableListener({ onFrame(c) }, handler)
            host?.onTextureReady(c.surfaceTexture)
        }
    }

    fun setDisplayRotation(deg: Int) = post { displayRotation = deg }

    fun setCamera(i: CameraInfo, single: Boolean, speed: Float, keepZoom: Boolean) = post {
        info = i
        singleLens = single || i.lensStops.size < 2
        plan = LensPlan(if (singleLens) listOf(1f) else i.lensStops)
        val stops = plan.stops
        motor.setRange(if (singleLens) 1f else stops.first(), if (i.front) 4f else if (singleLens) 8f else max(10f, stops.last() * 4f).coerceAtMost(30f))
        motor.maxSpeed = speed
        if (!keepZoom) motor.jumpTo(1f)
        lens = 1f; wantedLens = 1f; blendAge = Float.MAX_VALUE
        synchronized(zoomTs) { zoomTs.fill(0) }
        val start = plan.initial(motor.zoom)
        if (start != 1f) ask(start)
        host?.onZoom(motor.zoom, motor.min, motor.max, false)
    }

    /** Hands over a finished frame of its own to every request, null if none came. On the GL thread. */
    fun takePhoto(done: (Bitmap?) -> Unit) = post { photos.addLast(done) }
    private fun dropPhotos() { while (photos.isNotEmpty()) photos.removeFirst()(null) }

    fun setZoomSpeed(s: Float) = post { motor.maxSpeed = s }
    fun zoom(direction: Int) { motor.direction = direction }

    fun setEncoder(surface: Surface?, pts: ((Long) -> Long)?) {
        val job = Runnable {
            val e = egl ?: return@Runnable
            encoder?.let { e.destroy(it) }
            encoder = null; encoderPts = null
            if (surface != null) try { encoder = e.window(surface); encoderPts = pts } catch (x: Exception) {
                Log.e(TAG, "encoder", x); host?.onRenderError("Encoder: ${x.message}")
            }
        }
        runSync(job)
    }

    /** Camera thread: actual zoom of the frame taken at [ts]. */
    fun frameZoom(ts: Long, ratio: Float) {
        synchronized(zoomTs) { zoomTs[zoomHead] = ts; zoomOf[zoomHead] = ratio; zoomHead = (zoomHead + 1) and 63 }
    }

    /** Viewfinder point (0..1, y down) -> sensor point (0..1, y down). */
    fun toSensor(x: Float, y: Float, done: (Float, Float) -> Unit) = post {
        val i = info ?: return@post
        aim(i, motor.zoom / lens)
        val want = (pipe?.width ?: 4).toFloat() / max(1, pipe?.height ?: 3)
        var cx = (x - 0.5f) * (if (want > view.aspect) 1f else want / view.aspect) / view.zoom
        val cy = (0.5f - y) * (if (want > view.aspect) view.aspect / want else 1f) / view.zoom
        if (view.mirrorX) cx = -cx
        var nx = view.rot[0] * cx + view.rot[2] * cy
        val ny = view.rot[1] * cx + view.rot[3] * cy
        if (i.front) nx = -nx
        val (c, s) = when (i.sensorOrientation) { 90 -> 0f to 1f; 180 -> -1f to 0f; 270 -> 0f to -1f; else -> 1f to 0f }
        done((nx * c - ny * s + 0.5f).coerceIn(0f, 1f), (0.5f - (nx * s + ny * c)).coerceIn(0f, 1f))
    }

    fun release() {
        runSync {
            host = null
            preview?.let { egl?.destroy(it) }; encoder?.let { egl?.destroy(it) }
            cam?.release(); pipe?.release(); small?.release(); oldFrame?.release()
            egl?.release(); egl = null
        }
        thread.quitSafely()
    }

    // ---- frame loop ------------------------------------------------------------
    private fun onFrame(c: ExternalTexture) {
        if (c !== cam || egl == null) return
        try {
            egl!!.makeIdle()
            val ts = c.latch()
            waiting = 0L
            if (BuildConfig.DEBUG) stat(ts)
            // the zoom motor runs on every camera frame, so a short press counts at 5 fps too
            motor.step(if (motorTs == 0L) 0.033f else ((ts - motorTs) / 1e9f).coerceIn(0.001f, 0.1f))
            motorTs = ts
            if (!pacer.take(ts, targetFps())) return
            tryRender(c, ts, SystemClock.uptimeMillis())
        } catch (e: Exception) { Log.e(TAG, "frame", e); host?.onRenderError(e.message ?: e.toString()) }
    }

    private var seen = 0
    private var drawn = 0
    private fun stat(ts: Long) {
        if (seen++ < 3 || seen % 30 == 0) {
            val b = ByteBuffer.allocateDirect(4)
            pipe?.newestClean?.let { it.bind(); G.glReadPixels(it.w / 2, it.h / 2, 1, 1, G.GL_RGBA, G.GL_UNSIGNED_BYTE, b) }
            Log.d(TAG, "in=$seen drawn=$drawn rot=$displayRotation/${info?.sensorOrientation} ts=$ts info=${info != null} preview=${preview != null} centre=${b[0].toInt() and 255},${b[1].toInt() and 255},${b[2].toInt() and 255} glErr=${G.glGetError()}")
        }
    }

    private fun targetFps() = min(info?.fps ?: 30, look.fps)

    private fun tryRender(c: ExternalTexture, ts: Long, since: Long) {
        val switching = wantedLens != lens
        var ratio = lens
        if (switching) {
            val known = lookup(ts)
            if (known == null && SystemClock.uptimeMillis() - since < 60) {
                // the capture result usually lands within a few ms of the image
                waiting = ts
                handler.postDelayed({ if (waiting == ts && c === cam && egl != null) try { egl!!.makeIdle(); tryRender(c, ts, since) } catch (e: Exception) { Log.e(TAG, "late", e) } }, 3)
                return
            }
            waiting = 0L
            if (known != null) ratio = if (abs(known - wantedLens) < 0.04f * wantedLens) wantedLens else known
            else if (SystemClock.uptimeMillis() - wantedAt > 900) ratio = wantedLens     // phone never reports it
        }
        render(c, ts, ratio)
    }

    private fun lookup(ts: Long): Float? = synchronized(zoomTs) {
        for (i in zoomTs.indices) if (zoomTs[i] != 0L && abs(zoomTs[i] - ts) < 2_000_000L) return zoomOf[i]
        null
    }

    private fun aim(i: CameraInfo, digital: Float) {
        // the SurfaceTexture matrix already turns the image upright for the natural orientation
        val natural = if (i.sensorOrientation % 180 == 90) i.size.height.toFloat() / i.size.width else i.size.width.toFloat() / i.size.height
        view.aspect = if (displayRotation % 180 == 90) 1f / natural else natural
        view.rotate(-displayRotation)
        view.zoom = max(1f, digital)
        view.mirrorX = i.front && !look.mirrorSelfie
    }

    private fun render(c: ExternalTexture, ts: Long, ratio: Float) {
        val i = info ?: return
        val p = pipe ?: return
        val dt = if (lastTs == 0L) 0.033f else ((ts - lastTs) / 1e9f).coerceIn(0.001f, 0.25f)
        lastTs = ts

        var z = motor.zoom
        if (z < ratio) z = ratio            // the wider lens is not there yet: hold, never show black
        aim(i, z / ratio)

        if (abs(ratio / lens - 1f) > 0.05f) beginDissolve(p, c, z)
        lens = ratio
        val next = plan.next(z, motor.velocity, wantedLens)
        if (next != wantedLens && blendAge > BLEND && SystemClock.uptimeMillis() - wantedAt > 500) ask(next)

        val want = max(touchGlitch, shakeGlitch)
        shakeGlitch *= exp(-dt / 0.35f)
        glitch += (want - glitch) * (1f - exp(-dt / if (want > glitch) 0.05f else 0.22f))
        if (glitch < 0.004f) glitch = 0f

        p.process(c, view, dissolve(z, dt), look, glitch, ts / 1e9, look.fakeNow())
        lastZoom = z
        drawn++
        photos.removeFirstOrNull()?.let { done ->
            done(try { p.snapshot() } catch (e: Throwable) { Log.e(TAG, "photo", e); null })     // out of memory included
        }

        val e = egl!!
        encoder?.let { s ->
            val pts = encoderPts?.invoke(ts) ?: -1L
            if (pts >= 0) {
                e.makeCurrent(s); p.present(p.width, p.height)
                e.setTime(s, pts); e.swap(s)
            }
        }
        preview?.let { s ->
            if (e.makeCurrent(s)) { p.present(previewW, previewH); e.setTime(s, System.nanoTime()); e.swap(s) }
        }
        e.makeIdle()
        val moving = motor.moving
        if (moving || moveTold) host?.onZoom(z, motor.min, motor.max, moving)
        moveTold = moving
    }

    private fun ask(ratio: Float) {
        wantedLens = ratio; wantedAt = SystemClock.uptimeMillis()
        host?.requestLens(ratio)
    }

    private fun beginDissolve(p: RetroPipeline, c: ExternalTexture, z: Float) {
        val from = p.newestClean ?: return
        val keep = oldFrame?.takeIf { it.w == from.w && it.h == from.h } ?: Fbo(from.w, from.h).also { oldFrame?.release(); oldFrame = it }
        G.glBindFramebuffer(G.GL_READ_FRAMEBUFFER, from.id)
        G.glBindFramebuffer(G.GL_DRAW_FRAMEBUFFER, keep.id)
        G.glBlitFramebuffer(0, 0, from.w, from.h, 0, 0, from.w, from.h, G.GL_COLOR_BUFFER_BIT, G.GL_NEAREST)
        val s = small ?: Fbo(SMALL_W, SMALL_H).also { small = it }
        val one = floatArrayOf(1f, 1f, 1f)
        p.drawCamera(c, view, s, Dissolve(keep.tex, 0f, z / lastZoom, 0f, 0f, one))
        val a = read(s)
        p.drawCamera(c, view, s, null)
        match = LensAligner.match(a, read(s), SMALL_W, SMALL_H)
        blendAge = 0f
        blendZoom = lastZoom
        if (BuildConfig.DEBUG) Log.d(TAG, "lens change at $z from $lastZoom: shift ${match.shiftX},${match.shiftY} gain ${match.gain.joinToString()}")
    }

    private fun read(f: Fbo): ByteArray {
        f.bind()
        val b = ByteBuffer.allocateDirect(f.w * f.h * 4)
        G.glReadPixels(0, 0, f.w, f.h, G.GL_RGBA, G.GL_UNSIGNED_BYTE, b)
        return ByteArray(b.capacity()).also { b.rewind(); b.get(it) }
    }

    private fun dissolve(z: Float, dt: Float): Dissolve? {
        if (blendAge > SETTLE) return null
        val t = (blendAge / BLEND).coerceIn(0f, 1f)
        val s = 1f - smooth((blendAge / SETTLE).coerceIn(0f, 1f))          // how much correction is left
        blendAge += dt
        val g = FloatArray(3) { 1f + (match.gain[it] - 1f) * s }
        return Dissolve(oldFrame!!.tex, smooth(t), z / blendZoom, match.shiftX * s, match.shiftY * s, g)
    }

    private fun smooth(t: Float) = t * t * (3 - 2 * t)

    private companion object {
        const val TAG = "RenderEngine"
        const val BLEND = 0.20f          // seconds of cross-dissolve
        const val SETTLE = 1.1f          // seconds until parallax / colour correction is gone
        const val SMALL_W = 160
        const val SMALL_H = 120
    }
}
