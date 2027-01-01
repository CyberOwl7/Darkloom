package app.darkloom.engine

import androidx.exifinterface.media.ExifInterface
import app.darkloom.core.Shot
import java.io.File
import java.io.IOException
import java.io.InputStream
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
                target.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, it.seconds?.toString())
                target.setAttribute(ExifInterface.TAG_F_NUMBER, it.aperture?.toString())
                target.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.iso?.toString())
                target.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, it.focalLength?.let { mm -> "${(mm * 1000).roundToInt()}/1000" })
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
