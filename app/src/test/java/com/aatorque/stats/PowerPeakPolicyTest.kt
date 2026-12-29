package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class PowerPeakPolicyTest {
    @Test fun confirmsBelowOldRecordAndKeepsHigherReading() {
        val oldRecord = 489.0
        val next = 485.06502492
        assertTrue(next < oldRecord)
        assertEquals(493.6502466, PowerPeakPolicy.confirmedValue(493.6502466, next, 10L, 11L, 93L)!!, 0.0)
        assertEquals(510.0, PowerPeakPolicy.confirmedValue(500.0, 510.0, 10L, 11L, 93L)!!, 0.0)
    }

    @Test fun twentyFivePercentAndTwoSecondsAreInclusive() {
        fun check(second: Double, token: Long = 11L, age: Long = 2000L) =
            PowerPeakPolicy.confirmedValue(500.0, second, 10L, token, age)
        assertEquals(500.0, check(375.0)!!, 0.0)
        assertEquals(625.0, check(625.0)!!, 0.0)
        assertEquals(500.0, check(400.0)!!, 0.0)
        assertNull(check(374.99))
        assertNull(check(625.01))
        assertNull(check(500.0, 10L))
        assertNull(check(500.0, 9L))
        assertNull(check(500.0, age = 2001L))
        assertNull(check(Double.NaN))
        assertNull(check(Double.POSITIVE_INFINITY))
    }

    @Test fun limitedToPowerAndTorque() {
        assertTrue(PowerPeakPolicy.applies("torque_e1a236,1880094478"))
        assertTrue(PowerPeakPolicy.applies("torque_e15b07,-2138499810"))
        assertFalse(PowerPeakPolicy.applies("torque_221c1b,-318725782"))
        assertFalse(PowerPeakPolicy.applies("torque_ff125d,0"))
    }
}
