import dev.replayx.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FakeTimer : Timer {
    var now = 0L
    private class Task(val at: Long, val r: Runnable, var cancelled: Boolean = false)
    private val tasks = ArrayList<Task>()
    override fun postDelayed(ms: Long, r: Runnable): Any { val t = Task(now + ms, r); tasks.add(t); return t }
    override fun cancel(handle: Any) { (handle as Task).cancelled = true }
    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val nxt = tasks.filter { !it.cancelled && it.at <= target }.minByOrNull { it.at } ?: break
            now = nxt.at; tasks.remove(nxt); nxt.r.run()
        }
        now = target
    }
}

class VolEnv {
    val timer = FakeTimer(); var combos = 0; val vols = ArrayList<Int>()
    val v = VolumeCombo(timer, 150, { combos++ }, { vols.add(it) })
    fun down(c: Int, rep: Int = 0) = v.onKey(c, true, rep)
    fun up(c: Int) = v.onKey(c, false, 0)
}

fun logicTests() {
    println("\n=== VolumeCombo ===")
    run {
        val e = VolEnv()
        val d = e.down(KEY_VOL_UP); e.timer.advance(50); val u = e.up(KEY_VOL_UP); e.timer.advance(500)
        T.check("toque breve: se consume y el volumen sube UNA vez, sin combo", d && u && e.vols == listOf(KEY_VOL_UP) && e.combos == 0)
    }
    run {
        val e = VolEnv(); e.down(KEY_VOL_UP); e.timer.advance(160)
        val r1 = e.down(KEY_VOL_UP, 1); e.timer.advance(50); val r2 = e.down(KEY_VOL_UP, 2); e.up(KEY_VOL_UP)
        T.check("mantener pulsado: 1 cambio al vencer la ventana + 1 por repetición", r1 && r2 && e.vols.size == 3 && e.combos == 0, "vols=${e.vols.size}")
    }
    run {
        val e = VolEnv()
        e.down(KEY_VOL_UP); e.timer.advance(100); val c = e.down(KEY_VOL_DOWN); e.timer.advance(1000)
        val u1 = e.up(KEY_VOL_UP); val u2 = e.up(KEY_VOL_DOWN); e.timer.advance(1000)
        T.check("ambas teclas en <150 ms: 1 combo, 0 cambios de volumen, todo consumido", c && u1 && u2 && e.combos == 1 && e.vols.isEmpty())
    }
    run {
        val e = VolEnv()
        e.down(KEY_VOL_DOWN); e.timer.advance(60); e.down(KEY_VOL_UP)          // orden inverso
        T.check("combo también con − primero y + después", e.combos == 1 && e.vols.isEmpty())
    }
    run {
        val e = VolEnv()
        e.down(KEY_VOL_UP); e.timer.advance(200); e.down(KEY_VOL_DOWN); e.timer.advance(300)
        T.check("teclas separadas >150 ms NO son combo: dos cambios individuales", e.combos == 0 && e.vols == listOf(KEY_VOL_UP, KEY_VOL_DOWN), "vols=${e.vols}")
    }
    run {
        val e = VolEnv()
        e.down(KEY_VOL_UP); e.timer.advance(50); e.down(KEY_VOL_DOWN)            // combo
        e.up(KEY_VOL_UP); val d2 = e.down(KEY_VOL_UP); e.timer.advance(500)      // vuelve a pulsar + mientras − sigue
        T.check("tras el combo, volver a pulsar con la otra tecla aún pulsada no cambia el volumen ni dispara 2.º combo", d2 && e.combos == 1 && e.vols.isEmpty())
    }
    run {
        val e = VolEnv()
        val r = e.down(KEY_VOL_UP, 3); val u = e.up(KEY_VOL_UP)
        T.check("repetición/soltar de una tecla que no registramos NO se consume (no rompe el sistema)", !r && !u && e.vols.isEmpty())
    }
    run {
        val e = VolEnv(); e.down(KEY_VOL_UP); e.v.reset(); e.timer.advance(500)
        T.check("reset() (grabación detenida/servicio desconectado) cancela la tecla en espera", e.vols.isEmpty() && e.combos == 0)
    }
    run {
        val e = VolEnv()
        repeat(2) { e.down(KEY_VOL_UP); e.timer.advance(20); e.down(KEY_VOL_DOWN); e.up(KEY_VOL_UP); e.up(KEY_VOL_DOWN); e.timer.advance(2000) }
        T.check("dos combos separados → dos disparos", e.combos == 2 && e.vols.isEmpty())
    }

    println("\n=== TriggerCombo (teclas de mando) ===")
    val L1 = 102; val R1 = 103; var fired = 0
    val tc = TriggerCombo(300) { fired++ }
    tc.onKey(L1, R1, L1, true, 0, 0); tc.onKey(L1, R1, R1, true, 0, 200)
    T.check("L1+R1 en <300 ms dispara", fired == 1)
    tc.onKey(L1, R1, L1, false, 0, 300); tc.onKey(L1, R1, R1, false, 0, 310)
    tc.onKey(L1, R1, L1, true, 0, 1000); tc.onKey(L1, R1, R1, true, 0, 1500)
    T.check("separadas >300 ms no dispara", fired == 1)
    tc.reset(); tc.onKey(L1, R1, L1, true, 0, 2000); tc.onKey(L1, R1, L1, true, 5, 2100); tc.onKey(L1, R1, 99, true, 0, 2150)
    T.check("repeticiones y teclas ajenas se ignoran", fired == 1)

    println("\n=== QuickTile: modelo y acciones ===")
    T.check("detenido → inactivo y toque = START", tileModel(false, 0, 1000).let { !it.active && it.subtitle == "Detenido" } && tileAction(false, 0, 1000) == TileAction.START)
    T.check("grabando → activo y toque = STOP", tileModel(true, 0, 1000).let { it.active && it.subtitle == "Grabando" } && tileAction(true, 0, 1000) == TileAction.STOP)
    T.check("iniciando → 'Iniciando…' y toques IGNORADOS (sin doble diálogo)", tileModel(false, 21_000, 1000).subtitle == "Iniciando…" && tileAction(false, 21_000, 1000) == TileAction.IGNORE)
    T.check("si el arranque nunca llega (20 s), vuelve a permitir START", tileAction(false, 21_000, 22_000) == TileAction.START)
    T.check("grabando tiene prioridad sobre 'iniciando'", tileAction(true, 99_999, 1000) == TileAction.STOP)

    println("\n=== StopCoordinator (parada con guardados en curso) ===")
    run {
        var idle = 0; val s = StopCoordinator { idle++ }
        T.check("sin guardados: requestStop cierra al instante, una vez", run { s.requestStop(); s.requestStop(); idle == 1 })
    }
    run {
        var idle = 0; val s = StopCoordinator { idle++ }
        s.beginSave(); s.beginSave(); s.requestStop()
        val a = idle; s.endSave(); val b = idle; s.endSave()
        T.check("con 2 guardados en curso: espera a que terminen ambos", a == 0 && b == 0 && idle == 1)
        T.check("tras pedir parar, no se aceptan guardados nuevos", !s.beginSave())
    }
    run {
        var idle = 0; val cnt = AtomicInteger(); val s = StopCoordinator { idle++ }
        val ts = (1..8).map { thread { repeat(500) { if (s.beginSave()) { cnt.incrementAndGet(); s.endSave() } } } }
        Thread.sleep(2); s.requestStop(); ts.forEach { it.join() }
        T.check("concurrencia (8 hilos): el cierre ocurre exactamente una vez", idle == 1, "cierres=$idle guardados=${cnt.get()}")
    }
}
