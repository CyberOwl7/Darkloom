package app.darkloom.engine

import android.graphics.Color
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.SingleColorLut
import app.darkloom.core.HlgBrightness
import kotlin.math.roundToInt

/** [HlgBrightness] as a Media3 effect. Put it before the look, on HLG clips that Media3 tone maps with OpenGL. */
@OptIn(UnstableApi::class)
fun hlgVideoEffect(): Effect {
    val steps = IntArray(SIZE) { (HlgBrightness.apply(it / (SIZE - 1f)) * 255).roundToInt() }
    return SingleColorLut.createFromCube(
        Array(SIZE) { r -> Array(SIZE) { g -> IntArray(SIZE) { b -> Color.rgb(steps[r], steps[g], steps[b]) } } },
    )
}

private const val SIZE = 33
