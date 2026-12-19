package dev.replayx

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Captura (MediaProjection → VirtualDisplay → Surface del MediaCodec H.264) + audio (AudioRecord → AAC)
 * y vuelca las muestras codificadas en el [RingBuffer]. Todo con codificadores hardware cuando existen.
 */
class Recorder(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val cfg: Config,
    private val ring: RingBuffer,
    private val onError: (String) -> Unit,
) {
    private val dm = ctx.getSystemService(DisplayManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var vd: VirtualDisplay? = null
    @Volatile private var video: VideoEnc? = null
    private var audio: AudioPipe? = null
    private var epoch = 0
    private var rotation = -1
    @Volatile private var stopped = false
    var software = false; private set
    var audioNote = ""; private set

    private class Screen(val w: Int, val h: Int, val dpi: Int, val rot: Int)

    @Suppress("DEPRECATION")
    private fun screen(): Screen {
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        d.getRealMetrics(m)
        return Screen(m.widthPixels, m.heightPixels, m.densityDpi, d.rotation)
    }

    fun describe(): String {
        val v = video ?: return ""
        return "${v.w}x${v.h} · ${v.fps} fps · " + if (software) "codificación por SOFTWARE (no hay hardware)" else "hardware"
    }

    fun start() {
        val s = screen(); rotation = s.rot
        val (w, h) = Caps.fitSize(s.w, s.h, cfg.resShort)
        ring.newEpoch(0)
        val v = VideoEnc(w, h, 0); video = v
        // Android 14+: solo se puede crear UN VirtualDisplay por proyección; al rotar se usa setSurface/resize.
        vd = projection.createVirtualDisplay("ReplayX", w, h, s.dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, v.inputSurface, null, main)
        dm.registerDisplayListener(listener, main)
        if (cfg.audio != AUDIO_NONE) {
            audio = AudioPipe().also { it.start() }
        }
    }

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && !stopped) rotateIfNeeded()
        }
    }

    private fun rotateIfNeeded() {
        val s = screen()
        if (s.rot == rotation) return
        rotation = s.rot
        val old = video ?: return
        val (w, h) = Caps.fitSize(s.w, s.h, cfg.resShort)
        if (w == old.w && h == old.h) return
        try {
            epoch++
            ring.newEpoch(epoch)
            val n = VideoEnc(w, h, epoch)
            vd?.setSurface(n.inputSurface)
            vd?.resize(w, h, s.dpi)
            video = n
            old.stop()
        } catch (t: Throwable) {
            onError("Rotación: ${t.message}")
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        runCatching { dm.unregisterDisplayListener(listener) }
        runCatching { audio?.shutdown() }
        runCatching { video?.stop() }
        runCatching { vd?.release() }
        runCatching { projection.stop() }
    }

    // ---------------------------------------------------------------- vídeo
    private inner class VideoEnc(val w: Int, val h: Int, val ep: Int) {
        private val codec: MediaCodec
        private val encSurface: Surface
        private val gl: GlFrameLimiter
        val inputSurface: Surface get() = gl.inputSurface
        val fps: Int = Caps.effectiveFps(w, h, cfg.fps)
        @Volatile private var run = true
        private val thread: Thread

        init {
            val info = Caps.avcEncoder()
            software = info == null || !Caps.isHardware(info)
            codec = if (info != null) MediaCodec.createByCodecName(info.name) else MediaCodec.createEncoderByType(Caps.AVC)
            val (minK, maxK) = Caps.bitrateRangeKbps()
            val fmt = MediaFormat.createVideoFormat(Caps.AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, cfg.bitrateKbps.coerceIn(minK, maxK) * 1000)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)               // keyframe cada 1 s: granularidad de corte
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger("max-bframes", 0)                                   // sin B-frames: PTS monótonos para el muxer
            }
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encSurface = codec.createInputSurface()
            codec.start()
            // Límite real de FPS: la pantalla se dibuja en el codificador solo cuando toca (ver GlFrameLimiter).
            gl = try {
                GlFrameLimiter(encSurface, w, h, fps, ::requestSync) { src, outF, beat ->
                    RecorderState.fpsInfo.value = "Pantalla $src fps → codificados $outF fps" + if (beat > 0) " (+$beat latido)" else ""
                }
            } catch (t: Throwable) {
                runCatching { codec.stop() }; runCatching { codec.release() }; runCatching { encSurface.release() }
                throw t
            }
            thread = Thread({ drain() }, "replayx-venc-$ep").also { it.start() }
        }

        private fun drain() {
            val bi = MediaCodec.BufferInfo()
            var scratch = ByteArray(1 shl 18)
            try {
                while (run) {
                    val i = codec.dequeueOutputBuffer(bi, 10_000)
                    if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        ring.setVideoFormat(ep, codec.outputFormat)
                    } else if (i >= 0) {
                        if (bi.size > 0 && (bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val b = codec.getOutputBuffer(i)!!
                            b.position(bi.offset); b.limit(bi.offset + bi.size)
                            if (bi.size > scratch.size) scratch = ByteArray(bi.size * 2)
                            b.get(scratch, 0, bi.size)
                            ring.add(TRACK_VIDEO, ep, (bi.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0, bi.presentationTimeUs, scratch, bi.size)
                        }
                        codec.releaseOutputBuffer(i, false)
                    }
                }
            } catch (t: Throwable) {
                if (run) onError("Codificador de vídeo: ${t.message}")
            }
        }

        private fun requestSync() {
            runCatching { codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        }

        fun stop() {
            run = false
            runCatching { gl.release() }              // primero la fuente de fotogramas
            runCatching { thread.join(500) }
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { encSurface.release() }
        }
    }

    // ---------------------------------------------------------------- audio
    private inner class AudioPipe : Thread("replayx-audio") {
        private val rate = 48_000
        private val frames = 1024
        private val chunk = frames * 2 // shorts (estéreo)
        @Volatile private var run = true
        private var internal: AudioRecord? = null
        private var mic: AudioRecord? = null

        fun shutdown() { run = false; runCatching { join(800) } }

        private fun fmt() = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()

        private fun bufSize() = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT), 4096) * 4

        @SuppressLint("MissingPermission")
        private fun buildInternal(): AudioRecord? = try {
            val cap = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            AudioRecord.Builder().setAudioFormat(fmt()).setBufferSizeInBytes(bufSize())
                .setAudioPlaybackCaptureConfig(cap).build().takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (t: Throwable) { null }

        @SuppressLint("MissingPermission")
        private fun buildMic(): AudioRecord? = try {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC).setAudioFormat(fmt())
                .setBufferSizeInBytes(bufSize()).build().takeIf { it.state == AudioRecord.STATE_INITIALIZED }
        } catch (t: Throwable) { null }

        private fun readFull(r: AudioRecord, a: ShortArray): Int {
            var off = 0
            while (run && off < a.size) {
                val n = r.read(a, off, a.size - off)
                if (n < 0) return -1
                off += n
            }
            return off
        }

        override fun run() {
            var enc: MediaCodec? = null
            try {
                val wantInt = cfg.audio == AUDIO_INTERNAL || cfg.audio == AUDIO_BOTH
                val wantMic = cfg.audio == AUDIO_MIC || cfg.audio == AUDIO_BOTH
                if (wantInt) internal = buildInternal()
                if (wantMic) mic = buildMic()
                audioNote = when {
                    wantInt && internal == null && wantMic && mic == null -> "Audio no disponible en este dispositivo"
                    wantInt && internal == null -> "Audio interno no disponible (sin permiso o bloqueado por el sistema)"
                    wantMic && mic == null -> "Micrófono no disponible"
                    else -> ""
                }
                if (internal == null && mic == null) return
                val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
                }
                val e = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                enc = e
                e.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                e.start()
                internal?.startRecording(); mic?.startRecording()

                val a = ShortArray(chunk); val b = ShortArray(chunk)
                val bi = MediaCodec.BufferInfo()
                val chunkUs = frames * 1_000_000L / rate
                var total = 0L
                var baseUs = -1L
                var lastPts = -1L
                var scratch = ByteArray(4096)
                while (run) {
                    val ra = internal?.let { readFull(it, a) } ?: 0
                    val rb = mic?.let { readFull(it, b) } ?: 0
                    if (ra < 0 || rb < 0 || !run) break
                    val out = when {
                        internal != null && mic != null -> { for (i in 0 until chunk) a[i] = (a[i] + b[i]).coerceIn(-32768, 32767).toShort(); a }
                        internal != null -> a
                        else -> b
                    }
                    // Misma base de tiempo que los fotogramas de vídeo (CLOCK_MONOTONIC), sin deriva acumulada.
                    val startNow = System.nanoTime() / 1000 - chunkUs
                    if (baseUs < 0) baseUs = startNow
                    var pts = baseUs + total * 1_000_000L / rate
                    if (startNow - pts > 150_000) { baseUs += startNow - pts; pts = startNow }   // solo corrige hacia delante
                    if (pts <= lastPts) pts = lastPts + chunkUs                                  // AAC: PTS estrictamente crecientes
                    lastPts = pts
                    total += frames

                    val idx = e.dequeueInputBuffer(20_000)
                    if (idx >= 0) {
                        val ib = e.getInputBuffer(idx)!!
                        ib.clear()
                        ib.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(out, 0, chunk)
                        e.queueInputBuffer(idx, 0, chunk * 2, pts, 0)
                    }
                    while (true) {
                        val o = e.dequeueOutputBuffer(bi, 0)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            ring.audioFormat = e.outputFormat
                        } else if (o >= 0) {
                            if (bi.size > 0 && (bi.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                val ob = e.getOutputBuffer(o)!!
                                ob.position(bi.offset); ob.limit(bi.offset + bi.size)
                                if (bi.size > scratch.size) scratch = ByteArray(bi.size * 2)
                                ob.get(scratch, 0, bi.size)
                                ring.add(TRACK_AUDIO, -1, false, bi.presentationTimeUs, scratch, bi.size)
                            }
                            e.releaseOutputBuffer(o, false)
                        } else break
                    }
                }
            } catch (t: Throwable) {
                if (run) audioNote = "Audio detenido: ${t.message}"
            } finally {
                runCatching { internal?.stop() }; runCatching { internal?.release() }
                runCatching { mic?.stop() }; runCatching { mic?.release() }
                runCatching { enc?.stop() }; runCatching { enc?.release() }
            }
        }
    }
}
