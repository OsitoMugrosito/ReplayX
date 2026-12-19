package dev.replayx

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Display
import android.view.KeyEvent
import java.io.File

/**
 * Informe de texto para pegar/compartir tras probar en un teléfono. Nada sale de la app por sí solo
 * (no hay permiso de Internet): el usuario decide si lo comparte desde la hoja de compartir de Android.
 */
object Diagnostics {
    private fun StringBuilder.sec(title: String, block: StringBuilder.() -> Unit) {
        appendLine("\n## $title")
        try { block() } catch (t: Throwable) { appendLine("(no disponible: ${t.javaClass.simpleName}: ${t.message})") }
    }

    @Suppress("DEPRECATION")
    fun report(ctx: Context): String = buildString {
        appendLine("ReplayX · informe de diagnóstico")
        val cfg = Prefs.load(ctx)

        sec("Dispositivo") {
            appendLine("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            if (Build.VERSION.SDK_INT >= 31) appendLine("SoC: ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
            appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · parche ${Build.VERSION.SECURITY_PATCH}")
            val mi = ActivityManager.MemoryInfo()
            ctx.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
            appendLine("RAM total ${mi.totalMem / 1_000_000} MB · libre ${mi.availMem / 1_000_000} MB · poca memoria: ${mi.lowMemory}")
        }

        var sw = 0; var sh = 0
        sec("Pantalla") {
            val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            val m = DisplayMetrics(); d.getRealMetrics(m)
            sw = minOf(m.widthPixels, m.heightPixels); sh = maxOf(m.widthPixels, m.heightPixels)
            appendLine("${m.widthPixels}x${m.heightPixels} px · ${m.densityDpi} dpi · rotación ${d.rotation}")
            appendLine("Refresco actual ${"%.1f".format(d.refreshRate)} Hz · modos: " + d.supportedModes.map { Math.round(it.refreshRate) }.distinct().sorted().joinToString(", ") + " Hz")
        }

        sec("Codificadores H.264 (todos)") {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && Caps.AVC in it.supportedTypes }
            if (infos.isEmpty()) appendLine("NINGUNO")
            for (i in infos) {
                val vc = i.getCapabilitiesForType(Caps.AVC).videoCapabilities
                appendLine("• ${i.name} · hardware=${Caps.isHardware(i)} · vendor=${i.isVendor}")
                appendLine("   anchos ${vc.supportedWidths} · altos ${vc.supportedHeights} · alineación ${vc.widthAlignment}x${vc.heightAlignment}")
                appendLine("   bitrate ${vc.bitrateRange.lower / 1000}–${vc.bitrateRange.upper / 1000} kbps")
                val lv = i.getCapabilitiesForType(Caps.AVC).profileLevels.maxOfOrNull { it.level }
                appendLine("   nivel AVC máximo: $lv")
            }
            val aac = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { it.isEncoder && MediaFormat.MIMETYPE_AUDIO_AAC in it.supportedTypes }
            appendLine("Codificador AAC: $aac")
            appendLine("Elegido por ReplayX: ${Caps.avcEncoder()?.name} (hardware=${Caps.avcEncoder()?.let { Caps.isHardware(it) }})")
        }

        sec("Configuración y valores efectivos") {
            val (w, h) = Caps.fitSize(sw, sh, cfg.resShort)
            appendLine("Pedido: ${cfg.resShort}p · ${cfg.fps} fps · ${cfg.bitrateKbps} kbps · búfer ${cfg.bufferSec} s · audio ${cfg.audio}")
            appendLine("Efectivo: ${w}x$h · ${Caps.effectiveFps(w, h, cfg.fps)} fps")
            appendLine("Resoluciones ofrecidas: ${Caps.offeredResolutions(ctx)} · FPS ofrecidos: ${Caps.offeredFps(ctx, cfg.resShort)}")
        }

        sec("Estado en ejecución") {
            appendLine("Grabando: ${RecorderState.running.value}")
            appendLine("Estado: ${RecorderState.status.value}")
            appendLine("FPS medidos: ${RecorderState.fpsInfo.value}")
            val ring = ctx.cacheDir.listFiles { f -> f.name.startsWith("ring_") }?.sumOf { dir -> dir.walkTopDown().filter(File::isFile).sumOf { it.length() } } ?: 0L
            appendLine("Caché del búfer: ${ring / 1_000_000} MB")
        }

        sec("Permisos y ajustes") {
            appendLine("Audio (RECORD_AUDIO): ${ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED}")
            if (Build.VERSION.SDK_INT >= 33) appendLine("Notificaciones: ${ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED}")
            appendLine("Superposición (botón flotante): ${Settings.canDrawOverlays(ctx)}")
            appendLine("Accesibilidad ReplayX activa: ${isKeyServiceEnabled(ctx)}")
            appendLine("Sin restricción de batería: ${ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)}")
            val k = KeyLearn.lastKey.value
            appendLine("Última tecla detectada (modo detectar teclas): " + if (k == 0) "ninguna" else KeyEvent.keyCodeToString(k))
            appendLine("Atajos: volumen=${cfg.volumeCombo} · mando=${cfg.triggerCombo} (${KeyEvent.keyCodeToString(cfg.triggerA)}+${KeyEvent.keyCodeToString(cfg.triggerB)}) · flotante=${cfg.floating}")
        }

        sec("Almacenamiento") {
            val st = StatFs(Environment.getExternalStorageDirectory().path)
            appendLine("Libre: ${st.availableBytes / 1_000_000} MB de ${st.totalBytes / 1_000_000} MB")
        }
    }
}
