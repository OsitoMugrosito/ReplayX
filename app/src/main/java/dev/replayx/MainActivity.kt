package dev.replayx

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val resumes = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFF5252), background = Color.Black, surface = Color.Black,
                    onBackground = Color.White, onSurface = Color.White,
                ),
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = Color.Black) { App(resumes.intValue) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumes.intValue += 1 // refresca permisos/estado al volver de Ajustes del sistema
    }
}

private val Dim = Color(0xFFAAAAAA)

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF111111)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun Chips(label: String, items: List<Pair<String, Boolean>>, onPick: (Int) -> Unit) {
    Text(label, fontSize = 13.sp, color = Dim)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { i, item ->
            FilterChip(selected = item.second, onClick = { onPick(i) }, label = { Text(item.first) })
        }
    }
}

@Composable
private fun SwitchRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(text, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun App(resumeTick: Int) {
    val ctx = LocalContext.current
    var cfg by remember { mutableStateOf(Prefs.load(ctx)) }
    fun upd(c: Config) { cfg = c; Prefs.save(ctx, c) }

    val running by RecorderState.running.collectAsState()
    val status by RecorderState.status.collectAsState()
    val fpsInfo by RecorderState.fpsInfo.collectAsState()
    val learning by KeyLearn.learning.collectAsState()
    val lastKey by KeyLearn.lastKey.collectAsState()
    val a11yOn = remember(resumeTick) { isKeyServiceEnabled(ctx) }
    val overlayOk = remember(resumeTick) { Settings.canDrawOverlays(ctx) }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("ReplayX", fontSize = 28.sp, fontWeight = FontWeight.Bold)

        // ---------------------------------------------------------------- estado
        Section("Estado") {
            Text(if (running) "● Grabando · búfer de ${cfg.bufferSec / 60} min" else "○ Detenido")
            if (status.isNotEmpty()) Text(status, fontSize = 12.sp, color = Dim)
            if (running && fpsInfo.isNotEmpty()) Text(fpsInfo, fontSize = 12.sp, color = Dim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (running) RecorderService.instance?.stopRecording()
                    else ctx.startActivity(Intent(ctx, CaptureActivity::class.java))
                }) { Text(if (running) "Detener" else "Iniciar grabación") }
                if (running) OutlinedButton(onClick = { RecorderService.instance?.saveClip() }) { Text("Guardar clip") }
            }
            Text("Atajo: añade el icono «ReplayX» al panel de ajustes rápidos (editar mosaicos).", fontSize = 12.sp, color = Dim)
        }

        // ---------------------------------------------------------------- calidad
        Section("Calidad") {
            val ress = remember { Caps.offeredResolutions(ctx) }
            Chips("Resolución", ress.map { "${it}p" to (cfg.resShort == it) }) { upd(cfg.copy(resShort = ress[it])) }
            val fpsList = remember(cfg.resShort) { Caps.offeredFps(ctx, cfg.resShort) }
            Chips("FPS (solo los que soporta tu codificador)", fpsList.map { "$it" to (cfg.fps == it) }) { upd(cfg.copy(fps = fpsList[it])) }
            val range = remember { Caps.bitrateRangeKbps() }
            val lo = range.first.toFloat(); val hi = maxOf(range.second.toFloat(), lo + 1f)
            Text("Bitrate: ${"%.1f".format(cfg.bitrateKbps / 1000.0)} Mbps", fontSize = 13.sp, color = Dim)
            Slider(
                value = cfg.bitrateKbps.toFloat().coerceIn(lo, hi),
                onValueChange = { upd(cfg.copy(bitrateKbps = (it / 500f).roundToInt() * 500)) },
                valueRange = lo..hi,
            )
            val bufs = listOf(60, 120, 180, 300, 600)
            Chips("Duración del búfer", bufs.map { "${it / 60} min" to (cfg.bufferSec == it) }) { upd(cfg.copy(bufferSec = bufs[it])) }
            val mb = ((cfg.bitrateKbps + if (cfg.audio != AUDIO_NONE) 128 else 0) / 8.0 * cfg.bufferSec / 1024.0).roundToInt()
            Text("Caché temporal ≈ $mb MB (se borra al detener). Los cambios se aplican al iniciar de nuevo.", fontSize = 12.sp, color = Dim)
        }

        // ---------------------------------------------------------------- audio
        Section("Audio") {
            val modes = listOf(
                AUDIO_INTERNAL to "Audio interno", AUDIO_MIC to "Micrófono",
                AUDIO_BOTH to "Audio interno + micrófono", AUDIO_NONE to "Sin audio",
            )
            modes.forEach { m ->
                Row(Modifier.fillMaxWidth().clickable { upd(cfg.copy(audio = m.first)) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = cfg.audio == m.first, onClick = { upd(cfg.copy(audio = m.first)) })
                    Text(m.second)
                }
            }
            Text("El audio interno solo captura apps que lo permiten; algunas lo bloquean y saldrán sin sonido.", fontSize = 12.sp, color = Dim)
        }

        // ---------------------------------------------------------------- atajos
        Section("Atajos para guardar") {
            SwitchRow("Volumen + y − a la vez", cfg.volumeCombo) { upd(cfg.copy(volumeCombo = it)) }
            SwitchRow("Gatillos / teclas de mando", cfg.triggerCombo) { upd(cfg.copy(triggerCombo = it)) }
            Text(
                "Teclas actuales: ${KeyEvent.keyCodeToString(cfg.triggerA)} + ${KeyEvent.keyCodeToString(cfg.triggerB)}",
                fontSize = 12.sp, color = Dim,
            )
            SwitchRow("Modo detectar teclas", learning) { KeyLearn.learning.value = it; if (it) KeyLearn.lastKey.value = 0 }
            if (learning) {
                Text("Pulsa tu gatillo ahora. Última tecla recibida: " + if (lastKey == 0) "ninguna" else KeyEvent.keyCodeToString(lastKey))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = lastKey != 0, onClick = { upd(cfg.copy(triggerA = lastKey)) }) { Text("Usar como A") }
                    OutlinedButton(enabled = lastKey != 0, onClick = { upd(cfg.copy(triggerB = lastKey)) }) { Text("Usar como B") }
                }
                Text(
                    "Si no aparece nada, ese gatillo no envía teclas (p. ej. los gatillos táctiles del REDMAGIC que Game Space convierte en toques en pantalla) y no se puede detectar: usa volumen o el botón flotante.",
                    fontSize = 12.sp, color = Dim,
                )
            }
            if ((cfg.volumeCombo || cfg.triggerCombo) && !a11yOn) {
                Text("Falta activar el servicio de accesibilidad «ReplayX» (solo lee teclas físicas).", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("Abrir accesibilidad") }
                Text("Android 13+: si aparece bloqueado, abre Info de la app ReplayX → ⋮ → «Permitir ajustes restringidos».", fontSize = 12.sp, color = Dim)
            }
            Text("Con el combo de volumen activo y grabando, los botones solos reaccionan con ~150 ms de retraso. Algunos fabricantes pueden limitar este método.", fontSize = 12.sp, color = Dim)
        }

        // ---------------------------------------------------------------- botón flotante
        Section("Botón flotante") {
            SwitchRow("Mostrar botón flotante", cfg.floating) {
                upd(cfg.copy(floating = it))
                if (it && !overlayOk) ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }
            if (cfg.floating && !overlayOk) {
                Button(onClick = { ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }) { Text("Conceder permiso de superposición") }
            }
            Text("Tamaño: ${cfg.floatDp} dp", fontSize = 13.sp, color = Dim)
            Slider(value = cfg.floatDp.toFloat(), onValueChange = { upd(cfg.copy(floatDp = it.roundToInt())) }, valueRange = 32f..80f)
            Text("Opacidad: ${cfg.floatAlpha}%", fontSize = 13.sp, color = Dim)
            Slider(value = cfg.floatAlpha.toFloat(), onValueChange = { upd(cfg.copy(floatAlpha = it.roundToInt())) }, valueRange = 20f..80f)
            Text("Un toque guarda · arrastra para moverlo · mantén pulsado para ocultarlo 60 s (o usa la notificación). Se ve en las grabaciones. Se aplica al iniciar.", fontSize = 12.sp, color = Dim)
        }

        // ---------------------------------------------------------------- diagnóstico
        Section("Diagnóstico") {
            Text("Genera un texto con los codificadores reales de tu móvil, tasa de refresco, permisos y FPS medidos. No se envía nada por sí solo: tú eliges dónde compartirlo.", fontSize = 12.sp, color = Dim)
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "ReplayX diagnóstico")
                    .putExtra(Intent.EXTRA_TEXT, Diagnostics.report(ctx))
                ctx.startActivity(Intent.createChooser(send, "Compartir informe"))
            }) { Text("Compartir informe de diagnóstico") }
        }

        // ---------------------------------------------------------------- galería
        Section("Galería de clips") { Gallery(resumeTick) }
    }
}

@Composable
private fun Gallery(resumeTick: Int) {
    val ctx = LocalContext.current
    val saved by RecorderState.clips.collectAsState()
    var items by remember { mutableStateOf(listOf<Clip>()) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(saved, reload, resumeTick) { items = withContext(Dispatchers.IO) { Clips.query(ctx) } }

    if (items.isEmpty()) Text("Aún no hay clips en Movies/ReplayX.", fontSize = 13.sp, color = Dim)
    items.forEach { c ->
        var bmp by remember(c.uri) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(c.uri) {
            bmp = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.loadThumbnail(c.uri, Size(192, 108), null) }.getOrNull() }
        }
        Row(
            Modifier.fillMaxWidth().clickable {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(c.uri, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.width(96.dp).height(54.dp).background(Color(0xFF222222))) {
                bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            Column(Modifier.weight(1f)) {
                Text(c.name, fontSize = 13.sp, maxLines = 1)
                Text("${"%.1f".format(c.size / 1048576.0)} MB · ${c.durMs / 1000} s", fontSize = 12.sp, color = Dim)
            }
            OutlinedButton(onClick = {
                runCatching { ctx.contentResolver.delete(c.uri, null, null) }
                reload++
            }) { Text("Borrar") }
        }
    }
}
