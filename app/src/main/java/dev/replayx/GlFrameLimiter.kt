package dev.replayx

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Canalización  VirtualDisplay → SurfaceTexture → (OpenGL) → Surface del codificador.
 *
 * Es el mecanismo REAL de límite de FPS: cada fotograma de la pantalla llega aquí y [FrameLimiter] decide si se
 * dibuja en el codificador o se descarta (los descartados nunca se codifican). Los timestamps originales de la
 * pantalla se conservan (eglPresentationTimeANDROID), de modo que el reloj de vídeo es el de SurfaceFlinger.
 *
 * Si la pantalla queda estática no llegan fotogramas: cada ~1 s se re-presenta el último (un "latido" a 1 fps) y se
 * pide un fotograma clave, para que el búfer siempre tenga keyframes recientes y el clip no quede sin vídeo.
 * Fuera de esos latidos NO se duplica ningún fotograma.
 */
class GlFrameLimiter(
    private val encoderSurface: Surface,
    private val w: Int,
    private val h: Int,
    fps: Int,
    private val onSyncRequest: () -> Unit,
    private val onStats: (srcFps: Int, outFps: Int, heartbeats: Int) -> Unit,
) {
    private val thread = HandlerThread("replayx-gl").also { it.start() }
    private val handler = Handler(thread.looper)
    private val limiter = FrameLimiter(fps)

    lateinit var inputSurface: Surface; private set
    @Volatile private var released = false

    private var st: SurfaceTexture? = null
    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var prog = 0; private var tex = 0
    private var uTex = -1; private var aPos = -1; private var aTc = -1
    private val mtx = FloatArray(16)
    private val quad: java.nio.FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 0f, 1f, -1f, 1f, 0f, -1f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)); position(0)
    }

    // estado del reloj / estadísticas (solo se toca desde el hilo GL)
    private var clockOffsetNs = 0L
    private var gotFirst = false
    private var lastPtsNs = 0L
    private var lastWallNs = 0L
    private var seen = 0; private var out = 0; private var beats = 0; private var ticks = 0

    private fun setup() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(dpy != EGL14.EGL_NO_DISPLAY) { "EGL sin display" }
        val ver = IntArray(2)
        check(EGL14.eglInitialize(dpy, ver, 0, ver, 1)) { "eglInitialize falló" }
        val attr = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            0x3142, 1,                                   // EGL_RECORDABLE_ANDROID
            EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        check(EGL14.eglChooseConfig(dpy, attr, 0, cfgs, 0, 1, n, 0) && n[0] > 0) { "sin EGLConfig grabable" }
        ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        surf = EGL14.eglCreateWindowSurface(dpy, cfgs[0], encoderSurface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) { "eglMakeCurrent falló" }

        prog = program(VS, FS)
        aPos = GLES20.glGetAttribLocation(prog, "aPosition"); aTc = GLES20.glGetAttribLocation(prog, "aTexCoord")
        uTex = GLES20.glGetUniformLocation(prog, "uTexMatrix")
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glViewport(0, 0, w, h)

        val s = SurfaceTexture(tex)
        s.setDefaultBufferSize(w, h)
        s.setOnFrameAvailableListener({ onFrame() }, handler)
        st = s
        inputSurface = Surface(s)
        handler.postDelayed(tick, 500)
    }

    private fun onFrame() {
        if (released) return
        val s = st ?: return
        try {
            s.updateTexImage()                         // SIEMPRE se consume: si no, el productor se bloquea
            val ts = s.timestamp
            if (!gotFirst) {                           // si el reloj de la pantalla no es el de System.nanoTime(), se alinea con el del audio
                val diff = System.nanoTime() - ts
                clockOffsetNs = if (abs(diff) > 1_000_000_000L) diff else 0L
                gotFirst = true
            }
            seen++
            if (!limiter.accept(ts)) return
            s.getTransformMatrix(mtx)
            present(ts + clockOffsetNs)
            out++
        } catch (t: Throwable) { /* un fotograma perdido no debe tumbar la grabación */ }
    }

    private fun present(ptsNs: Long) {
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniformMatrix4fv(uTex, 1, false, mtx, 0)
        quad.position(0); GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aPos)
        quad.position(2); GLES20.glVertexAttribPointer(aTc, 2, GLES20.GL_FLOAT, false, 16, quad); GLES20.glEnableVertexAttribArray(aTc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPos); GLES20.glDisableVertexAttribArray(aTc)
        EGLExt.eglPresentationTimeANDROID(dpy, surf, ptsNs)
        EGL14.eglSwapBuffers(dpy, surf)
        lastPtsNs = ptsNs; lastWallNs = System.nanoTime()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val now = System.nanoTime()
            if (gotFirst && now - lastWallNs >= 1_000_000_000L) {      // pantalla estática: latido a 1 fps + fotograma clave
                try { present(lastPtsNs + (now - lastWallNs)); beats++; onSyncRequest() } catch (t: Throwable) {}
            }
            if (++ticks % 2 == 0) { onStats(seen, out, beats); seen = 0; out = 0; beats = 0 }
            handler.postDelayed(this, 500)
        }
    }

    // IMPORTANTE: este init va DESPUÉS de declarar todas las propiedades (tick incluida). El hilo GL las usa
    // mientras el constructor espera; si el init estuviera arriba, leería propiedades aún sin inicializar.
    init {
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        handler.post { try { setup() } catch (t: Throwable) { err = t }; latch.countDown() }
        latch.await()
        err?.let { release(); throw it }
    }

    fun release() {
        if (released) return
        released = true
        val latch = CountDownLatch(1)
        handler.removeCallbacksAndMessages(null)
        handler.post {
            runCatching { st?.setOnFrameAvailableListener(null) }
            runCatching { if (::inputSurface.isInitialized) inputSurface.release() }
            runCatching { st?.release() }
            if (dpy != EGL14.EGL_NO_DISPLAY) {
                runCatching { EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
                if (surf != EGL14.EGL_NO_SURFACE) runCatching { EGL14.eglDestroySurface(dpy, surf) }
                if (ctx != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(dpy, ctx) }
                // OJO: no eglTerminate(): el display EGL es global al proceso y al rotar hay otro limitador activo.
            }
            runCatching { EGL14.eglReleaseThread() }
            latch.countDown()
        }
        latch.await(1500, TimeUnit.MILLISECONDS)
        thread.quitSafely()
    }

    private fun program(vs: String, fs: String): Int {
        fun sh(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
            val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, sh(GLES20.GL_VERTEX_SHADER, vs)); GLES20.glAttachShader(p, sh(GLES20.GL_FRAGMENT_SHADER, fs))
        GLES20.glLinkProgram(p)
        val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
        return p
    }

    private companion object {
        const val VS = "uniform mat4 uTexMatrix;attribute vec4 aPosition;attribute vec4 aTexCoord;varying vec2 vTc;" +
            "void main(){gl_Position=aPosition;vTc=(uTexMatrix*aTexCoord).xy;}"
        const val FS = "#extension GL_OES_EGL_image_external : require\nprecision mediump float;varying vec2 vTc;" +
            "uniform samplerExternalOES sTexture;void main(){gl_FragColor=texture2D(sTexture,vTc);}"
    }
}
