package dev.replayx

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.min

/** Botón flotante: arrastrable, transparencia configurable, un toque guarda, pulsación larga lo oculta 60 s. */
class FloatingButton(private val ctx: Context, private val cfg: Config, private val onTap: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private val px = (cfg.floatDp * ctx.resources.displayMetrics.density).toInt()
    private var attached = false
    private val showAgain = Runnable { show() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE53935.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val lp = WindowManager.LayoutParams(
        px, px, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = cfg.floatX; y = cfg.floatY
        alpha = min(cfg.floatAlpha, 80) / 100f
    }

    private val view = object : View(ctx) {
        override fun onDraw(c: Canvas) {
            val r = width / 2f
            ring.strokeWidth = width * 0.07f
            c.drawCircle(r, r, r * 0.9f, fill)
            c.drawCircle(r, r, r * 0.9f, ring)
            c.drawCircle(r, r, r * 0.28f, dot)
        }
    }.apply { setOnTouchListener(::touch) }

    private var downX = 0f; private var downY = 0f
    private var startX = 0; private var startY = 0
    private var dragging = false
    private var downAt = 0L

    private fun touch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false; downAt = e.eventTime }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (!dragging && (abs(dx) > slop || abs(dy) > slop)) dragging = true
                if (dragging) { lp.x = startX + dx.toInt(); lp.y = startY + dy.toInt(); runCatching { wm.updateViewLayout(view, lp) } }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) Prefs.savePos(ctx, lp.x, lp.y)
                else if (e.eventTime - downAt > 600) hideFor(60_000)
                else { flash(); onTap() }
            }
        }
        return true
    }

    private fun flash() {
        view.animate().scaleX(0.7f).scaleY(0.7f).setDuration(80).withEndAction {
            view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }.start()
    }

    fun show() {
        main.removeCallbacks(showAgain)
        if (attached) return
        try { wm.addView(view, lp); attached = true } catch (t: Throwable) { /* sin permiso de superposición */ }
    }

    fun hideFor(ms: Long) {
        remove()
        main.postDelayed(showAgain, ms)
    }

    fun toggle() { if (attached) hideFor(Long.MAX_VALUE / 4) else show() }

    fun remove() {
        main.removeCallbacks(showAgain)
        if (attached) { runCatching { wm.removeView(view) }; attached = false }
    }
}
