package app.darkloom.cutout

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import app.darkloom.engine.RawPictures
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Cuts the subject out of a photo, on the phone. */
internal object CutOut {
    /** Keeps a very large photo from filling the memory. */
    private const val LARGEST = 4096
    /** The size at which edges are refined. More would be slower without a visible gain. */
    private const val EDGE_SIDE = 1024

    /** The subject on a see-through background, trimmed to its size. Null if the photo has no clear subject. */
    fun make(context: Context, photo: Uri): Bitmap? {
        val picture = open(context.contentResolver, photo)
        val mask = findSubject(context, picture) ?: return null
        val box = mask.bounds() ?: return null
        val left = box.left * picture.width / mask.width
        val top = box.top * picture.height / mask.height
        val right = (box.right * picture.width + mask.width - 1) / mask.width
        val bottom = (box.bottom * picture.height + mask.height - 1) / mask.height
        val result = Bitmap.createBitmap(right - left, bottom - top, Bitmap.Config.ARGB_8888)
        val row = IntArray(result.width)
        for (y in 0 until result.height) {
            picture.getPixels(row, 0, row.size, left, top + y, row.size, 1)
            val maskY = ((top + y + 0.5f) * mask.height / picture.height - 0.5f).coerceAtLeast(0f)
            for (x in row.indices) {
                val maskX = ((left + x + 0.5f) * mask.width / picture.width - 0.5f).coerceAtLeast(0f)
                val alpha = (mask.at(maskX, maskY) * (row[x] ushr 24) + 0.5f).toInt()
                row[x] = (alpha shl 24) or (row[x] and 0xFFFFFF)
            }
            result.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return result
    }

    private fun findSubject(context: Context, picture: Bitmap): Mask? {
        val square = picture.shrink(SubjectModel.SIDE, SubjectModel.SIDE)
        val rough = SubjectModel.run(context.assets, square.pixels()).stretched() ?: return null
        val scale = minOf(1f, EDGE_SIDE.toFloat() / maxOf(picture.width, picture.height))
        val width = (picture.width * scale).toInt().coerceAtLeast(1)
        val height = (picture.height * scale).toInt().coerceAtLeast(1)
        val pixels = picture.shrink(width, height).pixels()
        val light = FloatArray(pixels.size) {
            val p = pixels[it]
            (0.299f * (p shr 16 and 255) + 0.587f * (p shr 8 and 255) + 0.114f * (p and 255)) / 255
        }
        // Just wide enough for the model's own pixels. A wider radius leaves a glow of background around the subject.
        val radius = (maxOf(width, height) / 256).coerceAtLeast(1)
        return followEdges(rough.resized(width, height), light, radius).withoutHaze().takeIf(Mask::isClear)
    }

    /** Halves each side until it is close. One large step would skip pixels, and the model then misses parts. */
    private fun Bitmap.shrink(newWidth: Int, newHeight: Int): Bitmap {
        fun step(from: Int, to: Int) = if (from >= to * 2) from / 2 else from
        var now = this
        while (now.width >= newWidth * 2 || now.height >= newHeight * 2) {
            now = Bitmap.createScaledBitmap(now, step(now.width, newWidth), step(now.height, newHeight), true)
        }
        return Bitmap.createScaledBitmap(now, newWidth, newHeight, true)
    }

    private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

    private fun open(resolver: ContentResolver, photo: Uri): Bitmap {
        if (resolver.getType(photo) == "image/x-adobe-dng") return RawPictures.open(resolver, photo, LARGEST)
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val scale = LARGEST.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1) {
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
    }

    /** Saves a new picture beside the others. PNG, because JPEG has no see-through pixels. */
    fun save(resolver: ContentResolver, picture: Bitmap): Uri {
        val time = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val details = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Darkloom_${time}_cutout.png")
            put(MediaColumns.MIME_TYPE, "image/png")
            put(MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Darkloom")
            put(MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, details)
            ?: throw IOException("No place to save the picture")
        try {
            val written = resolver.openOutputStream(uri)?.use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (written != true) throw IOException("The picture could not be written")
            resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
