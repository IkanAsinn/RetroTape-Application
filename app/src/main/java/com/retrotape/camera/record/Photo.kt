package com.retrotape.camera.record

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Stills go to Pictures/RetroTape, named like the clips so the library can tell the format. */
object Photo {
    fun save(ctx: Context, styleId: String, picture: Bitmap): Uri? {
        val now = Date()
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "RT_${styleId.uppercase()}_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(now) + ".jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RetroTape")
            put(MediaStore.Images.Media.DATE_TAKEN, now.time)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val r = ctx.contentResolver
        var uri: Uri? = null
        return try {
            uri = r.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: error("MediaStore refused the file")
            val ok = r.openOutputStream(uri)?.use { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: false
            check(ok) { "JPEG not written" }
            r.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            Log.e("Photo", "save", e)
            uri?.let { u -> runCatching { r.delete(u, null, null) } }
            null
        }
    }
}
