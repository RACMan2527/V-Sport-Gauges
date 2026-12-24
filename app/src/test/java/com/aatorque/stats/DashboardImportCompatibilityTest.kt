package com.aatorque.stats

import com.aatorque.datastore.Display
import com.aatorque.datastore.Screen
import com.aatorque.datastore.UserPreference
import com.aatorque.prefs.DashboardImportCompatibility
import org.junit.Assert.*
import org.junit.Test

class DashboardImportCompatibilityTest {
    @Test fun legacyImportNormalizesAllDashboardPositionsWithoutChangingOtherFields() {
        val smooth = Display.newBuilder().setPid("vs_VS_ROLLING_MPG").setModifierType(3)
            .setModifierEnabled(true).setModifierWindowSeconds(5).setMinValue(0).setMaxValue(99).build()
        val disabled = smooth.toBuilder().setModifierEnabled(false).setModifierWindowSeconds(0).build()
        val trend = smooth.toBuilder().setModifierType(1).build()
        val old = UserPreference.newBuilder().addScreens(Screen.newBuilder()
            .addGauges(smooth).addDisplays(disabled).addDisplays(trend).setHorizontalGauge(smooth))
            .setHorizontalBarDisplay(smooth).setPidPollingIntervalMs(125).build()
        val result = DashboardImportCompatibility.normalize(UserPreference.parseFrom(old.toByteArray()))
        val expected = smooth.toBuilder().setModifierType(2).build()
        assertEquals(expected, result.getScreens(0).getGauges(0))
        assertEquals(disabled.toBuilder().setModifierType(2).setModifierWindowSeconds(2).build(), result.getScreens(0).getDisplays(0))
        assertEquals(trend, result.getScreens(0).getDisplays(1))
        assertEquals(expected, result.getScreens(0).horizontalGauge)
        assertEquals(expected, result.horizontalBarDisplay)
        assertEquals(125, result.pidPollingIntervalMs)
        assertEquals(result, DashboardImportCompatibility.normalize(result))
    }
}
