package cn.mist.reader

import org.junit.Test
import org.junit.Assert.*

class CoverPalette42Test {
    @Test fun neutralCoverUsesStableFallback() {
        assertEquals(7,PaletteDefault)
        assertNull(sampledCoverTone(intArrayOf(0xffffffff.toInt(),0xff101010.toInt(),0xffcccccc.toInt())))
    }
    @Test fun migrationRetainsOldPresetAsCustomAndHexIsBounded() {
        assertEquals(PaletteDefault,paletteSelection(7).first)
        assertEquals(PaletteCover,paletteSelection(8).first)
        assertEquals(PaletteDefault,paletteSelection(9).first)
        assertEquals(PaletteCustom to 0xff925621.toInt(),paletteSelection(4))
        assertEquals(PaletteCustom to 0xff123456.toInt(),paletteSelection(PaletteCustom,0x00123456))
        assertEquals(0xff123abc.toInt(),parseCustomAccent("#123ABC"))
        assertNull(parseCustomAccent("123"))
        assertNull(parseCustomAccent("12345678"))
        assertNull(parseCustomAccent("ZZZZZZ"))
    }
    @Test fun customArbitraryColorsStayReadable(){
        listOf(0xff000000,0xffffffff,0xff00ff00,0xffff0000,0xff0000ff,0xff787878).forEach{c->
            for(dark in listOf(false,true)){
                val accent=accessibleAccent(c.toInt(),dark)
                assertTrue(contrastRatio(accent,if(dark)0xff303030.toInt() else 0xfff8f8f8.toInt())>=4.5)
            }
        }
    }
    @Test fun whiteGuttersDoNotDrownBlueCover() {
        val pixels=IntArray(256){i->if(i<192)0xffffffff.toInt() else 0xff1f80bd.toInt()}
        val tone=requireNotNull(sampledCoverTone(pixels))
        assertTrue(tone.hue in 190f..220f)
    }
    @Test fun coverLabelsAndOnPrimaryContrastAcrossHues() {
        for(hue in 0..350 step 10)for(saturation in listOf(.2f,.55f,1f))for(dark in listOf(false,true)){
            val a=coverAccent(CoverTone(hue.toFloat(),saturation),dark)
            assertTrue(contrastRatio(a,if(dark)0xff303030.toInt() else 0xfff8f8f8.toInt())>=4.5)
            assertTrue(contrastRatio(a,if(dark)0xff1b1b1b.toInt() else 0xffffffff.toInt())>=4.5)
        }
    }
}
