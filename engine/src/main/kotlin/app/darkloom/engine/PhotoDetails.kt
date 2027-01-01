package app.darkloom.engine

import android.os.Build
import androidx.exifinterface.media.ExifInterface
import app.darkloom.core.Shot
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Carries when and how a photo was taken from one file to another. */
object PhotoDetails {

    /**
     * A photo without such details is left without them. [to] is an upright JPEG or PNG.
     * [shot] is what a RAW photo says about itself, because Android writes that where ExifInterface does not look.
     * [missingTimeZone] may supply the zone, such as "+02:00", when the photo has only a local time.
     */
    fun copy(from: () -> InputStream?, to: File, shot: Shot? = null, missingTimeZone: (localTime: String?) -> String? = { null }) {
        try {
            val source = from()?.use(::ExifInterface) ?: return
            val target = ExifInterface(to)
            shot?.let {
                target.set(it)
                target.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, source.getAttribute(ExifInterface.TAG_DATETIME))
            }
            for (tag in TAGS) source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
            if (source.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) == null) {
                missingTimeZone(target.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                    ?.let { target.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
            }
            target.setAttribute(ExifInterface.TAG_SOFTWARE, "Darkloom")
            target.saveAttributes()
        } catch (_: IOException) {
            // The picture itself is already in the file.
        }
    }

    /** For a photo the app took itself, just now. [to] is upright. */
    fun add(to: File, shot: Shot) {
        try {
            val target = ExifInterface(to)
            target.set(shot)
            val now = ZonedDateTime.now()
            val time = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US))
            val zone = now.format(DateTimeFormatter.ofPattern("xxx", Locale.US))
            for (tag in listOf(ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED)) {
                target.setAttribute(tag, time)
            }
            for (tag in listOf(ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED)) {
                target.setAttribute(tag, zone)
            }
            target.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            target.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            target.setAttribute(ExifInterface.TAG_SOFTWARE, "Darkloom")
            target.saveAttributes()
        } catch (_: IOException) {
            // The picture itself is already in the file.
        }
    }

    private fun ExifInterface.set(shot: Shot) {
        setAttribute(ExifInterface.TAG_EXPOSURE_TIME, shot.seconds?.toString())
        setAttribute(ExifInterface.TAG_F_NUMBER, shot.aperture?.toString())
        setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, shot.iso?.toString())
        setAttribute(ExifInterface.TAG_FOCAL_LENGTH, shot.focalLength?.let { mm -> "${(mm * 1000).roundToInt()}/1000" })
    }

    // Android hides a photo's place from apps without a separate permission, so it is not listed.
    private val TAGS = listOf(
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
