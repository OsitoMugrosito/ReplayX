package dev.replayx

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow

object RecorderState {
    val running = MutableStateFlow(false)
    val status = MutableStateFlow("")
    val clips = MutableStateFlow(0)      // se incrementa en cada clip guardado (refresca la galería)
    val fpsInfo = MutableStateFlow("")   // FPS medidos: pantalla → codificados
    @Volatile var startingUntil = 0L     // SystemClock.elapsedRealtime() hasta el que el tile muestra «Iniciando…»
}

/** Modo "detectar teclas": el KeyService publica la última tecla recibida para configurar gatillos. */
object KeyLearn {
    val learning = MutableStateFlow(false)
    val lastKey = MutableStateFlow(0)
}

fun isKeyServiceEnabled(ctx: Context): Boolean {
    val s = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val full = "${ctx.packageName}/${KeyService::class.java.name}"
    val short = "${ctx.packageName}/.KeyService"
    return s.split(':').any { it.equals(full, true) || it.equals(short, true) }
}
