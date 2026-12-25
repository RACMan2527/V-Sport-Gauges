package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class ManualObdProbePolicyTest {
    private val oil = ManualObdProbePolicy.Target.OIL_CONTROL
    private val power = ManualObdProbePolicy.Target.POWER_MIRROR
    private val ignition = ManualObdProbePolicy.Target.IGNITION_MODE

    @Test fun onlyFourExplicitReadOnlyCommands() {
        assertEquals(listOf(
            "14DA11F1/222345/142AF111", "14DA80F1/22F085/14DAF180",
            "14DA11F1/22207E/142AF111", "14DA11F1/2220D0/142AF111"
        ), ManualObdProbePolicy.Target.values().map { "${it.header}/${it.command}/${it.replyHeader}" })
    }

    @Test fun acceptsCapturedOilControlAndRawZeroWithoutInterpretingIt() {
        val captured = ManualObdProbePolicy.decode(oil, arrayOf("142AF111046223457F"))
        assertEquals(ManualObdProbePolicy.Decoded("VALUE", 127, true), captured)
        assertEquals(73.679177, captured.value!! * 0.580151, 0.000001)
        assertEquals(ManualObdProbePolicy.Decoded("VALUE", 0, true),
            ManualObdProbePolicy.decode(power, arrayOf("14 DA F1 80 04 62 F0 85 00 00 00 00")))
        assertEquals(ManualObdProbePolicy.Decoded("VALUE", 2, false),
            ManualObdProbePolicy.decode(ignition, arrayOf("62 20 7E 02")))
    }

    @Test fun distinguishesInvalidAndAmbiguousReplies() {
        fun decode(vararg raw: String) = ManualObdProbePolicy.decode(ignition, raw)
        assertEquals("NO_RESPONSE", ManualObdProbePolicy.decode(ignition, null).status)
        assertEquals("NO_DATA", decode("NO DATA").status)
        assertEquals("UNDECODED", decode("14DAF1800462207E02").status)
        assertEquals("UNDECODED", decode("142AF111046220D002").status)
        assertEquals("NEGATIVE_31", decode("142AF111 03 7F 22 31 00").status)
        assertEquals("AMBIGUOUS", decode("62207E00", "62207E02").status)
        assertEquals("AMBIGUOUS", decode("62207E00", "7F2231").status)
        assertNull(decode("NO DATA").value)
    }

    @Test fun noConcurrentAdmissionsAndCooldownAfterActualTransmission() {
        val gate = ManualObdProbePolicy.Admission()
        assertTrue(gate.begin(0L))
        assertFalse(gate.begin(100_000L)) // no admission while original call still in flight
        gate.finish(100_000L, false, 0L)
        assertTrue(gate.begin(100_000L))
        gate.finish(100_500L, true, 500L)
        assertEquals(15_000L, gate.waitMs(100_500L))
        assertFalse(gate.begin(115_499L))
        assertTrue(gate.begin(115_500L))
        gate.finish(118_881L, true, 3381L)
        assertEquals(60_000L, gate.waitMs(118_881L))
        assertFalse(gate.begin(178_880L))
        assertTrue(gate.begin(178_881L))
    }

    @Test fun requiresFreshStationaryEvidence() {
        assertTrue(ManualObdProbePolicy.stationary(0.0, null))
        assertTrue(ManualObdProbePolicy.stationary(null, true))
        assertFalse(ManualObdProbePolicy.stationary(null, null))
        assertFalse(ManualObdProbePolicy.stationary(0.0, false))
        assertFalse(ManualObdProbePolicy.stationary(5.0, true))
        assertFalse(ManualObdProbePolicy.stationary(Double.NaN, true))
    }
}
