package cn.mist.reader

import org.junit.Assert.*
import org.junit.Test

class PanelHandleMotion45Test {
    @Test
    fun upwardAndShortDragsCannotDismiss() {
        val policy = PanelHandleDrag45(72f)
        policy.start()
        assertEquals(0f, policy.move(-90f), .01f)
        assertEquals(45f, policy.move(45f), .01f)
        assertFalse(policy.end())
        assertEquals(0f, policy.offsetPx, .01f)
    }

    @Test
    fun onlyOneSufficientDownwardGestureCanDismiss() {
        val policy = PanelHandleDrag45(72f)
        repeat(3) {
            policy.start()
            policy.move(50f)
            assertFalse(policy.end())
        }
        policy.start()
        policy.move(40f)
        policy.move(40f)
        assertTrue(policy.end())
        assertEquals(0f, policy.offsetPx, .01f)
    }

    @Test
    fun cancellingOrReversingGestureRestoresPosition() {
        val policy = PanelHandleDrag45(72f)
        policy.start()
        policy.move(120f)
        assertFalse(policy.end(cancelled = true))
        assertEquals(0f, policy.offsetPx, .01f)
        policy.start()
        policy.move(80f)
        policy.move(-25f)
        assertFalse(policy.end())
        policy.start()
        assertEquals(0f, policy.move(Float.NaN), .01f)
        assertEquals(0f, policy.move(Float.NEGATIVE_INFINITY), .01f)
        assertFalse(policy.end())
    }
}
