package com.aatorque.stats

/** Menu direction is intentionally independent of dashboard rotation. */
internal object QuickMenuNavigation {
    /** The displayed order and selection dispatch share this single identity list. */
    enum class MainItem(val label: String) {
        RESET("Resets"),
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
        when {
            page == "confirm" -> 1 // Destructive actions default to Cancel.
            page == "main" && returning -> mainSize - 2
            else -> 0
        }

    enum class ResetItem(val label: String) {
        TRIP("Reset TRIP 3"), RECORDS("Reset MIN/MAX"),
        PIDS("Recover PID Communication"), TORQUE("Restart Torque"), BACK("Back")
    }

    enum class SpeedItem(val label: String) {
        DISPLAY("Display Speed Limit"), FALLBACK("25 MPH Fallback"),
        SOUND("Overspeed Alert Sound"), AMOUNT("Overspeed Amount"),
        CURRENT("Current Speed"), HIDE_DELTA("Hide if Limit Delta visible"),
        TONE("Alert Tone"), VOLUME("Alert Volume"), TEST("Test Alert Sound"), BACK("Back")
    }

    fun speedItems(currentSpeedEnabled: Boolean): List<SpeedItem> =
        SpeedItem.values().filter { currentSpeedEnabled || it != SpeedItem.HIDE_DELTA }

    fun rotate(index: Int, legacyDirection: Int, count: Int): Int =
        Math.floorMod(index - legacyDirection, count)

    // Keep both timing sliders aligned with menu rotation, without changing
    // the established dashboard or APL playback direction.
    fun sliderProgress(progress: Int, legacyDirection: Int, max: Int, step: Int = 5): Int =
        (progress - legacyDirection * step).coerceIn(0, max)
}
