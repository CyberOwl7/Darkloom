package app.darkloom.engine

import android.graphics.Bitmap
import app.darkloom.core.Look

/**
 * Applies looks to a screen-sized photo quickly enough to follow a slider, by keeping the GPU ready
 * between calls. Create, use and close it on one background thread. Save with [PhotoRenderer].
 */
class PhotoPreview : AutoCloseable {
    private val pass = LookPass()
    private var loaded: Bitmap? = null

    /** [source] must be ARGB_8888, at most 2048 pixels on each side, and not change between calls. */
    fun render(source: Bitmap, look: Look): Bitmap {
        if (loaded !== source) {
            pass.load(source)
            loaded = source
        }
        val uniforms = look.uniforms()
        val colorSpace = checkNotNull(source.colorSpace) { "The photo has no colour space" }
        val output = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888, true, colorSpace)
        pass.draw(uniforms, output)
        output.setHasAlpha(source.hasAlpha())
        output.gainmap = source.gainmap?.let { if (uniforms.colourKept == 1f) it else it.redraw(uniforms.colourKept) }
        return output
    }

    override fun close() = pass.close()
}
