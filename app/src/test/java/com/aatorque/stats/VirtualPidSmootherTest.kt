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
    @Test fun defaultsAndExplicitOff() {
        val d = com.aatorque.datastore.Display.newBuilder().setPid("vs_VS_ROLLING_MPG")
        assertEquals(2,VirtualPidSmoother.seconds(d.build()))
        assertEquals(0,VirtualPidSmoother.seconds(d.setModifierEnabled(false).build()))
        assertEquals(0,VirtualPidSmoother.defaultSeconds("torque_0c,0"))
        assertEquals(4,VirtualPidSmoother.seconds(d.setModifierEnabled(true).setModifierType(3).setModifierWindowSeconds(4).build()))
        assertEquals(0,VirtualPidSmoother.seconds(d.setModifierType(2).build()))
    }
}
