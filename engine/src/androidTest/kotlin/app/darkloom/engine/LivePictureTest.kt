package app.darkloom.engine

import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.darkloom.core.Look
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** Draws a code where the camera would put its frames, and reads it from the copy that the GPU makes. */
@RunWith(AndroidJUnit4::class)
class LivePictureTest {
    @Test fun aCodeCanBeReadFromTheCopy() {
        val text = "https://example.com/table/12"
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0)
        LiveRenderer { Look.NEUTRAL }.use { renderer ->
            // Larger than the copy, so that it is also made smaller.
            val input = renderer.Input(1440, 1080)
            val canvas = input.surface.lockCanvas(null)
            canvas.drawColor(Color.GRAY)
            val size = 320f / code.width
            val paint = Paint()
            for (x in 0 until code.width) {
                for (y in 0 until code.height) {
                    paint.color = if (code[x, y]) Color.BLACK else Color.WHITE
                    canvas.drawRect(300 + x * size, 500 + y * size, 300 + (x + 1) * size, 500 + (y + 1) * size, paint)
                }
            }
            input.surface.unlockCanvasAndPost(canvas)
            val end = SystemClock.uptimeMillis() + 5_000
            while (input.texture.timestamp == 0L && SystemClock.uptimeMillis() < end) {
                SystemClock.sleep(50)
                input.drawFrame()
            }
            input.askForPicture()
            val copy = renderer.fetchPicture()
            assertNotNull(copy)
            val picture = checkNotNull(copy).inGreys()
            assertEquals(1280 to 960, picture.width to picture.height)
            val source = PlanarYUVLuminanceSource(
                picture.greys, picture.width, picture.height, 0, 0, picture.width, picture.height, false,
            )
            assertEquals(text, QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
            input.release()
        }
    }
}
