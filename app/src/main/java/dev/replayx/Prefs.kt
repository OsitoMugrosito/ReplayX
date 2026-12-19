package dev.replayx

import android.content.Context
import android.view.KeyEvent

const val AUDIO_NONE = 0
const val AUDIO_INTERNAL = 1
const val AUDIO_MIC = 2
const val AUDIO_BOTH = 3

data class Config(
    val resShort: Int = 720,          // lado corto en píxeles (720p)
    val fps: Int = 40,
    val bitrateKbps: Int = 5000,
    val bufferSec: Int = 300,         // 5 minutos
    val audio: Int = AUDIO_INTERNAL,
    val volumeCombo: Boolean = false,
    val triggerCombo: Boolean = false,
    val triggerA: Int = KeyEvent.KEYCODE_BUTTON_L1,
    val triggerB: Int = KeyEvent.KEYCODE_BUTTON_R1,
    val floating: Boolean = false,
    val floatDp: Int = 48,
    val floatAlpha: Int = 50,         // 20..80 (Android bloquea toques bajo overlays con más de 80% de opacidad)
    val floatX: Int = 0,
    val floatY: Int = 300,
)

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("replayx", Context.MODE_PRIVATE)

    fun load(c: Context): Config {
        val p = sp(c); val d = Config()
        return Config(
            p.getInt("res", d.resShort), p.getInt("fps", d.fps), p.getInt("kbps", d.bitrateKbps),
            p.getInt("buf", d.bufferSec), p.getInt("audio", d.audio),
            p.getBoolean("vol", d.volumeCombo), p.getBoolean("trig", d.triggerCombo),
            p.getInt("trigA", d.triggerA), p.getInt("trigB", d.triggerB),
            p.getBoolean("float", d.floating), p.getInt("floatDp", d.floatDp), p.getInt("floatAlpha", d.floatAlpha),
            p.getInt("fx", d.floatX), p.getInt("fy", d.floatY),
        )
    }

    fun save(c: Context, g: Config) {
        sp(c).edit()
            .putInt("res", g.resShort).putInt("fps", g.fps).putInt("kbps", g.bitrateKbps)
            .putInt("buf", g.bufferSec).putInt("audio", g.audio)
            .putBoolean("vol", g.volumeCombo).putBoolean("trig", g.triggerCombo)
            .putInt("trigA", g.triggerA).putInt("trigB", g.triggerB)
            .putBoolean("float", g.floating).putInt("floatDp", g.floatDp).putInt("floatAlpha", g.floatAlpha)
            .putInt("fx", g.floatX).putInt("fy", g.floatY)
            .apply()
    }

    fun savePos(c: Context, x: Int, y: Int) { sp(c).edit().putInt("fx", x).putInt("fy", y).apply() }
}
