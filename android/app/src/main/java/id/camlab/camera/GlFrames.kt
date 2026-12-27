package id.camlab.camera

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A surface for a video decoder that turns what is drawn on it into bitmaps of at most 720p, so it needs no screen. */
class GlFrames(private val deliver: (Bitmap) -> Unit) {
    private val thread = HandlerThread("camlab-gl").apply { start() }
    private val handler = Handler(thread.looper)
    private val pace = Pace()
    @Volatile var surface: Surface? = null; private set
    private var texture: SurfaceTexture? = null
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var target: EGLSurface = EGL14.EGL_NO_SURFACE
    private var config: EGLConfig? = null
    private var program = 0
    private var width = 0
    private var height = 0
    private var pixels: ByteBuffer? = null
    private val matrix = FloatArray(16)

    init {
        val ready = java.util.concurrent.CountDownLatch(1)
        handler.post { try { setUp() } catch (e: Exception) { Log.e(CameraService.TAG, "gl", e) } finally { ready.countDown() } }
        ready.await()
    }

    /** The size of the video. Nothing is delivered before it is known. */
    fun size(w: Int, h: Int) { handler.post { val (a, b) = fit(w, h); if (a != width || b != height) resize(a, b) } }

    fun release() {
        handler.post {
            surface?.release(); surface = null
            texture?.release()
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, target)
                EGL14.eglDestroyContext(display, context)
                EGL14.eglReleaseThread()
            }
        }
        thread.quitSafely()
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        check(EGL14.eglInitialize(display, v, 0, v, 1)) { "eglInitialize" }
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
        config = checkNotNull(configs[0]) { "eglChooseConfig" }
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        resize(16, 16)
        width = 0 // the real size comes later
        program = GLES20.glCreateProgram()
        for ((type, text) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, text); GLES20.glCompileShader(s); GLES20.glAttachShader(program, s)
        }
        GLES20.glLinkProgram(program)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, n, 0)
        check(n[0] == 1) { "shader: " + GLES20.glGetProgramInfoLog(program) }
        GLES20.glUseProgram(program)
        val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        corners.position(0)
        val at = GLES20.glGetAttribLocation(program, "p")
        GLES20.glEnableVertexAttribArray(at)
        GLES20.glVertexAttribPointer(at, 2, GLES20.GL_FLOAT, false, 0, corners)
        GLES20.glGenTextures(1, n, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, n[0])
        for (f in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, f, GLES20.GL_LINEAR)
        for (w in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, w, GLES20.GL_CLAMP_TO_EDGE)
        texture = SurfaceTexture(n[0]).also { it.setOnFrameAvailableListener({ _ -> draw() }, handler); surface = Surface(it) }
    }

    private fun resize(w: Int, h: Int) {
        val old = target
        target = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, target, target, context)) { "eglMakeCurrent" }
        if (old != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, old)
        width = w; height = h
        pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
    }

    private fun draw() {
        val t = texture ?: return
        try {
            t.updateTexImage() // always, or the decoder runs out of buffers
            val buffer = pixels ?: return
            if (width == 0 || !pace.due(SystemClock.elapsedRealtime())) return
            t.getTransformMatrix(matrix)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "m"), 1, false, matrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            buffer.rewind()
            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            buffer.rewind()
            deliver(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(buffer) })
        } catch (e: Exception) { Log.e(CameraService.TAG, "gl frame", e) }
    }

    companion object {
        /** Shrinks to fit 1280x720 (or 720x1280), keeps the shape, never enlarges; even numbers for the video encoder. */
        fun fit(w: Int, h: Int): Pair<Int, Int> {
            val s = minOf(1.0, 1280.0 / maxOf(w, h), 720.0 / minOf(w, h))
            return maxOf(2, Math.round(w * s).toInt() and 1.inv()) to maxOf(2, Math.round(h * s).toInt() and 1.inv())
        }
        // glReadPixels starts at the bottom row and a bitmap at the top one, so the picture is drawn upside down.
        private const val VERTEX = "attribute vec2 p; uniform mat4 m; varying vec2 c;" +
            "void main() { gl_Position = vec4(p, 0.0, 1.0); c = (m * vec4((p.x + 1.0) / 2.0, (1.0 - p.y) / 2.0, 0.0, 1.0)).xy; }"
        private const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES t; varying vec2 c;" +
            "void main() { gl_FragColor = vec4(texture2D(t, c).rgb, 1.0); }"
    }
}
