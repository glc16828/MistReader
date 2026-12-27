package cn.mist.reader

import android.graphics.Bitmap
import android.graphics.Color
import coil.size.Size
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class ReaderProfileTest {
    @Test fun groupsCoverAndOddRemainder() {
        assertEquals(listOf(listOf(0),listOf(1,2),listOf(3,4),listOf(5)), readerSpreads(6,true,true))
        assertEquals(listOf(listOf(0,1),listOf(2)), readerSpreads(3,true,false))
        assertEquals(listOf(listOf(0),listOf(1)), readerSpreads(2,false,true))
        assertTrue(readerSpreads(0,true,true).isEmpty())
        assertTrue(readerUsesDouble(3,true))
        assertFalse(readerUsesDouble(3,false))
        assertTrue(readerUsesDouble(6,false))
        assertTrue(readerRtl(6))
        assertFalse(readerRtl(5))
    }
    @Test fun migrateAmbientBrightnessToSystem() {
        assertEquals(1, ReaderProfile(light = 0).normalized().light)
        assertEquals(1, ReaderProfile(light = 1).normalized().light)
        assertEquals(2, ReaderProfile(light = 2).normalized().light)
        assertEquals(1, ReaderProfile(light = -1).normalized().light)
        assertEquals(1, ReaderProfile().light)
    }
    @Test fun finalDoubleSpreadIncludesLastPageWhileResumeRemainsFirst() {
        val spread = readerSpreads(6, true, false).last()
        assertEquals(4, spread.first())
        assertEquals(5, spread.last())
    }
    @Test fun stripFooterDoesNotSupplyAnImageOffset() {
        assertEquals(2 to 140, readerStripPosition(4, 2, 140))
        assertEquals(3 to 0, readerStripPosition(4, 4, 75))
        assertEquals(0 to 0, readerStripPosition(0, 3, 100))
    }
    @Test fun sanitizeProfile() {
        val p = ReaderProfile(mode=100,manual=Float.NaN,wide=9,preload=-1,fit=9).normalized()
        assertEquals(7,p.mode)
        assertEquals(.65f,p.manual,0.001f)
        assertEquals(2,p.wide)
        assertEquals(0,p.preload)
        assertEquals(3,p.fit)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderImageTransformTest {
    @Test fun cropWhiteMarginsWithoutCroppingContent() = runBlocking {
        val b = Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        for (x in 10 until 90) for (y in 10 until 90) b.setPixel(x,y,Color.RED)
        val trimmed = ReaderImageTransform(true,false,0).transform(b,Size.ORIGINAL)
        assertEquals(80,trimmed.width)
        assertEquals(80,trimmed.height)
        assertEquals(Color.RED,trimmed.getPixel(0,0))
    }
    @Test fun rotateAndSplitWideArtwork() = runBlocking {
        val b = Bitmap.createBitmap(160,100,Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.CYAN)
        val rotated = ReaderImageTransform(false,true,0).transform(b,Size.ORIGINAL)
        assertEquals(100,rotated.width)
        assertEquals(160,rotated.height)
        val half = ReaderImageTransform(false,false,2).transform(b,Size.ORIGINAL)
        assertEquals(80,half.width)
        assertEquals(100,half.height)
    }
}
