package com.retrotape.camera.gl

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES30 as G
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

object Gl {
    fun externalTexture(): Int {
        val t = IntArray(1)
        G.glGenTextures(1, t, 0)
        G.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, t[0])
        params(GLES11Ext.GL_TEXTURE_EXTERNAL_OES)
        return t[0]
    }

    fun texture(w: Int, h: Int): Int {
        val t = IntArray(1)
        G.glGenTextures(1, t, 0)
        G.glBindTexture(G.GL_TEXTURE_2D, t[0])
        params(G.GL_TEXTURE_2D)
        if (w > 0) G.glTexImage2D(G.GL_TEXTURE_2D, 0, G.GL_RGBA8, w, h, 0, G.GL_RGBA, G.GL_UNSIGNED_BYTE, null)
        return t[0]
    }

    fun deleteTexture(id: Int) = G.glDeleteTextures(1, intArrayOf(id), 0)

    private fun params(target: Int) {
        G.glTexParameteri(target, G.GL_TEXTURE_MIN_FILTER, G.GL_LINEAR)
        G.glTexParameteri(target, G.GL_TEXTURE_MAG_FILTER, G.GL_LINEAR)
        G.glTexParameteri(target, G.GL_TEXTURE_WRAP_S, G.GL_CLAMP_TO_EDGE)
        G.glTexParameteri(target, G.GL_TEXTURE_WRAP_T, G.GL_CLAMP_TO_EDGE)
    }
}

class Fbo(val w: Int, val h: Int) {
    val tex = Gl.texture(w, h)
    val id: Int

    init {
        val f = IntArray(1)
        G.glGenFramebuffers(1, f, 0)
        id = f[0]
        bind()
        G.glFramebufferTexture2D(G.GL_FRAMEBUFFER, G.GL_COLOR_ATTACHMENT0, G.GL_TEXTURE_2D, tex, 0)
        G.glClearColor(0f, 0f, 0f, 1f)
        G.glClear(G.GL_COLOR_BUFFER_BIT)
    }

    fun bind() {
        G.glBindFramebuffer(G.GL_FRAMEBUFFER, id)
        G.glViewport(0, 0, w, h)
    }

    fun release() {
        G.glDeleteFramebuffers(1, intArrayOf(id), 0)
        Gl.deleteTexture(tex)
    }
}

/** Texture fed from a Bitmap (the character generator). */
class BitmapTexture {
    val id = Gl.texture(0, 0)
    private var w = 0
    private var h = 0
    fun upload(b: Bitmap) {
        G.glBindTexture(G.GL_TEXTURE_2D, id)
        if (b.width != w || b.height != h) {
            GLUtils.texImage2D(G.GL_TEXTURE_2D, 0, b, 0); w = b.width; h = b.height
        } else GLUtils.texSubImage2D(G.GL_TEXTURE_2D, 0, 0, 0, b)
    }
    fun release() = Gl.deleteTexture(id)
}

class Program(vertex: String, fragment: String) {
    val id: Int = G.glCreateProgram()
    private val loc = HashMap<String, Int>()

    init {
        val v = compile(G.GL_VERTEX_SHADER, vertex)
        val f = compile(G.GL_FRAGMENT_SHADER, fragment)
        G.glAttachShader(id, v); G.glAttachShader(id, f)
        G.glLinkProgram(id)
        val ok = IntArray(1)
        G.glGetProgramiv(id, G.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + G.glGetProgramInfoLog(id) }
        G.glDeleteShader(v); G.glDeleteShader(f)
    }

    private fun compile(type: Int, src: String): Int {
        val s = G.glCreateShader(type)
        G.glShaderSource(s, src)
        G.glCompileShader(s)
        val ok = IntArray(1)
        G.glGetShaderiv(s, G.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "shader: " + G.glGetShaderInfoLog(s) }
        return s
    }

    fun use() = G.glUseProgram(id)
    fun u(n: String): Int = loc.getOrPut(n) { G.glGetUniformLocation(id, n) }
    fun set(n: String, a: Float) = G.glUniform1f(u(n), a)
    fun set(n: String, a: Int) = G.glUniform1i(u(n), a)
    fun set(n: String, a: Float, b: Float) = G.glUniform2f(u(n), a, b)
    fun set(n: String, v: FloatArray) = when (v.size) {
        3 -> G.glUniform3fv(u(n), 1, v, 0)
        else -> G.glUniform4fv(u(n), 1, v, 0)
    }
    fun texture(unit: Int, n: String, id: Int, target: Int = G.GL_TEXTURE_2D) {
        G.glActiveTexture(G.GL_TEXTURE0 + unit)
        G.glBindTexture(target, id)
        set(n, unit)
    }
    fun release() = G.glDeleteProgram(id)
}

class Shaders(private val assets: AssetManager) {
    private fun read(n: String) = assets.open("shaders/$n").bufferedReader().use { it.readText() }
    private val quad = read("quad.vert")
    private val common = read("common.glsl")
    fun effect(n: String) = Program(quad, read(n).replace("#include common.glsl", common))
    fun camera(): Program = Program(
        quad,
        "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n" +
            read("camera.body.glsl").replace("SAMPLER", "samplerExternalOES"),
    )
}

fun drawQuad() = G.glDrawArrays(G.GL_TRIANGLES, 0, 3)

/** One oversized triangle in a real vertex buffer; attribute-less draws are ignored by some drivers. */
class Quad {
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    init {
        G.glGenVertexArrays(1, vao, 0); G.glBindVertexArray(vao[0])
        G.glGenBuffers(1, vbo, 0); G.glBindBuffer(G.GL_ARRAY_BUFFER, vbo[0])
        val b = ByteBuffer.allocateDirect(24).order(ByteOrder.nativeOrder()).asFloatBuffer()
        b.put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)).position(0)
        G.glBufferData(G.GL_ARRAY_BUFFER, 24, b, G.GL_STATIC_DRAW)
        G.glEnableVertexAttribArray(0)
        G.glVertexAttribPointer(0, 2, G.GL_FLOAT, false, 0, 0)
    }
    fun release() { G.glDeleteVertexArrays(1, vao, 0); G.glDeleteBuffers(1, vbo, 0) }
}
