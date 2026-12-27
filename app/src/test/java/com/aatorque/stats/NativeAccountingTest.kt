package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NativeAccountingTest {
    @Test fun threeDistinctSamplesQualifyTheSameCountersThatGaugesSee() {
        val ledger = NativeAccounting()
        val trip = NativeTrip(ledger)
        fun feed(now: Long, sample: Long) =
            trip.observe(ObdFrame(900.0,36.0,extra=mapOf("015E" to 3.6),
                sampledAt=mapOf("015E" to sample)),now,"015E")
        feed(0,0)
        feed(500,0)
        feed(1000,1000)
        assertFalse(ledger.qualified)
        assertTrue(ledger.drain().isEmpty())
        val frame = feed(2000,2000)
        assertTrue(ledger.qualified)
        val all = ledger.drain()
        assertEquals(3,all.size)
        assertTrue(all.first().seed)
        assertEquals(2.0,all.last().seconds,0.0)
        assertEquals(0.02,all.last().km,1e-9)
        assertEquals(0.02,all.last().coveredKm,1e-9)
        assertEquals(0.002,all.last().liters!!,1e-9)
        assertEquals(frame.trip["trip.fuel"],all.last().liters)
        assertEquals(frame.trip["trip.mpg"],all.last().mpg)
        assertTrue(ledger.drain().isEmpty())
        trip.gap()
        feed(3000,3000)
        assertFalse(ledger.qualified)
        assertTrue(ledger.drain().isEmpty())
    }

    @Test fun missingRatePreservesDistanceButCannotBridgeFuel() {
        val ledger = NativeAccounting()
        fun feed(t: Long, rate: Double) =
            ledger.observe(NativeAccounting.Counters(t,t/100000.0,t/1000.0,0.01,20.0,0.01,t),rate)
        feed(0,1.0)
        feed(500,1.0)
        feed(1000,Double.NaN)
        feed(1500,1.0)
        feed(2000,1.0)
        assertFalse(ledger.qualified)
        val partial = ledger.drain()
        assertEquals(0.01,partial.last().km,1e-9)
        assertTrue(partial.all { it.liters == null })
        feed(5000,1.0)
        assertFalse(ledger.qualified)
        ledger.gap()
        repeat(5) { feed(6000+it*100L,0.0) }
        assertFalse(ledger.qualified)
        assertTrue(ledger.drain(true).all { it.liters == null })
    }
}
