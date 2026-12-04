package com.ncorder

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import kotlin.math.cos
import kotlin.math.sin

class Prog(vs: String, fs: String) {
    val id: Int
    private val locs = HashMap<String, Int>()

    init {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, v); GLES20.glAttachShader(id, f)
        GLES20.glBindAttribLocation(id, 0, "aPos")
        GLES20.glLinkProgram(id)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException(GLES20.glGetProgramInfoLog(id))
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException(GLES20.glGetShaderInfoLog(s).take(300))
        return s
    }

    fun use() = GLES20.glUseProgram(id)
    fun u(n: String) = locs.getOrPut(n) { GLES20.glGetUniformLocation(id, n) }
}

// Runs on its own thread: camera frame -> effect shader -> picture texture -> screen / photo / video encoder.
class Renderer {
    private val thread = HandlerThread("ncorder-gl").apply { start() }
    private val gh = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var egl: Egl
    private lateinit var pb: EGLSurface
    private var win: EGLSurface? = null
    private var winW = 0
    private var winH = 0
    private var camTex = 0
    private lateinit var st: SurfaceTexture
    lateinit var camSurface: Surface
    private val camMat = FloatArray(16)
    private val progs = HashMap<Int, Prog>()
    private lateinit var blit: Prog
    private val fbo = IntArray(2)
    private val tex = IntArray(2)
    private var cur = 0
    private var rotDeg = 90
    private var mirror = false
    private val t0 = SystemClock.elapsedRealtime()
    private var photoCb: ((ByteBuffer, Int, Int) -> Unit)? = null
    private var rec: Recorder? = null
    private var recSurf: EGLSurface? = null
    private var released = false
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
    }

    @Volatile var outW = 0
    @Volatile var outH = 0
    @Volatile var effect = 0
    @Volatile var bri = 0f
    @Volatile var con = 1f
    @Volatile var sat = 1f
    @Volatile var sharp = 0f
    var onAspect: ((Int, Int) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    init {
        val l = CountDownLatch(1)
        gh.post {
            egl = Egl(); pb = egl.pbuffer(1, 1); egl.make(pb)
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0); camTex = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            st = SurfaceTexture(camTex)
            camSurface = Surface(st)
            st.setOnFrameAvailableListener({ draw() }, gh)
            blit = Prog(Effects.VERT, Effects.BLIT)
            l.countDown()
        }
        l.await()
    }

    // Called on the main thread before the camera starts sending frames.
    fun configure(w: Int, h: Int, rot: Int, mir: Boolean) {
        st.setDefaultBufferSize(w, h)
        gh.post {
            rotDeg = rot; mirror = mir
            val turned = rot % 180 != 0
            val nw = if (turned) h else w
            val nh = if (turned) w else h
            if (nw != outW || nh != outH) { outW = nw; outH = nh; alloc(nw, nh) }
            main.post { onAspect?.invoke(nw, nh) }
        }
    }

    private fun alloc(w: Int, h: Int) {
        if (fbo[0] != 0) { GLES20.glDeleteFramebuffers(2, fbo, 0); GLES20.glDeleteTextures(2, tex, 0) }
        GLES20.glGenTextures(2, tex, 0); GLES20.glGenFramebuffers(2, fbo, 0)
        for (i in 0..1) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[i])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[i], 0)
            GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    fun setWindow(s: Surface?, w: Int, h: Int) {
        val l = CountDownLatch(1)
        gh.post {
            win?.let { egl.destroy(it) }; win = null
            if (s != null && s.isValid) win = egl.window(s)
            winW = w; winH = h
            l.countDown()
        }
        l.await()
    }

    fun photo(cb: (ByteBuffer, Int, Int) -> Unit) { gh.post { photoCb = cb } }

    fun startRecord(r: Recorder) {
        gh.post {
            try { recSurf = egl.window(r.surface); rec = r } catch (e: Exception) { r.fail() }
        }
    }

    fun stopRecord(done: () -> Unit) {
        gh.post {
            val r = rec; val s = recSurf
            rec = null; recSurf = null
            r?.endVideo()
            s?.let { egl.destroy(it) }
            done()
        }
    }

    private fun prog(i: Int): Prog {
        progs[i]?.let { return it }
        return try {
            Prog(Effects.VERT, Effects.fragment(i)).also { progs[i] = it }
        } catch (e: Exception) {
            main.post { onError?.invoke(Effects.names[i] + " can't run on this phone: " + (e.message ?: "")) }
            effect = 0
            if (i == 0) throw e
            prog(0)
        }
    }

    private fun quadDraw() {
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun blitTo(t: Int) {
        blit.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
        GLES20.glUniform1i(blit.u("uT"), 0)
        quadDraw()
    }

    private fun draw() {
        if (released) return
        egl.make(pb)
        try { st.updateTexImage() } catch (e: Exception) { return }
        st.getTransformMatrix(camMat)
        if (outW == 0 || fbo[0] == 0) return
        val prev = 1 - cur
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[cur])
        GLES20.glViewport(0, 0, outW, outH)
        val p = prog(effect)
        p.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camTex)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[prev])
        GLES20.glUniform1i(p.u("uCam"), 0); GLES20.glUniform1i(p.u("uHist"), 1)
        GLES20.glUniformMatrix4fv(p.u("uTex"), 1, false, camMat, 0)
        val a = Math.toRadians(rotDeg.toDouble())
        val c = cos(a).toFloat(); val s = sin(a).toFloat()
        GLES20.glUniformMatrix2fv(p.u("uRot"), 1, false, floatArrayOf(c, s, -s, c), 0)
        GLES20.glUniform1f(p.u("uMir"), if (mirror) -1f else 1f)
        GLES20.glUniform1f(p.u("uTime"), (SystemClock.elapsedRealtime() - t0) / 1000f)
        GLES20.glUniform2f(p.u("uRes"), outW.toFloat(), outH.toFloat())
        GLES20.glUniform1f(p.u("uBri"), bri); GLES20.glUniform1f(p.u("uCon"), con)
        GLES20.glUniform1f(p.u("uSat"), sat); GLES20.glUniform1f(p.u("uSharp"), sharp)
        quadDraw()

        photoCb?.let { cb ->
            photoCb = null
            val bb = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder())
            GLES20.glReadPixels(0, 0, outW, outH, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bb)
            cb(bb, outW, outH)
        }

        win?.let {
            egl.make(it)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, winW, winH)
            blitTo(tex[cur])
            egl.swap(it)
        }

        val r = rec; val rs = recSurf
        if (r != null && rs != null) {
            egl.make(rs)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, r.w, r.h)
            blitTo(tex[cur])
            egl.pts(rs, r.pts(st.timestamp))
            egl.swap(rs)
        }
        cur = prev
    }

    fun release() {
        gh.post {
            released = true
            try { win?.let { egl.destroy(it) }; egl.release() } catch (e: Exception) { }
            thread.quitSafely()
        }
    }
}
