package app.darkloom.core

/** Builds the GLSL for each kind of input from one shared body, so the look cannot drift. */
object LookShader {

    enum class Input {
        /** An ordinary texture: a photo tile, or a frame handed over by Media3. */
        TEXTURE_2D,

        /** A camera frame, which Android exposes through an external texture. */
        EXTERNAL,
    }

    val vertex: String by lazy { read("look.vert") }

    fun fragment(input: Input): String {
        val header = when (input) {
            Input.TEXTURE_2D -> "#version 300 es\n#define SOURCE sampler2D\n"
            Input.EXTERNAL ->
                "#version 300 es\n#extension GL_OES_EGL_image_external_essl3 : require\n" +
                    "#define SOURCE samplerExternalOES\n"
        }
        return header + read("look.glsl")
    }

    private fun read(name: String): String =
        checkNotNull(LookShader::class.java.getResourceAsStream("/shaders/$name")) {
            "Missing shader $name"
        }.bufferedReader().use { it.readText() }
}
