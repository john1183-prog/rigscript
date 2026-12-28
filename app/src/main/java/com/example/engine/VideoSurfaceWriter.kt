package com.example.engine

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * P1 (export speed): puts a Canvas-drawn frame into a video encoder's input surface. The frame is still drawn by
 * [RigRenderer] into a software bitmap, so the pixels are the same as before; only the way into the encoder changes: the
 * bitmap is uploaded to a texture and drawn 1:1 into the surface, so the RGB to YUV conversion is done by the video
 * hardware instead of a Kotlin loop, and upload and encode run on this thread while the next frame is being drawn.
 *
 * Every EGL and GL call runs on the one thread owned here. NOT device-tested.
 */
internal class VideoSurfaceWriter(private val surfaces: List<Surface>, private val sizes: List<Pair<Int, Int>>) {

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "VideoSurfaceWriter") }
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private val eglSurfaces = ArrayList<EGLSurface>()
    private var program = 0
    private var positionAt = -1
    private var coordAt = -1
    private val textures = IntArray(surfaces.size)
    private val allocated = BooleanArray(surfaces.size)
    private var current = -1

    /** x, y, u, v of a strip over the whole surface; its top (y = +1) shows the bitmap's first row (v = 0). */
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
        position(0)
    }

    /** Time spent on this thread, summed over frames. Read them only after the frames' futures have completed. */
    var uploadNs = 0L
        private set
    var swapNs = 0L
        private set
    var afterNs = 0L
        private set

    /** Sets up EGL and GL for every surface. Throws with the reason when this device cannot. */
    fun init() {
        await(thread.submit(Callable { initOnThread() }))
    }

    /**
     * Uploads [bitmap], shows it at [timeNs] on surface [index], then runs [after] (draining the encoder) on this thread.
     * The bitmap must not be drawn into again until the returned future has completed (see [await]).
     */
    fun submit(index: Int, bitmap: Bitmap, timeNs: Long, after: () -> Unit): Future<*> = thread.submit {
        val start = System.nanoTime()
        makeCurrent(index)
        val (width, height) = sizes[index]
        GLES20.glViewport(0, 0, width, height)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[index])
        val first = !allocated[index]
        if (first) {
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            allocated[index] = true
        } else {
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bitmap)
        }
        GLES20.glUseProgram(program)
        quad.position(0)
        GLES20.glVertexAttribPointer(positionAt, 2, GLES20.GL_FLOAT, false, 16, quad)
        quad.position(2)
        GLES20.glVertexAttribPointer(coordAt, 2, GLES20.GL_FLOAT, false, 16, quad)
        GLES20.glEnableVertexAttribArray(positionAt)
        GLES20.glEnableVertexAttribArray(coordAt)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        if (first) checkGl("draw")
        val uploaded = System.nanoTime()
        EGLExt.eglPresentationTimeANDROID(display, eglSurfaces[index], timeNs)
        check(EGL14.eglSwapBuffers(display, eglSurfaces[index])) { "eglSwapBuffers failed, ${eglError()}" }
        val swapped = System.nanoTime()
        after()
        uploadNs += uploaded - start
        swapNs += swapped - uploaded
        afterNs += System.nanoTime() - swapped
    }

    /** Waits for [future]; a failure on the writer thread is thrown here as it was. */
    fun await(future: Future<*>) {
        try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** Releases EGL and ends the thread. Safe after a failed [init] and safe to call twice. */
    fun release() {
        if (thread.isShutdown) return
        runCatching { await(thread.submit(Callable { releaseOnThread() })) }
        thread.shutdown()
    }

    private fun initOnThread() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(display != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed, ${eglError()}" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "no recordable EGL config" }
        context = EGL14.eglCreateContext(display, configs[0]!!, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed, ${eglError()}" }
        for (surface in surfaces) {
            val egl = EGL14.eglCreateWindowSurface(display, configs[0]!!, surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(egl != null && egl != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed, ${eglError()}" }
            eglSurfaces += egl
        }
        makeCurrent(0)
        program = link(VERTEX, FRAGMENT)
        positionAt = GLES20.glGetAttribLocation(program, "position")
        coordAt = GLES20.glGetAttribLocation(program, "coord")
        GLES20.glGenTextures(textures.size, textures, 0)
        for (texture in textures) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        checkGl("setup")
    }

    private fun makeCurrent(index: Int) {
        if (current == index) return
        check(EGL14.eglMakeCurrent(display, eglSurfaces[index], eglSurfaces[index], context)) { "eglMakeCurrent failed, ${eglError()}" }
        current = index
    }

    private fun releaseOnThread() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        if (program != 0) GLES20.glDeleteProgram(program)
        if (textures.any { it != 0 }) GLES20.glDeleteTextures(textures.size, textures, 0)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        for (surface in eglSurfaces) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        EGL14.eglTerminate(display)
        eglSurfaces.clear()
        program = 0
        current = -1
        display = EGL14.EGL_NO_DISPLAY
        context = EGL14.EGL_NO_CONTEXT
    }

    private fun link(vertex: String, fragment: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] == GLES20.GL_TRUE) { "shader failed to compile: ${GLES20.glGetShaderInfoLog(shader)}" }
            return shader
        }
        val v = compile(GLES20.GL_VERTEX_SHADER, vertex)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
        val linked = GLES20.glCreateProgram()
        GLES20.glAttachShader(linked, v)
        GLES20.glAttachShader(linked, f)
        GLES20.glLinkProgram(linked)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(linked, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] == GLES20.GL_TRUE) { "program failed to link: ${GLES20.glGetProgramInfoLog(linked)}" }
        return linked
    }

    private fun checkGl(step: String) {
        val error = GLES20.glGetError()
        check(error == GLES20.GL_NO_ERROR) { "GL error at $step: 0x${Integer.toHexString(error)}" }
    }

    private fun eglError(): String = "EGL error 0x${Integer.toHexString(EGL14.eglGetError())}"

    private companion object {
        const val VERTEX = "attribute vec2 position; attribute vec2 coord; varying vec2 at;\n" +
            "void main() { at = coord; gl_Position = vec4(position, 0.0, 1.0); }\n"

        // highp: at 1920 rows mediump texture coordinates can miss a texel. The bitmap is premultiplied; dividing by
        // alpha gives the same colours getPixels() handed the old NV12 loop.
        const val FRAGMENT = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n" +
            "uniform sampler2D picture; varying vec2 at;\n" +
            "void main() { vec4 c = texture2D(picture, at); gl_FragColor = vec4(c.a > 0.0 ? c.rgb / c.a : c.rgb, 1.0); }\n"
    }
}
