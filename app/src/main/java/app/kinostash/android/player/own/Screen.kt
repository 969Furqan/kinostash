package app.kinostash.android.player.own

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.view.Surface
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Puts decoded pictures on the screen (or whatever is behind [Surface]), in the right colours. All of it on one thread, the player's. */
@UnstableApi
internal class Screen {
    private var display: EGLDisplay? = null
    private var context: EGLContext? = null
    private var config: EGLConfig? = null
    private var on: Surface? = null
    private var window: EGLSurface? = null
    private val programs = HashMap<Int, Program>()
    private val textures = IntArray(3)
    private val sizes = LongArray(3)

    private class Program(val id: Int) {
        val at = GLES20.glGetAttribLocation(id, "at")
        val crop = GLES20.glGetUniformLocation(id, "crop"); val side = GLES20.glGetUniformLocation(id, "side")
        val matrix = GLES20.glGetUniformLocation(id, "m"); val zero = GLES20.glGetUniformLocation(id, "zero")
    }

    fun show(p: Picture, surface: Surface) {
        if (!surface.isValid || !ready(surface)) return
        val size = IntArray(2)
        EGL14.eglQuerySurface(display, window, EGL14.EGL_WIDTH, size, 0); EGL14.eglQuerySurface(display, window, EGL14.EGL_HEIGHT, size, 1)
        GLES20.glViewport(0, 0, size[0], size[1])
        val beyond = if (p.colours and Picture.PQ != 0) 1 else if (p.colours and Picture.HLG != 0) 2 else 0
        val pr = programs.getOrPut(beyond) { Program(program(beyond)) }
        GLES20.glUseProgram(pr.id)
        val data = p.data!!; val half = (p.height + 1) / 2
        plane(0, data, 0, p.yStride, p.height)
        plane(1, data, p.yStride * p.height, p.uvStride, half)
        plane(2, data, p.yStride * p.height + p.uvStride * half, p.uvStride, half)
        // (Rows are a little longer than the picture is wide. And the colours belong to every other point, not to the middle between two.)
        GLES20.glUniform2f(pr.crop, p.points.toFloat() / p.yStride, p.points / 2f / p.uvStride); GLES20.glUniform1f(pr.side, 0.25f / p.uvStride)
        val (matrix, zero) = colours(p.colours)
        GLES20.glUniformMatrix3fv(pr.matrix, 1, false, matrix, 0); GLES20.glUniform3fv(pr.zero, 1, zero, 0)
        GLES20.glVertexAttribPointer(pr.at, 2, GLES20.GL_FLOAT, false, 0, CORNERS); GLES20.glEnableVertexAttribArray(pr.at)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(display, window)
    }

    private fun plane(n: Int, data: ByteBuffer, from: Int, w: Int, h: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + n); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[n])
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        data.position(from)
        val size = w.toLong() shl 32 or h.toLong()
        if (sizes[n] == size) GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, data)
        else { GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, w, h, 0, GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, data); sizes[n] = size }
    }

    private fun ready(surface: Surface): Boolean {
        if (window != null && on === surface) return true
        leave()
        if (display == null) {
            val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(EGL14.eglInitialize(d, IntArray(2), 0, IntArray(2), 1)) { "No EGL" }
            val found = arrayOfNulls<EGLConfig>(1)
            check(EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE), 0, found, 0, 1, IntArray(1), 0) && found[0] != null) { "No EGL config" }
            config = found[0]; display = d
            context = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0).takeIf { it != EGL14.EGL_NO_CONTEXT }
            check(context != null) { "No EGL context" }
        }
        val w = runCatching { EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0) }.getOrNull()
        if (w == null || w == EGL14.EGL_NO_SURFACE) return false // (it's gone already: the app is being left)
        window = w; on = surface
        if (!EGL14.eglMakeCurrent(display, window, window, context)) { leave(); return false }
        if (textures[0] == 0) {
            GLES20.glGenTextures(3, textures, 0)
            for (t in textures) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t)
                for (f in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, f, GLES20.GL_LINEAR)
                for (f in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, f, GLES20.GL_CLAMP_TO_EDGE)
            }
        }
        return true
    }

    /** Lets go of the surface. */
    fun leave() {
        if (window != null) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, window)
        }
        window = null; on = null
    }

    fun release() {
        leave()
        if (display == null) return
        EGL14.eglDestroyContext(display, context); EGL14.eglReleaseThread() // (its textures go with it)
        display = null; context = null; config = null
        programs.clear(); textures.fill(0); sizes.fill(0)
    }

    private fun program(beyond: Int): Int {
        fun shader(type: Int, text: String) = GLES20.glCreateShader(type).also { s ->
            GLES20.glShaderSource(s, text); GLES20.glCompileShader(s)
            val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader: ${GLES20.glGetShaderInfoLog(s)}" }
        }
        val id = GLES20.glCreateProgram()
        GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, WHERE)); GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fragment(beyond)))
        GLES20.glLinkProgram(id); GLES20.glUseProgram(id)
        for ((i, n) in listOf("y", "u", "v").withIndex()) GLES20.glUniform1i(GLES20.glGetUniformLocation(id, n), i)
        return id
    }

    internal companion object {
        private val CORNERS = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

        private const val WHERE = """
            attribute vec2 at; uniform vec2 crop; uniform float side; varying vec2 t; varying vec2 c;
            void main() {
                vec2 p = vec2(at.x * 0.5 + 0.5, 0.5 - at.y * 0.5);
                t = vec2(p.x * crop.x, p.y); c = vec2(p.x * crop.y + side, p.y);
                gl_Position = vec4(at, 0.0, 1.0);
            }"""

        /** [beyond] white: such films are made for screens far brighter than a phone's is usually; it's brought back into what every screen can show. */
        internal fun fragment(beyond: Int) = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D y; uniform sampler2D u; uniform sampler2D v; uniform mat3 m; uniform vec3 zero; varying vec2 t; varying vec2 c;
            """.trimIndent() + when (beyond) {
            1 -> """
            vec3 light(vec3 e) { vec3 p = pow(max(e, 0.0), vec3(1.0 / 78.84375)); return pow(max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p), vec3(1.0 / 0.1593017578125)) * 10000.0 / 203.0; }
            """
            2 -> """
            vec3 light(vec3 e) { vec3 l = mix(e * e / 3.0, (exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, step(0.5, e)); return l * pow(max(dot(l, vec3(0.2627, 0.678, 0.0593)), 0.0001), 0.2) * 1000.0 / 203.0; }
            """
            else -> ""
        } + (if (beyond == 0) "" else """
            vec3 calm(vec3 l) {
                float top = max(max(l.r, l.g), max(l.b, 0.0001)); const float white = 5.0;
                l *= (1.0 + top / (white * white)) / (1.0 + top) * 1.6;
                l = mat3(1.6605, -0.1246, -0.0182, -0.5876, 1.1329, -0.1006, -0.0728, -0.0083, 1.1187) * l;
                return pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.2));
            }
            """) + """
            void main() {
                vec3 e = m * (vec3(texture2D(y, t).r, texture2D(u, c).r, texture2D(v, c).r) - zero);
                gl_FragColor = vec4(${if (beyond == 0) "e" else "calm(light(clamp(e, 0.0, 1.0)))"}, 1.0);
            }"""

        /** From brightness and colour to red, green and blue (by columns), and what black and no colour are. */
        internal fun colours(c: Int): Pair<FloatArray, FloatArray> {
            val (kr, kb) = when (c and 15) { 1 -> 0.299f to 0.114f; 3 -> 0.2627f to 0.0593f; else -> 0.2126f to 0.0722f }
            val full = c and Picture.FULL != 0; val kg = 1 - kr - kb
            val l = if (full) 1f else 255f / 219; val s = if (full) 1f else 255f / 224
            val r = 2 * (1 - kr) * s; val b = 2 * (1 - kb) * s
            return floatArrayOf(l, l, l, 0f, -b * kb / kg, b, r, -r * kr / kg, 0f) to floatArrayOf(if (full) 0f else 16f / 255, 128f / 255, 128f / 255)
        }
    }
}
