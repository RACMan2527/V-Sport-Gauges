package com.aatorque.prefs

import com.aatorque.datastore.Display
import com.aatorque.datastore.Screen
import com.aatorque.datastore.UserPreference
import org.junit.Assert.*
import org.junit.Test

class FuelFlowUpgradeTest {
    @Test fun repairOnlyMatchingHorizontalScriptOnce() {
        val bar = Display.newBuilder().setPid("torque_ff125d,0").setUnit("G/h")
            .setEnableScript(true).setCustomScript("ROUND(a * 3.758411784,1)").setMaxValue(40).build()
        val original = UserPreference.newBuilder()
            .addScreens(Screen.newBuilder().addGauges(bar).setHorizontalGauge(bar).build())
            .addScreens(Screen.newBuilder().setHorizontalGauge(bar.toBuilder().setUnit("L/h")).build())
            .addScreens(Screen.newBuilder().setHorizontalGauge(bar.toBuilder().setEnableScript(false)).build())
            .addScreens(Screen.newBuilder().setHorizontalGauge(bar.toBuilder().setPid("torque_04,0")).build())
            .addScreens(Screen.newBuilder().setHorizontalGauge(bar.toBuilder().setCustomScript("a / 3.785")).build())
            .build()
        val fixed = FuelFlowUpgrade.corrected(original)
        val expected = bar.toBuilder().setCustomScript("ROUND(a / 3.785411784,1)").build()
        assertEquals(original.toBuilder().setScreens(0,
            original.getScreens(0).toBuilder().setHorizontalGauge(expected)).build(), fixed)
        assertSame(fixed, FuelFlowUpgrade.corrected(fixed))
    }
}
