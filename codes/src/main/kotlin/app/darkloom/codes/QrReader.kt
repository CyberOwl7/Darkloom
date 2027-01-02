package app.darkloom.codes

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Finds a QR code in a grey picture, whichever way up. ZXing is plain Java, so it needs no Google Play services, and a
 * code that is made to attack its reader cannot reach the phone's memory. Use it on one thread at a time.
 */
internal class QrReader {
    private val zxing = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
                // White codes on a dark ground.
                DecodeHintType.ALSO_INVERTED to true,
            ),
        )
    }

    fun read(greys: ByteArray, width: Int, height: Int): String? = try {
        val picture = PlanarYUVLuminanceSource(greys, width, height, 0, 0, width, height, false)
        zxing.decodeWithState(BinaryBitmap(HybridBinarizer(picture))).text?.takeIf { it.isNotBlank() }
    } catch (_: NotFoundException) {
        null
    } finally {
        zxing.reset()
    }
}
