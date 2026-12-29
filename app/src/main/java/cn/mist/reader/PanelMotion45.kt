package cn.mist.reader

/**
 * The only drag that can dismiss a secondary panel is an explicit downward
 * gesture starting on its handle. Scrollable content never owns this policy.
 * Reset on cancellation/release, so separate swipes cannot accumulate.
 */
internal class PanelHandleDrag45(private val thresholdPx: Float) {
    init { require(thresholdPx.isFinite() && thresholdPx > 0f) }

    var offsetPx: Float = 0f
        private set

    fun start() { offsetPx = 0f }

    fun move(deltaPx: Float): Float {
        if (deltaPx.isFinite()) {
            // Bound geometry even if a broken input device reports huge deltas.
            offsetPx = (offsetPx + deltaPx).coerceIn(0f, thresholdPx * 3f)
        }
        return offsetPx
    }

    fun end(cancelled: Boolean = false): Boolean {
        val dismiss = !cancelled && offsetPx >= thresholdPx
        offsetPx = 0f
        return dismiss
    }
}
