package dev.replayx

enum class TileAction { START, STOP, IGNORE }
class TileModel(val active: Boolean, val subtitle: String)

/** "Iniciando": entre el toque del tile y el arranque del servicio (diálogo del sistema) → evita dobles lanzamientos. */
fun isStarting(running: Boolean, startingUntil: Long, now: Long) = !running && now < startingUntil

fun tileModel(running: Boolean, startingUntil: Long, now: Long) = when {
    running -> TileModel(true, "Grabando")
    isStarting(running, startingUntil, now) -> TileModel(false, "Iniciando…")
    else -> TileModel(false, "Detenido")
}

fun tileAction(running: Boolean, startingUntil: Long, now: Long) = when {
    running -> TileAction.STOP
    isStarting(running, startingUntil, now) -> TileAction.IGNORE
    else -> TileAction.START
}

/** Al detener, espera a que acaben los guardados en curso antes de cerrar el servicio y borrar el búfer. */
class StopCoordinator(private val onIdleStop: () -> Unit) {
    private var pending = 0
    private var stopRequested = false
    private var fired = false

    fun isStopRequested(): Boolean = synchronized(this) { stopRequested }

    /** false si ya se pidió detener: no se aceptan guardados nuevos. */
    fun beginSave(): Boolean = synchronized(this) {
        if (stopRequested) false else { pending++; true }
    }

    fun endSave() = fireIfIdle { pending-- }
    fun requestStop() = fireIfIdle { stopRequested = true }

    private fun fireIfIdle(change: () -> Unit) {
        val go = synchronized(this) {
            change()
            val idle = stopRequested && pending == 0 && !fired
            if (idle) fired = true
            idle
        }
        if (go) onIdleStop()      // fuera del lock, una sola vez
    }
}
