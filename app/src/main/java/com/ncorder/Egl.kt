package com.ncorder

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface

// One EGL context that can draw into several surfaces (pbuffer, screen, video encoder).
class Egl {
    private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var config: EGLConfig? = null
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT

    init {
        val v = IntArray(2)
        EGL14.eglInitialize(display, v, 0, v, 1)
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        for (recordable in intArrayOf(1, 0)) {
            val a = mutableListOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT
            )
            if (recordable == 1) { a.add(0x3142); a.add(1) } // EGL_RECORDABLE_ANDROID
            a.add(EGL14.EGL_NONE)
            EGL14.eglChooseConfig(display, a.toIntArray(), 0, cfgs, 0, 1, n, 0)
            if (n[0] > 0) break
        }
        config = cfgs[0]
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
    }

    fun window(s: Any): EGLSurface = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0)
    fun pbuffer(w: Int, h: Int): EGLSurface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
    fun make(s: EGLSurface) { EGL14.eglMakeCurrent(display, s, s, context) }
    fun swap(s: EGLSurface) { EGL14.eglSwapBuffers(display, s) }
    fun pts(s: EGLSurface, ns: Long) { EGLExt.eglPresentationTimeANDROID(display, s, ns) }
    fun destroy(s: EGLSurface) { EGL14.eglDestroySurface(display, s) }
    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
    }
}
