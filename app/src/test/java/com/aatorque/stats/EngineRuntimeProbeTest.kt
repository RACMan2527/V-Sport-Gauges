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
        assertTrue(p.due(epoch, 0, unknown, false))
        assertFalse(p.due(epoch, 4999, unknown, false))
        assertTrue(p.due(epoch, 5000, unknown, false))
        p.accepted(unknown, 60)
        assertFalse(p.due(epoch, 6000, running, false))
        assertTrue(p.due(epoch, 10000, running, false))
        p.accepted(running, 65)
        assertFalse(p.due(epoch, 20000, running, false))
        assertFalse(p.due(epoch, 25000, unknown, false))
        assertTrue(p.due(epoch+30000, 30000, unknown, false))
    }

    @Test fun finalUnavailableIsBoundedAndConfirmedOffRearms() {
        val p = EngineRuntimePolicy()
        assertTrue(p.due(epoch, 0, running, false))
        assertTrue(p.due(epoch, 5000, running, false))
        assertTrue(p.due(epoch, 10000, running, false))
        assertFalse(p.due(epoch, 15000, running, false))
        assertFalse(p.due(epoch, 16000, off, true))
        assertTrue(p.due(epoch, 20000, unknown, false))
        assertFalse(p.due(0, 30000, EngineState.State.DISCONNECTED, false))
    }

    @Test fun validatesSourceAndProgression() {
        val t = epoch+5000
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+100))
        assertFalse(EngineRuntimeEvidence.valid(70.0,t,t+1,epoch,t+100))
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+3399))
        assertTrue(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+5000))
        assertFalse(EngineRuntimeEvidence.valid(70.0,t,t,epoch,t+5001))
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
