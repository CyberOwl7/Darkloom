package app.darkloom.core

import java.io.File

/** Writes reference colours for `tools/check_shader.py`: the uniforms, then "input expected". */
fun main(args: Array<String>) {
    val u = Look.TEST.uniforms()
    val colours = TestChart.patches +
        (0..4095).map { i -> (0xFF shl 24) or ((i shr 8) * 17 shl 16) or ((i shr 4 and 15) * 17 shl 8) or ((i and 15) * 17) }
    val hex = { c: Int -> "%06x".format(c and 0xFFFFFF) }
    File(args[0]).writeText(
        buildString {
            appendLine("${u.gainR} ${u.gainG} ${u.gainB} ${u.contrast} ${u.saturation} ${u.strength}")
            for (c in colours) appendLine("${hex(c)} ${hex(LookMath.apply(c, u))}")
        },
    )
}
