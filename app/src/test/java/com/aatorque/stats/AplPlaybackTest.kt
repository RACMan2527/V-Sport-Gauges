package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AplPlaybackTest {
    private fun csv(times: List<Long>): String {
        val channels = AplPlayback.Channel.values()
        val h = "local_time,relative_ms,session,event_end_reason," +
            channels.joinToString(",") { c -> listOf("raw","quality","source_token","age_ms","age_limit_ms").joinToString(",") { c.key+"_"+it } }
        return h + "\n" + times.mapIndexed { index,t ->
            "2026-12-10T14:20:43-05:00,$t,2,event_complete," +
                channels.joinToString(",") { c ->
                    val quality = if (c == AplPlayback.Channel.OIL && index == 1) "EXPIRED" else if(index==1) "STALE" else "VALID"
                    val value = if(c == AplPlayback.Channel.SPEED) 100 else index+1
                    "$value,$quality,123,100,2000"
                }
        }.joinToString("\n")
    }
    @Test fun fixedTimelineAndAllRows() {
        val run = AplPlayback.parse(csv((0..659).map { it * 200L - 10000L }).reader())
        assertEquals(660, run.rows.size)
        assertEquals(-10000L, run.firstMs)
        assertEquals(131800L, run.durationMs)
        assertEquals(50, run.indexAt(10000L))
        assertEquals(659, run.indexAt(131800L))
    }
    @Test fun fullTenHertzRecordingRetainsAllRowsAndOldTimeline() {
        val run = AplPlayback.parse(csv((0..1319).map { it * 100L - 10000L }).reader())
        assertEquals(1320, run.rows.size)
        assertEquals(-10000L, run.firstMs)
        assertEquals(131900L, run.durationMs)
        assertEquals(100, run.indexAt(10000L))
        assertEquals(1319, run.indexAt(131900L))
        assertEquals(100L,AplRecordingTiming.PERIOD_MS)
        assertTrue(AplRecordingTiming.bufferReady(100,9900L))
        assertFalse(AplRecordingTiming.bufferReady(99,9900L))
        assertFalse(AplRecordingTiming.bufferReady(100,9400L))
        assertEquals(100.0,AplRecordingTiming.qualifiedPercent(100),0.0)
    }
    @Test fun qualityAndSpeed() {
        val run = AplPlayback.parse(csv(listOf(-10000L,-9800L,0L)).reader())
        assertEquals(62.1371192237334, run.rows[0].readings.getValue(AplPlayback.Channel.SPEED).value, 0.0001)
        assertTrue(run.rows[1].readings.getValue(AplPlayback.Channel.GEAR).cached)
        assertNull(run.rows[1].readings[AplPlayback.Channel.OIL])
        assertEquals(1, run.indexAt(9999L))
    }
    @Test fun clockPreservesOriginalTiming() {
        assertEquals(1500L,AplPlayback.elapsed(1000,200,1200,0.5,19600))
        assertEquals(3000L,AplPlayback.elapsed(1000,200,1200,2.0,19600))
        assertEquals(19600L,AplPlayback.elapsed(19000,200,1200,2.0,19600))
    }
}
