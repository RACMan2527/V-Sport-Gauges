package com.aatorque.stats

import kotlin.math.roundToInt

/** An excursion is independent of changes to the posted limit or allowance.
 * Only a valid speed below the effective limit clears an active excursion. */
private class OverspeedExcursion {
    var active = false
        private set

    fun reset() { active = false }

    /** Returns true only on entry. The caller has already qualified both inputs. */
    fun observe(posted: Int, speed: Double, amount: Int): Boolean {
        val wasActive = active
        if (speed < posted) active = false
        // Enter when the same whole-MPH value shown on the sign reaches the
        // allowance. Keep exit based on actual speed below the posted limit.
        else if (speed.roundToInt().toLong() >= posted.toLong() + amount.coerceIn(1, 20)) active = true
        return active && !wasActive
    }
}

/** One audible event per excursion; invalid samples cannot arm or trigger it. */
internal class OverspeedPolicy {
    private val excursion = OverspeedExcursion()

    fun reset() = excursion.reset()

    fun observe(limit: Int?, mph: Double?, amount: Int, enabled: Boolean): Boolean {
        if (!valid(limit, mph)) return false
        val entered = excursion.observe(requireNotNull(limit), requireNotNull(mph), amount)
        return entered && enabled
    }

    companion object {
        fun valid(limit: Int?, mph: Double?): Boolean =
            limit != null && limit > 0 && mph != null && mph.isFinite() && mph >= 0
    }
}

/** Independent display preference with the identical excursion state machine. */
internal class OverspeedDisplayPolicy {
    private val excursion = OverspeedExcursion()
    private var lastSession: Long? = null

    fun reset() {
        excursion.reset()
        lastSession = null
    }

    fun currentMph(limit: Int?, mph: Double?, amount: Int,
                   mode: OverspeedDisplayMode, deltaVisible: Boolean,
                   session: Long = 0L): Int? {
        if (lastSession != session) {
            excursion.reset()
            lastSession = session
        }
        if (mode == OverspeedDisplayMode.OFF) {
            reset()
            return null
        }
        // A retained/unknown fix may occur during limit confirmation. Hide an
        // unavailable speed, but do not treat missing evidence as deceleration.
        if (!OverspeedPolicy.valid(limit, mph)) return null
        val speed = requireNotNull(mph)
        excursion.observe(requireNotNull(limit), speed, amount)
        // Suppressing the overlay for a visible Delta gauge does not end the excursion.
        if (mode == OverspeedDisplayMode.WITHOUT_DELTA && deltaVisible) return null
        return speed.takeIf { excursion.active }?.roundToInt()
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
