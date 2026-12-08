package com.aatorque.stats

/** Only the disagreement indication is buffered, never the selected numerical limit.
 * Input distance is cumulative qualified GPS travel within the active session.
 * A different limit pair, provider change, missing match or GPS gap starts a new episode.
 */
internal class RoadDisagreementBuffer {
    data class Key(val state: String?, val stateMph: Int, val osmMph: Int)
    data class Result(val confirmed: Boolean, val distanceMetres: Double, val elapsedMs: Long)
    companion object {
        const val DISTANCE_METRES = 91.44 // 300 ft
        const val DURATION_MS = 5000L
        private const val MAX_FIX_GAP_MS = 3500L
    }
    private var key: Key? = null
    private var firstFix = -1L
    private var lastFix = -1L
    private var firstDistance = 0.0
    private var lastDistance = 0.0

    fun reset() {
        key = null; firstFix = -1L; lastFix = -1L
        firstDistance = 0.0; lastDistance = 0.0
    }

    fun observe(next: Key?, fixMs: Long, travelled: Double): Result {
        if (next == null || !travelled.isFinite() || travelled < 0 || fixMs < 0) {
            reset()
            return Result(false, 0.0, 0)
        }
        if (key != next || lastFix < 0 || fixMs - lastFix !in 1L..MAX_FIX_GAP_MS ||
            travelled < lastDistance) {
            key = next
            firstFix = fixMs
            firstDistance = travelled
        }
        lastFix = fixMs
        lastDistance = travelled
        val elapsed = fixMs - firstFix
        val distance = (travelled - firstDistance).coerceAtLeast(0.0)
        return Result(elapsed >= DURATION_MS && distance >= DISTANCE_METRES, distance, elapsed)
    }
}
