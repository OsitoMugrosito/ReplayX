import dev.replayx.FrameLimiter
import java.util.Random

fun simulate(srcHz: Double, limit: Int, seconds: Int, jitterMs: Double, rnd: Random): Triple<Int, List<Long>, Double> {
    val lim = FrameLimiter(limit); val out = ArrayList<Long>()
    val step = 1e9 / srcHz; var t = 1_000_000_000.0; val end = t + seconds * 1e9
    while (t < end) { val ts = (t + (rnd.nextDouble() - 0.5) * 2 * jitterMs * 1e6).toLong(); if (lim.accept(ts)) out.add(ts); t += step }
    return Triple(out.size, out, out.size / seconds.toDouble())
}

fun fpsTests() {
    println("\n=== FrameLimiter (límite real de FPS) ===")
    val rnd = Random(7)
    for (limit in listOf(40, 30, 60)) {
        for (hz in listOf(24.0, 30.0, 45.0, 50.0, 60.0, 72.0, 90.0, 120.0, 144.0)) {
            val (_, ts, eff) = simulate(hz, limit, 30, 0.6, rnd)
            val expected = minOf(hz, limit.toDouble())
            val ok = eff in expected * 0.96..expected * 1.04
            val inc = ts.zipWithNext().all { it.second > it.first }
            T.check("fuente ${hz.toInt()} Hz → límite $limit: efectivo ${"%.1f".format(eff)} fps (esperado ≈${expected.toInt()})", ok && inc)
        }
    }
    // la fuente más lenta que el límite NO se duplica ni se altera
    val (n, _, _) = simulate(30.0, 40, 10, 0.3, rnd)
    T.check("fuente 30 Hz con límite 40: pasan TODOS los fotogramas (sin duplicar)", n in 298..301, "n=$n")
    // pausa (pantalla estática) y reanudación
    val lim = FrameLimiter(40); var t = 1_000_000_000L; var acc = 0
    repeat(300) { if (lim.accept(t)) acc++; t += 16_666_667 }       // 5 s a 60 Hz
    t += 3_000_000_000L                                               // 3 s sin cambios
    repeat(300) { if (lim.accept(t)) acc++; t += 16_666_667 }       // otros 5 s
    T.check("pausa de 3 s y reanudación: ≈40 fps en tramos activos (400 ±16)", acc in 384..416, "aceptados=$acc")
    // separación mínima entre fotogramas aceptados (sin ráfagas)
    val (_, ts, _) = simulate(120.0, 40, 10, 0.3, rnd)
    val minGapMs = ts.zipWithNext().minOf { (it.second - it.first) / 1e6 }
    T.check("sin ráfagas: separación mínima ≥ 8 ms a 120 Hz→40", minGapMs >= 8.0, "min=${"%.1f".format(minGapMs)} ms")
}
