package cn.mist.reader

/**
 * The live scene stays a GPU display list, never a bitmap or a screenshot.
 * During a scroll we refresh the sampled list at most every 40ms (25Hz)
 * while any intervening frames still draw the real body directly. Stationary
 * changes, entering a new scene and size changes must record immediately.
 * This controller is draw-thread local, not Compose state/a running timer.
 */
internal class GlassCaptureCadence49(private val minimumMotionIntervalMs: Long = 40L) {
    init { require(minimumMotionIntervalMs > 0L) }

    private var lastRecord: Long? = null
    private var width = 0
    private var height = 0
    private var lastMotion = false

    fun shouldRecord(available: Boolean, moving: Boolean, now: Long, width: Int, height: Int): Boolean {
        if (!available || width <= 0 || height <= 0) {
            lastRecord = null
            this.width = 0
            this.height = 0
            lastMotion = false
            return false
        }
        val changedSize = this.width != width || this.height != height
        val stoppedMoving = lastMotion && !moving
        val last = lastRecord
        val record = last == null || changedSize || stoppedMoving || !moving ||
            now < last || (now - last >= minimumMotionIntervalMs)
        this.width = width
        this.height = height
        lastMotion = moving
        if (record) lastRecord = now
        return record
    }
}

/** Motion changes sampling frequency only. User-selected material quality and
 * actual scene availability are the only reasons to choose a static material. */
internal fun effectiveGlassQuality49(quality: Int, capture: Boolean): Int =
    if (capture) quality.coerceIn(0, 2) else 2
