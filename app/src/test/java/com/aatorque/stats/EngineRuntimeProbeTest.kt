package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class EngineRuntimeProbeTest {
    private val epoch = 1_797_000_000_000L
    private val unknown = EngineState.State.UNKNOWN
    private val running = EngineState.State.RUNNING
    private val off = EngineState.State.OFF

    @Test fun optionalCadenceAndFinalRead() {
        val p = EngineRuntimePolicy()
        assertTrue(p.due(epoch, 0, unknown))
        assertFalse(p.due(epoch, 4999, unknown))
        assertTrue(p.due(epoch, 5000, unknown))
        p.accepted(unknown, 60, false)
        assertFalse(p.due(epoch, 6000, running))
        assertTrue(p.due(epoch, 10000, running))
        p.accepted(running, 65, true)
        assertFalse(p.due(epoch, 20000, running))
        assertFalse(p.due(epoch, 25000, unknown))
        assertTrue(p.due(epoch+30000, 30000, unknown))
    }

    @Test fun finalUnavailableIsBoundedAndOffRearms() {
        val p = EngineRuntimePolicy()
        assertTrue(p.due(epoch, 0, running))
        assertTrue(p.due(epoch, 5000, running))
        assertTrue(p.due(epoch, 10000, running))
        assertFalse(p.due(epoch, 15000, running))
        assertTrue(p.due(epoch, 16000, off))
        assertFalse(p.due(epoch, 20000, off))
        assertTrue(p.due(epoch, 21000, off))
        assertFalse(p.due(epoch, 26000, off))
        assertTrue(p.due(epoch, 30000, unknown))
        assertFalse(p.due(0, 30000, EngineState.State.DISCONNECTED))
    }

    @Test fun sameConnectionOffRearmsAfterSuccessfulRuntime() {
        val p = EngineRuntimePolicy()
        assertTrue(p.due(epoch, 0, running))
        p.accepted(running, 1, true)
        assertFalse(p.due(epoch, 10000, running))
        // UNKNOWN alone must not rearm normal driving.
        assertFalse(p.due(epoch, 15000, unknown))
        // EngineState exposes both confirmed and inferred shutdown as OFF.
        assertTrue(p.due(epoch, 20000, off))
        assertTrue(p.due(epoch, 25000, off))
        assertFalse(p.due(epoch, 30000, off))
        assertFalse(p.due(epoch, 54999, off))
        assertTrue(p.due(epoch, 55000, off))
        assertFalse(p.due(epoch, 60000, off))
        assertTrue(p.due(epoch, 85000, off))
        assertTrue(p.due(epoch, 90000, unknown))
        assertFalse(p.due(epoch, 94999, running))
        assertTrue(p.due(epoch, 95000, running))
        p.accepted(running, 2, true)
        assertFalse(p.due(epoch, 100000, running))
    }

    @Test fun validatesSourceAndProgression() {
        val t = epoch+5000
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+100))
        assertFalse(EngineRuntimeEvidence.valid(70.0,t,t+1,epoch,t+100))
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+3399))
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+5000))
        assertFalse(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+5001))
        assertTrue(EngineRuntimeEvidence.validResponse(70.0,t,t,epoch,t+5001))
        assertFalse(EngineRuntimeEvidence.validResponse(70.0,epoch-1,epoch-1,epoch,t))
        assertFalse(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t-1))
        assertFalse(EngineRuntimeEvidence.valid(0.0,0,0,epoch,t))
        assertFalse(EngineRuntimeEvidence.valid(70.5,t,t,epoch,t+100))
        assertFalse(EngineRuntimeEvidence.valid(65536.0,t,t,epoch,t+100))
        assertFalse(EngineRuntimeEvidence.valid(70.0,epoch-1,epoch-1,epoch,t))
        val r = EngineRuntimeEvidence.Reading(epoch,70,t,5000,100,false)
        assertTrue(EngineRuntimeEvidence.increasing(r,75,t+5000))
        assertFalse(EngineRuntimeEvidence.increasing(r,70,t+5000))
        assertFalse(EngineRuntimeEvidence.increasing(r,1,t+5000))
        assertEquals(t-70000,r.startWall)
    }
}
