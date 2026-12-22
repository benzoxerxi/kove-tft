package com.benzos.kovetft.core

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Optional fullscreen ("fill") scaler:
 *
 * MediaProjection is captured at the phone's own aspect ratio into a SurfaceTexture,
 * then drawn with GLES onto the 800x480 encoder surface using a centered crop. This
 * removes the letterbox bars produced when mirroring a 20:9 phone into a 5:3 TFT.
 *
 * Only landscape orientation is supported; otherwise [start] returns false and the
 * caller falls back to the direct (letterboxed) projection path.
 */
class KoveFill(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val outSurface: Surface,
    private val outW: Int,
    private val outH: Int,
    private val log: (String) -> Unit,
) {
    private var srcW = 0
    private var srcH = 0
    private var cropX = 0
    private var cropY = 0
    @Volatile private var running = false
    private var thread: Thread? = null

    private fun even(v: Int) = if (v % 2 == 0) v else v + 1

    /** @return true when the GL scaler thread initialized successfully. */
    fun start(): Boolean {
        val dw: Int
        val dh: Int
        if (Build.VERSION.SDK_INT >= 30) {
            val wm = ctx.getSystemService(WindowManager::class.java)
            val b = wm.currentWindowMetrics.bounds
            dw = b.width(); dh = b.height()
        } else {
            val dm = ctx.resources.displayMetrics
            dw = dm.widthPixels; dh = dm.heightPixels
        }
        if (dw <= dh) {
            log("FILL skipped: phone is portrait — rotate to landscape or turn FILL off")
            return false
        }
        val aspect = dw.toDouble() / dh.toDouble()
        val target = outW.toDouble() / outH.toDouble()
        if (aspect >= target) {
            srcH = outH
            srcW = even((srcH * aspect).roundToInt())
            cropX = ((srcW - outW) / 2).coerceAtLeast(0).let { it - (it % 2) }
            cropY = 0
        } else {
            srcW = outW
            srcH = even((srcW / aspect).roundToInt())
            cropX = 0
            cropY = ((srcH - outH) / 2).coerceAtLeast(0).let { it - (it % 2) }
        }
        if (srcW < outW || srcH < outH) return false

        running = true
        val latch = CountDownLatch(1)
        val ok = AtomicBoolean(false)
        thread = Thread({
            ok.set(renderLoop())
            latch.countDown()
        }, "KoveTFT-Fill").also { it.isDaemon = true; it.start() }
        val ready = try { latch.await(3, TimeUnit.SECONDS) } catch (_: InterruptedException) { false }
        if (!ready || !ok.get()) {
            release()
            return false
        }
        log("FILL crop ${srcW}x${srcH} -> ${outW}x${outH} (crop offset $cropX,$cropY)")
        return true
    }

    fun release() {
        running = false
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            try { t.join(1500) } catch (_: InterruptedException) { }
        }
    }

    private fun renderLoop(): Boolean {
        var display = EGL14.EGL_NO_DISPLAY
        var context = EGL14.EGL_NO_CONTEXT
        var eglSurface = EGL14.EGL_NO_SURFACE
        var texture: SurfaceTexture? = null
        var inputSurface: Surface? = null
        var vd: VirtualDisplay? = null
        var program = 0
        var ctrl: HandlerThread? = null
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val ver = IntArray(2)
            if (!EGL14.eglInitialize(display, ver, 0, ver, 1)) {
                log("FILL eglInitialize failed")
                return false
            }
            val cfgAttrs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(display, cfgAttrs, 0, configs, 0, 1, num, 0) || num[0] <= 0) {
                log("FILL eglChooseConfig failed")
                return false
            }
            val config = configs[0]!!
            context = EGL14.eglCreateContext(
                display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
            )
            if (context == EGL14.EGL_NO_CONTEXT) {
                log("FILL eglCreateContext failed 0x${Integer.toHexString(EGL14.eglGetError())}")
                return false
            }
            eglSurface = EGL14.eglCreateWindowSurface(
                display, config, outSurface, intArrayOf(EGL14.EGL_NONE), 0
            )
            if (eglSurface == EGL14.EGL_NO_SURFACE) {
                log("FILL eglCreateWindowSurface failed 0x${Integer.toHexString(EGL14.eglGetError())}")
                return false
            }
            if (!EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) {
                log("FILL eglMakeCurrent failed")
                return false
            }

            val texIds = IntArray(1)
            GLES20.glGenTextures(1, texIds, 0)
            val texId = texIds[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            val st = SurfaceTexture(texId)
            texture = st
            st.setDefaultBufferSize(srcW, srcH)
            val frameAvailable = AtomicBoolean(false)
            val ct = HandlerThread("KoveTFT-FillCtrl").apply { start() }
            ctrl = ct
            val cbHandler = Handler(ct.looper)
            st.setOnFrameAvailableListener({ frameAvailable.set(true) }, cbHandler)
            val inSurf = Surface(st)
            inputSurface = inSurf

            vd = projection.createVirtualDisplay(
                "KoveTFT-fill",
                srcW, srcH, 160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inSurf, null, cbHandler
            )
            if (vd == null) {
                log("FILL createVirtualDisplay returned null")
                return false
            }

            program = buildProgram()
            if (program == 0) return false
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aTex = GLES20.glGetAttribLocation(program, "aTex")
            val uMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
            val uSampler = GLES20.glGetUniformLocation(program, "sTex")

            val posBuf = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            val u0 = cropX.toFloat() / srcW
            val u1 = (cropX + outW).toFloat() / srcW
            val v0 = cropY.toFloat() / srcH
            val v1 = (cropY + outH).toFloat() / srcH
            val texBuf = floatBuffer(
                floatArrayOf(
                    u0, v0,
                    u1, v0,
                    u0, v1,
                    u1, v1,
                )
            )
            val texMatrix = FloatArray(16)
            var lastTs = 0L

            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glViewport(0, 0, outW, outH)

            while (running) {
                val t0 = System.nanoTime()
                if (frameAvailable.getAndSet(false)) {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                    lastTs = st.timestamp
                }
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                GLES20.glUseProgram(program)
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
                GLES20.glUniform1i(uSampler, 0)
                GLES20.glUniformMatrix4fv(uMatrix, 1, false, texMatrix, 0)
                GLES20.glEnableVertexAttribArray(aPos)
                GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, posBuf)
                GLES20.glEnableVertexAttribArray(aTex)
                GLES20.glVertexAttribPointer(aTex, 2, GLES20.GL_FLOAT, false, 0, texBuf)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glDisableVertexAttribArray(aPos)
                GLES20.glDisableVertexAttribArray(aTex)

                val ts = System.nanoTime()
                EGLExt.eglPresentationTimeANDROID(display, eglSurface, ts)
                if (!EGL14.eglSwapBuffers(display, eglSurface)) {
                    log("FILL eglSwapBuffers failed 0x${Integer.toHexString(EGL14.eglGetError())}")
                    return false
                }
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                if (elapsedMs < 32L) {
                    try { Thread.sleep(32L - elapsedMs) } catch (_: InterruptedException) { }
                }
            }
            return true
        } catch (e: Exception) {
            log("FILL error ${e.javaClass.simpleName}: ${e.message}")
            return false
        } finally {
            try { vd?.release() } catch (_: Exception) { }
            try { ctrl?.quitSafely() } catch (_: Exception) { }
            try { texture?.release() } catch (_: Exception) { }
            try { inputSurface?.release() } catch (_: Exception) { }
            try {
                if (display != EGL14.EGL_NO_DISPLAY) {
                    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                    if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                    EGL14.eglTerminate(display)
                }
            } catch (_: Exception) { }
            if (program != 0) try { GLES20.glDeleteProgram(program) } catch (_: Exception) { }
        }
    }

    private fun floatBuffer(data: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(data); position(0)
        }

    private fun buildProgram(): Int {
        val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT)
        if (vs == 0 || fs == 0) return 0
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            log("FILL program link failed: ${GLES20.glGetProgramInfoLog(p)}")
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            log("FILL shader compile failed: ${GLES20.glGetShaderInfoLog(s)}")
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }

    companion object {
        private const val VERTEX = """
            attribute vec4 aPos;
            attribute vec4 aTex;
            uniform mat4 uTexMatrix;
            varying vec2 vTex;
            void main() {
                gl_Position = aPos;
                vTex = (uTexMatrix * aTex).xy;
            }
        """
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() {
                gl_FragColor = texture2D(sTex, vTex);
            }
        """
    }
}
