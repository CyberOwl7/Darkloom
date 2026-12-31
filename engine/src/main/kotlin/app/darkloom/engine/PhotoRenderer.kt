package app.darkloom.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.opengl.GLES30
import android.opengl.GLUtils
import android.opengl.Matrix
import app.darkloom.core.Look
import app.darkloom.core.LookShader
import java.nio.ByteBuffer

/**
 * Applies a look to a photo at full size. Works in tiles so that a very large photo needs no GPU
 * texture bigger than [tileSize]. Call it from a background thread.
 */
class PhotoRenderer(private val tileSize: Int = 2048) {

    /**
     * Returns a new bitmap. The original's Ultra HDR gain map is carried across unchanged, which
     * keeps the photo HDR; adjusting the gain map to follow the look is stage 3 work.
     */
    fun render(source: Bitmap, look: Look): Bitmap {
        val colorSpace = checkNotNull(source.colorSpace) { "The photo has no colour space" }
        val output =
            Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888, true, colorSpace)
        val canvas = Canvas(output)
        val copy = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
        val uniforms = look.uniforms()

        EglSession().use {
            val program = LookProgram(LookShader.Input.TEXTURE_2D)
            val ids = IntArray(3)
            GLES30.glGenTextures(2, ids, 0)
            GLES30.glGenFramebuffers(1, ids, 2)
            val (input, target, framebuffer) = ids

            for (y in 0 until source.height step tileSize) {
                for (x in 0 until source.width step tileSize) {
                    val w = minOf(tileSize, source.width - x)
                    val h = minOf(tileSize, source.height - y)
                    val tile = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888, true, colorSpace)
                    Canvas(tile).drawBitmap(source, Rect(x, y, x + w, y + h), Rect(0, 0, w, h), copy)

                    bind(input)
                    GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, tile, 0)
                    bind(target)
                    GLES30.glTexImage2D(
                        GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
                    )
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
                    GLES30.glFramebufferTexture2D(
                        GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                        GLES30.GL_TEXTURE_2D, target, 0,
                    )
                    GLES30.glViewport(0, 0, w, h)
                    // Row 0 of the bitmap is row 0 of both textures, so nothing needs flipping.
                    program.draw(input, IDENTITY, uniforms)

                    val pixels = ByteBuffer.allocateDirect(w * h * 4)
                    GLES30.glReadPixels(
                        0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels,
                    )
                    checkGl("read tile")
                    tile.copyPixelsFromBuffer(pixels)
                    canvas.drawBitmap(tile, x.toFloat(), y.toFloat(), copy)
                    tile.recycle()
                }
            }
            GLES30.glDeleteFramebuffers(1, ids, 2)
            GLES30.glDeleteTextures(2, ids, 0)
            program.release()
        }
        source.gainmap?.let { output.gainmap = it }
        return output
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

    private companion object {
        val IDENTITY = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    }
}
