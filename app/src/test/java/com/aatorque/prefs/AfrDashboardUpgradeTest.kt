package com.aatorque.prefs

import com.aatorque.datastore.*
import com.aatorque.stats.GaugeScale
import com.aatorque.stats.GaugeScaleSettings
import org.junit.Assert.*
import org.junit.Test

class AfrDashboardUpgradeTest {
    @Test fun scopeAndRoundTrip() {
        val bar = Display.newBuilder().setPid("torque_ff125d,0").setUnit("G/h")
            .setEnableScript(true).setCustomScript("ROUND(a / 3.785411784,1)").setMaxValue(40).build()
        val screen = Screen.newBuilder().setTitle("V-SPORT DISPLAY").setHorizontalGauge(bar)
        for (id in listOf("torque_e15b07,-2138499810","torque_e1a236,1880094478","torque_221c1b,-318725782"))
            screen.addGauges(Display.newBuilder().setPid(id))
        val original = UserPreference.newBuilder().addScreens(screen).addScreens(screen).build()
        val fixed = AfrDashboardUpgrade.corrected(original)
        val afr = UserPreference.parseFrom(fixed.toByteArray()).getScreens(0).horizontalGauge
        assertEquals("vs_VS_AFR_CALCULATED",afr.pid)
        assertFalse(afr.enableScript)
        assertEquals("",afr.unit)
        assertEquals(14.7,requireNotNull(GaugeScaleSettings.center(afr,false)),0.0)
        assertEquals(MaxControl.BOTH,afr.maxMarksActive)
        assertEquals(MaxControl.BOTH,afr.maxValuesActive)
        assertEquals(original.toBuilder().setScreens(0,screen.setHorizontalGauge(afr)).build(),fixed)
        assertSame(fixed,AfrDashboardUpgrade.corrected(fixed))
        val unrelated = original.toBuilder().setScreens(0,screen.setHorizontalGauge(bar).setTitle("Other")).build()
        assertSame(unrelated,AfrDashboardUpgrade.corrected(unrelated))
    }

    @Test fun customCenterKeepsBothEndsAndInvertsTheNeedle() {
        assertEquals(0.5,GaugeScale.fraction(14.7,8.0,22.0,center=14.7),0.0)
        assertEquals(14.7,GaugeScale.valueAt(0.5,8.0,22.0,center=14.7),0.0)
        for (v in listOf(8f,10f,14.7f,16f,22f)) {
            val pos = GaugeScale.positionValue(v,8f,22f,14.7)
            assertEquals(v,GaugeScale.actualValue(pos,8f,22f,14.7),0.00001f)
        }
        assertEquals(0.5,GaugeScale.fraction(0.0,-5.0,20.0),0.0)
        assertEquals(0.2,GaugeScale.fraction(0.0,-5.0,20.0,false),1e-8)
    }
}
