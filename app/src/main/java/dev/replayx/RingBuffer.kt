package dev.replayx

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

const val TRACK_VIDEO = 0
const val TRACK_AUDIO = 1
private const val HEADER = 14 // track(1) + key(1) + pts(8) + size(4)

class SegView(val file: File, val limit: Long)

/** Vista congelada del búfer para guardar un clip mientras la grabación continúa. */
class Snapshot internal constructor(
    val segs: List<SegView>,
    val cutoffUs: Long,
    val videoFormat: Any?,
    val audioFormat: Any?,
    internal val owned: List<RingBuffer.Segment>,
)

/**
 * Búfer circular en disco (cacheDir) formado por segmentos que SIEMPRE empiezan en un fotograma clave.
 * Los muestras codificadas (H.264/AAC) se guardan tal cual, sin recodificar. Para guardar un clip se
 * recorren los segmentos en orden y se mezclan con MediaMuxer: al no haber "unión" de ficheros MP4 no
 * se pierde vídeo entre fragmentos.
 */
class RingBuffer(private val dir: File, @Volatile var windowUs: Long, private val segmentUs: Long = 5_000_000L) {

    class Segment(val file: File, val epoch: Int, val startUs: Long) {
        var endUs = startUs
        var bytes = 0L
        var refs = 0
        var evicted = false
        var out: DataOutputStream? = null
    }

    private val lock = Any()
    private val segments = ArrayList<Segment>()
    private var current: Segment? = null
    private val videoFormats = HashMap<Int, Any>()
    @Volatile var audioFormat: Any? = null
    private var epoch = 0
    private var lastVideoUs = 0L
    private var seq = 0
    private var closed = false

    init {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() } // restos de sesiones anteriores
    }

    /** Nueva "época": cambia la resolución (rotación). Un clip solo contiene una época. */
    fun newEpoch(e: Int) = synchronized(lock) { epoch = e }

    fun setVideoFormat(e: Int, f: Any) = synchronized(lock) { videoFormats[e] = f }

    fun add(track: Int, e: Int, key: Boolean, ptsUs: Long, data: ByteArray, size: Int) {
        synchronized(lock) {
            if (closed) return
            var seg = current
            if (track == TRACK_VIDEO) {
                if (e < epoch) return
                if (key && (seg == null || seg.epoch != e || ptsUs - seg.startUs >= segmentUs)) {
                    seg = open(e, ptsUs)
                } else if (!key && seg?.epoch != e) return
                lastVideoUs = ptsUs
            }
            val s = seg ?: return // todavía no hay fotograma clave: se descarta
            val o = s.out ?: return
            o.writeByte(track)
            o.writeByte(if (key) 1 else 0)
            o.writeLong(ptsUs)
            o.writeInt(size)
            o.write(data, 0, size)
            s.bytes += HEADER + size
            if (track == TRACK_VIDEO) s.endUs = ptsUs
            trim()
        }
    }

    private fun open(e: Int, ptsUs: Long): Segment {
        current?.out?.close()
        current?.out = null
        val s = Segment(File(dir, "seg_${seq++}.bin"), e, ptsUs)
        s.out = DataOutputStream(BufferedOutputStream(FileOutputStream(s.file), 1 shl 16))
        segments.add(s)
        current = s
        return s
    }

    /** Elimina el segmento más antiguo mientras el resto siga cubriendo la ventana completa. */
    private fun trim() {
        while (segments.size > 1 && lastVideoUs - segments[1].startUs >= windowUs) {
            val old = segments.removeAt(0)
            old.evicted = true
            if (old.refs == 0) old.file.delete()
        }
    }

    /** Fija los segmentos de la última época para un guardado. Hay que llamar a [release] después. */
    fun snapshot(): Snapshot? = synchronized(lock) {
        val last = if (segments.isEmpty()) return null else segments[segments.size - 1]
        current?.out?.flush()
        val owned = segments.filter { it.epoch == last.epoch }
        owned.forEach { it.refs++ }
        Snapshot(owned.map { SegView(it.file, it.bytes) }, lastVideoUs - windowUs, videoFormats[last.epoch], audioFormat, owned)
    }

    fun release(s: Snapshot) = synchronized(lock) {
        s.owned.forEach {
            it.refs--
            if (it.evicted && it.refs == 0) it.file.delete()
        }
    }

    fun clear() = synchronized(lock) {
        closed = true
        current?.out?.close()
        current = null
        segments.forEach { it.file.delete() }
        segments.clear()
    }

    fun diskBytes(): Long = synchronized(lock) { segments.sumOf { it.bytes } }
    fun segmentCount(): Int = synchronized(lock) { segments.size }
}

class ScanResult(val startUs: Long, val videoSamples: Int, val audioSamples: Int)

object SegmentReader {
    private fun skipFully(inp: DataInputStream, n: Int) {
        var left = n
        while (left > 0) {
            val k = inp.skipBytes(left)
            if (k <= 0) { inp.readUnsignedByte(); left-- } else left -= k   // fuerza avance/EOF
        }
    }

    /**
     * Recorre solo cabeceras. El clip empieza en el ÚLTIMO fotograma clave con pts <= cutoff (pre-roll):
     * así el clip cubre >= la ventana completa y, con pantalla estática, arranca en el fotograma que seguía
     * visible. Si no hay ninguno anterior al cutoff (grabación más corta que la ventana), usa el primero.
     */
    fun scan(snap: Snapshot): ScanResult? {
        val keys = ArrayList<Long>()
        var videoN = 0
        val audio = ArrayList<Long>()
        for (s in snap.segs) {
            DataInputStream(BufferedInputStream(FileInputStream(s.file), 1 shl 16)).use { inp ->
                var left = s.limit
                while (left >= HEADER) {
                    val t = inp.readUnsignedByte()
                    val k = inp.readUnsignedByte() == 1
                    val pts = inp.readLong()
                    val n = inp.readInt()
                    skipFully(inp, n)
                    left -= (HEADER + n)
                    if (t == TRACK_VIDEO) { videoN++; if (k) keys.add(pts) } else audio.add(pts)
                }
            }
        }
        if (keys.isEmpty()) return null
        val start = keys.lastOrNull { it <= snap.cutoffUs } ?: keys[0]
        return ScanResult(start, videoN, audio.count { it >= start })
    }

    fun read(snap: Snapshot, sink: (track: Int, key: Boolean, ptsUs: Long, data: ByteArray, size: Int) -> Unit) {
        var buf = ByteArray(1 shl 16)
        for (s in snap.segs) {
            DataInputStream(BufferedInputStream(FileInputStream(s.file), 1 shl 16)).use { inp ->
                var left = s.limit
                while (left >= HEADER) {
                    val t = inp.readUnsignedByte()
                    val k = inp.readUnsignedByte() == 1
                    val pts = inp.readLong()
                    val n = inp.readInt()
                    if (n > buf.size) buf = ByteArray(n * 2)
                    inp.readFully(buf, 0, n)
                    left -= (HEADER + n)
                    sink(t, k, pts, buf, n)
                }
            }
        }
    }
}

/** Decide qué muestras entran en el clip: empieza en el primer fotograma clave >= cutoff y rebasa tiempos a 0. */
class ClipWindow(private val cutoffUs: Long) {
    private var started = false
    private var base = 0L
    fun map(track: Int, key: Boolean, pts: Long): Long? {
        if (track == TRACK_VIDEO) {
            if (!started) {
                if (key && pts >= cutoffUs) { started = true; base = pts } else return null
            }
            return pts - base
        }
        if (!started || pts < base) return null
        return pts - base
    }
}
