package app.darkloom.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore.MediaColumns
import app.darkloom.core.missingTurn

/** Android's own decoder for RAW photos, with the turn it leaves out. */
object RawPictures {
    /** Opens a RAW photo upright, with its longest side at most [longestSide] pixels. */
    fun open(resolver: ContentResolver, uri: Uri, longestSide: Int): Bitmap {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = longestSide.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1) {
                decoder.setTargetSize(
                    (info.size.width * scale).toInt().coerceAtLeast(1),
                    (info.size.height * scale).toInt().coerceAtLeast(1),
                )
            }
        }
        return upright(resolver, uri, picture)
    }

    /** Turns a [picture] that Android opened from the RAW photo at [uri]. */
    fun upright(resolver: ContentResolver, uri: Uri, picture: Bitmap): Bitmap {
        val columns = arrayOf(MediaColumns.ORIENTATION, MediaColumns.WIDTH, MediaColumns.HEIGHT)
        val turn = resolver.query(uri, columns, null, null, null)?.use {
            if (!it.moveToFirst()) return@use 0
            missingTurn(it.getInt(0), stored = it.getInt(1) to it.getInt(2), opened = picture.width to picture.height)
        } ?: 0
        if (turn == 0) return picture
        val matrix = Matrix().apply { postRotate(turn.toFloat()) }
        return Bitmap.createBitmap(picture, 0, 0, picture.width, picture.height, matrix, true)
    }
}
