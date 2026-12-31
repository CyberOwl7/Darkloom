package app.darkloom.engine

import android.content.Context
import android.opengl.Matrix
import androidx.annotation.OptIn
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import app.darkloom.core.Look
import app.darkloom.core.LookShader

/**
 * The look as a Media3 effect, for both playback and export. [look] is read on every frame, so a
 * slider can change it while a video plays. Give an export a fixed look.
 */
@OptIn(UnstableApi::class)
class LookVideoEffect(private val look: () -> Look) : GlEffect {

    constructor(look: Look) : this({ look })

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    private inner class Program(private val useHdr: Boolean) : BaseGlShaderProgram(useHdr, 1) {
        private val program = LookProgram(LookShader.Input.TEXTURE_2D)
        private val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

        override fun configure(inputWidth: Int, inputHeight: Int) = Size(inputWidth, inputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                // Media3 hands over SDR frames still encoded, and HDR frames as linear light.
                program.draw(inputTexId, identity, look().uniforms(), isLinearHdr = useHdr)
            } catch (e: IllegalStateException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            program.release()
        }
    }
}
