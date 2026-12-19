import dev.replayx.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class ClipStats(val startOk: Boolean, val durS: Double, val monotonic: Boolean, val v: Int, val a: Int, val firstAudioMs: Double, val fmtV: Any?, val fmtA: Any?)

fun readClip(snap: Snapshot): ClipStats? {
    val scan = SegmentReader.scan(snap) ?: return null
    val win = ClipWindow(scan.startUs)
    var first = true; var startOk = false; var last = -1L; var vLast = 0L; var mono = true
    var v = 0; var a = 0; var lastA = -1L; var firstA = -1L
    SegmentReader.read(snap) { t, k, p, _, _ ->
        val m = win.map(t, k, p) ?: return@read
        if (t == TRACK_VIDEO) {
            if (first) { startOk = k && m == 0L; first = false }
            if (m < last) mono = false
            last = m; vLast = m; v++
        } else { if (m < lastA) mono = false; lastA = m; if (firstA < 0) firstA = m; a++ }
    }
    if (a != scan.audioSamples || v != scan.videoSamples && false) { /* scan cuenta todo el vídeo; solo se compara audio */ }
    return ClipStats(startOk, vLast / 1e6, mono, v, a, firstA / 1000.0, snap.videoFormat, snap.audioFormat)
}

fun feed(rb: RingBuffer, e: Int, fromSec: Int, toSec: Int, fps: Int = 40, frameBytes: Int = 2000) {
    val frame = ByteArray(frameBytes) { 1 }; val audio = ByteArray(300) { 2 }
    var nextAudio = fromSec * 1_000_000L
    for (f in (fromSec * fps) until (toSec * fps)) {
        val pts = f * 1_000_000L / fps
        rb.add(TRACK_VIDEO, e, (f % fps) == 0, pts, frame, frame.size)
        while (nextAudio <= pts) { rb.add(TRACK_AUDIO, -1, false, nextAudio, audio, audio.size); nextAudio += 21_333 }
    }
}

fun ringTests() {
    println("\n=== RingBuffer / ClipWindow / scan ===")
    val dir = File("/tmp/rb_test"); dir.deleteRecursively()
    val rb = RingBuffer(dir, 30_000_000L, 5_000_000L)
    rb.setVideoFormat(0, "fmtV0"); rb.audioFormat = "fmtA"

    rb.add(TRACK_AUDIO, -1, false, 0, ByteArray(10), 10)
    rb.add(TRACK_VIDEO, 0, false, 0, ByteArray(10), 10)
    T.check("sin keyframe no se escribe nada", rb.segmentCount() == 0 && rb.snapshot() == null)

    rb.newEpoch(0); feed(rb, 0, 0, 100)
    T.check("segmentos acotados (ventana 30 s)", rb.segmentCount() in 6..8, "segmentos=${rb.segmentCount()}")
    T.check("ficheros en disco == segmentos vivos", dir.listFiles()!!.size == rb.segmentCount())

    val snap = rb.snapshot()!!
    val c = readClip(snap)!!
    T.check("clip empieza en keyframe con t=0", c.startOk)
    T.check("clip cubre la ventana COMPLETA (>=30 s, <=31 s) gracias al pre-roll", c.durS >= 30.0 && c.durS <= 31.0, "dur=${c.durS}")
    T.check("tiempos monótonos (audio y vídeo)", c.monotonic)
    T.check("1er audio dentro de 25 ms del inicio del vídeo (sync A/V en el búfer)", c.firstAudioMs in 0.0..25.0, "firstAudio=${c.firstAudioMs} ms")
    T.check("hay audio y vídeo", c.a > 1000 && c.v > 1000, "audio=${c.a} video=${c.v}")
    T.check("formatos presentes", c.fmtV == "fmtV0" && c.fmtA == "fmtA")
    val sc = SegmentReader.scan(snap)!!
    T.check("scan: nº de audio coincide con el leído", sc.audioSamples == c.a, "scan=${sc.audioSamples} leído=${c.a}")

    // guardado concurrente: la grabación sigue y no se borran los segmentos retenidos
    val before = snap.segs.map { it.file }
    feed(rb, 0, 100, 160)
    T.check("segmentos del snapshot siguen en disco mientras se graba", before.all { it.exists() })
    var n2 = 0; SegmentReader.read(snap) { _, _, _, _, _ -> n2++ }
    T.check("snapshot sigue siendo legible tras evicción", n2 > 0)
    rb.release(snap)
    T.check("tras release se borran los evictados", before.none { it.exists() }, "quedan=${before.count { it.exists() }}")

    val s1 = rb.snapshot()!!; rb.release(s1)
    feed(rb, 0, 160, 170)
    val s2 = rb.snapshot()!!
    T.check("clips consecutivos sin parar", s2.cutoffUs > s1.cutoffUs); rb.release(s2)

    // rotación
    rb.setVideoFormat(1, "fmtV1"); rb.newEpoch(1)
    rb.add(TRACK_VIDEO, 0, true, 171_000_000L, ByteArray(10), 10)       // muestra tardía de época vieja
    feed(rb, 1, 171, 185)
    val s3 = rb.snapshot()!!
    val c3 = readClip(s3)!!
    T.check("tras rotar, el clip usa solo la última época", c3.fmtV == "fmtV1" && c3.startOk && c3.durS < 15, "dur=${c3.durS}")
    rb.release(s3)

    // clear + closed
    rb.clear()
    rb.add(TRACK_VIDEO, 1, true, 999_000_000L, ByteArray(10), 10)
    T.check("clear borra todo y add() posterior NO recrea segmentos", dir.listFiles()!!.isEmpty() && rb.snapshot() == null)

    // pantalla estática: solo "latido" a 1 fps con keyframe en cada uno
    val d2 = File("/tmp/rb_static"); d2.deleteRecursively()
    val st = RingBuffer(d2, 30_000_000L, 5_000_000L); st.setVideoFormat(0, "v"); st.audioFormat = "a"; st.newEpoch(0)
    val fr = ByteArray(500); val au = ByteArray(300); var na = 0L
    for (s in 0 until 100) {
        st.add(TRACK_VIDEO, 0, true, s * 1_000_000L, fr, fr.size)
        while (na <= s * 1_000_000L) { st.add(TRACK_AUDIO, -1, false, na, au, au.size); na += 21_333 }
    }
    val sst = st.snapshot()!!; val cs = readClip(sst)!!
    T.check("pantalla estática (latido 1 fps): clip >= 30 s y empieza en keyframe", cs.startOk && cs.durS >= 30.0 && cs.durS <= 31.0, "dur=${cs.durS}")
    st.release(sst); st.clear()
}

fun fiveMinuteTest() {
    println("\n=== Ventana REAL de 5 min, 40 fps, guardados concurrentes ===")
    val dir = File("/tmp/rb_5min"); dir.deleteRecursively()
    val rb = RingBuffer(dir, 300_000_000L, 5_000_000L)
    rb.setVideoFormat(0, "v"); rb.audioFormat = "a"; rb.newEpoch(0)
    val stop = AtomicBoolean(false); val errors = ArrayList<String>(); var saves = 0; var maxDisk = 0L
    val saver = thread {
        while (!stop.get()) {
            try {
                val s = rb.snapshot()
                if (s != null) {
                    try {
                        val c = readClip(s)
                        if (c == null || !c.startOk || !c.monotonic) synchronized(errors) { errors.add("clip inválido: $c") }
                        saves++
                    } finally { rb.release(s) }
                }
            } catch (t: Throwable) { synchronized(errors) { errors.add(t.toString()) } }
            Thread.sleep(20)
        }
    }
    val t0 = System.currentTimeMillis()
    val frame = ByteArray(6000) { 1 }; val audio = ByteArray(300) { 2 }
    var na = 0L
    val total = 12 * 60                       // 12 min de contenido, generado sin esperar tiempo real
    for (f in 0 until total * 40) {
        val pts = f * 25_000L
        rb.add(TRACK_VIDEO, 0, f % 40 == 0, pts, frame, frame.size)
        while (na <= pts) { rb.add(TRACK_AUDIO, -1, false, na, audio, audio.size); na += 21_333 }
        if (f % 40 == 0) Thread.sleep(10)          // frena al generador: así los guardados ocurren de verdad MIENTRAS se escribe
        if (f % 4000 == 0) maxDisk = maxOf(maxDisk, rb.diskBytes())
    }
    stop.set(true); saver.join()
    val s = rb.snapshot()!!; val c = readClip(s)!!; rb.release(s)
    val perSec = 40 * (6000 + 14) + 47 * (300 + 14)
    T.check("clip final cubre 5 min completos (>=300 s y <=301 s)", c.durS >= 300.0 && c.durS <= 301.0, "dur=${c.durS} s")
    T.check("empieza en keyframe, tiempos monótonos", c.startOk && c.monotonic)
    T.check("disco acotado ≈ ventana + 1 segmento", maxDisk < perSec * 312L, "máx=${maxDisk / 1_000_000} MB, tope=${perSec * 312L / 1_000_000} MB")
    T.check("guardados concurrentes sin errores y legibles", errors.isEmpty() && saves > 10, "guardados=$saves errores=${errors.take(2)}")
    T.check("no quedan ficheros retenidos de más", dir.listFiles()!!.size <= rb.segmentCount() + 0, "ficheros=${dir.listFiles()!!.size} segs=${rb.segmentCount()}")
    println("     (duración del test: ${(System.currentTimeMillis() - t0) / 1000} s)")
    rb.clear()
}
