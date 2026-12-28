package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class DockBehavior35Test {
    @Test fun directionalHysteresisAndJitter(){
        val policy=DockScrollPolicy(24f)
        assertFalse(policy.consume(-9f))
        assertFalse(policy.consume(1f))
        assertFalse(policy.consume(-14f))
        assertTrue(policy.consume(-11f))
        assertTrue(policy.consume(7f))
        assertTrue(policy.consume(-3f))
        assertTrue(policy.consume(20f))
        assertFalse(policy.consume(5f))
        assertFalse(policy.consume(Float.NaN))
        assertTrue(policy.consume(-27f))
        policy.reset()
        assertFalse(policy.collapsed)
    }

    @Test fun latestRealReadingOnly(){
        val demo=stories.first()
        val real=demo.copy(id="real",local=true)
        val older=demo.copy(id="older",local=true)
        assertNull(latestDockSpot(emptyList()))
        assertNull(latestDockSpot(listOf(Spot(demo,Chapter("预览"),0,4,100L))))
        val recent=Spot(real,Chapter("第三话"),2,8,11L)
        assertEquals(recent,latestDockSpot(listOf(
            Spot(older,Chapter("第一话"),0,4,10L),recent,Spot(demo,Chapter("预览"),0,4,100L))))
    }
}
