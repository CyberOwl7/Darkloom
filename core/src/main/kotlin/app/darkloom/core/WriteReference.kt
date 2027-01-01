package app.darkloom.core

import java.io.File

/** Writes reference colours for `tools/check_shader.py`: one line for each stage, an
 * empty line, then "input expected". */
fun main(args: Array<String>) {
    val u = Look.TEST.uniforms()
    val colours = TestChart.patches +
        (0..4095).map { i -> (0xFF shl 24) or ((i shr 8) * 17 shl 16) or ((i shr 4 and 15) * 17 shl 8) or ((i and 15) * 17) }
    val hex = { c: Int -> "%06x".format(c and 0xFFFFFF) }
    File(args[0]).writeText(
        buildString {
            for (s in u.stages) {
                val values = listOf(
                    s.gainR, s.gainG, s.gainB, s.contrast, s.saturation, s.strength, s.highlights, s.shadows, s.vibrance,
                )
                appendLine((values + s.curve.toList()).joinToString(" "))
            }
            appendLine()
            for (c in colours) appendLine("${hex(c)} ${hex(LookMath.apply(c, u))}")
        },
    )
}
