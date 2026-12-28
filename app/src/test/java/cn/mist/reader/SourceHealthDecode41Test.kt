package cn.mist.reader

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SourceHealthDecode41Test {
    @Test fun decodeSyntheticBitmapNotHeaderOnly() {
        val bitmap=Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888)
        val bytes=ByteArrayOutputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.PNG,100,out);out.toByteArray() }
        bitmap.recycle()
        decodeHealthProbeImage(bytes)
        assertThrows(Exception::class.java){ decodeHealthProbeImage(bytes.copyOf(8)) }
    }
}
