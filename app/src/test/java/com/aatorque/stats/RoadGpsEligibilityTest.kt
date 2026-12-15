package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadGpsEligibilityTest {
    @Test fun ownershipAndPermissions() {
        for (ecu in listOf(false, true))
            for (foreground in listOf(false, true))
                for (precise in listOf(false, true))
                    for (background in listOf(false, true)) {
                        val expected = when {
                            !precise -> false
                            foreground -> true
                            ecu -> background
                            else -> false
                        }
                        assertEquals("ecu=$ecu foreground=$foreground precise=$precise background=$background",
                            expected, RoadGpsEligibility.allowed(ecu, foreground, precise, background))
                    }
    }
}
