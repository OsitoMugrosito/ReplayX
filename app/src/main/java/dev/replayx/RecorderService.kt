package dev.replayx

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.service.quicksettings.TileService
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Servicio en primer plano: mantiene MediaProjection + codificadores + búfer vivos aunque la app esté cerrada.
 *
 * Parada segura: al detener, la captura se corta enseguida pero el servicio (y el búfer en disco) siguen vivos
 * hasta que terminen los guardados en curso ([StopCoordinator]); solo entonces se borra la caché y se cierra.
 */
class RecorderService : Service() {
    companion object {
        const val ACTION_START = "dev.replayx.START"
        const val ACTION_SAVE = "dev.replayx.SAVE"
        const val ACTION_STOP = "dev.replayx.STOP"
        const val ACTION_TOGGLE_FLOAT = "dev.replayx.TOGGLE_FLOAT"
        private const val CH = "replayx"
        private const val NOTIF_ID = 42
        @Volatile var instance: RecorderService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var ring: RingBuffer? = null
    private var recorder: Recorder? = null
    private var projection: MediaProjection? = null
    private var floating: FloatingButton? = null
    private var cfgNow = Config()
    @Volatile private var stopping = false
    private var lastSave = 0L
    private val coordinator = StopCoordinator { main.post { finishService() } }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() { instance = this }
    override fun onDestroy() {
        instance = null
        RecorderState.running.value = false
        RecorderState.startingUntil = 0
        io.shutdown()                      // deja terminar lo que ya esté en cola (p. ej. el borrado de caché)
        refreshTile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_START -> start(intent!!)
            ACTION_SAVE -> saveClip()
            ACTION_STOP -> stopRecording()
            ACTION_TOGGLE_FLOAT -> floating?.toggle()
        }
        // Un intent suelto (notificación vieja, reinicio) no debe dejar un servicio huérfano.
        if (action != ACTION_START && !RecorderState.running.value && !stopping) stopSelf()
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        val cfg0 = Prefs.load(this)
        val hasAudioPerm = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var cfg = if (cfg0.audio != AUDIO_NONE && !hasAudioPerm) cfg0.copy(audio = AUDIO_NONE) else cfg0
        var note = if (cfg0.audio != AUDIO_NONE && !hasAudioPerm) "Audio desactivado: falta el permiso de audio" else ""

        // 1) startForeground INMEDIATO: Android exige llamarlo <5 s tras startForegroundService().
        //    Android 14+: tipo mediaProjection solo tras el consentimiento; tipo microphone exige RECORD_AUDIO concedido
        //    y la app "en uso" (visible). Si el sistema rechaza el micrófono, se degrada sin tumbar la captura.
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        val wantsMic = Build.VERSION.SDK_INT >= 30 && (cfg.audio == AUDIO_MIC || cfg.audio == AUDIO_BOTH)
        if (wantsMic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIF_ID, notification(cfg, ""), type)
        } catch (e: SecurityException) {
            if (!wantsMic) { failEarly("El sistema rechazó el servicio en primer plano: ${e.message}"); return }
            try {
                cfg = cfg.copy(audio = if (cfg.audio == AUDIO_BOTH) AUDIO_INTERNAL else AUDIO_NONE)
                note = "El sistema bloqueó el micrófono en segundo plano; se graba sin micrófono"
                startForeground(NOTIF_ID, notification(cfg, ""), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } catch (e2: Throwable) { failEarly("No se pudo iniciar el servicio: ${e2.message}"); return }
        } catch (e: Throwable) { failEarly("No se pudo iniciar el servicio: ${e.message}"); return }

        if (RecorderState.running.value) return
        if (stopping) { toast("Terminando el guardado anterior; vuelve a iniciar en unos segundos"); RecorderState.startingUntil = 0; return }
        cfgNow = cfg

        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java) else intent.getParcelableExtra("data")
        if (data == null) { fail("Falta el permiso de captura de pantalla"); return }

        try {
            cacheDir.listFiles { f -> f.name.startsWith("ring_") }?.forEach { it.deleteRecursively() }
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            projection = p
            // Android 14+: registrar el callback ANTES de crear el VirtualDisplay (si no, SecurityException).
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { main.post { stopRecording() } }      // p. ej. el usuario detiene desde la barra de estado
            }, main)
            val segUs = (cfg.bufferSec * 1_000_000L / 20).coerceIn(2_000_000L, 5_000_000L)
            val r = RingBuffer(File(cacheDir, "ring_${System.currentTimeMillis()}"), cfg.bufferSec * 1_000_000L, segUs)
            ring = r
            val rec = Recorder(this, p, cfg, r) { msg -> main.post { RecorderState.status.value = msg; toast(msg); stopRecording() } }
            recorder = rec
            rec.start()
            RecorderState.running.value = true
            RecorderState.startingUntil = 0
            val st = rec.describe() + if (note.isNotEmpty()) " · $note" else ""
            RecorderState.status.value = st
            main.postDelayed({   // la nota de audio la fija el hilo de audio tras arrancar
                if (RecorderState.running.value && rec.audioNote.isNotEmpty()) RecorderState.status.value = st + " · " + rec.audioNote
            }, 1500)
            if (cfg.floating && Settings.canDrawOverlays(this)) floating = FloatingButton(this, cfg) { saveClip() }.also { it.show() }
            refreshTile()
        } catch (t: Throwable) {
            fail("No se pudo iniciar: ${t.message}")
        }
    }

    private fun failEarly(msg: String) {
        RecorderState.status.value = msg; RecorderState.startingUntil = 0
        toast(msg); refreshTile(); stopSelf()
    }

    private fun fail(msg: String) {
        RecorderState.status.value = msg
        RecorderState.startingUntil = 0
        toast(msg)
        stopRecording()
    }

    /** Guarda los últimos N minutos en un MP4 independiente sin detener la grabación. */
    fun saveClip() {
        if (stopping || !RecorderState.running.value) { toast("ReplayX no está grabando"); return }
        val now = SystemClock.elapsedRealtime()
        if (now - lastSave < 1500) return
        lastSave = now
        val r = ring ?: return
        if (!coordinator.beginSave()) return
        val snap = r.snapshot()
        if (snap == null) { coordinator.endSave(); toast("Todavía no hay vídeo en el búfer"); return }
        try {
            io.execute {
                try {
                    val uri = ClipSaver.save(applicationContext, snap)
                    main.post {
                        if (uri != null) { RecorderState.clips.value += 1; toast("Clip guardado en Movies/ReplayX"); buzz() } else toast("No se pudo guardar el clip")
                    }
                } catch (t: Throwable) {
                    main.post { toast("Error al guardar: ${t.message}") }
                } finally {
                    r.release(snap)
                    coordinator.endSave()           // si se pidió parar y era el último, aquí se cierra el servicio
                }
            }
        } catch (e: RejectedExecutionException) {
            r.release(snap); coordinator.endSave()
        }
    }

    fun stopRecording() {
        if (stopping) return
        stopping = true
        RecorderState.running.value = false
        RecorderState.startingUntil = 0
        RecorderState.fpsInfo.value = ""
        runCatching { floating?.remove() }; floating = null
        val rec = recorder; recorder = null
        if (rec != null) runCatching { rec.stop() } else runCatching { projection?.stop() }
        projection = null
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(cfgNow, "Terminando de guardar…")) }
        refreshTile()
        coordinator.requestStop()          // cierra ya, o cuando acabe el último guardado en curso
    }

    private fun finishService() {
        val r = ring; ring = null
        io.execute { r?.clear() }          // ya no hay guardados en curso: es seguro borrar la caché
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun refreshTile() = runCatching { TileService.requestListeningState(this, ComponentName(this, QuickTile::class.java)) }

    private fun toast(s: String) { main.post { Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show() } }

    private fun buzz() {
        runCatching { getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    private fun notification(cfg: Config, extra: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH, "ReplayX", NotificationManager.IMPORTANCE_LOW),
        )
        fun act(a: String, title: String): Notification.Action {
            val pi = PendingIntent.getService(this, a.hashCode(), Intent(this, RecorderService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_tile), title, pi).build()
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(if (extra.isEmpty()) "ReplayX está grabando" else "ReplayX")
            .setContentText(if (extra.isEmpty()) "Búfer de ${cfg.bufferSec / 60} min · pulsa «Guardar clip»" else extra)
            .setOngoing(true)
            .setContentIntent(open)
        if (extra.isEmpty()) {
            b.addAction(act(ACTION_SAVE, "Guardar clip"))
            if (cfg.floating) b.addAction(act(ACTION_TOGGLE_FLOAT, "Ocultar/mostrar botón"))
            b.addAction(act(ACTION_STOP, "Detener"))
        }
        return b.build()
    }
}
