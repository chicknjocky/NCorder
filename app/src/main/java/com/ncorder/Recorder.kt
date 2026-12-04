package com.ncorder

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Encodes the effect-processed frames (via an input Surface) and the microphone into one MP4 in Movies/NCorder.
class Recorder(private val ctx: Context, val w: Int, val h: Int, @Volatile private var useAudio: Boolean) {
    val uri: Uri
    private val pfd: ParcelFileDescriptor
    private val muxer: MediaMuxer
    private val vc: MediaCodec
    val surface: Surface
    private val startNano = System.nanoTime()
    private var firstTs = -1L
    private var firstArrive = 0L
    private var vTrack = -1
    private var aTrack = -1
    @Volatile private var started = false
    @Volatile private var stopping = false
    @Volatile private var failed = false
    private var vThread: Thread? = null
    private var aThread: Thread? = null

    companion object {
        // Largest size (same shape) that this phone's H.264 encoder can do.
        fun fit(w: Int, h: Int): Pair<Int, Int> {
            var ww = w and 1.inv()
            var hh = h and 1.inv()
            try {
                val info = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { it.isEncoder && "video/avc" in it.supportedTypes }
                val caps = info?.getCapabilitiesForType("video/avc")?.videoCapabilities
                while (caps != null && !caps.isSizeSupported(ww, hh) && ww > 320) {
                    ww = (ww * 3 / 4) and 1.inv(); hh = (hh * 3 / 4) and 1.inv()
                }
            } catch (e: Exception) { }
            return Pair(ww, hh)
        }
    }

    init {
        val name = "NCorder_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val v = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/NCorder")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, v)!!
        pfd = ctx.contentResolver.openFileDescriptor(uri, "rw")!!
        muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val bitrate = (w.toLong() * h * 30 * 0.12).toInt().coerceIn(2_000_000, 40_000_000)
        val f = MediaFormat.createVideoFormat("video/avc", w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        vc = MediaCodec.createEncoderByType("video/avc")
        vc.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = vc.createInputSurface()
        vc.start()
    }

    // Video presentation time in ns, on the same clock as the audio.
    fun pts(ts: Long): Long {
        if (firstTs < 0) { firstTs = ts; firstArrive = System.nanoTime() }
        return (ts - firstTs) + (firstArrive - startNano)
    }

    fun begin() {
        vThread = Thread { drainVideo() }.also { it.start() }
        if (useAudio) aThread = Thread { audioLoop() }.also { it.start() }
    }

    fun fail() { failed = true }
    fun endVideo() { try { vc.signalEndOfInputStream() } catch (e: Exception) { } }

    @Synchronized private fun addTrack(f: MediaFormat, video: Boolean) {
        if (video) vTrack = muxer.addTrack(f) else aTrack = muxer.addTrack(f)
        maybeStart()
    }

    @Synchronized private fun maybeStart() {
        if (!started && vTrack >= 0 && (!useAudio || aTrack >= 0)) { muxer.start(); started = true }
    }

    private fun waitStarted() { while (!started && !failed && !(stopping && vTrack < 0)) Thread.sleep(5) }

    private fun drainVideo() {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val i = vc.dequeueOutputBuffer(info, 10_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) addTrack(vc.outputFormat, true)
                else if (i >= 0) {
                    val b = vc.getOutputBuffer(i)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0) {
                        waitStarted()
                        if (started) { b.position(info.offset); b.limit(info.offset + info.size); muxer.writeSampleData(vTrack, b, info) }
                    }
                    vc.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } catch (e: Exception) { failed = true }
    }

    private fun audioLoop() {
        var ar: AudioRecord? = null
        var ac: MediaCodec? = null
        try {
            val rate = 44100
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            ar = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
            val f = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 128000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            ac = MediaCodec.createEncoderByType("audio/mp4a-latm")
            ac.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            ac.start(); ar.startRecording()
            val base = (System.nanoTime() - startNano) / 1000
            var total = 0L
            var eos = false
            var done = false
            val info = MediaCodec.BufferInfo()
            while (!done) {
                if (!eos) {
                    val ii = ac.dequeueInputBuffer(5000)
                    if (ii >= 0) {
                        val ib = ac.getInputBuffer(ii)!!
                        ib.clear()
                        val n = ar.read(ib, ib.capacity())
                        val pts = base + total * 1_000_000L / rate
                        if (stopping) { ac.queueInputBuffer(ii, 0, maxOf(n, 0), pts, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eos = true }
                        else if (n > 0) { ac.queueInputBuffer(ii, 0, n, pts, 0); total += n / 2 }
                        else ac.queueInputBuffer(ii, 0, 0, pts, 0)
                    }
                }
                while (true) {
                    val oi = ac.dequeueOutputBuffer(info, 0)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) addTrack(ac.outputFormat, false)
                    else if (oi >= 0) {
                        val b = ac.getOutputBuffer(oi)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0) {
                            waitStarted()
                            if (started) { b.position(info.offset); b.limit(info.offset + info.size); muxer.writeSampleData(aTrack, b, info) }
                        }
                        ac.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break }
                    } else break
                }
            }
        } catch (e: Exception) {
            useAudio = false   // keep recording the picture without sound
            maybeStart()
        } finally {
            try { ar?.stop() } catch (e: Exception) { }
            ar?.release()
            try { ac?.stop() } catch (e: Exception) { }
            ac?.release()
        }
    }

    // Stops everything, closes the file, and reports the saved video (or null if nothing usable was recorded).
    fun finish(onDone: (Uri?) -> Unit) {
        Thread {
            stopping = true
            try { vThread?.join(4000); aThread?.join(4000) } catch (e: Exception) { }
            var ok = started && !failed
            try { if (started) muxer.stop() } catch (e: Exception) { ok = false }
            try { muxer.release() } catch (e: Exception) { }
            try { vc.stop() } catch (e: Exception) { }
            try { vc.release() } catch (e: Exception) { }
            try { surface.release() } catch (e: Exception) { }
            try { pfd.close() } catch (e: Exception) { }
            if (ok) {
                val v = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                ctx.contentResolver.update(uri, v, null, null)
                onDone(uri)
            } else {
                try { ctx.contentResolver.delete(uri, null, null) } catch (e: Exception) { }
                onDone(null)
            }
        }.start()
    }
}
