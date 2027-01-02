package app.darkloom.engine

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.util.Log
import android.view.Surface
import app.darkloom.core.LensMatch
import app.darkloom.core.Look
import app.darkloom.core.LookShader
import app.darkloom.core.LookUniforms
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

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
    private var copier: Sampler? = null
    private var matchPictures: MatchPictures? = null

    class Output(
        val surface: EGLSurface,
        val width: Int,
        val height: Int,
        val transform: (updated: FloatArray, original: FloatArray) -> Unit,
    )

    inner class Input(private val width: Int, private val height: Int) {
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

        /** Takes the newest frame and draws it to every output. Returns false if the frame is already gone. */
        fun drawFrame(): Boolean {
            egl.makeOffscreenCurrent()
            try {
                texture.updateTexImage()
            } catch (e: RuntimeException) {
                // A camera that closes can take its last frame away before it is drawn. That must not stop the app.
                Log.w("LiveRenderer", "Skipped a frame", e)
                return false
            }
            texture.getTransformMatrix(inputMatrix)
            val correction = match?.let {
                val pictures = matchPictures ?: MatchPictures().also { made -> matchPictures = made }
                pictures.take(textureId, inputMatrix)
                it.next(pictures, texture.timestamp)
            }
            val uniforms = correction?.let { LookUniforms.ofCurve(it.curve) } ?: look().uniforms()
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
            return true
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

        /** Asks for a copy of the newest frame that is large enough to read a code from. Get it with [fetchPicture]. */
        fun askForPicture() {
            egl.makeOffscreenCurrent()
            // The camera's picture lies on its side in most phones, and is turned while it is drawn.
            val isTurned = abs(inputMatrix[0]) < abs(inputMatrix[1])
            val scale = minOf(1f, PICTURE_LONG_SIDE / maxOf(width, height).toFloat())
            val long = (width * scale).toInt()
            val short = (height * scale).toInt()
            val (wide, high) = if (isTurned) short to long else long to short
            val ready = copier?.takeIf { it.width == wide && it.height == high }
                ?: Sampler(wide, high).also {
                    copier?.release()
                    copier = it
                }
            ready.ask(textureId, inputMatrix)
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

    /** A copy of a frame, just as the GPU delivers it. */
    class Copy(private val pixels: IntArray, private val width: Int, private val height: Int) {
        /** Takes a moment, so it is not for the drawing thread. Green is close enough to how bright something looks. */
        fun inGreys() = LivePicture(ByteArray(pixels.size) { (pixels[it] ushr 16).toByte() }, width, height)
    }

    /** What [Input.askForPicture] asked for. */
    fun fetchPicture(): Copy? {
        val ready = copier ?: return null
        egl.makeOffscreenCurrent()
        val pixels = IntArray(ready.width * ready.height)
        ready.fetch { it.order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(pixels) }
        return Copy(pixels, ready.width, ready.height)
    }

    private inner class Sampler(val width: Int, val height: Int) {
        private val picture = SmallPicture(width, height, levels = 1)
        private val buffer = IntArray(1)
        private var isAsked = false

        init {
            GLES30.glGenBuffers(1, buffer, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            GLES30.glBufferData(GLES30.GL_PIXEL_PACK_BUFFER, width * height * 4, null, GLES30.GL_STREAM_READ)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
        }

        fun read(textureId: Int, matrix: FloatArray): IntArray? {
            val last = if (isAsked) fetch { argb(it, width * height) } else null
            ask(textureId, matrix)
            return last
        }

        fun ask(textureId: Int, matrix: FloatArray) {
            picture.draw(textureId, matrix)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, picture.framebuffers[0])
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            isAsked = true
            // Frames for the screen go to the default framebuffer.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            checkGl("sample frame")
        }

        fun <T> fetch(read: (ByteBuffer) -> T): T {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, buffer[0])
            val bytes = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER, 0, width * height * 4, GLES30.GL_MAP_READ_BIT,
            ) as ByteBuffer
            val result = read(bytes)
            GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            return result
        }

        fun release() {
            GLES30.glDeleteBuffers(1, buffer, 0)
            picture.release()
        }
    }

    /**
     * Small copies of the last two frames. Making one costs the GPU little. Reading one back makes it wait, so
     * that is left until [LensMatch] asks, and then it cannot be put off: the jump has to be hidden in this frame.
     */
    private inner class MatchPictures : LensMatch.Pictures {
        // Starting from a larger copy and halving it keeps fine detail from flickering.
        private val copies = List(2) { SmallPicture(LensMatch.WIDTH shl FINE, LensMatch.HEIGHT shl FINE, levels = FINE + 2) }
        private val bytes = ByteBuffer.allocateDirect(LensMatch.WIDTH * LensMatch.HEIGHT * 4)
        private var newest = 0

        fun take(textureId: Int, matrix: FloatArray) {
            newest = 1 - newest
            copies[newest].draw(textureId, matrix)
        }

        override fun rough() = read(copies[newest], FINE + 1, LensMatch.ROUGH_WIDTH, LensMatch.ROUGH_HEIGHT)
        override fun now() = read(copies[newest], FINE, LensMatch.WIDTH, LensMatch.HEIGHT)
        override fun before() = read(copies[1 - newest], FINE, LensMatch.WIDTH, LensMatch.HEIGHT)

        private fun read(picture: SmallPicture, level: Int, width: Int, height: Int): IntArray {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, picture.framebuffers[level])
            bytes.clear()
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            checkGl("read small picture")
            return argb(bytes, width * height)
        }

        fun release() = copies.forEach { it.release() }
    }

    /** A small copy of a frame before the look. Each level is half the size of the one before. */
    private inner class SmallPicture(private val width: Int, private val height: Int, private val levels: Int) {
        private val target = IntArray(1)
        private val unchanged = Look.NEUTRAL.uniforms()
        val framebuffers = IntArray(levels)

        init {
            GLES30.glGenTextures(1, target, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, width, height)
            GLES30.glGenFramebuffers(levels, framebuffers, 0)
            for (level in 0 until levels) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffers[level])
                GLES30.glFramebufferTexture2D(
                    GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target[0], level,
                )
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun draw(textureId: Int, matrix: FloatArray) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffers[0])
            GLES30.glViewport(0, 0, width, height)
            program.draw(textureId, matrix, unchanged)
            if (levels > 1) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target[0])
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            }
            // Frames for the screen go to the default framebuffer.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun release() {
            GLES30.glDeleteFramebuffers(levels, framebuffers, 0)
            GLES30.glDeleteTextures(1, target, 0)
        }
    }

    override fun close() {
        outputs.keys.toList().forEach(::removeOutput)
        egl.makeOffscreenCurrent()
        sampler?.release()
        copier?.release()
        matchPictures?.release()
        program.release()
        egl.close()
    }

    private companion object {
        const val SAMPLE_WIDTH = 64
        const val SAMPLE_HEIGHT = 48
        /** Enough for a code that fills a fifth of the picture's width, and quick to search. */
        const val PICTURE_LONG_SIDE = 1280
        /** The first copy for matching is this many times twice as large as what is read from it. */
        const val FINE = 2

        /** OpenGL gives red, green, blue and alpha bytes in that order. */
        fun argb(bytes: ByteBuffer, count: Int): IntArray {
            val pixels = IntArray(count)
            bytes.order(ByteOrder.BIG_ENDIAN).asIntBuffer().get(pixels)
            for (i in pixels.indices) pixels[i] = pixels[i] ushr 8 or (0xFF shl 24)
            return pixels
        }
    }
}
