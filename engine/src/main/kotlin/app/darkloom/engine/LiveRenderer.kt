package app.darkloom.engine

import android.graphics.SurfaceTexture
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.view.Surface
import app.darkloom.core.Look
import app.darkloom.core.LookShader

/**
 * Draws live frames through the look, from input surfaces to any number of output surfaces. It
 * knows nothing about CameraX, so tests can feed it a known picture. Use it on one thread only.
 */
internal class LiveRenderer(private val look: () -> Look) : AutoCloseable {
    private val egl = EglSession()
    private val program = LookProgram(LookShader.Input.EXTERNAL)
    private val outputs = mutableMapOf<Any, Output>()
    private val inputMatrix = FloatArray(16)
    private val outputMatrix = FloatArray(16)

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
            val uniforms = look().uniforms()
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

    override fun close() {
        outputs.keys.toList().forEach(::removeOutput)
        egl.makeOffscreenCurrent()
        program.release()
        egl.close()
    }
}
