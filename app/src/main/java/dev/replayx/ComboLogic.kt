package dev.replayx

/** Planificador inyectable (en Android: Handler; en pruebas: reloj falso). */
interface Timer {
    fun postDelayed(ms: Long, r: Runnable): Any
    fun cancel(handle: Any)
}

const val KEY_VOL_UP = 24
const val KEY_VOL_DOWN = 25

/**
 * Combo Volumen+ / Volumen−. Devuelve true si la tecla debe CONSUMIRSE (que Android no cambie el volumen).
 * La primera pulsación se retiene [window] ms: si llega la otra → [onCombo] y no se toca el volumen; si no llega,
 * se reaplica el cambio con [onVolume] (y las repeticiones al mantener pulsado).
 */
class VolumeCombo(
    private val timer: Timer,
    private val window: Long,
    private val onCombo: () -> Unit,
    private val onVolume: (Int) -> Unit,
) {
    private var pending = 0
    private var pendingHandle: Any? = null
    private val held = HashSet<Int>()
    private val solo = HashSet<Int>()
    private val combo = HashSet<Int>()

    fun reset() {
        pendingHandle?.let { timer.cancel(it) }
        pendingHandle = null
        pending = 0; held.clear(); solo.clear(); combo.clear()
    }

    private fun cancelPending() { pendingHandle?.let { timer.cancel(it) }; pendingHandle = null; pending = 0 }

    fun onKey(code: Int, down: Boolean, repeat: Int): Boolean {
        val other = if (code == KEY_VOL_UP) KEY_VOL_DOWN else KEY_VOL_UP
        if (down) {
            if (repeat > 0) {
                if (code !in held) return false          // la pulsó el sistema antes de que empezáramos: no es nuestra
                if (code in solo) onVolume(code)
                return true
            }
            if (pending == other) {
                cancelPending()
                held.add(code); combo.add(code); combo.add(other)
                onCombo()
                return true
            }
            if (other in combo) { held.add(code); combo.add(code); return true }
            held.add(code)
            pending = code
            pendingHandle = timer.postDelayed(window, Runnable {
                if (pending == code) { pending = 0; pendingHandle = null; solo.add(code); onVolume(code) }
            })
            return true
        }
        if (pending == code) { cancelPending(); onVolume(code) }     // pulsación breve sin pareja
        solo.remove(code); combo.remove(code)
        return held.remove(code)
    }
}

/** Combo de dos teclas arbitrarias (gatillos de mando). Solo observa: nunca consume. */
class TriggerCombo(private val windowMs: Long, private val onCombo: () -> Unit) {
    private val downAt = HashMap<Int, Long>()
    fun reset() = downAt.clear()
    fun onKey(a: Int, b: Int, code: Int, down: Boolean, repeat: Int, timeMs: Long) {
        if (code != a && code != b) return
        if (!down) { downAt.remove(code); return }
        if (repeat != 0) return
        downAt[code] = timeMs
        val other = if (code == a) b else a
        val t = downAt[other]
        if (a != b && t != null && timeMs - t <= windowMs) onCombo()
    }
}
