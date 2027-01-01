package com.aatorque.stats

/**
 * Display-only, distance/fuel weighted 60-second window. Six hundred completed
 * 100 ms slots plus the in-progress slot. All calls use the monotonic clock and
 * are serialized by RollingMpg's caller.
 *
 * Accepted cumulative-counter deltas replace the provisional held rate as soon
 * as the next qualified observation arrives. Reads project that last confirmed
 * rate in 100 ms steps, without writing provisional distance or fuel to either
 * the confirmed window or trip accounting. A missed display tick is elapsed
 * time, not a lost sample.
 */
internal class Mpg60Window {
    companion object {
        const val SLOT_MS = 100L
        private const val CAPACITY = 600
        private const val WINDOW_MS = CAPACITY * SLOT_MS
    }

    private val miles = DoubleArray(CAPACITY)
    private val gallons = DoubleArray(CAPACITY)
    private var next = 0
    private var count = 0
    private var totalMiles = 0.0
    private var totalGallons = 0.0
    private var partialMiles = 0.0
    private var partialGallons = 0.0
    private var bucketStart = 0L
    private var observedAt = 0L
    private var milesPerMs = 0.0
    private var gallonsPerMs = 0.0

    fun clear() {
        next = 0
        count = 0
        totalMiles = 0.0
        totalGallons = 0.0
        partialMiles = 0.0
        partialGallons = 0.0
        milesPerMs = 0.0
        gallonsPerMs = 0.0
    }

    fun seed(now: Long) {
        clear()
        bucketStart = now
        observedAt = now
    }

    private fun finishSlot() {
        if (count == CAPACITY) {
            totalMiles -= miles[next]
            totalGallons -= gallons[next]
        } else count++
        miles[next] = partialMiles
        gallons[next] = partialGallons
        totalMiles += partialMiles
        totalGallons += partialGallons
        next = (next + 1) % CAPACITY
        // Rebase running totals every revolution to bound floating-point drift.
        if (next == 0) {
            totalMiles = miles.sum()
            totalGallons = gallons.sum()
        }
        partialMiles = 0.0
        partialGallons = 0.0
        bucketStart += SLOT_MS
    }

    // Caller has already validated freshness, resets, plausibility and movement.
    fun observe(now: Long, deltaMiles: Double, deltaGallons: Double) {
        val elapsed = now - observedAt
        check(elapsed > 0)
        milesPerMs = deltaMiles / elapsed
        gallonsPerMs = deltaGallons / elapsed
        var cursor = observedAt
        while (cursor < now) {
            val end = minOf(now, bucketStart + SLOT_MS)
            val duration = end - cursor
            partialMiles += milesPerMs * duration
            partialGallons += gallonsPerMs * duration
            cursor = end
            if (cursor == bucketStart + SLOT_MS) finishSlot()
        }
        observedAt = now
    }

    fun value(now: Long): Double? {
        val heldMs = (now - observedAt) / SLOT_MS * SLOT_MS
        val cutoff = observedAt + heldMs - WINDOW_MS
        var recentMiles = totalMiles + partialMiles + milesPerMs * heldMs
        var recentGallons = totalGallons + partialGallons + gallonsPerMs * heldMs

        // The ring already contains at most 60 s of completed actual slots.
        // Remove the oldest slots that have aged out during the held interval,
        // prorating only a fractional boundary slot for irregular timestamps.
        val oldest = (next + CAPACITY - count) % CAPACITY
        var start = bucketStart - count * SLOT_MS
        for (i in 0 until count) {
            if (cutoff <= start) break
            val fraction = minOf(cutoff - start, SLOT_MS).toDouble() / SLOT_MS
            val index = (oldest + i) % CAPACITY
            recentMiles -= miles[index] * fraction
            recentGallons -= gallons[index] * fraction
            start += SLOT_MS
        }
        // RollingMpg's freshness gate limits projection to ten seconds, so
        // the cutoff cannot extend into the current partial slot or projection.
        // Subtracting nearly equal floating-point totals can leave a phantom
        // positive fuel value (or a negative distance). Re-sum retained
        // nonnegative contributions when cancellation is significant.
        if (recentGallons <= 1e-12 || recentMiles <= 1e-12) {
            recentMiles = partialMiles + milesPerMs * heldMs
            recentGallons = partialGallons + gallonsPerMs * heldMs
            start = bucketStart - count * SLOT_MS
            for (i in 0 until count) {
                val fraction = (start + SLOT_MS - cutoff).coerceIn(0L, SLOT_MS).toDouble() / SLOT_MS
                val index = (oldest + i) % CAPACITY
                recentMiles += miles[index] * fraction
                recentGallons += gallons[index] * fraction
                start += SLOT_MS
            }
        }
        if (recentGallons <= 0.0 || recentMiles < 0.0) return null
        return (recentMiles / recentGallons).takeIf { it.isFinite() }
    }
}
