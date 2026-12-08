package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class ArcGisQueryLimitsTest {
    private fun length(ids: LongArray): Int = ArcGisQueryLimits.encode(
        ArcGisQueryLimits.geometryParameters("SPEED_LIMIT >= 1 AND SPEED_LIMIT <= 120",
            "OBJECTID,SPEED_LIMIT,SIDE_IND", ids)).length

    @Test fun sixDigitAndSevenDigitObjectIds() {
        val six = LongArray(200) { 900000L + it }
        val seven = LongArray(200) { 1000000L + it }
        assertTrue(length(six) <= ArcGisQueryLimits.MAX_QUERY_BYTES)
        assertTrue(length(seven) > 2048)
        assertTrue(length(seven.copyOfRange(0, 100)) <= ArcGisQueryLimits.MAX_QUERY_BYTES)
        assertTrue(length(seven.copyOfRange(100, 200)) <= ArcGisQueryLimits.MAX_QUERY_BYTES)
    }
}
