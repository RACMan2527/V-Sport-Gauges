package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class IgnitionDiagnosticsTest {
    @Test fun nativePowerAndInputValuesAreRenderedAsState() {
        val frame = ObdFrame(null,0.0,ignitionPowerMode=2,ignitionInput=1,ignitionSampledAt=1_000L)
        assertEquals("RUN / ON",IgnitionDiagnostics.describe(frame,1_500L))
    }

    @Test fun staleNativeIgnitionStateIsNotPresentedAsCurrent() {
        val frame = ObdFrame(null,0.0,ignitionPowerMode=2,ignitionInput=1,ignitionSampledAt=1_000L)
        assertEquals("—",IgnitionDiagnostics.describe(frame,3_501L))
    }
}
