package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

/** Deterministic admission/load model, not a handset benchmark.
 * Two dashboard consumers, the fixed ten APL PIDs, stable batch association,
 * and one user-set 100 ms interval. No assumptions about source freshness. */
class PidAcquisitionLoadTest {
    @Test fun twoDashboardsAndAplShareTenPhysicalPidsAtManualRate() {
        val coordinator = PidReadCoordinator<Int>()
        val source = Any()
        val gaugeKeys = setOf("horsepower", "torque", "oil_pressure", "gear", "engine_load")
        val gaugeIds = AplPidInventory.requirements.filter { it.key in gaugeKeys }.map { it.id }
        val all = AplPidInventory.ids
        val lastSupplemental = mutableMapOf<String, Long>()
        val counts = all.associateWith { 0 }.toMutableMap()
        var now = 0L
        val clock = { now }
        val period = SupplementalPidPolicy.period(false, 100L)
        var gaugeCalls = 0
        var batchCalls = 0
        repeat(100) {
            // Two dashboard consumers ask for the same set (worst-case overlap).
            repeat(2) {
                for (id in gaugeIds) {
                    val read = coordinator.read(id, source, 1L, 2L, 3L, false, period, clock) {
                        gaugeCalls++
                        counts[id] = counts.getValue(id) + 1
                        1 // deliberately unchanged data
                    }
                    assertEquals(1, read.value)
                }
            }
            val selected = all.filter { SupplementalPidPolicy.due(now, lastSupplemental[it], period, it in gaugeIds) }
            for (group in AplReadPolicy.groups(selected, true, all)) {
                val admitted = coordinator.tryGroup(group, source, 1L, 2L, 3L, period, clock,
                    eligible = { it !in gaugeIds }) { ids, started ->
                    batchCalls++
                    ids.associateWith { id ->
                        counts[id] = counts.getValue(id) + 1
                        lastSupplemental[id] = started
                        1
                    }
                }
                assertEquals(group.size, admitted)
            }
            // A gauge joining an already served supplemental PID does not issue another read.
            for (id in selected) {
                assertFalse(coordinator.read(id, source, 1L, 2L, 3L, false, period, clock) {
                    fail("Duplicate physical acquisition for $id"); 0
                }.acquired)
            }
            now += period
        }
        assertEquals(10_000L, now)
        assertTrue(counts.values.all { it == 100 })
        assertEquals(1000, counts.values.sum())
        assertEquals(500, gaugeCalls)
        assertEquals(100, batchCalls)
    }
}
