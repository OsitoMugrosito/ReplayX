package dev.replayx

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.quicksettings.TileService

/** Activity transparente: pide permisos y el consentimiento de captura y arranca el servicio. */
class CaptureActivity : Activity() {
    private val reqPerm = 1
    private val reqCapture = 2

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RecorderState.startingUntil = SystemClock.elapsedRealtime() + 20_000   // el tile muestra «Iniciando…» y ignora toques
        refreshTile()
        val cfg = Prefs.load(this)
        val need = ArrayList<String>()
        if (cfg.audio != AUDIO_NONE && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isEmpty()) askCapture() else requestPermissions(need.toTypedArray(), reqPerm)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        askCapture() // si se denegó el audio, el servicio sigue sin audio y lo indica en el estado
    }

    private fun askCapture() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val i = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else mpm.createScreenCaptureIntent()
        startActivityForResult(i, reqCapture)
    }

    @Deprecated("API clásica: evita depender de androidx para esta Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqCapture) { finish(); return }
        if (resultCode != RESULT_OK || data == null) {          // el usuario canceló el diálogo del sistema
            RecorderState.startingUntil = 0
            refreshTile()
            finish(); return
        }
        startForegroundService(
            Intent(this, RecorderService::class.java).setAction(RecorderService.ACTION_START)
                .putExtra("code", resultCode).putExtra("data", data),
        )
        // Android 14+: un servicio con tipo "microphone" solo puede arrancar mientras la app es visible.
        // Mantener esta Activity transparente ~1,2 s evita que startForeground() se ejecute "en segundo plano".
        val cfg = Prefs.load(this)
        val mic = cfg.audio == AUDIO_MIC || cfg.audio == AUDIO_BOTH
        if (mic) Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1200) else finish()
    }

    private fun refreshTile() = runCatching { TileService.requestListeningState(this, ComponentName(this, QuickTile::class.java)) }
}
