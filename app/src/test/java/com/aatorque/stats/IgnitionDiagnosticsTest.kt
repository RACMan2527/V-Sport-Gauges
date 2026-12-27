package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class IgnitionDiagnosticsTest {
    @Test fun retiredIgnitionAliasesRemainExcluded() {
        for (alias in listOf("22207E", "2220D0", "22207e,0", "torque_2220D0,-123", "0x22207E,1"))
            assertTrue(alias, IgnitionDiagnostics.retired(alias))
        for (alias in listOf("011F", "221940", "221141", "22F085"))
            assertFalse(alias, IgnitionDiagnostics.retired(alias))
    }

    @Test fun bcmPowerModeAcceptsOnlyExactSingleByteResponse() {
        val mode = IgnitionDiagnostics.decode("14 2A F1 40 04 62 F0 85 01",100L)!!
        assertEquals("0x01 · ACC",mode.display)
        assertTrue(mode.fresh(10100L))
        assertFalse(mode.fresh(10101L))
        assertEquals("0x03 · Unknown",IgnitionDiagnostics.decode("142AF1400462F08503",100L)?.display)
        for (bad in listOf("NO DATA","TIMEOUT","142AF1110462F08500","62F08500",
            "142AF140037F2231","142AF1400362F085","142AF1400562F0850001",
            "142AF1400462F08500\r142AF1400462F08502"))
            assertNull(bad,IgnitionDiagnostics.decode(bad,100L))
    }
}
