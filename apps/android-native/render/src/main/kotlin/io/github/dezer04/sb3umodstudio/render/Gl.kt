package io.github.dezer04.sb3umodstudio.render

import android.opengl.GLES30
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer

/** small GLES 3.0 helpers: programs with fixed attribute slots, buffers, textures */
object Gl {
    const val TAG = "SB3UMS-GL"
    // attribute slots shared by every program (ShaderGen's names)
    const val A_POSITION = 0; const val A_NORMAL = 1; const val A_UV = 2; const val A_UVB = 3; const val A_COLOR = 4
    const val A_SKIN_INDEX = 5; const val A_SKIN_WEIGHT = 6; const val A_INSTANCE = 7      // 7..10: the instance matrix
    private val ATTRS = listOf("position" to A_POSITION, "normal" to A_NORMAL, "uv" to A_UV, "uvB" to A_UVB, "color4" to A_COLOR,
        "skinIndex" to A_SKIN_INDEX, "skinWeight" to A_SKIN_WEIGHT, "instanceMatrix" to A_INSTANCE)

    fun floats(a: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(a).also { it.position(0) }
    fun ints(a: IntArray): IntBuffer = ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().put(a).also { it.position(0) }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src); GLES30.glCompileShader(s)
        val ok = IntArray(1); GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { val log = GLES30.glGetShaderInfoLog(s); GLES30.glDeleteShader(s); throw IllegalStateException("shader: $log") }
        return s
    }

    /** a linked program; uniforms looked up by name and cached */
    class Program(vert: String, frag: String) {
        val id: Int
        private val uniforms = HashMap<String, Int>()
        init {
            val v = shader(GLES30.GL_VERTEX_SHADER, vert); val f = shader(GLES30.GL_FRAGMENT_SHADER, frag)
            id = GLES30.glCreateProgram()
            GLES30.glAttachShader(id, v); GLES30.glAttachShader(id, f)
            for ((n, l) in ATTRS) GLES30.glBindAttribLocation(id, l, n)
            GLES30.glLinkProgram(id)
            val ok = IntArray(1); GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
            GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
            if (ok[0] == 0) { val log = GLES30.glGetProgramInfoLog(id); GLES30.glDeleteProgram(id); throw IllegalStateException("link: $log") }
        }
        fun u(name: String): Int = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
        fun delete() = GLES30.glDeleteProgram(id)
    }

    fun buffer(target: Int, data: java.nio.Buffer, bytes: Int, usage: Int = GLES30.GL_STATIC_DRAW): Int {
        val b = IntArray(1); GLES30.glGenBuffers(1, b, 0)
        GLES30.glBindBuffer(target, b[0]); GLES30.glBufferData(target, bytes, data, usage)
        return b[0]
    }

    /** an RGBA8 texture, mipmapped when both sides are powers of two (as three.js's makeTexture) */
    /** into: a texture that gets this picture instead of the one it has (0: a new one) */
    fun texture(rgba: ByteArray, w: Int, h: Int, into: Int = 0): Int {
        val t = intArrayOf(into); if (into == 0) GLES30.glGenTextures(1, t, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(rgba))
        val pot = (w and (w - 1)) == 0 && (h and (h - 1)) == 0
        if (pot) GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, if (pot) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        return t[0]
    }

    /** a sampler object for a GX wrap pair (three's ClampToEdge 1001 / Repeat 1000 / MirroredRepeat 1002) */
    fun sampler(wrapS: Int, wrapT: Int, mip: Boolean = true): Int {
        fun gl(w: Int) = when (w) { 1001 -> GLES30.GL_CLAMP_TO_EDGE; 1002 -> GLES30.GL_MIRRORED_REPEAT; else -> GLES30.GL_REPEAT }
        val s = IntArray(1); GLES30.glGenSamplers(1, s, 0)
        GLES30.glSamplerParameteri(s[0], GLES30.GL_TEXTURE_WRAP_S, gl(wrapS)); GLES30.glSamplerParameteri(s[0], GLES30.GL_TEXTURE_WRAP_T, gl(wrapT))
        GLES30.glSamplerParameteri(s[0], GLES30.GL_TEXTURE_MIN_FILTER, if (mip) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR)
        GLES30.glSamplerParameteri(s[0], GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        return s[0]
    }

    fun check(where: String) { val e = GLES30.glGetError(); if (e != GLES30.GL_NO_ERROR) Log.w(TAG, "$where: GL error 0x${Integer.toHexString(e)}") }

    fun mat4(m: DoubleArray) = FloatArray(16) { m[it].toFloat() }
}
