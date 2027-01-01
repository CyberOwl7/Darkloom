package app.darkloom.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import app.darkloom.core.Dng
import app.darkloom.core.RawDeveloper
import app.darkloom.core.RawSettings
import java.io.FileInputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.util.concurrent.ConcurrentLinkedQueue

/** An open RAW photo, developed from the sensor's own data. Every function is slow, so call it in the background. */
class RawPhoto private constructor(dng: Dng) {
    private val developer = RawDeveloper(dng)
    val shot = dng.shot

    /** The light the camera believed it saw. */
    val asShot by lazy { developer.asShot }

    private var tiles: Collection<RawDeveloper.Tile> = emptyList()
    private var tilesFor: RawSettings? = null

    /** The finished picture at full size. */
    fun develop(settings: RawSettings): Bitmap {
        val colour = developer.colour(settings)
        val result = empty(1)
        developer.tiles(settings) { result.put(colour.develop(it)) }
        return result
    }

    /** A picture for [PhotoPreview]. Quick when only exposure or white balance changed since the last one. */
    fun preview(settings: RawSettings): Bitmap {
        var step = 2
        while (developer.size(step).let { maxOf(it.first, it.second) } > PREVIEW_PIXELS) step *= 2
        val slowPart = RawSettings(noise = settings.noise, sharpness = settings.sharpness)
        if (slowPart != tilesFor) {
            // Let go of the old ones first, because both together may not fit in memory.
            tiles = emptyList()
            tilesFor = null
            val made = ConcurrentLinkedQueue<RawDeveloper.Tile>()
            developer.tiles(settings, step) { made += it }
            tiles = made
            tilesFor = slowPart
        }
        val colour = developer.colour(settings)
        val result = empty(step)
        tiles.parallelStream().forEach { result.put(colour.develop(it)) }
        return result
    }

    private fun empty(step: Int): Bitmap {
        val (width, height) = developer.size(step)
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
    }

    /** Pieces never overlap, so several threads can do this at once. */
    private fun Bitmap.put(piece: RawDeveloper.Piece) =
        setPixels(piece.pixels, 0, piece.width, piece.x, piece.y, piece.width, piece.height)

    companion object {
        private const val PREVIEW_PIXELS = 2048

        /** Null if [RawPictures] must open this one, with Android's own decoder. */
        fun open(resolver: ContentResolver, uri: Uri): RawPhoto? = try {
            resolver.openFileDescriptor(uri, "r")?.use { file ->
                // Mapped, so that the phone reads only the parts in use and can drop them again.
                FileInputStream(file.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }
            }?.let(Dng::read)?.let(::RawPhoto)
        } catch (_: IOException) {
            null
        }
    }
}
