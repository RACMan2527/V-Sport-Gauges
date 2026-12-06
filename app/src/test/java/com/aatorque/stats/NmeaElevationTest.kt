package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class NmeaElevationTest {
    private fun gga(quality: Int, altitude: String, separation: String): String {
        val payload = "GNGGA,123519,3850.0,N,07520.0,W,$quality,08,0.9,$altitude,M,$separation,M,,"
        val checksum = payload.fold(0) { a, ch -> a xor ch.code }
        return "$" + payload + "*" + "%02X".format(checksum)
    }
    @Test fun usesSeaLevelNotEllipsoid() {
        val fix = NmeaElevation.parse(gga(1,"9.1","-34.1"))!!
        assertEquals(9.1, fix.mslMetres, 0.0001)
        assertEquals(-34.1, fix.geoidMetres!!, 0.0001)
    }
    @Test fun acceptsNegativeElevation() {
        assertEquals(-1.5, NmeaElevation.parse(gga(1,"-1.5","-34"))!!.mslMetres, 0.0001)
    }
    @Test fun rejectsBadFixAndChecksum() {
        assertNull(NmeaElevation.parse(gga(0,"9.1","-34.1")))
        assertNull(NmeaElevation.parse(gga(1,"NaN","-34.1")))
        val good = gga(1,"9.1","-34.1")
        assertNull(NmeaElevation.parse(good.dropLast(2)))
    }
}
