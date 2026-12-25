package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class IgnitionPowerProbePolicyTest {
    @Test fun onlyExpectedPositiveResponseIsDecoded() {
        assertEquals(0, IgnitionPowerProbePolicy.decode(arrayOf("62 20 7E 00")))
        assertEquals(1, IgnitionPowerProbePolicy.decode(arrayOf("7E8 04 62 20 7E 01 00 00 00")))
        assertEquals(2, IgnitionPowerProbePolicy.decode(arrayOf("7E8:62207E02")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("NO DATA")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("7F 22 31")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("7E9 04 62 20 7E 01")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("62 20 D0 00")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("62 20 7E 00", "62 20 7E 01")))
        assertNull(IgnitionPowerProbePolicy.decode(arrayOf("62 20 7E 00 01")))
    }

    @Test fun throttleAndNeverOverlapAcrossConnections() {
        val policy = IgnitionPowerProbePolicy()
        assertFalse(policy.begin(0, 0))
        assertTrue(policy.begin(10, 100))
        assertTrue(policy.pending(10))
        assertFalse(policy.begin(10, 200))
        assertFalse(policy.begin(11, 200))
        policy.finish(200, 100, true)
        assertFalse(policy.pending(10))
        assertFalse(policy.begin(10, 5199))
        assertTrue(policy.begin(10, 5200))
        policy.finish(5300, 100, false)
        assertFalse(policy.begin(10, 20299))
        assertTrue(policy.begin(10, 20300))
        policy.finish(21500, 1200, true)
        assertFalse(policy.begin(10, 81499))
        assertFalse(policy.begin(11, 81499))
        assertTrue(policy.begin(10, 81500))
        policy.finish(81600, 100, true)
        assertTrue(policy.begin(11, 81601))
    }
}
