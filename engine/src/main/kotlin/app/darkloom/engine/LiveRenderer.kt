package app.darkloom.engine

import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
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
    private var matchSampler: Sampler? = null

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
            val correction = match?.next(sampleNow(), MATCH_WIDTH, texture.timestamp)
            val uniforms = correction?.let { plain.withGain(it.gain) } ?: plain
            if (correction != null) moveView(correction)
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

        /**
         * Asks for a small copy of the newest frame before the look, and returns the one asked for last time, if
         * any. Waiting for it at once would hold up the live picture. The ARGB pixels have no particular direction.
         */
        fun sample(): IntArray? {
            egl.makeOffscreenCurrent()
            val ready = sampler ?: Sampler(SAMPLE_WIDTH, SAMPLE_HEIGHT).also { sampler = it }
            return ready.read(textureId, inputMatrix)
        }

        private fun moveView(to: LensMatch.Correction) {
            val size = 1 / to.zoom
            val view = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
            view[0] = size
            view[5] = size
            view[12] = (1 - size) / 2 + to.x
            view[13] = (1 - size) / 2 + to.y
            Matrix.multiplyMM(inputMatrix, 0, inputMatrix.copyOf(), 0, view, 0)
        }

        /** Waits for the copy, because a change of lens has to be hidden in its first frame. */
        private fun sampleNow(): IntArray {
            val ready = matchSampler ?: Sampler(MATCH_WIDTH, MATCH_HEIGHT, steps = 2).also { matchSampler = it }
            return ready.readNow(textureId, inputMatrix)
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

    /** With [steps], it starts from a copy twice as large for each and halves that, so that fine detail does not flicker. */
    private inner class Sampler(private val width: Int, private val height: Int, private val steps: Int = 0) {
        private val size = width * height * 4
        private val source = IntArray(1)
        private val target = IntArray(1)
        private val framebuffer = IntArray(1)
        private val buffer = IntArray(1)
        private var isAsked = false
        private val unchanged = Look.NEUTRAL.uniforms()

        init {
            GLES30.glGenTextures(1, target, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, steps + 1, GLES30.GL_RGBA8, width shl steps, height shl steps)
            for ((place, step) in listOf(source to 0, framebuffer to steps)) {
                GLES30.glGenFramebuffers(1, place, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, place[0])
                GLES30.glFramebufferTexture2D(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target[0], step,
                )
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glGenBuffers(1, buffer, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, size, null, GLES30.GL_STREAM_READ)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }

        fun read(textureId: Int, matrix: FloatArray): IntArray? {
            val last = if (isAsked) fetch() else null
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, source[0])
            GLES30.glViewport(0, 0, width shl steps, height shl steps)
            program.draw(textureId, matrix, unchanged)
            if (steps > 0) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0])
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
            }
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            isAsked = true
            // Frames for the screen go to the default framebuffer.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            checkGl("sample frame")
            return last
        }

        fun readNow(textureId: Int, matrix: FloatArray): IntArray {
            isAsked = false
            read(textureId, matrix)
            isAsked = false
            return fetch()
        }

        private fun fetch(): IntArray {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            val bytes = GLES30.glMapBufferRange(GLES30.GL_PIXEL_PACK_BUFFER, 0, size, GLES30.GL_MAP_READ_BIT) as ByteBuffer
            val pixels = IntArray(width * height) {
                Color.rgb(bytes[it * 4].toInt() and 0xFF, bytes[it * 4 + 1].toInt() and 0xFF, bytes[it * 4 + 2].toInt() and 0xFF)
            }
            GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            return pixels
        }

        fun release() {
            GLES30.glDeleteBuffers(1, buffer, 0)
            GLES30.glDeleteFramebuffers(1, source, 0)
            GLES30.glDeleteFramebuffers(1, framebuffer, 0)
            GLES30.glDeleteTextures(1, target, 0)
        }
    }

    override fun close() {
        outputs.keys.toList().forEach(::removeOutput)
        egl.makeOffscreenCurrent()
        sampler?.release()
        matchSampler?.release()
        program.release()
        egl.close()
    }

    private companion object {
        const val SAMPLE_WIDTH = 64
        const val SAMPLE_HEIGHT = 48
        const val MATCH_WIDTH = 128
        const val MATCH_HEIGHT = 96
    }
}
