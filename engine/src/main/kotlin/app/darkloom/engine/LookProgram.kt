package app.darkloom.engine

import android.opengl.GLES11Ext
import android.opengl.GLES30
import app.darkloom.core.Curves
import app.darkloom.core.LookShader
import app.darkloom.core.LookUniforms
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The look shader compiled for one kind of input. Draws to whatever framebuffer is bound. Must be
 * created, used and released on a thread that has a current OpenGL ES 3 context.
 */
internal class LookProgram(input: LookShader.Input) {
    private val target = when (input) {
        LookShader.Input.TEXTURE_2D -> GLES30.GL_TEXTURE_2D
        LookShader.Input.EXTERNAL -> GLES11Ext.GL_TEXTURE_EXTERNAL_OES
    }
    private val program = link(LookShader.vertex, LookShader.fragment(input))
    private val position = GLES30.glGetAttribLocation(program, "aPosition")
    private val texMatrix = uniform("uTexMatrix")
    private val texture = uniform("uTexture")
    private val stages = uniform("uStages")
    private val gain = perStage("uGain")
    private val contrast = perStage("uContrast")
    private val saturation = perStage("uSaturation")
    private val strength = perStage("uStrength")
    private val highlights = perStage("uHighlights")
    private val shadows = perStage("uShadows")
    private val vibrance = perStage("uVibrance")
    private val curve = perStage("uCurve", size = Curves.STEPS)
    private val linearHdr = uniform("uLinearHdr")

    fun draw(textureId: Int, matrix: FloatArray, look: LookUniforms, isLinearHdr: Boolean = false) {
        GLES30.glUseProgram(program)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(target, textureId)
        GLES30.glUniform1i(texture, 0)
        GLES30.glUniformMatrix4fv(texMatrix, 1, false, matrix, 0)
        GLES30.glUniform1i(stages, look.stages.size)
        look.stages.forEachIndexed { i, stage ->
            GLES30.glUniform3f(gain[i], stage.gainR, stage.gainG, stage.gainB)
            GLES30.glUniform1f(contrast[i], stage.contrast)
            GLES30.glUniform1f(saturation[i], stage.saturation)
            GLES30.glUniform1f(strength[i], stage.strength)
            GLES30.glUniform1f(highlights[i], stage.highlights)
            GLES30.glUniform1f(shadows[i], stage.shadows)
            GLES30.glUniform1f(vibrance[i], stage.vibrance)
            GLES30.glUniform3fv(curve[i], Curves.STEPS, stage.curve, 0)
        }
        GLES30.glUniform1i(linearHdr, if (isLinearHdr) 1 else 0)

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glEnableVertexAttribArray(position)
        GLES30.glVertexAttribPointer(position, 2, GLES30.GL_FLOAT, false, 0, QUAD.duplicate())
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(position)
        GLES30.glBindTexture(target, 0)
        checkGl("draw look")
    }

    fun release() = GLES30.glDeleteProgram(program)

    private fun uniform(name: String) = GLES30.glGetUniformLocation(program, name)

    /**
     * Where each stage's part of an array starts, when a part is [size] items long. Every place is
     * asked for by name, because OpenGL ES does not promise that the places follow each other.
     */
    private fun perStage(name: String, size: Int = 1) =
        IntArray(LookUniforms.MAX_STAGES) { uniform("$name[${it * size}]") }

    companion object {
        private val QUAD = ByteBuffer.allocateDirect(8 * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            .apply { rewind() }

        private fun link(vertex: String, fragment: String): Int {
            val program = GLES30.glCreateProgram()
            val shaders = listOf(
                compile(GLES30.GL_VERTEX_SHADER, vertex),
                compile(GLES30.GL_FRAGMENT_SHADER, fragment),
            )
            shaders.forEach { GLES30.glAttachShader(program, it) }
            GLES30.glLinkProgram(program)
            shaders.forEach(GLES30::glDeleteShader)
            val status = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
            check(status[0] == GLES30.GL_TRUE) { GLES30.glGetProgramInfoLog(program) }
            return program
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES30.GL_TRUE) { GLES30.glGetShaderInfoLog(shader) }
            return shader
        }
    }
}

internal fun checkGl(step: String) {
    val error = GLES30.glGetError()
    check(error == GLES30.GL_NO_ERROR) { "$step: GL error 0x${error.toString(16)}" }
}
