package com.retrotape.camera.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView
import com.retrotape.camera.Prefs
import com.retrotape.camera.R
import com.retrotape.camera.RetroStyle
import com.retrotape.camera.record.VideoImporter
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** The tapes you made, plus "run an existing video through this format". */
class LibraryActivity : Activity() {
    private class Clip(val uri: Uri, val name: String, val ms: Long, val date: Long, val photo: Boolean)
    private var clips = listOf<Clip>()
    private val pool = Executors.newFixedThreadPool(2)
    private lateinit var grid: GridView
    private lateinit var empty: TextView
    private lateinit var root: FrameLayout
    private var importer: VideoImporter? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = Prefs(this)
        root = FrameLayout(this).apply { setBackgroundColor(0xFF15130F.toInt()); fitsSystemWindows = true }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dpi(20f), dpi(8f), dpi(12f), dpi(4f)) }
        head.addView(osdText(getString(R.string.library), 27f, OSD_YELLOW), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        fun button(s: String, f: () -> Unit) = head.addView(osdText(s, 21f).apply { setPadding(dpi(14f), dpi(12f), dpi(14f), dpi(12f)); setOnClickListener { f() } })
        button(getString(R.string.import_as, prefs.style.title.uppercase())) { choose() }
        button(getString(R.string.back)) { finish() }
        col.addView(head)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT; columnWidth = dpi(170f); stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dpi(10f); verticalSpacing = dpi(12f); setPadding(dpi(20f), dpi(8f), dpi(20f), dpi(20f)); clipToPadding = false
            adapter = shelf
            setOnItemClickListener { _, _, i, _ -> startActivity(Intent(this@LibraryActivity, PlayerActivity::class.java).setData(clips[i].uri)) }
        }
        col.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(col)
        empty = osdText(getString(R.string.library_empty), 21f, 0xB0FFFFFF.toInt()).apply { gravity = Gravity.CENTER }
        root.addView(empty, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)
    }

    override fun onResume() { super.onResume(); load() }
    override fun onDestroy() { importer?.cancelled = true; pool.shutdownNow(); super.onDestroy() }

    private fun load() = pool.execute {
        val list = ArrayList<Clip>()
        val c = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        contentResolver.query(c, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATE_ADDED),
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("Movies/RetroTape%"), "${MediaStore.Video.Media.DATE_ADDED} DESC, ${MediaStore.Video.Media._ID} DESC")?.use {
            while (it.moveToNext()) list += Clip(ContentUris.withAppendedId(c, it.getLong(0)), it.getString(1) ?: "", it.getLong(2), it.getLong(3) * 1000, false)
        }
        val p = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        contentResolver.query(p, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_ADDED),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?", arrayOf("Pictures/RetroTape%"), null)?.use {
            while (it.moveToNext()) list += Clip(ContentUris.withAppendedId(p, it.getLong(0)), it.getString(1) ?: "", 0, it.getLong(2) * 1000, true)
        }
        list.sortWith(compareByDescending<Clip> { it.date }.thenByDescending { ContentUris.parseId(it.uri) })
        runOnUiThread { clips = list; shelf.notifyDataSetChanged(); empty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE }
    }

    private val shelf = object : BaseAdapter() {
        override fun getCount() = clips.size
        override fun getItem(i: Int) = clips[i]
        override fun getItemId(i: Int) = ContentUris.parseId(clips[i].uri)
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val act = this@LibraryActivity
            val v = old as? LinearLayout ?: LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF24211C.toInt()); setPadding(dpi(6f), dpi(6f), dpi(6f), dpi(6f))
                addView(ImageView(act).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Color.BLACK) }, LinearLayout.LayoutParams(MATCH_PARENT, dpi(118f)))
                addView(osdText("", 20f).apply { setPadding(0, dpi(5f), 0, 0) }); addView(osdText("", 16f, 0xA8FFFFFF.toInt()))
            }
            val clip = clips[i]
            val img = v.getChildAt(0) as ImageView
            val style = RetroStyle.of(clip.name.split("_").getOrNull(1)?.lowercase())
            (v.getChildAt(1) as TextView).text = getString(R.string.clip_line, style.title, if (clip.photo) getString(R.string.photo) else "%d:%02d".format(clip.ms / 60000, clip.ms / 1000 % 60))
            (v.getChildAt(2) as TextView).text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(clip.date))
            img.tag = clip.uri; img.setImageDrawable(null)
            pool.execute {
                val t = runCatching { contentResolver.loadThumbnail(clip.uri, Size(480, 360), null) }.getOrNull() ?: return@execute
                runOnUiThread { if (img.tag == clip.uri) img.setImageBitmap(t) }
            }
            return v
        }
    }

    // ---- import -----------------------------------------------------------------
    private fun choose() {
        val i = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("video/*")
        else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
        @Suppress("DEPRECATION") startActivityForResult(i, 7)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (code == 7 && result == RESULT_OK && uri != null) convert(uri)
    }

    private fun convert(uri: Uri) {
        if (importer != null) return
        val prefs = Prefs(this)
        val job = VideoImporter(this, uri, prefs.look(), prefs.b("retroAudio", true)).also { importer = it }
        val label = osdText("", 25f, OSD_YELLOW).apply { gravity = Gravity.CENTER }
        val cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(0xF0101C6E.toInt()); isClickable = true
            addView(label)
            addView(osdText(getString(R.string.cancel), 21f).apply { setPadding(dpi(24f), dpi(18f), dpi(24f), dpi(18f)); setOnClickListener { job.cancelled = true } })
        }
        root.addView(cover, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        fun show(p: Float) {
            val n = (p * 20).toInt().coerceIn(0, 20)
            label.text = getString(R.string.importing, "\u2588".repeat(n) + "\u2591".repeat(20 - n), (p * 100).toInt())
        }
        show(0f)
        thread(name = "import") {
            var last = 0L
            val out = try {
                job.run { p -> val t = System.currentTimeMillis(); if (t - last > 100) { last = t; runOnUiThread { show(p) } } }
            } catch (e: Exception) { Log.e("Library", "import", e); null }
            Log.i("Library", "imported $out")
            runOnUiThread {
                importer = null; root.removeView(cover); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                if (isDestroyed) return@runOnUiThread
                if (out == null && !job.cancelled) AlertDialog.Builder(this).setMessage(R.string.import_failed).setPositiveButton(android.R.string.ok, null).show()
                load()
            }
        }
    }
}

class PlayerActivity : Activity() {
    private var video: VideoView? = null
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val uri = intent.data ?: return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val type = contentResolver.getType(uri) ?: "video/mp4"
        val photo = type.startsWith("image/")
        val screen: View = if (photo) ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setImageURI(uri) } else VideoView(this).also { video = it }
        root.addView(screen, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; fitsSystemWindows = true; setPadding(dpi(12f), dpi(4f), dpi(12f), 0) }
        fun button(s: Int, f: () -> Unit) = bar.addView(osdText(getString(s), 23f).apply { setPadding(dpi(14f), dpi(12f), dpi(14f), dpi(12f)); setOnClickListener { f() } })
        button(R.string.back) { finish() }
        bar.addView(osdText(if (photo) getString(R.string.photo) else "PLAY \u25B6", 23f, OSD_YELLOW).apply { gravity = Gravity.CENTER; setPadding(0, dpi(12f), 0, dpi(12f)) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        button(R.string.share) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
        }
        button(R.string.delete) {
            AlertDialog.Builder(this).setMessage(if (photo) R.string.delete_photo_ask else R.string.delete_ask)
                .setPositiveButton(R.string.delete) { _, _ -> runCatching { contentResolver.delete(uri, null, null) }.onFailure { Log.w("Player", "delete", it) }; finish() }
                .setNegativeButton(R.string.cancel, null).show()
        }
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
        setContentView(root)
        val video = video ?: return
        video.setMediaController(MediaController(this).also { it.setAnchorView(video) })
        video.setVideoURI(uri)
        video.setOnPreparedListener { video.start() }
        video.setOnErrorListener { _, _, _ -> AlertDialog.Builder(this).setMessage(R.string.play_failed).setPositiveButton(android.R.string.ok) { _, _ -> finish() }.show(); true }
    }
    override fun onPause() { video?.pause(); super.onPause() }
}
