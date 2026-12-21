package com.aatorque.stats

/** A provider failure is distinct from an unknown limit or an unusable GPS fix. */
internal object PostedSpeedSignState {
    const val ASSUMED_MPH = 25

    /** A completed, recent lookup with valid position and coverage is required.
     *  A retained or confirmed real limit always takes precedence. */
    fun assumedLimit(enabled: Boolean, hasLimit: Boolean, qualifiedPosition: Boolean,
                     covered: Boolean, now: Long, missingFixMs: Long): Int? =
        ASSUMED_MPH.takeIf {
            enabled && !hasLimit && qualifiedPosition && covered &&
                missingFixMs >= 0L && now - missingFixMs in 0L..3500L
        }

    fun showWarning(hasLimit: Boolean, uncovered: Boolean, loading: Boolean, fetchFailed: Boolean): Boolean =
        !hasLimit && uncovered && !loading && fetchFailed
}
