package com.retrotape.camera.record

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import com.retrotape.camera.Look
import com.retrotape.camera.gl.Egl
import com.retrotape.camera.gl.ExternalTexture
import com.retrotape.camera.gl.RetroPipeline
import com.retrotape.camera.gl.SourceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Runs an existing video through the current format. Blocking; call from a worker thread. */
class VideoImporter(private val ctx: Context, private val source: Uri, private val look: Look, private val retroAudio: Boolean) {
    @Volatile var cancelled = false

    private class Packet(val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private class Sound(val format: MediaFormat, val packets: List<Packet>)

    fun run(progress: (Float) -> Unit): Uri? {
        val sound = try { transcodeAudio { progress(it * 0.15f) } } catch (e: Exception) { android.util.Log.w("Importer", "audio skipped", e); null }
        if (cancelled) return null
        return transcodeVideo(sound) { progress(0.15f + it * 0.85f) }
    }

    private fun open(prefix: String): Pair<MediaExtractor, MediaFormat>? {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, source, null)
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)!!.startsWith(prefix)) { ex.selectTrack(i); return ex to f }
        }
        ex.release()
        return null
    }

    // ---- sound: decode -> mono 44.1k -> retro -> AAC in memory ----------------------
    private fun transcodeAudio(progress: (Float) -> Unit): Sound? {
        val (ex, fmt) = open("audio/") ?: return null
        val total = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1) else 1L
        val dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        val enc = Codecs.aac()
        val packets = ArrayList<Packet>()
        var outFormat: MediaFormat? = null
        try {
            dec.configure(fmt, null, null, 0); dec.start(); enc.start()
            val dsp = RetroAudio(look.style.audio, AUDIO_RATE).apply { wear = look.wear }
            val info = MediaCodec.BufferInfo(); val eInfo = MediaCodec.BufferInfo()
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var float = false
            var fed = false; var decoded = false; var done = false
            val block = ShortArray(1024); var fill = 0; var samples = 0L
            var last = 0f; var phase = 0.0

            fun drain(wait: Long) {
                while (true) {
                    val i = enc.dequeueOutputBuffer(eInfo, wait)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { outFormat = enc.outputFormat; continue }
                    if (i < 0) return
                    if (eInfo.size > 0 && eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val src = enc.getOutputBuffer(i)!!
                        val b = ByteBuffer.allocate(eInfo.size)
                        src.position(eInfo.offset); src.limit(eInfo.offset + eInfo.size); b.put(src); b.flip()
                        packets.add(Packet(b, MediaCodec.BufferInfo().apply { set(0, b.limit(), eInfo.presentationTimeUs, eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()) }))
                    }
                    enc.releaseOutputBuffer(i, false)
                    if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; return }
                }
            }
            fun flush(end: Boolean) {
                if (retroAudio) dsp.process(block, fill)
                var i: Int
                do { i = enc.dequeueInputBuffer(10_000); if (i < 0) drain(0) } while (i < 0 && !cancelled)
                if (i < 0) return
                val b = enc.getInputBuffer(i)!!; b.clear()
                b.order(ByteOrder.nativeOrder()).asShortBuffer().put(block, 0, fill)
                enc.queueInputBuffer(i, 0, fill * 2, samples * 1_000_000L / AUDIO_RATE, if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                samples += fill; fill = 0
                drain(0)
            }
            while (!decoded && !cancelled) {
                if (!fed) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); progress((ex.sampleTime.toFloat() / total).coerceIn(0f, 1f)); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = dec.outputFormat
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val raw = dec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    raw.position(info.offset); raw.limit(info.offset + info.size)
                    val sh = raw.asShortBuffer(); val fl = raw.asFloatBuffer()
                    val frames = (if (float) fl.remaining() else sh.remaining()) / channels
                    val step = rate.toDouble() / AUDIO_RATE
                    for (k in 0 until frames) {
                        var m = 0f
                        for (c in 0 until channels) m += if (float) fl.get(k * channels + c) else sh.get(k * channels + c) / 32768f
                        m /= channels
                        while (phase < 1.0) {               // linear resampling
                            block[fill++] = ((last + (m - last) * phase.toFloat()) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                            if (fill == block.size) flush(false)
                            phase += step
                        }
                        phase -= 1.0
                        last = m
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoded = true
                }
            }
            if (!cancelled) { flush(true); var spins = 0; while (!done && spins++ < 200) drain(10_000) }
        } finally {
            runCatching { dec.stop() }; dec.release(); runCatching { enc.stop() }; enc.release(); ex.release()
        }
        val f = outFormat
        return if (f == null || packets.isEmpty()) null else Sound(f, packets)
    }

    // ---- picture -----------------------------------------------------------------
    private fun transcodeVideo(sound: Sound?, progress: (Float) -> Unit): Uri? {
        val (ex, fmt) = open("video/") ?: error("No video track")
        val style = look.style
        val rotation = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else 0
        fmt.setInteger(MediaFormat.KEY_ROTATION, 0)       // turned in the shader, identically on every phone
        val vw = fmt.getInteger(MediaFormat.KEY_WIDTH); val vh = fmt.getInteger(MediaFormat.KEY_HEIGHT)
        val total = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1) else 1L
        val shot = shootDate()

        val clip = OutputClip(ctx, style.id)
        val mux = Mux(clip, if (sound != null) 2 else 1)
        val egl = Egl()
        val frames = HandlerThread("import-frames").apply { start() }
        var ok = false
        var pipe: RetroPipeline? = null; var tex: ExternalTexture? = null; var dec: MediaCodec? = null; var enc: MediaCodec? = null
        try {
            pipe = RetroPipeline(ctx).apply { configure(style, look.wide) }
            tex = ExternalTexture()
            val arrived = Semaphore(0)
            tex.surfaceTexture.setOnFrameAvailableListener({ arrived.release() }, Handler(frames.looper))
            val decSurface = android.view.Surface(tex.surfaceTexture)
            enc = Codecs.video(style.outWidth(look.wide), style.outH, style.fps, style.bitrate)
            val input = enc.createInputSurface()
            val window = egl.window(input)
            enc.start()
            dec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec.configure(fmt, decSurface, null, 0)
            dec.start()

            val view = SourceView().apply {
                aspect = if (rotation % 180 == 90) vh.toFloat() / vw else vw.toFloat() / vh
                rotate(rotation)          // picture must turn clockwise, so sample counter-clockwise
            }
            var vTrack = -1; var aTrack = -1; var aNext = 0
            val info = MediaCodec.BufferInfo(); val eInfo = MediaCodec.BufferInfo()
            fun audioUntil(us: Long) {
                if (sound == null || aTrack < 0) return
                while (aNext < sound.packets.size && sound.packets[aNext].info.presentationTimeUs <= us) {
                    val p = sound.packets[aNext++]; mux.write(aTrack, p.data, p.info)
                }
            }
            fun drain(wait: Long): Boolean {
                while (true) {
                    val i = enc.dequeueOutputBuffer(eInfo, wait)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        vTrack = mux.add(enc.outputFormat); if (sound != null) aTrack = mux.add(sound.format); continue
                    }
                    if (i < 0) return false
                    if (eInfo.size > 0 && eInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        audioUntil(eInfo.presentationTimeUs); mux.write(vTrack, enc.getOutputBuffer(i)!!, eInfo)
                    }
                    enc.releaseOutputBuffer(i, false)
                    if (eInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }

            var fed = false; var decoded = false
            val step = 1_000_000L / style.fps
            var nextUs = Long.MIN_VALUE; var firstUs = -1L
            while (!decoded && !cancelled) {
                if (!fed) {
                    val i = dec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (n < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                        else { dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5_000)
                if (o >= 0) {
                    val us = info.presentationTimeUs
                    val take = info.size > 0 && (nextUs == Long.MIN_VALUE || us >= nextUs - step / 3)
                    dec.releaseOutputBuffer(o, take)
                    if (take) {
                        if (firstUs < 0) firstUs = us
                        nextUs = if (nextUs == Long.MIN_VALUE || us > nextUs + 2 * step) us + step else nextUs + step
                        if (arrived.tryAcquire(2, TimeUnit.SECONDS)) {
                            egl.makeIdle()
                            tex.latch()
                            pipe.process(tex, view, null, look, 0f, us / 1e6, if (look.dateMode == Look.DATE_REAL && shot != null) Date(shot + us / 1000) else look.fakeNow((shot ?: System.currentTimeMillis()) + us / 1000))
                            egl.makeCurrent(window); pipe.present(pipe.width, pipe.height)
                            egl.setTime(window, us * 1000); egl.swap(window); egl.makeIdle()
                        }
                        progress((us.toFloat() / total).coerceIn(0f, 1f))
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoded = true
                }
                drain(0)
            }
            if (!cancelled) {
                enc.signalEndOfInputStream()
                var spins = 0
                while (!drain(20_000) && spins++ < 300) Unit
                audioUntil(Long.MAX_VALUE)
                ok = true
            }
            egl.destroy(window); input.release(); decSurface.release()
        } finally {
            runCatching { dec?.stop() }; dec?.release(); runCatching { enc?.stop() }; enc?.release(); ex.release()
            runCatching { egl.makeIdle(); tex?.release(); pipe?.release(); egl.release() }
            frames.quitSafely()
            val finished = mux.finish()
            if (ok && finished) clip.publish() else { clip.discard(); ok = false }
        }
        return if (ok) clip.uri else null
    }

    /** Imported clips show the day they were shot. */
    private fun shootDate(): Long? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(ctx, source)
            val s = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE) ?: return null
            SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s.take(15))?.time?.takeIf { it > 0 }
        } finally { r.release() }
    }.getOrNull()
}
