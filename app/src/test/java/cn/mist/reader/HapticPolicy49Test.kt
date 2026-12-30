package cn.mist.reader

import android.view.HapticFeedbackConstants
import org.junit.Assert.*
import org.junit.Test

class HapticPolicy49Test {
    @Test fun allThreeSemanticEffectsRespectTheAppSwitch() {
        for(kind in MistHaptic.values())assertNull(mistHapticConstant(false,kind))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK,mistHapticConstant(true,MistHaptic.Tap))
        assertEquals(HapticFeedbackConstants.CONFIRM,mistHapticConstant(true,MistHaptic.Confirm))
        assertEquals(HapticFeedbackConstants.REJECT,mistHapticConstant(true,MistHaptic.Warning))
    }
}
