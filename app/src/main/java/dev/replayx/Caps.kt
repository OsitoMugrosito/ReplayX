package dev.replayx

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Capacidades REALES del codificador H.264 del dispositivo. */
object Caps {
    const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

    fun isHardware(i: MediaCodecInfo) = i.isHardwareAccelerated && !i.isSoftwareOnly

    fun avcEncoder(): MediaCodecInfo? {
        val all = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && AVC in it.supportedTypes }
        return all.firstOrNull { isHardware(it) } ?: all.firstOrNull()
    }

    private fun videoCaps() = avcEncoder()?.getCapabilitiesForType(AVC)?.videoCapabilities

    private fun align(v: Float, a: Int) = max(a, (v / a).roundToInt() * a)

    /** Tamaño de salida con el lado corto ≈ shortTarget, respetando alineación del codificador; null si no se soporta. */
    fun sizeFor(w: Int, h: Int, shortTarget: Int): Pair<Int, Int>? {
        val vc = videoCaps()
        val f = shortTarget.toFloat() / min(w, h)
        val ow = align(w * f, vc?.widthAlignment ?: 2)
        val oh = align(h * f, vc?.heightAlignment ?: 2)
        return if (vc == null || vc.isSizeSupported(ow, oh)) ow to oh else null
    }

    /** Intenta el objetivo y, si el hardware no lo soporta, baja la resolución. Nunca sube de la pantalla real. */
    fun fitSize(w: Int, h: Int, shortTarget: Int): Pair<Int, Int> {
        var t = min(shortTarget, min(w, h))
        repeat(8) {
            sizeFor(w, h, t)?.let { return it }
            t = t * 3 / 4
        }
        return align(w / 2f, 2) to align(h / 2f, 2)
    }

    fun offeredResolutions(ctx: Context): List<Int> {
        val m = ctx.resources.displayMetrics
        val sw = min(m.widthPixels, m.heightPixels); val sh = max(m.widthPixels, m.heightPixels)
        val list = listOf(480, 720, 1080).filter { it <= sw && sizeFor(sw, sh, it) != null }
        return list.ifEmpty { listOf(min(sw, 720)) }
    }

    private fun fpsFor(w: Int, h: Int): List<Int> {
        val vc = videoCaps() ?: return listOf(30)
        return listOf(24, 30, 40, 60).filter {
            try { vc.getSupportedFrameRatesFor(w, h).contains(it.toDouble()) } catch (e: IllegalArgumentException) { false }
        }
    }

    fun offeredFps(ctx: Context, resShort: Int): List<Int> {
        val m = ctx.resources.displayMetrics
        val sw = min(m.widthPixels, m.heightPixels); val sh = max(m.widthPixels, m.heightPixels)
        val (w, h) = fitSize(sw, sh, resShort)
        return fpsFor(w, h).ifEmpty { listOf(30) }
    }

    /** FPS efectivo: el pedido si el hardware lo soporta para este tamaño; si no, el mayor soportado por debajo. */
    fun effectiveFps(w: Int, h: Int, wanted: Int): Int {
        val ok = fpsFor(w, h)
        if (ok.isEmpty()) return min(wanted, 30)
        return ok.filter { it <= wanted }.maxOrNull() ?: ok.min()
    }

    fun bitrateRangeKbps(): Pair<Int, Int> {
        val r = videoCaps()?.bitrateRange ?: return 1000 to 20000
        return max(1000, r.lower / 1000) to min(40000, max(2000, r.upper / 1000))
    }
}
