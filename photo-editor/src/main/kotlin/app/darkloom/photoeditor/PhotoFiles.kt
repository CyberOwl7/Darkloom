package app.darkloom.photoeditor

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import app.darkloom.engine.PhotoRenderer
import app.darkloom.engine.RawPhoto
import app.darkloom.engine.RawPictures
import app.darkloom.engine.drawOnGainmap
import app.darkloom.engine.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import kotlin.math.roundToInt

/**
 * The time zone of a photo that only says its local time, found from the exact moment Android has for
 * it. Null when either is missing or they do not differ by a real time zone.
 */
internal fun timeZone(localTime: String?, takenMs: Long?): String? {
    if (localTime == null || takenMs == null) return null
    val local = try {
        LocalDateTime.parse(localTime, DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"))
    } catch (_: DateTimeParseException) {
        return null
    }
    val seconds = local.toEpochSecond(ZoneOffset.UTC) - Math.floorDiv(takenMs, 1000L)
    if (seconds % (15 * 60) != 0L || seconds !in -12 * 3600L..14 * 3600L) return null
    return DateTimeFormatter.ofPattern("xxx").format(ZoneOffset.ofTotalSeconds(seconds.toInt()))
}

/** An opened photo. [copy] is set when it was made by an earlier edit that can be changed. */
internal class OpenedPhoto(val source: Uri, val edit: Edit, val copy: Uri?, val sourceIsGone: Boolean)

/**
 * Reads photos, saves edited copies and remembers the settings behind each copy. An original is only
 * ever read. Every function here is slow, so call it in the background.
 */
internal class PhotoFiles(private val context: Context, private val remover: ObjectRemover? = null) {
    private val resolver = context.contentResolver
    private val json = Json { ignoreUnknownKeys = true }
    private val recipes = File(context.filesDir, "photo-edits").apply { mkdirs() }

    /**
     * The settings that made one saved copy. The sizes in bytes show whether either file has changed
     * since, or whether Android has given its number to another photo.
     */
    @Serializable
    private data class Recipe(val copyBytes: Long, val source: String, val sourceBytes: Long, val edit: Edit)

    fun open(photo: Uri): OpenedPhoto {
        val recipe = recipeFile(photo)?.let(::read)
        if (recipe == null || recipe.copyBytes != bytes(photo)) return OpenedPhoto(photo, Edit(), null, false)
        val source = Uri.parse(recipe.source)
        return if (bytes(source) == recipe.sourceBytes) {
            OpenedPhoto(source, recipe.edit, photo, false)
        } else {
            OpenedPhoto(photo, Edit(), null, sourceIsGone = true)
        }
    }

    private fun recipeFile(photo: Uri): AtomicFile? =
        if (photo.authority == MediaStore.AUTHORITY) AtomicFile(File(recipes, "${ContentUris.parseId(photo)}.json")) else null

    private fun read(file: AtomicFile): Recipe? = try {
        json.decodeFromString<Recipe>(file.readFully().decodeToString())
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private fun bytes(photo: Uri): Long? = try {
        resolver.openAssetFileDescriptor(photo, "r")?.use { it.length }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** The sensor's own data, or null for an ordinary photo or a kind of RAW that only Android can open. */
    fun openRaw(photo: Uri): RawPhoto? = if (isRaw(photo)) RawPhoto.open(resolver, photo) else null

    private fun isRaw(photo: Uri) = resolver.getType(photo) == "image/x-adobe-dng"

    /** Reads a photo upright, no larger than [longestSide] if given. */
    fun decode(photo: Uri, longestSide: Int? = null): Bitmap {
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, photo)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            // The look works on ordinary colour. These two hold HDR colour in a form it cannot read.
            if (info.colorSpace == ColorSpace.get(ColorSpace.Named.BT2020_HLG) ||
                info.colorSpace == ColorSpace.get(ColorSpace.Named.BT2020_PQ)
            ) {
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
            }
            val longest = maxOf(info.size.width, info.size.height)
            if (longestSide != null && longest > longestSide) {
                decoder.setTargetSize(
                    maxOf(1, info.size.width * longestSide / longest),
                    maxOf(1, info.size.height * longestSide / longest),
                )
            }
        }
        // Android leaves only RAW photos lying on their side.
        return if (isRaw(photo)) RawPictures.upright(resolver, photo, picture) else picture
    }

    /** The whole photo at full size, as a bitmap that can be drawn on. */
    fun openFull(source: Uri, edit: Edit): Bitmap {
        val photo = openRaw(source)?.develop(edit.raw) ?: decode(source)
        return if (photo.isMutable) photo else photo.copy(checkNotNull(photo.config), true).also { photo.recycle() }
    }

    /** The finished photo at full size. */
    fun render(source: Uri, edit: Edit): Bitmap {
        // Opened again for the saved photo only after the remover let go of its own.
        remover?.prepare(edit) { openFull(source, edit) }
        val photo = openFull(source, edit)
        remover?.draw(photo, edit)
        val result = PhotoRenderer().render(photo, edit.look, edit.framing)
        if (edit.marks.isNotEmpty()) {
            val placement =
                Placement(edit.framing.placement(photo.width, photo.height), photo.width, photo.height)
            // Android drops a bitmap's gain map as soon as a Canvas is made for it.
            val gainmap = result.gainmap
            MarkPainter.draw(Canvas(result), edit.marks, placement)
            result.gainmap = gainmap
            result.drawOnGainmap { canvas, colour -> MarkPainter.draw(canvas, edit.marks, placement, colour) }
        }
        photo.recycle()
        return result
    }

    /**
     * Saves the edit as a new photo, or over [copy], which must be a copy Darkloom made earlier.
     * Returns where it went, which is a new photo if Android no longer lets Darkloom change the copy.
     */
    fun save(source: Uri, edit: Edit, copy: Uri?): Uri {
        val photo = render(source, edit)
        val isPng = photo.hasAlpha()
        // Written in full before the library is touched, so a failure cannot damage an earlier copy.
        val file = File.createTempFile("save", if (isPng) ".png" else ".jpg", context.cacheDir)
        try {
            val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            file.outputStream().use {
                check(photo.compress(format, JPEG_QUALITY, it)) { "The photo could not be encoded" }
            }
            photo.recycle()
            copyDetails(source, file)
            val target = copy?.takeIf { replace(it, file) } ?: insert(file, if (isPng) "image/png" else "image/jpeg")
            val recipe = Recipe(file.length(), source.toString(), bytes(source) ?: -1, edit)
            recipeFile(target)?.writeText(json.encodeToString(recipe))
            return target
        } finally {
            file.delete()
        }
    }

    private fun replace(copy: Uri, file: File): Boolean = try {
        checkNotNull(resolver.openOutputStream(copy, "wt")).use { out -> file.inputStream().use { it.copyTo(out) } }
        true
    } catch (_: SecurityException) {
        // Darkloom was reinstalled since, so Android treats the copy as another app's photo.
        false
    } catch (_: FileNotFoundException) {
        false
    }

    private fun insert(file: File, type: String): Uri {
        val values = ContentValues().apply {
            put(MediaColumns.DISPLAY_NAME, "Darkloom_${System.currentTimeMillis()}.${file.extension}")
            put(MediaColumns.MIME_TYPE, type)
            put(MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Darkloom")
            put(MediaColumns.IS_PENDING, 1)
        }
        val target = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            checkNotNull(resolver.openOutputStream(target)).use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(target, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
        return target
    }

    /** Keeps when and how the photo was taken. A photo without such details is saved without them. */
    private fun copyDetails(source: Uri, file: File) {
        try {
            val from = resolver.openInputStream(source)?.use {
                // ExifInterface would read a whole RAW photo into memory, but Android writes its details at the start.
                ExifInterface(if (isRaw(source)) it.readNBytes(1 shl 20).inputStream() else it)
            } ?: return
            val to = ExifInterface(file)
            openRaw(source)?.shot?.let { shot ->
                // Android writes these where ExifInterface does not look for them.
                to.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, shot.seconds?.toString())
                to.setAttribute(ExifInterface.TAG_F_NUMBER, shot.aperture?.toString())
                to.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, shot.iso?.toString())
                to.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, shot.focalLength?.let { "${(it * 1000).roundToInt()}/1000" })
                to.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, from.getAttribute(ExifInterface.TAG_DATETIME))
            }
            for (tag in DETAILS) from.getAttribute(tag)?.let { to.setAttribute(tag, it) }
            // Without a time zone, Android would list a copy saved days later under today.
            if (from.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) == null) {
                timeZone(to.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL), takenMs(source))
                    ?.let { to.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
            }
            to.setAttribute(ExifInterface.TAG_SOFTWARE, "Darkloom")
            to.saveAttributes()
        } catch (_: IOException) {
            // The picture itself is already in the file.
        }
    }

    /** When Android's photo library says the photo was taken, if it knows. */
    private fun takenMs(photo: Uri): Long? =
        resolver.query(photo, arrayOf(MediaColumns.DATE_TAKEN), null, null, null)?.use { row ->
            if (row.moveToFirst() && !row.isNull(0)) row.getLong(0) else null
        }

    // An edit in progress is kept in a file because it can be too large for Android's own saved state.

    @Serializable
    private data class Draft(val photo: String, val edit: Edit)

    private val draft = AtomicFile(File(context.filesDir, "photo-draft.json"))

    fun saveDraft(photo: Uri, edit: Edit) = draft.writeText(json.encodeToString(Draft(photo.toString(), edit)))

    fun deleteDraft() = draft.delete()

    fun loadDraft(photo: Uri): Edit? = try {
        json.decodeFromString<Draft>(draft.readFully().decodeToString()).takeIf { it.photo == photo.toString() }?.edit
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    private companion object {
        const val JPEG_QUALITY = 95

        // Android hides a photo's place from apps without a separate permission, so it is not listed.
        val DETAILS = listOf(
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_LENS_MAKE,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_COPYRIGHT,
            ExifInterface.TAG_IMAGE_DESCRIPTION,
        )
    }
}
