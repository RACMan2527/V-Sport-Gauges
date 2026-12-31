package com.aatorque.prefs

import com.aatorque.datastore.*
import org.junit.Assert.*
import org.junit.Test

class ThrottleDashboardUpgradeTest {
    @Test fun changesOnlyFirstHorizontalGaugeAndIsIdempotent() {
        val bar=Display.newBuilder().setPid("vs_VS_AFR_CALCULATED").setLabel("AFRc")
            .setMinValue(8).setMaxValue(22).setCenterValue(14.7).setEnableScript(true)
            .setCustomScript("a/2").setModifierEnabled(true).build()
        val screen=Screen.newBuilder().setTitle("V-SPORT DISPLAY").setHorizontalGauge(bar)
            .addGauges(Display.newBuilder().setPid("torque_e15b07,-2138499810")).build()
        val original=UserPreference.newBuilder().addScreens(screen).addScreens(screen).build()
        val changed=ThrottleDashboardUpgrade.corrected(original)
        val updated=UserPreference.parseFrom(changed.toByteArray()).getScreens(0).horizontalGauge
        assertEquals("torque_11,0",updated.pid)
        assertEquals("THROTTLE",updated.label)
        assertEquals("%",updated.unit)
        assertEquals(0,updated.minValue)
        assertEquals(100,updated.maxValue)
        assertFalse(updated.enableScript)
        assertFalse(updated.hasCenterValue())
        assertFalse(updated.modifierEnabled)
        assertEquals(screen.gaugesList,changed.getScreens(0).gaugesList)
        assertEquals(screen,changed.getScreens(1))
        assertSame(changed,ThrottleDashboardUpgrade.corrected(changed))
    }
}
