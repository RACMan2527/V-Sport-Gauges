package com.aatorque.prefs

import com.aatorque.datastore.Display
import com.aatorque.datastore.UserPreference
import com.aatorque.stats.VirtualPid

/** Owner-specific 3.47.2 dashboard change. No defaults or other screens change. */
internal object Trip3DashboardLayout {
    private val mpg = VirtualPid.PREFIX + VirtualPid.ROLLING_MPG
    private val average = VirtualPid.PREFIX + "VS_TRIP3_AVG_SPEED"
    private val efficiency = VirtualPid.PREFIX + VirtualPid.TRIP3_MPG_DELTA
    private val limit = VirtualPid.PREFIX + VirtualPid.SPEED_LIMIT_DELTA

    private fun withoutModifier(display: Display): Display =
        if (display.modifierEnabled) display.toBuilder().setModifierEnabled(false).build()
        else display

    /** Null means the owner's dashboard is not present (e.g. before restore).
     * Accept either arrangement so a retry or an already swapped layout is safe. */
    fun corrected(data: UserPreference): UserPreference? {
        val matches = data.screensList.withIndex().filter { (_, screen) ->
            screen.title == "TRIP 3" && screen.gaugesCount == 3 && screen.hasHorizontalGauge() &&
                screen.getGauges(0).pid == mpg && screen.getGauges(1).pid == average &&
                setOf(screen.getGauges(2).pid, screen.horizontalGauge.pid) == setOf(efficiency, limit)
        }
        val (index, screen) = matches.singleOrNull() ?: return null
        val third = screen.getGauges(2)
        val bar = screen.horizontalGauge
        val effSource = if (third.pid == efficiency) third else bar
        val limitSource = if (third.pid == limit) third else bar
        val effRound = effSource.toBuilder()
            .setDisabled(false).setShowLabel(true).setLabel("EFF Δ").setUnit("mpg")
            .setMinValue(-10).setMaxValue(10).clearHorizontalMinValue().clearHorizontalMaxValue()
            .clearCenterValue().setCenterZero(true).setTicksActive(true)
            .setScaleTickCount(11).setScaleLabelCount(3)
            .setWholeNumbers(false).setEnableScript(false).clearCustomScript()
            .setModifierEnabled(false).build()
        val limitBar = limitSource.toBuilder()
            .setDisabled(false).setShowLabel(true).setLabel("LIMIT DELTA").setUnit("mph")
            .setMinValue(-20).setMaxValue(20).setHorizontalMinValue(-20.0).setHorizontalMaxValue(20.0)
            .clearCenterValue().setCenterZero(true).setTicksActive(true)
            .setScaleTickCount(21).setScaleLabelCount(5)
            .setWholeNumbers(true).setEnableScript(false).clearCustomScript()
            .setHorizontalDailyMaxEnabled(false).setModifierEnabled(false).build()
        val updated = screen.toBuilder()
            .setGauges(0, withoutModifier(screen.getGauges(0)))
            .setGauges(1, withoutModifier(screen.getGauges(1)))
            .setGauges(2, effRound).setHorizontalGauge(limitBar)
        screen.displaysList.forEachIndexed { i, display ->
            updated.setDisplays(i, withoutModifier(display))
        }
        val fixed = updated.build()
        return if (fixed == screen) data else data.toBuilder().setScreens(index, fixed).build()
    }
}
