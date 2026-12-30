package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class GlassCadence49Test {
    @Test fun scrollRecordingIsBoundedWithoutTurningOffTheMaterial() {
        val cadence=GlassCaptureCadence49()
        // At 120Hz the body has 120 opportunities to draw, but most frames
        // reuse the previous display list only for the optical overlay.
        val frames=(0..119).map{(it*1000L/120L)}
        val sampled=frames.filter { cadence.shouldRecord(true,true,it,1080,2400) }
        assertEquals(0L,sampled.first())
        assertTrue(sampled.size in 20..25)
        assertTrue(sampled.zipWithNext().all { (a,b)->b-a>=40L })
        assertEquals(0,effectiveGlassQuality49(0,true))
        assertEquals(1,effectiveGlassQuality49(1,true))
    }

    @Test fun firstFrameSizeChangeAndSettlingAlwaysRefreshTheBackdrop() {
        val cadence=GlassCaptureCadence49()
        assertTrue(cadence.shouldRecord(true,false,100,100,200))
        assertFalse(cadence.shouldRecord(true,true,101,100,200))
        assertTrue(cadence.shouldRecord(true,true,102,200,100))
        assertFalse(cadence.shouldRecord(true,true,104,200,100))
        // A settled page is current even before the motion sample interval.
        assertTrue(cadence.shouldRecord(true,false,105,200,100))
        assertTrue(cadence.shouldRecord(true,false,106,200,100))
    }

    @Test fun disablingCaptureAndClockRollbackInvalidatePriorSamples() {
        val cadence=GlassCaptureCadence49()
        assertTrue(cadence.shouldRecord(true,true,200,100,300))
        assertFalse(cadence.shouldRecord(false,true,201,100,300))
        assertTrue(cadence.shouldRecord(true,true,202,100,300))
        assertTrue(cadence.shouldRecord(true,true,5,100,300))
        assertFalse(cadence.shouldRecord(true,true,6,0,300))
        assertTrue(cadence.shouldRecord(true,true,7,100,300))
        assertEquals(2,effectiveGlassQuality49(0,false))
        assertEquals(2,effectiveGlassQuality49(2,true))
    }
}
