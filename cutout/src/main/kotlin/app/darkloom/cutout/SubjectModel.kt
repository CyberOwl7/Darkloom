package app.darkloom.cutout

import android.content.res.AssetManager
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel

/** The model in assets. Everything that depends on which model it is stays in this file. */
internal object SubjectModel {
    private const val FILE = "subject.tflite"

    /** The model sees a square of this many pixels, whatever shape the photo has. */
    const val SIDE = 320
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)

    /** [pixels] are ARGB, [SIDE] by [SIDE]. Runs on the processor, where every phone gives the same result. */
    fun run(assets: AssetManager, pixels: IntArray): Mask {
        val options = CompiledModel.Options(Accelerator.CPU)
        return CompiledModel.create(assets, FILE, options).use { model ->
            val input = model.createInputBuffers()
            val output = model.createOutputBuffers()
            try {
                input[0].writeFloat(toInput(pixels))
                model.run(input, output)
                Mask(SIDE, SIDE, output[0].readFloat())
            } finally {
                (input + output).forEach { it.close() }
            }
        }
    }

    /** All red values, then green, then blue, scaled the way the model was trained. */
    fun toInput(pixels: IntArray): FloatArray {
        val brightest = pixels.maxOf { maxOf(it shr 16 and 255, it shr 8 and 255, it and 255) }.coerceAtLeast(1)
        val input = FloatArray(pixels.size * 3)
        for (channel in 0..2) {
            val shift = 16 - channel * 8
            for (i in pixels.indices) {
                val value = (pixels[i] shr shift and 255).toFloat() / brightest
                input[channel * pixels.size + i] = (value - MEAN[channel]) / DEVIATION[channel]
            }
        }
        return input
    }
}
