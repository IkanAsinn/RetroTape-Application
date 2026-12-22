package com.retrotape.camera

import android.Manifest
import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.retrotape.camera.camera.CameraController
import com.retrotape.camera.camera.CameraInfo
import com.retrotape.camera.gl.RenderEngine
import com.retrotape.camera.record.Recorder
import com.retrotape.camera.record.VideoImporter
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real thing without a screen: camera, zoom, shaders, codecs, muxer, MediaStore. */
@RunWith(AndroidJUnit4::class)
class PipelineTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx: Context = inst.targetContext
    private val made = ArrayList<Uri>()

    @Before fun grant() {
        for (p in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) inst.uiAutomation.grantRuntimePermission(ctx.packageName, p)
    }
    /** Copies stay in the app's external files for inspection; the gallery is left clean. */
    @After fun clean() = made.forEach { u ->
        val name = InstrumentationRegistry.getArguments().getString("keep") ?: "clip"
        val f = File(ctx.getExternalFilesDir(null), "$name-${made.indexOf(u)}.mp4")
        ctx.contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        ctx.contentResolver.delete(u, null, null)
    }

    private fun style() = RetroStyle.of(InstrumentationRegistry.getArguments().getString("style"))

    @Test fun recordsWhileZooming() {
        val prefs = Prefs(ctx)
        val look = prefs.look(style())
        val camera = CameraController(ctx)
        val engine = RenderEngine(ctx, look)
        val ready = CountDownLatch(1)
        var info: CameraInfo? = null
        val problems = ArrayList<String>()
        val zooms = ArrayList<Float>()
        val listener = object : CameraController.Listener {
            override fun onCameraReady(i: CameraInfo) { info = i; engine.setCamera(i, true, 0.42f, false); ready.countDown() }
            override fun onFrameZoom(timestamp: Long, ratio: Float) = engine.frameZoom(timestamp, ratio)
            override fun onCameraError(message: String) { problems += message }
        }
        engine.host = object : RenderEngine.Host {
            override fun onTextureReady(texture: SurfaceTexture) { camera.open(false, texture, 30, false, listener) }
            override fun requestLens(ratio: Float) { camera.setLens(ratio) }
            override fun onZoom(zoom: Float, min: Float, max: Float, moving: Boolean) { synchronized(zooms) { zooms += zoom } }
            override fun onRenderError(message: String) { problems += message }
        }
        try {
            engine.setDisplayRotation(if (look.style.portraitBody) 0 else 90)
            engine.prepareCamera()
            assertTrue("camera opens", ready.await(40, TimeUnit.SECONDS))
            val r = Recorder(ctx, look, look.style.fps, info!!.realtimeClock, true, true)
            val t0 = System.nanoTime()
            r.start()
            engine.setEncoder(r.surface, r::videoPts)
            engine.zoom(1); Thread.sleep(7000); engine.zoom(0)
            val p0 = System.nanoTime(); r.pause(); Thread.sleep(5000); r.resume(); val p1 = System.nanoTime()
            Thread.sleep(3000)
            engine.setEncoder(null, null)
            val live = ((System.nanoTime() - t0 - (p1 - p0)) / 1_000_000).toInt()
            val uri = r.stop()
            assertEquals(emptyList<String>(), problems)
            assertNotNull("clip saved", uri)
            made += uri!!
            check(uri, look, live - 2_500..live + 600)      // the pause must not be in the file
            synchronized(zooms) {
                assertTrue("zoomed ${zooms.last()}", zooms.last() > 1.05f)
                assertTrue("only ever zooms in", zooms.zipWithNext().all { (a, b) -> b >= a - 1e-4f })
            }
        } finally { camera.release(); engine.release() }
    }

    @Test fun importsSidewaysClip() {
        val f = File(ctx.cacheDir, "in.mp4")
        inst.context.assets.open("sideways.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        val look = Prefs(ctx).look(style())
        val uri = VideoImporter(ctx, Uri.fromFile(f), look, true).run { }
        assertNotNull(uri)
        made += uri!!
        check(uri, look, 2_700..3_400)
    }

    @Test fun cancelledImportLeavesNothing() {
        val f = File(ctx.cacheDir, "in.mp4")
        inst.context.assets.open("sideways.mp4").use { i -> f.outputStream().use { i.copyTo(it) } }
        val job = VideoImporter(ctx, Uri.fromFile(f), Prefs(ctx).look(style()), true)
        assertNull(job.run { if (it > 0.2f) job.cancelled = true })
    }

    private fun check(uri: Uri, look: Look, ms: IntRange) {
        val ex = MediaExtractor().apply { setDataSource(ctx, uri, null) }
        val mimes = (0 until ex.trackCount).map { ex.getTrackFormat(it) }
        val video = mimes.single { it.getString(MediaFormat.KEY_MIME) == "video/avc" }
        assertEquals(look.style.outW, video.getInteger(MediaFormat.KEY_WIDTH))
        assertEquals(look.style.outH, video.getInteger(MediaFormat.KEY_HEIGHT))
        assertTrue("has sound", mimes.any { it.getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" })
        ex.release()
        val m = MediaMetadataRetriever().apply { setDataSource(ctx, uri) }
        val d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt()
        m.release()
        assertTrue("duration $d in $ms", d in ms)
    }
}
