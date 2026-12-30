package cn.mist.reader

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

/** Feedback describes deliberate user events, not composition/animation frames.
 * Tap = ordinary activation, Confirm = selection/success, Warning = destructive
 * confirmation or a user-requested operation failing. Never use these for
 * passive reading, automatic paging, scrolling, prefetch or background jobs.
 */
internal enum class MistHaptic { Tap, Confirm, Warning }

internal fun mistHapticConstant(enabled: Boolean, kind: MistHaptic): Int? {
    if (!enabled) return null
    return when (kind) {
        MistHaptic.Tap -> HapticFeedbackConstants.CLOCK_TICK
        MistHaptic.Confirm -> HapticFeedbackConstants.CONFIRM
        MistHaptic.Warning -> HapticFeedbackConstants.REJECT
    }
}

/** Use Android's standard semantic effects and no override flags. The system's
 * haptic preferences and hardware support are still respected. Reduce-motion
 * affects visual animation (independent of the app's own tactile switch).
 */
internal fun haptic(view: View, enabled: Boolean, kind: MistHaptic = MistHaptic.Tap) {
    mistHapticConstant(enabled, kind)?.let { view.performHapticFeedback(it) }
}

internal fun haptic(l: Library, kind: MistHaptic = MistHaptic.Tap) =
    haptic(l.host.window.decorView, l.touch, kind)

/** Keep optional feedback routing separate from Compose's platform LocalView:
 * real app controls use the actual view, while a feedback-only fixture can
 * observe events without replacing the window or Android Compose owner. */
internal val LocalMistHapticTarget49=staticCompositionLocalOf<View?>{null}

/** Stable callback for pointer handlers: a live setting change cannot leave a
 * long-lived gesture handler using stale enablement. No emission on recomposition.
 */
@Composable
internal fun rememberHaptic(kind: MistHaptic = MistHaptic.Tap): () -> Unit {
    val view = rememberUpdatedState(LocalMistHapticTarget49.current ?: LocalView.current)
    val enabled = rememberUpdatedState(FeedbackEnabled.current)
    val effect = rememberUpdatedState(kind)
    return remember { { haptic(view.value, enabled.value, effect.value) } }
}
