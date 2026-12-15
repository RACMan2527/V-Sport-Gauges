package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RuntimeDiagnosticProbeTest {
    private val epoch = 1_797_000_000_000L
    private fun sample(seconds: Long, offset: Long, elapsed: Long = offset) =
        EngineRuntimeEvidence.Reading(epoch, seconds, epoch + offset, elapsed, 0, false)

    @Test fun screenShowsOnlyActualValueAndExpires() {
        val w = DiagnosticRuntimeWindow()
        assertTrue(w.due(epoch, 0))
        assertFalse(w.due(epoch, 999))
        w.record(epoch, sample(123, 0))
        assertEquals("00:02:03", w.display(epoch, 4000))
        assertEquals("", w.display(epoch, 5001))
        assertTrue(w.due(epoch, 6000))
        w.record(epoch, sample(0, 6000))
        assertEquals("00:00:00", w.display(epoch, 6000))
        w.record(epoch, null)
        assertEquals("", w.display(epoch, 6000))
        assertTrue(w.due(epoch + 1, 6001))
        assertEquals("", w.display(epoch + 1, 6001))
    }

    @Test fun screenOwnershipEndsSampling() {
        val a = Any()
        val b = Any()
        DiagnosticEngineRuntime.open(a)
        val first = DiagnosticEngineRuntime.session()!!
        DiagnosticEngineRuntime.open(a)
        assertSame(first, DiagnosticEngineRuntime.session())
        DiagnosticEngineRuntime.open(b)
        DiagnosticEngineRuntime.close(a)
        assertFalse(DiagnosticEngineRuntime.isCurrent(first))
        assertNotNull(DiagnosticEngineRuntime.session())
        DiagnosticEngineRuntime.close(b)
        assertNull(DiagnosticEngineRuntime.session())
    }

    @Test fun inferredOffIsBoundedAndRearmsOnlyAfterEpisodeEnds() {
        val p = RuntimeShutdownCheck()
        assertTrue(p.due(epoch, true, 0, epoch))
        assertEquals("unavailable_or_pre_inference", p.observe(null))
        assertFalse(p.due(epoch, true, 4999, epoch + 4999))
        assertTrue(p.due(epoch, true, 5000, epoch + 5000))
        assertEquals("awaiting_second_sample", p.observe(sample(123, 5000)))
        assertTrue(p.due(epoch, true, 10000, epoch + 10000))
        assertEquals("cached_timestamp", p.observe(sample(123, 5000)))
        assertFalse(p.due(epoch, true, 15000, epoch + 15000))
        assertFalse(p.due(epoch, false, 16000, epoch + 16000))
        assertTrue(p.due(epoch, true, 17000, epoch + 17000))
    }

    @Test fun distinguishesFreshZeroFrozenIncreasingAndSaturated() {
        for ((first, second, expected) in listOf(
            Triple(0L, 0L, "zero_corroborates_off"),
            Triple(123L, 123L, "frozen_corroborates_off"),
            Triple(123L, 128L, "increasing_conflicts_with_off"),
            Triple(65535L, 65535L, "saturated"))) {
            val p = RuntimeShutdownCheck()
            assertTrue(p.due(epoch, true, 0, epoch))
            p.observe(sample(first, 0))
            assertTrue(p.due(epoch, true, 5000, epoch + 5000))
            assertEquals(expected, p.observe(sample(second, 5000)))
            if (expected != "saturated")
                assertFalse(p.due(epoch, true, 10000, epoch + 10000))
        }
    }

    @Test fun separateInferredEpisodesCannotShareSamples() {
        val p = RuntimeShutdownCheck()
        assertTrue(p.due(epoch, true, 0, epoch, 1))
        assertEquals("awaiting_second_sample", p.observe(sample(123, 0)))
        assertTrue(p.due(epoch, true, 5000, epoch + 5000, 2))
        assertEquals("awaiting_second_sample", p.observe(sample(123, 5000)))
        assertTrue(p.due(epoch, true, 10000, epoch + 10000, 2))
        assertEquals("frozen_corroborates_off", p.observe(sample(123, 10000)))
    }

    @Test fun rejectsPreInferenceSamples() {
        val p = RuntimeShutdownCheck()
        assertTrue(p.due(epoch, true, 5000, epoch + 5000))
        assertEquals("unavailable_or_pre_inference", p.observe(sample(0, 4999)))
    }
}
