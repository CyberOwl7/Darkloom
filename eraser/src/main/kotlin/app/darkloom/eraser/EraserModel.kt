package app.darkloom.eraser

import android.content.res.AssetManager
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel

/** The model in assets, which makes up what was behind something. Nothing outside this file depends on which it is. */
object EraserModel {
    private const val FILE = "eraser.tflite"

    /** The model sees a square of this many pixels. */
    const val SIDE = 512

    /** [picture] is ARGB. Returns it with everything in [hole] made up. Takes seconds on the processor. */
    fun fill(assets: AssetManager, picture: IntArray, hole: BooleanArray): IntArray {
        val size = SIDE * SIDE
        require(picture.size == size && hole.size == size)
        val colours = FloatArray(3 * size)
        for (i in 0 until size) for (c in 0..2) colours[c * size + i] = (picture[i] shr (16 - 8 * c) and 255) / 255f
        val mask = FloatArray(size) { if (hole[it]) 1f else 0f }
        val made = CompiledModel.create(assets, FILE, CompiledModel.Options(Accelerator.CPU)).use { model ->
            val input = model.createInputBuffers()
            val output = model.createOutputBuffers()
            try {
                input[0].writeFloat(colours)
                input[1].writeFloat(mask)
                model.run(input, output)
                output[0].readFloat()
            } finally {
                (input + output).forEach { it.close() }
            }
        }
        return IntArray(size) { i ->
            if (!hole[i]) picture[i] else {
                fun colour(c: Int) = (made[c * size + i] + 0.5f).toInt().coerceIn(0, 255)
                (0xFF shl 24) or (colour(0) shl 16) or (colour(1) shl 8) or colour(2)
            }
        }
    }
}
