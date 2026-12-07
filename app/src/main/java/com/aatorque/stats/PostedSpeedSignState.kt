package com.aatorque.stats

/** A provider failure is distinct from an unknown limit or an unusable GPS fix. */
internal object PostedSpeedSignState {
    fun showWarning(hasLimit: Boolean, uncovered: Boolean, loading: Boolean, fetchFailed: Boolean): Boolean =
        !hasLimit && uncovered && !loading && fetchFailed
}
