package app.darkloom.cutout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs the real model. Needs no permission: an app may read what it saved itself. */
@RunWith(AndroidJUnit4::class)
class CutOutTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun cutsAPlainShapeOutOfItsBackground() {
        val picture = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            drawColor(Color.rgb(180, 200, 210))
            drawCircle(600f, 450f, 220f, Paint().apply { color = Color.rgb(200, 40, 30) })
        }
        val photo = CutOut.save(context.contentResolver, picture)
        try {
            val cut = CutOut.make(context, photo)
            assertNotNull("No subject found", cut)
            cut!!
            assertTrue("${cut.width} x ${cut.height}", cut.width in 420..560 && cut.height in 420..560)
            assertTrue(Color.alpha(cut.getPixel(cut.width / 2, cut.height / 2)) > 240)
            assertTrue(Color.alpha(cut.getPixel(2, 2)) < 20)
            assertEquals(200f, Color.red(cut.getPixel(cut.width / 2, cut.height / 2)).toFloat(), 3f)
        } finally {
            context.contentResolver.delete(photo, null, null)
        }
    }
}
