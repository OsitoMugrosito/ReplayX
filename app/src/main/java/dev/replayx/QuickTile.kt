package dev.replayx

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** El estado y la acción del tile salen de [tileModel]/[tileAction] (probadas en JVM); aquí solo se aplican. */
class QuickTile : TileService() {
    override fun onTileAdded() = refresh()
    override fun onStartListening() = refresh()      // el sistema lo llama cada vez que se abre el panel

    override fun onClick() {
        unlockAndRun {
            val now = SystemClock.elapsedRealtime()
            when (tileAction(RecorderState.running.value, RecorderState.startingUntil, now)) {
                TileAction.STOP -> {
                    val s = RecorderService.instance
                    if (s != null) s.stopRecording()
                    else { RecorderState.running.value = false; refresh() }   // estado obsoleto: se reconcilia
                }
                TileAction.START -> {
                    RecorderState.startingUntil = now + 20_000
                    refresh()
                    val i = Intent(this, CaptureActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (Build.VERSION.SDK_INT >= 34) {
                        startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    } else {
                        @Suppress("DEPRECATION") startActivityAndCollapse(i)
                    }
                }
                TileAction.IGNORE -> {}
            }
        }
    }

    private fun refresh() {
        val t = qsTile ?: return
        val m = tileModel(RecorderState.running.value, RecorderState.startingUntil, SystemClock.elapsedRealtime())
        t.state = if (m.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "ReplayX"
        t.subtitle = m.subtitle
        t.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        t.updateTile()
    }
}
