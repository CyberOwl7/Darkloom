package app.darkloom.engine

import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.view.Surface
import app.darkloom.core.LensMatch
import app.darkloom.core.Look
import app.darkloom.core.LookShader
import java.nio.ByteBuffer

/**
 * Draws live frames through the look, from input surfaces to any number of output surfaces. It
 * knows nothing about CameraX, so tests can feed it a known picture. Use it on one thread only. [match]
 * evens out the light of each frame before the look.
 */
internal class LiveRenderer(private val match: LensMatch? = null, private val look: () -> Look) : AutoCloseable {
    private val egl = EglSession()
    private val program = LookProgram(LookShader.Input.EXTERNAL)
    private val outputs = mutableMapOf<Any, Output>()
    private val inputMatrix = FloatArray(16)
    private val outputMatrix = FloatArray(16)
    private var sampler: Sampler? = null

    class Output(
        val surface: EGLSurface,
        val width: Int,
        val height: Int,
        val transform: (updated: FloatArray, original: FloatArray) -> Unit,
    )

    inner class Input(width: Int, height: Int) {
        private val textureId: Int
        val texture: SurfaceTexture
        val surface: Surface

        init {
            egl.makeOffscreenCurrent()
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            textureId = ids[0]
            val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
            GLES30.glBindTexture(target, textureId)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(target, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            texture = SurfaceTexture(textureId).apply { setDefaultBufferSize(width, height) }
            surface = Surface(texture)
        }

        /** Takes the newest frame and draws it to every output. */
        fun drawFrame() {
            egl.makeOffscreenCurrent()
            texture.updateTexImage()
            texture.getTransformMatrix(inputMatrix)
            val plain = look().uniforms()
            val uniforms = match?.let { plain.withGain(it.gainFor(sample(), texture.timestamp)) } ?: plain
            val lost = mutableListOf<Any>()
            for ((key, output) in outputs) {
                output.transform(outputMatrix, inputMatrix)
                egl.makeCurrent(output.surface)
                GLES30.glViewport(0, 0, output.width, output.height)
                program.draw(textureId, outputMatrix, uniforms)
                if (!egl.swap(output.surface, texture.timestamp)) lost += key
            }
            lost.forEach(::removeOutput)
        }

        /** A small copy of the newest frame before the look, as ARGB pixels in no particular direction. */
        fun sample(): IntArray {
            egl.makeOffscreenCurrent()
            val ready = sampler ?: Sampler().also { sampler = it }
            return ready.read(textureId, inputMatrix)
        }

        fun release() {
            texture.setOnFrameAvailableListener(null)
            surface.release()
            texture.release()
            egl.makeOffscreenCurrent()
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
        }
    }

    fun addOutput(
        key: Any,
        surface: Surface,
        width: Int,
        height: Int,
        transform: (updated: FloatArray, original: FloatArray) -> Unit = { updated, original ->
            original.copyInto(updated)
        },
    ) {
        removeOutput(key)
        outputs[key] = Output(egl.windowSurface(surface), width, height, transform)
    }

    fun removeOutput(key: Any) {
        outputs.remove(key)?.let { egl.destroy(it.surface) }
    }

    private inner class Sampler {
        private val target = IntArray(1)
        private val framebuffer = IntArray(1)
        private val bytes = ByteBuffer.allocateDirect(SAMPLE_WIDTH * SAMPLE_HEIGHT * 4)
        private val unchanged = Look.NEUTRAL.uniforms()

        init {
            GLES30.glGenTextures(1, target, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, SAMPLE_WIDTH, SAMPLE_HEIGHT)
            GLES30.glGenFramebuffers(1, framebuffer, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target[0], 0,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun read(textureId: Int, matrix: FloatArray): IntArray {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
            GLES30.glViewport(0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT)
            program.draw(textureId, matrix, unchanged)
            bytes.clear()
            GLES30.glReadPixels(
                0, 0, SAMPLE_WIDTH, SAMPLE_HEIGHT, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes,
            )
            // Frames for the screen go to the default framebuffer.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            checkGl("sample frame")
            return IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT) {
                Color.rgb(bytes[it * 4].toInt() and 0xFF, bytes[it * 4 + 1].toInt() and 0xFF, bytes[it * 4 + 2].toInt() and 0xFF)
            }
        }

        fun release() {
            GLES30.glDeleteFramebuffers(1, framebuffer, 0)
            GLES30.glDeleteTextures(1, target, 0)
        }
    }

    override fun close() {
        outputs.keys.toList().forEach(::removeOutput)
        egl.makeOffscreenCurrent()
        sampler?.release()
        program.release()
        egl.close()
    }

    private companion object {
        const val SAMPLE_WIDTH = 64
        const val SAMPLE_HEIGHT = 48
    }
}
