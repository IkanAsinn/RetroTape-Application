package com.retrotape.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlin.math.abs
import kotlin.math.hypot

data class CameraInfo(
    val id: String,
    val front: Boolean,
    val sensorOrientation: Int,
    val size: Size,
    val fps: Int,
    /** hardware zoom ratios at which a lens begins; [1] when only one lens is reachable */
    val lensStops: List<Float>,
    val hasTorch: Boolean,
    val realtimeClock: Boolean,
)

/** Camera2, one stream. Reports the true zoom ratio of every frame so the renderer can compensate. */
class CameraController(private val ctx: Context) {
    interface Listener {
        fun onCameraReady(info: CameraInfo)
        fun onFrameZoom(timestamp: Long, ratio: Float)
        fun onCameraError(message: String)
    }

    private val manager = ctx.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var builder: CaptureRequest.Builder? = null
    private var surface: Surface? = null
    private var chars: C? = null
    private var listener: Listener? = null
    private var generation = 0

    private var ratio = 1f
    private var torch = false
    private var stabilize = false

    fun open(front: Boolean, texture: SurfaceTexture, wantFps: Int, stabilize: Boolean, l: Listener) = handler.post {
        closeNow()
        listener = l
        this.stabilize = stabilize
        ratio = 1f
        val gen = ++generation
        try {
            val id = pick(front) ?: return@post l.onCameraError("No camera")
            val ch = manager.getCameraCharacteristics(id)
            chars = ch
            val info = describe(id, ch, wantFps)
            texture.setDefaultBufferSize(info.size.width, info.size.height)
            surface = Surface(texture)
            openDevice(id, info, gen)
        } catch (e: Exception) { fail(e) }
    }

    @SuppressLint("MissingPermission")
    private fun openDevice(id: String, info: CameraInfo, gen: Int) {
        manager.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                if (gen != generation) { d.close(); return }
                device = d
                try { startSession(d, info, gen) } catch (e: Exception) { fail(e) }
            }
            override fun onDisconnected(d: CameraDevice) { d.close(); if (gen == generation) device = null }
            override fun onError(d: CameraDevice, error: Int) {
                d.close()
                if (gen == generation) { device = null; listener?.onCameraError("Camera error $error") }
            }
        }, handler)
    }

    private fun startSession(d: CameraDevice, info: CameraInfo, gen: Int) {
        val s = surface ?: return
        d.createCaptureSession(SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR, listOf(OutputConfiguration(s)), { handler.post(it) },
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(cs: CameraCaptureSession) {
                    if (gen != generation) return
                    session = cs
                    builder = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(s)
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange(info.fps))
                        val af = chars?.get(C.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
                        if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in af)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    }
                    submit()
                    listener?.onCameraReady(info)
                }
                override fun onConfigureFailed(cs: CameraCaptureSession) { listener?.onCameraError("Camera session failed") }
            }))
    }

    private val results = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, t: TotalCaptureResult) {
            val ts = t.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
            val z = if (Build.VERSION.SDK_INT >= 30) t.get(CaptureResult.CONTROL_ZOOM_RATIO) ?: 1f else 1f
            listener?.onFrameZoom(ts, z)
        }
    }

    private fun submit() {
        val b = builder ?: return
        val s = session ?: return
        val ch = chars ?: return
        if (Build.VERSION.SDK_INT >= 30 && ch.get(C.CONTROL_ZOOM_RATIO_RANGE) != null) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, ratio)
        b.set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        val eis = CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
        val hasEis = eis in (ch.get(C.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0))
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, if (stabilize && hasEis) eis else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON in (ch.get(C.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: IntArray(0)))
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
        try { s.setRepeatingRequest(b.build(), results, handler) } catch (e: Exception) { Log.w(TAG, "submit", e) }
    }

    fun setLens(r: Float) = handler.post { if (r != ratio) { ratio = r; submit() } }
    fun setTorch(on: Boolean) = handler.post { torch = on; submit() }
    fun setStabilize(on: Boolean) = handler.post { stabilize = on; submit() }

    /** x, y in 0..1 of the sensor image (y down). */
    fun focus(x: Float, y: Float) = handler.post {
        val b = builder ?: return@post
        val s = session ?: return@post
        val ch = chars ?: return@post
        val a: Rect = ch.get(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return@post
        val side = a.width() / 9
        val rect = Rect(
            (x * a.width() - side / 2).toInt().coerceIn(0, a.width() - side), (y * a.height() - side / 2).toInt().coerceIn(0, a.height() - side), 0, 0,
        ).apply { right = left + side; bottom = top + side }
        val region = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX - 1))
        try {
            if ((ch.get(C.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, region)
            val afModes = ch.get(C.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            if ((ch.get(C.CONTROL_MAX_REGIONS_AF) ?: 0) > 0 && CaptureRequest.CONTROL_AF_MODE_AUTO in afModes) {
                b.set(CaptureRequest.CONTROL_AF_REGIONS, region)
                b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                s.capture(b.build(), results, handler)
                b.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            }
            submit()
            handler.removeCallbacks(refocus)
            handler.postDelayed(refocus, 5000)
        } catch (e: Exception) { Log.w(TAG, "focus", e) }
    }

    /** Back to continuous AF so a tap does not freeze focus for the rest of the take. */
    private val refocus = Runnable {
        val b = builder ?: return@Runnable
        val af = chars?.get(C.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        b.set(CaptureRequest.CONTROL_AE_REGIONS, null)
        b.set(CaptureRequest.CONTROL_AF_REGIONS, null)
        if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in af)
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        submit()
    }

    fun close() = handler.post { generation++; closeNow() }
    fun release() { close(); thread.quitSafely() }

    private fun closeNow() {
        handler.removeCallbacks(refocus)
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        surface?.release()
        session = null; device = null; builder = null; surface = null; torch = false
    }

    private fun fail(e: Exception) { Log.e(TAG, "camera", e); listener?.onCameraError(e.message ?: e.javaClass.simpleName) }

    private fun pick(front: Boolean): String? {
        val want = if (front) C.LENS_FACING_FRONT else C.LENS_FACING_BACK
        val ids = manager.cameraIdList
        return ids.firstOrNull { manager.getCameraCharacteristics(it).get(C.LENS_FACING) == want } ?: ids.firstOrNull()
    }

    private fun fpsRange(fps: Int): Range<Int> {
        val all = chars?.get(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return Range(fps, fps)
        return all.firstOrNull { it.lower == fps && it.upper == fps }
            ?: all.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: all.maxByOrNull { it.upper }!!
    }

    private fun describe(id: String, ch: C, wantFps: Int): CameraInfo {
        val ranges = ch.get(C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        val fps = if (wantFps >= 60 && ranges.any { it.lower == 60 && it.upper == 60 }) 60 else 30
        return CameraInfo(
            id, ch.get(C.LENS_FACING) == C.LENS_FACING_FRONT, ch.get(C.SENSOR_ORIENTATION) ?: 90,
            pickSize(ch, fps), fps, stops(ch), ch.get(C.FLASH_INFO_AVAILABLE) == true,
            ch.get(C.SENSOR_INFO_TIMESTAMP_SOURCE) == C.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME,
        )
    }

    /**
     * The retro formats have 144..540 lines, so a large 4:3 stream is the zoom reserve: digital zoom
     * stays lossless until the crop is smaller than the target.
     */
    private fun pickSize(ch: C, fps: Int): Size {
        val map = ch.get(C.SCALER_STREAM_CONFIGURATION_MAP)!!
        val frame = 1_000_000_000L / fps + 500_000L
        val ok = map.getOutputSizes(SurfaceTexture::class.java).filter {
            it.width <= 2600 && (map.getOutputMinFrameDuration(SurfaceTexture::class.java, it).let { d -> d == 0L || d <= frame })
        }
        val a = ch.get(C.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val sensor = if (a != null && a.height() > 0) a.width().toFloat() / a.height() else 4f / 3
        return ok.filter { abs(it.width.toFloat() / it.height - sensor) < 0.03f }.maxByOrNull { it.width }?.takeIf { it.width >= 1200 }
            ?: ok.maxByOrNull { it.width * it.height }
            ?: map.getOutputSizes(ImageFormat.YUV_420_888).first()
    }

    private fun stops(ch: C): List<Float> {
        if (Build.VERSION.SDK_INT < 30) return listOf(1f)
        val range = ch.get(C.CONTROL_ZOOM_RATIO_RANGE) ?: return listOf(1f)
        val physical = ch.physicalCameraIds
        val out = sortedSetOf(1f)
        if (range.lower < 0.95f) out.add(range.lower)
        val main = ch.get(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val mainEq = if (main != null) equivalent(main, ch) else null
        if (mainEq != null) for (p in physical) runCatching {
            val pc = manager.getCameraCharacteristics(p)
            val f = pc.get(C.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)!!.first()
            val r = equivalent(f, pc)!! / mainEq
            if (r > 1.6f && r < range.upper) out.add(r * 1.01f)
        }
        // near-duplicates (two lenses of the same focal length) are not worth a switch
        return out.fold(mutableListOf()) { acc, v -> if (acc.isEmpty() || v > acc.last() * 1.3f) acc.add(v); acc }
    }

    private fun equivalent(focal: Float, ch: C): Float? {
        val s = ch.get(C.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val d = hypot(s.width, s.height)
        return if (d > 0) focal / d else null
    }

    private companion object { const val TAG = "RetroCamera" }
}
