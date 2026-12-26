package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class IgnitionDiagnosticsTest {
    @Test fun retiredImportsNeverJoinGaugeDemandOrHealthInventory() {
        val manager = PidDataManager()
        val ids = listOf("22207E,1", "2220d0,-2", "torque_22207e,0", "0x2220D0,65")
        val keep = listOf("221c1b,-318725782","22199a,65","1f,0","0c,0")
        val subscription = manager.subscribe("gauge:foreground", ids + keep)
        assertEquals(keep, manager.demandSnapshot().activePidIds)
        assertEquals(keep.toSet(), manager.activeGaugePids())
        subscription.replacePids(ids)
        assertTrue(manager.activeGaugePids().isEmpty())
        assertTrue(manager.demandSnapshot().activePidIds.isEmpty())
        subscription.close()
    }
}
