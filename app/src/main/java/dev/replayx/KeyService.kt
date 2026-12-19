package dev.replayx

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Detecta combinaciones de teclas físicas. Solo actúa mientras ReplayX graba.
 * La lógica (ventana de 150 ms, repetición, combos) está en [VolumeCombo]/[TriggerCombo], probada en JVM con un
 * reloj falso. Aquí solo se conecta con Android. Gatillos/teclas de mando: solo se OBSERVAN, nunca se consumen.
 */
class KeyService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var lastFire = 0L

    private val timer = object : Timer {
        override fun postDelayed(ms: Long, r: Runnable): Any { main.postDelayed(r, ms); return r }
        override fun cancel(handle: Any) { main.removeCallbacks(handle as Runnable) }
    }
    private val volume = VolumeCombo(timer, 150, onCombo = { fire() }, onVolume = { adjust(it) })
    private val trigger = TriggerCombo(300) { fire() }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() = resetAll()
    override fun onUnbind(intent: Intent?): Boolean { resetAll(); return super.onUnbind(intent) }
    override fun onDestroy() { resetAll(); super.onDestroy() }

    private fun resetAll() { volume.reset(); trigger.reset() }

    override fun onKeyEvent(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN
        if (!down && e.action != KeyEvent.ACTION_UP) return false
        if (KeyLearn.learning.value && down) KeyLearn.lastKey.value = e.keyCode      // modo «detectar teclas»
        if (!RecorderState.running.value) { resetAll(); return false }               // sin grabar, no se toca nada
        val cfg = Prefs.load(this)
        if (cfg.triggerCombo) trigger.onKey(cfg.triggerA, cfg.triggerB, e.keyCode, down, e.repeatCount, e.eventTime)
        else trigger.reset()
        if (e.keyCode == KEY_VOL_UP || e.keyCode == KEY_VOL_DOWN) {
            if (cfg.volumeCombo) return volume.onKey(e.keyCode, down, e.repeatCount)
            volume.reset()
        }
        return false
    }

    private fun fire() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastFire < 1500) return
        lastFire = now
        RecorderService.instance?.saveClip()
    }

    private fun adjust(code: Int) {
        val dir = if (code == KEY_VOL_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        getSystemService(AudioManager::class.java)
            .adjustSuggestedStreamVolume(dir, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
    }
}
