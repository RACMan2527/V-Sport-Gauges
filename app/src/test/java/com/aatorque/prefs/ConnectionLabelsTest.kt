package com.aatorque.prefs

import org.junit.Assert.*
import org.junit.Test

class ConnectionLabelsTest {
    private fun state(stage: String, time: Long, busy: Boolean = true, parked: Boolean = false) =
        ConnectionLabels.from(busy,stage,parked,10000L,listOf(time))

    @Test fun pairingDoesNotProveCommunication() {
        assertEquals("Disconnected",state("Ready",9999,false).bluetooth)
        assertEquals("Unavailable",state("Connecting Bluetooth · 1 s",9999).ecu)
        assertEquals("Waiting for ECU",state("Waiting for ECU · 4 s",9999).ecu)
    }
    @Test fun cachedOrFutureSamplesCannotProveDelivery() {
        assertEquals("Awaiting fresh data",state("Native OBD · Reading",7999).ecu)
        assertEquals("Responding",state("Native OBD · Reading",8000).ecu)
        assertEquals("Waiting for samples",state("ECU connected",10001).pid)
    }
    @Test fun standbyAndLossAreDistinct() {
        assertEquals("Standby",state("Native OBD · Reading",9999,parked=true).ecu)
        assertEquals("ECU data lost",state("Native OBD · ECU data lost",9999,false).ecu)
    }
}
