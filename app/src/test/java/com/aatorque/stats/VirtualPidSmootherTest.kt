package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class VirtualPidSmootherTest {
    @Test fun firstValueImmediateAndDuplicateDoesNotRestart() {
        val s = VirtualPidSmoother(2000)
        s.accept(20.0,0)
        assertEquals(20.0,s.valueAt(0)!!,0.00001)
        s.accept(24.0,100)
        s.accept(24.0,600)
        assertEquals(22.0,s.valueAt(1100)!!,0.00001)
        assertEquals(24.0,s.valueAt(2100)!!,0.00001)
    }
    @Test fun retargetWithoutJumpAndClear() {
        val s = VirtualPidSmoother(2000)
        s.accept(20.0,0)
        s.accept(24.0,100)
        s.accept(16.0,1100)
        assertEquals(22.0,s.valueAt(1100)!!,0.00001)
        assertEquals(19.0,s.valueAt(2100)!!,0.00001)
        s.clear()
        assertNull(s.valueAt(2200))
        s.accept(30.0,2300)
        assertEquals(30.0,s.valueAt(2300)!!,0.00001)
    }
    @Test fun noAutomaticActivationForAnyPid() {
        val ids = VirtualPid.definitions.map { VirtualPid.PREFIX + it.id } +
            listOf("torque_0c,0", "torque_0d,0", "")
        for (pid in ids) {
            val d = com.aatorque.datastore.Display.newBuilder().setPid(pid).build()
            assertFalse(VirtualPidSmoother.enabled(d))
            assertEquals(0, VirtualPidSmoother.seconds(d))
            assertEquals(30, VirtualPidSmoother.window(d))
        }
    }

    @Test fun explicitSelectionsAndWindowsArePreserved() {
        val d = com.aatorque.datastore.Display.newBuilder().setPid("vs_VS_ROLLING_MPG")
            .setModifierType(3)
        assertEquals(0, VirtualPidSmoother.seconds(d.build()))
        assertEquals(2, VirtualPidSmoother.seconds(d.setModifierEnabled(true).build()))
        assertEquals(4, VirtualPidSmoother.seconds(d.setModifierWindowSeconds(4).build()))
        assertEquals(0, VirtualPidSmoother.seconds(d.setModifierEnabled(false).build()))
        for (type in listOf(1, 2)) {
            val saved = d.setModifierEnabled(true).setModifierType(type).setModifierWindowSeconds(5).build()
            assertTrue(VirtualPidSmoother.enabled(saved))
            assertEquals(type, VirtualPidSmoother.type(saved))
            assertEquals(5, VirtualPidSmoother.window(saved))
            assertEquals(0, VirtualPidSmoother.seconds(saved))
        }
    }
}
