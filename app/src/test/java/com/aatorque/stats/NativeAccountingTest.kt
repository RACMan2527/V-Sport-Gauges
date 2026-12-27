package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NativeAccountingTest {
    @Test fun threeDistinctSamplesQualifyAndDrainOnce() {
        val ledger = NativeAccounting()
        val trip = NativeTrip(ledger)
        fun feed(now: Long, sample: Long) {
            trip.observe(ObdFrame(900.0,36.0,extra=mapOf("015E" to 3.6),
                sampledAt=mapOf("015E" to sample)),now,"015E")
        }
        feed(0,0)
        feed(500,0)
        feed(1000,1000)
        assertFalse(ledger.qualified)
        val before = ledger.drain()
        assertEquals(0.0,before.sumOf { it.gallons },0.0)
        feed(2000,2000)
        assertTrue(ledger.qualified)
        val all = before + ledger.drain()
        assertEquals(2.0,all.sumOf { it.seconds },0.0)
        assertEquals(0.02/1.609344,all.sumOf { it.miles },1e-9)
        assertEquals(0.02/1.609344,all.sumOf { it.mpgMiles },1e-9)
        assertEquals(0.002/3.785411784,all.sumOf { it.gallons },1e-9)
        assertEquals(2000L,all.sumOf { it.fuelMs })
        assertTrue(ledger.drain().isEmpty())
        trip.gap()
        feed(3000,3000)
        assertFalse(ledger.qualified)
        assertTrue(ledger.drain().isEmpty())
    }

    @Test fun missingRatePreservesDistanceButCannotBridgeFuel() {
        val ledger = NativeAccounting()
        ledger.fuel(0,1.0,0.0)
        ledger.fuel(500,1.0,0.01)
        ledger.fuel(1000,Double.NaN,0.01)
        ledger.distance(0,1000,0.02)
        ledger.fuel(1500,1.0,0.02)
        ledger.fuel(2000,1.0,0.01)
        assertFalse(ledger.qualified)
        assertEquals(0.0,ledger.drain().single().gallons,0.0)
        ledger.fuel(5000,1.0,0.01)
        assertFalse(ledger.qualified)
        ledger.gap()
        repeat(5) { ledger.fuel(it*100L,0.0,0.01) }
        assertFalse(ledger.qualified)
        assertTrue(ledger.drain().isEmpty())
    }
}
