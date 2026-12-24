package com.aatorque.stats

import kotlin.math.roundToInt

/** One audible event per excursion; invalid samples cannot arm or trigger it. */
internal class OverspeedPolicy {
    private var lastLimit: Int? = null
    private var lastAmount: Int? = null
    private var armed = true

    fun reset() {
        lastLimit = null
        lastAmount = null
        armed = true
    }

    fun observe(limit: Int?, mph: Double?, amount: Int, enabled: Boolean): Boolean {
        if (!valid(limit, mph)) return false
        val posted = requireNotNull(limit)
        val excess = amount.coerceIn(1, 20)
        val speed = requireNotNull(mph)
        if (lastLimit != posted || lastAmount != excess) {
            armed = true
            lastLimit = posted
            lastAmount = excess
        }
        if (belowPostedLimit(posted, speed)) armed = true
        if (!reachedThreshold(posted, speed, excess) || !armed) return false
        armed = false
        return enabled
    }

    companion object {
        fun valid(limit: Int?, mph: Double?): Boolean =
            limit != null && limit > 0 && mph != null && mph.isFinite() && mph >= 0

        // Shared entry/exit comparisons for the audible and visual excursion.
        fun belowPostedLimit(posted: Int, speed: Double): Boolean = speed < posted
        fun reachedThreshold(posted: Int, speed: Double, excess: Int): Boolean =
            speed >= posted + excess
    }
}

/** Independent visual state, using the same entry and exit thresholds as the tone. */
internal class OverspeedDisplayPolicy {
    private var lastLimit: Int? = null
    private var lastAmount: Int? = null
    private var showing = false

    fun reset() {
        lastLimit = null
        lastAmount = null
        showing = false
    }

    fun currentMph(limit: Int?, mph: Double?, amount: Int,
                   mode: OverspeedDisplayMode, deltaVisible: Boolean): Int? {
        if (!OverspeedPolicy.valid(limit, mph) || mode == OverspeedDisplayMode.OFF) {
            reset()
            return null
        }
        val posted = requireNotNull(limit)
        val speed = requireNotNull(mph)
        val excess = amount.coerceIn(1, 20)
        if (lastLimit != posted || lastAmount != excess) {
            showing = false
            lastLimit = posted
            lastAmount = excess
        }
        if (OverspeedPolicy.belowPostedLimit(posted, speed)) showing = false
        else if (OverspeedPolicy.reachedThreshold(posted, speed, excess)) showing = true
        // Suppressing the overlay for a visible Delta gauge does not end the excursion.
        if (mode == OverspeedDisplayMode.WITHOUT_DELTA && deltaVisible) return null
        return speed.takeIf { showing }?.roundToInt()
    }
}

internal enum class OverspeedDisplayMode(val label: String) {
    OFF("Off"), ON("On"), WITHOUT_DELTA("Only if Limit Delta is not visible");
    fun next() = values()[(ordinal + 1) % values().size]
    fun toggleEnabled() = if (this == OFF) ON else OFF
    fun toggleHideDelta() = when (this) {
        OFF -> OFF
        ON -> WITHOUT_DELTA
        WITHOUT_DELTA -> ON
    }
}

internal enum class OverspeedTone(val label: String, val firstHz: Double, val secondHz: Double) {
    ASCENDING("Ascending", 660.0, 880.0),
    DESCENDING("Descending", 880.0, 660.0),
    SOFT("Soft ascending", 440.0, 660.0);
    fun next() = values()[(ordinal + 1) % values().size]
}
