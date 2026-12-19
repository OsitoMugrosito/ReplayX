package dev.replayx

/**
 * Decide qué fotogramas de la pantalla se codifican para no superar [fps]. Lógica pura (sin Android) → probada en JVM.
 *
 * No es un simple "descartar si han pasado < 25 ms" (eso convertiría 60 Hz en 30 fps). Usa objetivos acumulados
 * (next += intervalo) con una tolerancia de ~45 % del intervalo de la fuente, que se estima en vivo. Así 60 Hz → 40 fps,
 * 120 Hz → 40 fps, y las fuentes más lentas (30, 24 fps…) pasan TODAS sin duplicar ni inventar fotogramas.
 */
class FrameLimiter(fps: Int) {
    private val intervalNs = 1_000_000_000L / fps
    private var next = Long.MIN_VALUE
    private var lastIn = 0L
    private var srcNs = 0.0
    var seen = 0L; private set
    var accepted = 0L; private set

    fun accept(tsNs: Long): Boolean {
        seen++
        if (lastIn != 0L) {
            val d = tsNs - lastIn
            if (d in 1..200_000_000L) srcNs = if (srcNs == 0.0) d.toDouble() else srcNs * 0.9 + d * 0.1
        }
        lastIn = tsNs
        if (next == Long.MIN_VALUE) { next = tsNs + intervalNs; accepted++; return true }
        val tol = (srcNs * 0.45).toLong().coerceAtMost(intervalNs / 2)
        if (tsNs < next - tol) return false
        next += intervalNs
        if (next <= tsNs) next = tsNs + intervalNs      // tras una pausa (pantalla estática) se resincroniza
        accepted++
        return true
    }
}
