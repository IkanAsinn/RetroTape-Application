package com.retrotape.camera.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import com.retrotape.camera.Prefs
import com.retrotape.camera.R
import com.retrotape.camera.RetroStyle
import com.retrotape.camera.camera.CameraController
import com.retrotape.camera.camera.CameraInfo
import com.retrotape.camera.gl.RenderEngine
import com.retrotape.camera.record.Photo
import com.retrotape.camera.record.Recorder
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class MainActivity : Activity(), CameraBodyView.Host, RenderEngine.Host, CameraController.Listener, SensorEventListener {
    private lateinit var prefs: Prefs
    private lateinit var engine: RenderEngine
    private lateinit var camera: CameraController
    private lateinit var root: FrameLayout
    private lateinit var finder: SurfaceView
    private lateinit var body: CameraBodyView
    private lateinit var sprites: Sprites
    private val ui = Handler(Looper.getMainLooper())
    private var panel: View? = null
    private var recorder: Recorder? = null
    private var info: CameraInfo? = null
    private var front = false
    private var resumed = false
    private var keepZoom = false
    private var tones: ToneGenerator? = null
    private val shutter = MediaActionSound()
    private val hideZoom = Runnable { body.state.zoomShown = false; body.invalidate() }
    private val clearMessage = Runnable { body.state.message = null; body.invalidate() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = Prefs(this)
        sprites = Sprites(this)
        orient(prefs.style)
        engine = RenderEngine(this, prefs.look()).also { it.host = this }
        camera = CameraController(this)

        root = FrameLayout(this)
        finder = SurfaceView(this)
        root.addView(finder, FrameLayout.LayoutParams(1, 1))
        body = CameraBodyView(this, sprites).also { it.host = this }
        root.addView(body)
        setContentView(root)
        finder.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) = Unit
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { pushRotation(); engine.setPreview(h.surface, w, hh) }
            override fun surfaceDestroyed(h: SurfaceHolder) = engine.setPreview(null, 0, 0)
        })
        root.setOnApplyWindowInsetsListener { _, i ->
            val c = i.displayCutout
            body.setInsets(c?.safeInsetLeft ?: 0, c?.safeInsetTop ?: 0, c?.safeInsetRight ?: 0)
            i
        }
        body.setStyle(prefs.style, prefs.look().wide)
        body.state.info = prefs.b("info", true)
        getSystemService(DisplayManager::class.java).registerDisplayListener(rotationWatch, ui)
        shutter.load(MediaActionSound.SHUTTER_CLICK)
        askPermissions()
    }

    private fun orient(s: RetroStyle) {
        requestedOrientation = if (s.portraitBody) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private val rotationWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = Unit
        override fun onDisplayRemoved(id: Int) = Unit
        override fun onDisplayChanged(id: Int) { pushRotation() }
    }

    /**
     * Asked of the display itself: the activity's own copy can still hold the old rotation while a
     * switch between a landscape and a portrait body is under way.
     */
    private fun pushRotation() {
        val d = getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return
        engine.setDisplayRotation(d.rotation * 90)
    }

    // ---- lifecycle ---------------------------------------------------------------
    override fun onResume() {
        super.onResume()
        resumed = true
        immersive()
        pushRotation()
        engine.zoom(0)
        val sm = getSystemService(SensorManager::class.java)
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        body.state.battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100) / 100f
        if (granted(Manifest.permission.CAMERA)) startCamera(true)
    }

    override fun onPause() {
        resumed = false
        engine.zoom(0); engine.touchGlitch = 0f
        getSystemService(SensorManager::class.java).unregisterListener(this)
        if (starting) take++
        if (recorder != null) stopRecording()
        camera.close()
        setLight(false)
        super.onPause()
    }

    override fun onDestroy() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(rotationWatch)
        ui.removeCallbacksAndMessages(null)
        camera.release(); engine.release(); tones?.release(); shutter.release()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(has: Boolean) { super.onWindowFocusChanged(has); if (has) immersive() }

    @Suppress("DEPRECATION")
    private fun immersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.apply {
                hide(WindowInsets.Type.systemBars())
                systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    // ---- permissions ---------------------------------------------------------------
    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun askPermissions() {
        val need = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO).filter { !granted(it) }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }
    override fun onRequestPermissionsResult(code: Int, p: Array<String>, r: IntArray) {
        if (granted(Manifest.permission.CAMERA)) { say(null); if (resumed && info == null) startCamera(false) }
        else say(getString(R.string.need_camera), true)
    }

    // ---- camera --------------------------------------------------------------------
    /** Lower rates are made by dropping frames, so the camera itself only knows 30 and 60. */
    private fun cameraFps() = if (prefs.fps() == 60) 60 else 30
    private var openedFps = 30
    private fun startCamera(keep: Boolean) { keepZoom = keep; engine.prepareCamera() }

    override fun onTextureReady(texture: SurfaceTexture) {
        ui.post { if (resumed) camera.open(front, texture, cameraFps().also { openedFps = it }, prefs.b("eis", false), this) }
    }

    override fun onCameraReady(info: CameraInfo) {
        engine.setCamera(info, prefs.b("singleLens", true), speed(), keepZoom)
        Log.i(TAG, "camera ${info.id} ${info.size} fps=${info.fps} lenses=${info.lensStops}")
        ui.post { this.info = info; if (body.state.light) camera.setTorch(true); say(null) }
    }
    override fun onFrameZoom(timestamp: Long, ratio: Float) = engine.frameZoom(timestamp, ratio)
    override fun requestLens(ratio: Float) { camera.setLens(ratio) }
    override fun onCameraError(message: String) { ui.post { say(message, true) } }
    override fun onRenderError(message: String) { ui.post { say(message, true) } }

    private fun speed() = floatArrayOf(0.22f, 0.42f, 0.75f)[prefs.i("zoomSpeed", 1).coerceIn(0, 2)]

    override fun onZoom(zoom: Float, min: Float, max: Float, moving: Boolean) {
        ui.post {
            body.state.apply { this.zoom = zoom; zoomMin = min; zoomMax = max; if (moving) zoomShown = true }
            ui.removeCallbacks(hideZoom); ui.postDelayed(hideZoom, 1400)
            body.invalidate()
        }
    }

    private fun say(s: String?, sticky: Boolean = false) {
        ui.removeCallbacks(clearMessage)
        body.state.message = s; body.invalidate()
        if (s != null && !sticky) ui.postDelayed(clearMessage, 1800)
    }

    // ---- controls --------------------------------------------------------------------
    override fun onFinderRect(r: RectF) {
        val lp = finder.layoutParams as FrameLayout.LayoutParams
        lp.width = r.width().toInt() + 2; lp.height = r.height().toInt() + 2
        lp.leftMargin = r.left.toInt() - 1; lp.topMargin = r.top.toInt() - 1
        lp.gravity = Gravity.TOP or Gravity.START
        // posted: this arrives in the middle of a layout pass
        root.post { finder.layoutParams = lp }
    }

    override fun onPress(id: String) {
        when (id) {
            "tele" -> engine.zoom(1)
            "wide" -> engine.zoom(-1)
            "photo" -> shoot()
            else -> if (id.startsWith("dtmf") && recorder == null) dial(id.last())
        }
    }

    override fun onRelease(id: String) {
        when (id) {
            "tele", "wide", "cancel:tele", "cancel:wide" -> engine.zoom(0)
            "rec" -> if (starting) take++ else if (recorder == null) startRecording() else stopRecording()
            "play" -> recorder?.let { if (it.paused) it.resume() else it.pause(); body.state.paused = it.paused; body.invalidate() }
                ?: if (!body.state.busy && !starting) startActivity(Intent(this, LibraryActivity::class.java)) else Unit
            "menu" -> show(MenuPanel(this, prefs, ::closePanel, ::changed))
            "titler" -> {
                val on = !prefs.title().on
                prefs.put("title.on", on); changed("look")
                if (on && idle) say(getString(R.string.title_hold))
            }
            "light" -> setLight(!body.state.light)
            "selfie" -> { front = !front; body.state.selfie = front; if (front) setLight(false); info = null; startCamera(false); body.invalidate() }
            "format" -> if (idle) shelf()
            "next", "prev" -> if (idle) { val all = RetroStyle.entries; pick(all[(prefs.style.ordinal + (if (id == "next") 1 else all.size - 1)) % all.size]) }
        }
    }

    override fun onLongPress(id: String) {
        if (id != "titler") return
        if (!idle) return say(getString(R.string.after_take))
        prefs.put("title.on", true); changed("look")          // edit what you can see
        show(TitlePanel(this, prefs, ::closePanel, ::changed))
    }

    /** One frame exactly as the viewfinder shows it, also in the middle of a take. */
    private fun shoot() {
        if (info == null) return
        val style = prefs.style
        body.blink()
        // the click would end up on the tape
        if (idle && prefs.b("shutterSound", true)) shutter.play(MediaActionSound.SHUTTER_CLICK)
        engine.takePhoto { picture ->
            thread(name = "photo") {
                val uri = picture?.let { Photo.save(applicationContext, style.id, it) }
                picture?.recycle()
                Log.i(TAG, "photo $uri")
                ui.post { say(getString(if (uri != null) R.string.photo_saved else R.string.photo_failed)) }
            }
        }
    }

    private fun dial(c: Char) {
        val t = "0123456789*#".indexOf(c)
        try {
            val g = tones ?: ToneGenerator(AudioManager.STREAM_MUSIC, 45).also { tones = it }
            g.startTone(ToneGenerator.TONE_DTMF_0 + t, 130)
        } catch (e: RuntimeException) { Log.w(TAG, "tone", e) }
    }

    private fun setLight(on: Boolean) {
        val can = on && info?.hasTorch == true
        if (on && !can) say(getString(R.string.no_light))
        if (body.state.light == can) return
        body.state.light = can; camera.setTorch(can); body.invalidate()
    }

    override fun onFinderTap(x: Float, y: Float) { if (panel != null) closePanel() else engine.toSensor(x, y) { sx, sy -> camera.focus(sx, sy) } }
    override fun onFinderHold(x: Float, y: Float, active: Boolean) {
        val g = if (active && prefs.b("touchGlitch", true)) 0.35f + 0.65f * (1 - y) else 0f
        engine.touchGlitch = g; recorder?.dsp?.glitch = g
    }
    override fun onTitleGrab(x: Float, y: Float): Boolean {
        val t = prefs.title()
        return t.on && t.text.isNotBlank() && abs(x - t.x) < 0.10f + 0.022f * t.size * t.text.lines().maxOf { it.length } * 0.6f && abs(y - t.y) < 0.08f * t.size * (0.6f + t.text.lines().size * 0.5f)
    }
    override fun onTitleDrag(dx: Float, dy: Float) {
        val t = prefs.title()
        prefs.put("title.x", (t.x + dx).coerceIn(0.05f, 0.95f)); prefs.put("title.y", (t.y + dy).coerceIn(0.06f, 0.94f)); changed("look")
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP -> { if (e.repeatCount == 0) engine.zoom(1); true }
        KeyEvent.KEYCODE_VOLUME_DOWN -> { if (e.repeatCount == 0) engine.zoom(-1); true }
        KeyEvent.KEYCODE_CAMERA -> { if (e.repeatCount == 0) onRelease("rec"); true }
        else -> super.onKeyDown(code, e)
    }
    override fun onKeyUp(code: Int, e: KeyEvent): Boolean = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> { engine.zoom(0); true }
        else -> super.onKeyUp(code, e)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (!prefs.b("shakeGlitch", false)) return
        val g = abs(sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) - SensorManager.GRAVITY_EARTH)
        if (g > 3.5f) engine.shakeGlitch = max(engine.shakeGlitch, ((g - 3.5f) / 12f).coerceIn(0f, 1f))
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit

    // ---- panels -------------------------------------------------------------------------
    private fun show(v: View) {
        closePanel()
        panel = v
        val f = body.finder
        val lp = if (v is FormatShelf) FrameLayout.LayoutParams(-1, -1)
        else if (prefs.style.portraitBody) FrameLayout.LayoutParams(-1, (root.height * 0.62f).toInt()).apply { val m = dpi(10f); setMargins(m, f.top.toInt() - dpi(20f), m, 0) }
        else FrameLayout.LayoutParams(f.width().toInt(), f.height().toInt()).apply { gravity = Gravity.TOP or Gravity.START; leftMargin = f.left.toInt(); topMargin = f.top.toInt() }
        root.addView(v, lp)
    }

    private fun closePanel() {
        val p = panel ?: return
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(root.windowToken, 0)
        root.removeView(p); panel = null; immersive()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        when { panel != null -> closePanel(); recorder != null -> stopRecording(); else -> super.onBackPressed() }
    }

    private fun shelf() = show(FormatShelf(this, sprites, prefs.style, ::pick, ::closePanel))

    private fun pick(s: RetroStyle) {
        closePanel()
        if (s == prefs.style) return
        prefs.style = s
        orient(s)
        body.setStyle(s, prefs.look().wide)
        changed("fps")
    }

    private fun changed(what: String) {
        body.state.title = prefs.title().on
        when (what) {
            "speed" -> engine.setZoomSpeed(speed())
            "camera" -> if (idle) startCamera(true) else say(getString(R.string.after_take))
            "fps" -> if (idle) { engine.setLook(prefs.look()); if (cameraFps() != openedFps) startCamera(true) } else say(getString(R.string.after_take))
            "info" -> body.state.info = prefs.b("info", true)
            "shape" -> if (idle) { closePanel(); body.setStyle(prefs.style, prefs.look().wide); engine.setLook(prefs.look()) } else say(getString(R.string.after_take))
            // size and frame rate are fixed while a take is running
            else -> engine.setLook(if (idle) prefs.look() else prefs.look().copy(wide = takeWide, fps = takeFps))
        }
        body.invalidate()
    }
    private var takeWide = false
    private var takeFps = 30
    private val idle get() = recorder == null && !starting

    // ---- recording ------------------------------------------------------------------------
    private fun startRecording() {
        val i = info
        if (body.state.busy || starting || i == null) return
        closePanel()
        val look = prefs.look()
        takeWide = look.wide; takeFps = look.fps
        val fps = min(i.fps, look.fps)
        val sound = prefs.b("mic", true) && granted(Manifest.permission.RECORD_AUDIO)
        val retro = prefs.b("retroAudio", true)
        // opening codecs, microphone and file can take hundreds of ms: never on the UI thread
        val ticket = ++take
        starting = true
        thread(name = "start-take") {
            val r = try {
                Recorder(applicationContext, look, fps, i.realtimeClock, sound, retro).also { it.start(); engine.setEncoder(it.surface, it::videoPts) }
            } catch (e: Exception) { Log.e(TAG, "record", e); null }
            ui.post {
                starting = false
                when {
                    r == null -> say(getString(R.string.record_failed))
                    ticket != take || !resumed -> finish(r)          // left the app or pressed REC again meanwhile
                    else -> {
                        recorder = r
                        body.state.recording = true; body.state.paused = false
                        ui.post(clock); body.invalidate()
                    }
                }
            }
        }
    }
    private var take = 0
    private var starting = false

    private val clock = object : Runnable {
        override fun run() { val r = recorder ?: return; body.state.elapsedMs = r.elapsedMs; ui.postDelayed(this, 100) }
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        finish(r)
    }

    private fun finish(r: Recorder) {
        body.state.apply { recording = false; paused = false; busy = true }
        body.invalidate()
        thread(name = "finish-take") {
            engine.setEncoder(null, null)
            val uri: Uri? = try { r.stop() } catch (e: Exception) { Log.e(TAG, "stop", e); null }
            Log.i(TAG, "saved $uri")
            ui.post {
                body.state.busy = false; say(getString(if (uri != null) R.string.saved else R.string.record_failed))
                // settings that had to wait for the end of the take
                if (prefs.look().wide != takeWide) changed("shape")
                // away from the app only the look: coming back opens the camera at the right rate
                if (prefs.fps() != takeFps) { if (resumed) changed("fps") else engine.setLook(prefs.look()) }
            }
        }
    }

    private companion object { const val TAG = "RetroTape" }
}
