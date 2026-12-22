package com.retrotape.camera.record

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import com.retrotape.camera.Look
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max

const val AUDIO_RATE = 44100

/** A pending MediaStore entry in Movies/RetroTape. */
class OutputClip(private val ctx: Context, styleId: String) {
    val uri: Uri
    val fd: android.os.ParcelFileDescriptor

    init {
        val name = "RT_${styleId.uppercase()}_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RetroTape")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v) ?: error("MediaStore refused the file")
        fd = ctx.contentResolver.openFileDescriptor(uri, "rw") ?: error("Cannot open output")
    }

    fun publish() {
        fd.close()
        ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    }
    fun discard() { runCatching { fd.close() }; runCatching { ctx.contentResolver.delete(uri, null, null) } }
}

/** Muxer that waits for all tracks and buffers what arrives early. Thread safe. */
class Mux(clip: OutputClip, private var tracks: Int) {
    private val muxer = MediaMuxer(clip.fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private class Early(val track: Int, val data: ByteBuffer, val info: MediaCodec.BufferInfo)
    private val early = ArrayList<Early>()
    private var added = 0
    private var started = false
    var written = 0; private set

    @Synchronized fun add(f: MediaFormat): Int {
        val t = muxer.addTrack(f)
        added++
        begin()
        return t
    }

    /** A track that was promised will not come (its encoder failed): carry on with the others. */
    @Synchronized fun giveUpTrack() { if (!started) { tracks--; begin() } }

    private fun begin() {
        if (started || added == 0 || added < tracks) return
        muxer.start(); started = true
        early.sortBy { it.info.presentationTimeUs }
        early.forEach { muxer.writeSampleData(it.track, it.data, it.info); written++ }
        early.clear()
    }

    @Synchronized fun write(track: Int, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        if (started) { muxer.writeSampleData(track, data, info); written++; return }
        val copy = ByteBuffer.allocate(info.size)
        data.position(info.offset); data.limit(info.offset + info.size); copy.put(data); copy.flip()
        early.add(Early(track, copy, MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }))
    }

    /** true if a playable file was produced */
    @Synchronized fun finish(): Boolean {
        tracks = added
        runCatching { begin() }.onFailure { Log.e("Mux", "late start", it) }
        val ok = started && written > 0
        return try { if (ok) muxer.stop(); muxer.release(); ok } catch (e: Exception) { Log.e("Mux", "stop", e); false }
    }
}

object Codecs {
    fun video(w: Int, h: Int, fps: Int, bitrate: Int): MediaCodec {
        val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply { configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
    }
    fun aac(): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }
    }
}

/** One take. Create, [start], optionally [pause]/[resume], then [stop] off the main thread. */
class Recorder(
    private val ctx: Context, private val look: Look, fps: Int, private val realtimeClock: Boolean,
    private val withAudio: Boolean, private val retroAudio: Boolean,
) {
    private val style = look.style
    private val video = Codecs.video(style.outWidth(look.wide), style.outH, fps, style.bitrate)
    val surface: Surface = video.createInputSurface()
    private val clip = OutputClip(ctx, style.id)
    private var mic: AudioRecord? = null
    private val mux: Mux
    private var base = 0L
    @Volatile private var pausedAt = 0L
    @Volatile private var pausedTotal = 0L
    @Volatile private var running = false
    private var lastVideo = -1L
    private var threads = ArrayList<Thread>()
    val dsp = RetroAudio(style.audio, AUDIO_RATE).apply { wear = look.wear }

    init {
        if (withAudio) mic = openMic()
        mux = Mux(clip, if (mic != null) 2 else 1)
    }

    @SuppressLint("MissingPermission")
    private fun openMic(): AudioRecord? = try {
        val min = AudioRecord.getMinBufferSize(AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        AudioRecord(MediaRecorder.AudioSource.CAMCORDER, AUDIO_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(min, 8192) * 2)
            .takeIf { it.state == AudioRecord.STATE_INITIALIZED }
    } catch (e: Exception) { Log.w(TAG, "mic", e); null }

    fun start() {
        base = System.nanoTime()
        running = true
        video.start()
        threads += thread(name = "video-out") { drain(video, true) }
        mic?.let { m -> threads += thread(name = "audio", priority = Thread.MAX_PRIORITY) { audioLoop(m) } }
    }

    val paused get() = pausedAt != 0L
    val elapsedMs: Long get() = if (base == 0L) 0 else ((if (paused) pausedAt else System.nanoTime()) - base - pausedTotal) / 1_000_000

    fun pause() { if (!paused) pausedAt = System.nanoTime() }
    fun resume() { if (paused) { pausedTotal += System.nanoTime() - pausedAt; pausedAt = 0L } }

    /** Camera timestamp -> encoder timestamp, or -1 to skip the frame. */
    fun videoPts(sensorTs: Long): Long {
        if (!running || paused) return -1
        val nano = if (realtimeClock) sensorTs + (System.nanoTime() - SystemClock.elapsedRealtimeNanos()) else sensorTs
        // clocks that turn out not to be comparable: fall back to arrival time
        val now = System.nanoTime()
        val t = (if (nano > now || now - nano > 500_000_000L) now else nano) - base - pausedTotal
        if (t < 0 || t <= lastVideo) return -1
        lastVideo = t
        return t
    }

    private fun audioLoop(m: AudioRecord) {
        val enc = try { Codecs.aac().apply { start() } } catch (e: Exception) {
            Log.e(TAG, "no audio encoder", e)
            mux.giveUpTrack(); m.release()
            return
        }
        val out = thread(name = "audio-out") { drain(enc, false) }
        val buf = ShortArray(1024)
        var pts = -1L                                      // µs of the next sample
        try {
            m.startRecording()
            while (running) {
                val n = m.read(buf, 0, buf.size)
                if (n <= 0) { if (n < 0) { Log.w(TAG, "mic read $n"); break } else continue }
                if (paused) { pts = -1; continue }
                val end = (System.nanoTime() - base - pausedTotal) / 1000
                val span = n * 1_000_000L / AUDIO_RATE
                if (pts < 0) pts = max(end - span, lastAudio + 1)
                // sample clock vs. wall clock: only correct real gaps
                if (end - span - pts > 120_000) pts = end - span
                if (retroAudio) dsp.process(buf, n)
                feed(enc, buf, n, pts)
                lastAudio = pts
                pts += span
            }
        } catch (e: Exception) { Log.e(TAG, "audio", e) } finally {
            runCatching { m.stop() }; m.release()
            // a codec that broke down throws on every call: lose the sound, never the picture
            runCatching {
                val i = enc.dequeueInputBuffer(500_000)
                if (i >= 0) enc.queueInputBuffer(i, 0, 0, max(pts, 0), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            out.join(3000)
            runCatching { enc.stop() }; enc.release()
        }
    }
    private var lastAudio = -1L

    private fun feed(enc: MediaCodec, buf: ShortArray, n: Int, pts: Long) {
        val i = enc.dequeueInputBuffer(50_000)
        if (i < 0) return
        val b = enc.getInputBuffer(i)!!
        b.clear()
        b.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().put(buf, 0, n)
        enc.queueInputBuffer(i, 0, n * 2, pts, 0)
    }

    private fun drain(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        var track = -1
        var quietSince = 0L
        try {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, 100_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) track = mux.add(codec.outputFormat)
                else if (i >= 0) {
                    quietSince = 0
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0)
                        mux.write(track, codec.getOutputBuffer(i)!!, info)
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else if (!running) {
                    // an encoder that never saw a frame may not deliver EOS
                    if (quietSince == 0L) quietSince = SystemClock.uptimeMillis()
                    else if (SystemClock.uptimeMillis() - quietSince > 2500) return
                }
            }
        } catch (e: Exception) { Log.e(TAG, if (isVideo) "video drain" else "audio drain", e) }
        if (track < 0 && !isVideo) mux.giveUpTrack()
    }

    /** Blocking. Detach [surface] from the renderer first. Returns the clip, or null if nothing was recorded. */
    fun stop(): Uri? {
        running = false
        runCatching { video.signalEndOfInputStream() }
        threads.forEach { it.join(5000) }
        runCatching { video.stop() }
        video.release()
        surface.release()
        return if (mux.finish()) { clip.publish(); clip.uri } else { clip.discard(); null }
    }

    private companion object { const val TAG = "Recorder" }
}
