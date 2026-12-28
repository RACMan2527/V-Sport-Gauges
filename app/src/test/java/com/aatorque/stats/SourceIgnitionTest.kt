package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class SourceIgnitionTest {
    @Test fun retiredIgnitionAliasesRemainExcluded() {
        for (alias in listOf("22207E", "2220D0", "22207e,0", "torque_2220D0,-123", "0x22207E,1"))
            assertTrue(alias, SourceIgnition.retired(alias))
        for (alias in listOf("011F", "221940", "221141", "22F085"))
            assertFalse(alias, SourceIgnition.retired(alias))
    }

    @Test fun bcmPowerModeAcceptsOnlyExactSingleByteResponse() {
        val mode = SourceIgnition.decode("14 2A F1 40 04 62 F0 85 01",100L)!!
        assertEquals("0x01 · ACC",mode.display)
        assertTrue(mode.fresh(10100L))
        assertFalse(mode.fresh(10101L))
        assertEquals("0x03 · Unknown",SourceIgnition.decode("142AF1400462F08503",100L)?.display)
        for (bad in listOf("NO DATA","TIMEOUT","142AF1110462F08500","62F08500",
            "142AF140037F2231","142AF1400362F085","142AF1400562F0850001",
            "142AF1400462F08500\r142AF1400462F08502"))
            assertNull(bad,SourceIgnition.decode(bad,100L))
    }

    @Test fun knownPowerModesAndRpmConfirmPhysicalStateWithoutBlockingRemoteStart() {
        val off = EngineState.State.OFF
        val running = EngineState.State.RUNNING
        val unknown = EngineState.State.UNKNOWN
        for (byte in listOf(1,2,4)) {
            val power = SourceIgnition.PowerSample(byte,1L)
            assertEquals(true,power.expectsPids)
            assertEquals(off,SourceIgnition.engineState(power,off,0.0))
            assertEquals(running,SourceIgnition.engineState(power,running,650.0))
            assertEquals(unknown,SourceIgnition.engineState(power,unknown,null))
        }
        val power = SourceIgnition.PowerSample(0,1L)
        assertEquals(false,power.expectsPids)
        assertEquals(off,SourceIgnition.engineState(power,unknown,null))
        assertEquals(running,SourceIgnition.engineState(power,running,650.0))
        assertEquals(EngineState.State.DISCONNECTED,SourceIgnition.engineState(power,EngineState.State.DISCONNECTED,null))
        assertNull(SourceIgnition.PowerSample(3,1L).expectsPids)
        assertEquals(unknown,SourceIgnition.engineState(null,unknown,null))
    }

    @Test fun diagnosticIgnitionRequiresCurrentSourceConnectionFrameAndByte() {
        val active = NativeFeed.active
        val frame = NativeFeed.frame
        val sample = NativeFeed.ignition
        try {
            NativeFeed.active = true
            NativeFeed.frame = NativeFeed.Frame(ObdFrame(0.0, 0.0), 10100L, 10100L)
            NativeFeed.ignition = null
            assertEquals("No data", AcquisitionStatus.ignition(true, 10100L))
            NativeFeed.ignition = SourceIgnition.PowerSample(0, 100L)
            assertEquals("0x00 · Off", AcquisitionStatus.ignition(true, 10100L))
            assertEquals("No data", AcquisitionStatus.ignition(true, 10101L))
            NativeFeed.ignition = SourceIgnition.PowerSample(3, 10100L)
            assertEquals("0x03 · Unknown", AcquisitionStatus.ignition(true, 10100L))
            assertEquals("—", AcquisitionStatus.ignition(false, 10100L))
            assertEquals("No data", AcquisitionStatus.ignition(true, 12101L))
            NativeFeed.active = false
            assertEquals("N/A", AcquisitionStatus.ignition(true, 10100L))
        } finally {
            NativeFeed.ignition = sample
            NativeFeed.frame = frame
            NativeFeed.active = active
        }
    }
}
