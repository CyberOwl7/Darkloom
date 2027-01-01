package app.darkloom.engine

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import app.darkloom.core.LookShader
import app.darkloom.core.LookUniforms
import java.nio.ByteBuffer

/** Runs the look over bitmaps small enough for one GPU texture. Use it on one thread only. */
internal class LookPass : AutoCloseable {
    private val egl = EglSession()
    private val program = LookProgram(LookShader.Input.TEXTURE_2D)
    private val ids = IntArray(3)
    private val input get() = ids[0]
    private val target get() = ids[1]
    private var pixels = ByteBuffer.allocateDirect(0)

    init {
        GLES30.glGenTextures(2, ids, 0)
        GLES30.glGenFramebuffers(1, ids, 2)
    }

    /** Sends an ARGB_8888 bitmap to the GPU, where it stays for any number of [draw] calls. */
    fun load(bitmap: Bitmap) {
        bind(input)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        checkGl("load picture")
    }

    /** Draws the loaded picture into [output], which must have the same size. */
    fun draw(look: LookUniforms, output: Bitmap) {
        val w = output.width
        val h = output.height
        bind(target)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[2])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target, 0,
        )
        GLES30.glViewport(0, 0, w, h)
        // Row 0 of the bitmap is row 0 of both textures, so nothing needs flipping.
        program.draw(input, IDENTITY, look)

        if (pixels.capacity() < w * h * 4) pixels = ByteBuffer.allocateDirect(w * h * 4)
        pixels.clear()
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        checkGl("read picture")
        output.copyPixelsFromBuffer(pixels)
    }

    private fun bind(texture: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        for (filter in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, filter, GLES30.GL_NEAREST)
        }
        for (wrap in intArrayOf(GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_TEXTURE_WRAP_T)) {
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, wrap, GLES30.GL_CLAMP_TO_EDGE)
        }
    }

    override fun close() {
        GLES30.glDeleteFramebuffers(1, ids, 2)
        GLES30.glDeleteTextures(2, ids, 0)
        program.release()
        egl.close()
    }

    private companion object {
        val IDENTITY = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    }
}
