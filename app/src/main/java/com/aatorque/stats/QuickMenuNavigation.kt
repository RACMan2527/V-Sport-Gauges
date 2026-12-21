package com.aatorque.stats

/** Menu direction is intentionally independent of dashboard rotation. */
internal object QuickMenuNavigation {
    /** The displayed order and selection dispatch share this single identity list. */
    enum class MainItem(val label: String) {
        RESET("Reset Records"),
        FUEL_SUMMARY("Fuel Summary Preview"),
        APL("APL"),
        SPEED_LIMIT("Speed Limit"),
        SIZES("Gauge Sizes"),
        TIMING("Polling & Refresh"),
        BATTERY("Battery Stats"),
        DIAGNOSTICS("Live Diagnostics"),
        CLOSE("Close Menu"),
        VERSION("Version")
    }

    fun initialIndex(page: String, returning: Boolean, mainSize: Int): Int =
        if (page == "main" && returning) mainSize - 2 else 0

    fun rotate(index: Int, legacyDirection: Int, count: Int): Int =
        Math.floorMod(index - legacyDirection, count)

    // Keep both timing sliders aligned with menu rotation, without changing
    // the established dashboard or APL playback direction.
    fun sliderProgress(progress: Int, legacyDirection: Int, max: Int): Int =
        (progress - legacyDirection * 5).coerceIn(0, max)
}
