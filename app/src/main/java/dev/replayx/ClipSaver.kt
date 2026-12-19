package dev.replayx

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import java.io.IOException
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ClipSaver {
    const val FOLDER = "Movies/ReplayX"

    /**
     * Mezcla los segmentos (sin recodificar) en un MP4 nuevo dentro de Movies/ReplayX.
     *  - El clip empieza en el último fotograma clave <= (ahora − ventana): cubre la ventana completa (pre-roll).
     *  - Vídeo y audio comparten reloj; ambos se rebasan restando el PTS del primer fotograma clave.
     *  - La pista de audio solo se crea si hay muestras de audio (un track vacío hace fallar a MediaMuxer.stop()).
     *  - Si algo falla, la entrada de MediaStore se borra: nunca queda un MP4 corrupto a medias.
     */
    fun save(ctx: Context, snap: Snapshot): Uri? {
        val vFmt = snap.videoFormat as? MediaFormat ?: return null
        val aFmt = snap.audioFormat as? MediaFormat
        val scan = SegmentReader.scan(snap) ?: return null

        val need = snap.segs.sumOf { it.limit }
        val free = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        if (free < need + need / 10 + 32_000_000L) throw IOException("Sin espacio suficiente (hacen falta ~${need / 1_000_000} MB)")

        val name = "ReplayX_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val cv = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val res = ctx.contentResolver
        val uri = res.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv) ?: return null
        var videoWritten = 0
        try {
            res.openFileDescriptor(uri, "rw")!!.use { pfd ->
                val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val vt = muxer.addTrack(vFmt)
                    val at = if (aFmt != null && scan.audioSamples > 0) muxer.addTrack(aFmt) else -1
                    muxer.start()
                    val win = ClipWindow(scan.startUs)
                    val info = MediaCodec.BufferInfo()
                    SegmentReader.read(snap) { track, key, pts, data, size ->
                        val t = win.map(track, key, pts) ?: return@read
                        val idx = if (track == TRACK_VIDEO) vt else at
                        if (idx < 0) return@read
                        info.set(0, size, t, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        muxer.writeSampleData(idx, ByteBuffer.wrap(data, 0, size), info)
                        if (track == TRACK_VIDEO) videoWritten++
                    }
                    if (videoWritten > 0) muxer.stop()      // escribe el moov: sin esto el MP4 no se puede reproducir
                } finally {
                    runCatching { muxer.release() }
                }
            }
        } catch (t: Throwable) {
            runCatching { res.delete(uri, null, null) }
            throw t
        }
        if (videoWritten == 0) { res.delete(uri, null, null); return null }
        cv.clear(); cv.put(MediaStore.Video.Media.IS_PENDING, 0)
        res.update(uri, cv, null, null)
        return uri
    }
}

data class Clip(val uri: Uri, val name: String, val size: Long, val dateSec: Long, val durMs: Long)

object Clips {
    fun query(ctx: Context): List<Clip> {
        val out = ArrayList<Clip>()
        val p = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.DURATION,
        )
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, p,
            "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?", arrayOf("${ClipSaver.FOLDER}%"),
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                out.add(Clip(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)), c.getString(1) ?: "", c.getLong(2), c.getLong(3), c.getLong(4)))
            }
        }
        return out
    }
}
