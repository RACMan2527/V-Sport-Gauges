package com.aatorque.prefs

import com.aatorque.datastore.Display
import com.aatorque.datastore.Screen
import com.aatorque.datastore.UserPreference
import com.aatorque.stats.GaugeScaleSettings
import org.junit.Assert.*
import org.junit.Test

class Trip3DashboardLayoutTest {
    private fun display(pid: String, color: Int = 0, modifier: Boolean = false) =
        Display.newBuilder().setPid(pid).setChartColor(color).setModifierEnabled(modifier)
            .setModifierType(2).setModifierWindowSeconds(2).build()

    private val mpg = display("vs_VS_ROLLING_MPG", 123)
    private val average = display("vs_VS_TRIP3_AVG_SPEED", 456)
    private val limit = display("vs_VS_SPEED_LIMIT_DELTA", 789).toBuilder()
        .setMinValue(-20).setMaxValue(20).setWholeNumbers(true).setScaleTickCount(9)
        .setScaleLabelCount(3).setCenterZero(true).build()
    private val eff = display("vs_VS_TRIP3_MPG_DELTA", 123, true).toBuilder()
        .setMinValue(-10).setMaxValue(10).setWholeNumbers(true)
        .setCustomScript("a * 0.621371").setCenterValue(1.0)
        .setHorizontalMinValue(-9.0).setHorizontalMaxValue(9.0).build()
    private val time = display("vs_VS_TRIP3_TIME").toBuilder().setEnableScript(true)
        .setCustomScript("ROUND(a/3600,1)").build()
    private val tripMpg = display("vs_VS_TRIP3_MPG", modifier = true).toBuilder()
        .setEnableScript(true).setCustomScript("ROUND (a ,1)").build()
    private val other = Screen.newBuilder().setTitle("V-SPORT DISPLAY")
        .addGauges(display("torque_0c,0", modifier = true))
        .setHorizontalGauge(display("torque_11,0")).build()
    private val trip = Screen.newBuilder().setTitle("TRIP 3").addGauges(mpg).addGauges(average)
        .addGauges(limit).setHorizontalGauge(eff).addDisplays(time).addDisplays(tripMpg).build()
    private val original = UserPreference.newBuilder().addScreens(other).addScreens(trip)
        .setCurrentScreen(1).setPidPollingIntervalMs(50).setRefreshIntervalMs(100)
        .setSelectedFont("ev").build()

    @Test fun swapAndExportRoundTripPreservesOtherDashboardAndSettings() {
        val changed = requireNotNull(Trip3DashboardLayout.corrected(original))
        val restored = UserPreference.parseFrom(changed.toByteArray())
        val target = restored.getScreens(1)
        val round = target.getGauges(2)
        val bar = target.horizontalGauge
        assertEquals("vs_VS_TRIP3_MPG_DELTA", round.pid)
        assertEquals("EFF Δ", round.label)
        assertEquals("mpg", round.unit)
        assertEquals(-10, round.minValue)
        assertEquals(10, round.maxValue)
        assertTrue(round.centerZero)
        assertTrue(round.ticksActive)
        assertFalse(round.hasCenterValue())
        assertFalse(round.hasHorizontalMinValue())
        assertFalse(round.hasHorizontalMaxValue())
        assertFalse(round.wholeNumbers)
        assertFalse(round.enableScript)
        assertEquals("", round.customScript)
        assertEquals(eff.chartColor, round.chartColor)
        assertEquals(GaugeScaleSettings.Counts(11, 3), GaugeScaleSettings.read(round, true))
        assertEquals("vs_VS_SPEED_LIMIT_DELTA", bar.pid)
        assertEquals("LIMIT DELTA", bar.label)
        assertEquals("mph", bar.unit)
        assertEquals(-20.0, bar.horizontalMinValue, 0.0)
        assertEquals(20.0, bar.horizontalMaxValue, 0.0)
        assertTrue(bar.centerZero)
        assertTrue(bar.wholeNumbers)
        assertTrue(bar.ticksActive)
        assertFalse(bar.horizontalDailyMaxEnabled)
        assertEquals(limit.chartColor, bar.chartColor)
        assertEquals(GaugeScaleSettings.Counts(21, 5), GaugeScaleSettings.read(bar, false))
        assertTrue((target.gaugesList + target.displaysList + bar).none { it.modifierEnabled })
        assertEquals(time, target.getDisplays(0))
        assertEquals(tripMpg.toBuilder().setModifierEnabled(false).build(), target.getDisplays(1))
        assertEquals(mpg, target.getGauges(0))
        assertEquals(average, target.getGauges(1))
        assertEquals(other, restored.getScreens(0))
        assertEquals(original, restored.toBuilder().setScreens(1, trip).build())
        assertSame(changed, Trip3DashboardLayout.corrected(changed))
    }

    @Test fun findsTripByIdentityNotIndexAndAcceptsAlreadySwappedLayout() {
        val moved = original.toBuilder().clearScreens().addScreens(trip).addScreens(other).build()
        val fixed = requireNotNull(Trip3DashboardLayout.corrected(moved))
        assertEquals("vs_VS_TRIP3_MPG_DELTA", fixed.getScreens(0).getGauges(2).pid)
        assertEquals(other, fixed.getScreens(1))
        val swapped = trip.toBuilder().setGauges(2, eff).setHorizontalGauge(limit).build()
        assertEquals(fixed, Trip3DashboardLayout.corrected(moved.toBuilder().setScreens(0, swapped).build()))
    }

    @Test fun defaultsAndUnrelatedOrAmbiguousDashboardsAreNotMigrated() {
        assertNull(Trip3DashboardLayout.corrected(UserPreference.getDefaultInstance()))
        assertNull(Trip3DashboardLayout.corrected(original.toBuilder().clearScreens().addScreens(other).build()))
        assertNull(Trip3DashboardLayout.corrected(original.toBuilder().setScreens(1, trip.toBuilder().setTitle("Other")).build()))
        assertNull(Trip3DashboardLayout.corrected(original.toBuilder().setScreens(1, trip.toBuilder().setHorizontalGauge(other.horizontalGauge)).build()))
        assertNull(Trip3DashboardLayout.corrected(original.toBuilder().addScreens(trip).build()))
    }
}
