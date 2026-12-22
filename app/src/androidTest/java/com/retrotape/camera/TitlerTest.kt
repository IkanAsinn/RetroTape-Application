package com.retrotape.camera

import android.Manifest
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.retrotape.camera.ui.CameraBodyView
import com.retrotape.camera.ui.MainActivity
import com.retrotape.camera.ui.MenuPanel
import com.retrotape.camera.ui.TitlePanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A tap switches the title on and off, only holding the button opens its menu. */
@RunWith(AndroidJUnit4::class)
class TitlerTest {
    private val inst = InstrumentationRegistry.getInstrumentation()

    private inline fun <reified T : View> find(v: View): T? = all(v).filterIsInstance<T>().firstOrNull()
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun <T> ui(f: () -> T): T { var r: Result<T>? = null; inst.runOnMainSync { r = runCatching(f) }; return r!!.getOrThrow() }
    private fun until(what: String, f: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 30_000
        while (!ui(f)) { assertTrue(what, SystemClock.uptimeMillis() < end); Thread.sleep(100) }
    }

    @Test fun tapTogglesHoldOpens() {
        val ctx = inst.targetContext
        for (p in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) inst.uiAutomation.grantRuntimePermission(ctx.packageName, p)
        val prefs = Prefs(ctx)
        prefs.put("title.on", false); prefs.style = RetroStyle.VHS
        val act = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val root = act.window.decorView
        val body = ui { find<CameraBodyView>(root)!! }
        until("laid out") { body.centre("titler") != null }
        fun touch(action: Int) {
            val (x, y) = body.centre("titler")!!
            val t = SystemClock.uptimeMillis()
            MotionEvent.obtain(t, t, action, x, y, 0).let { body.dispatchTouchEvent(it); it.recycle() }
        }
        for (want in listOf(true, false, true)) {
            ui { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }
            Thread.sleep(900)
            assertEquals(want, prefs.title().on)
            assertNull("a tap must not open the menu", ui { find<TitlePanel>(root) })
        }
        ui { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }
        ui { touch(MotionEvent.ACTION_DOWN) }
        until("holding opens the menu") { find<TitlePanel>(root) != null }
        ui { touch(MotionEvent.ACTION_UP) }
        assertTrue("title is visible while editing", prefs.title().on)
        assertNotNull(ui { find<TitlePanel>(root) })
        ui { act.finish() }
    }

    /** From 24 back to 30 fps is one tap on the right arrow, and the arrows stop at both ends. */
    @Test fun frameRateStepsBothWays() {
        val ctx = inst.targetContext
        val prefs = Prefs(ctx)
        prefs.style = RetroStyle.VHS; prefs.put("vhs.fps", 24)
        val act = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val panel = ui { MenuPanel(act, prefs, {}, {}) }
        val name = act.getString(R.string.fps)
        fun tap(about: Int) = ui { all(panel).single { it.contentDescription == act.getString(about, name) }.performClick() }
        tap(R.string.step_on); assertEquals(30, prefs.fps())
        repeat(3) { tap(R.string.step_on) }; assertEquals(60, prefs.fps())
        tap(R.string.step_back); tap(R.string.step_back); assertEquals(24, prefs.fps())
        repeat(9) { tap(R.string.step_back) }; assertEquals(5, prefs.fps())
        ui { act.finish() }
    }
}
