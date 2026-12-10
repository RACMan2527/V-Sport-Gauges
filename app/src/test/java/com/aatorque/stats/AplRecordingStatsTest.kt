package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AplRecordingStatsTest {
    @Test fun filtersOnlyFinalizedRealRecordings() {
        val names = listOf("APL-20261210-140421-731-a.csv", "APL-20261210-142043-541-b.csv",
            "APL-TEST-20261202-151018-009-c.csv", "APL-20261210-142043-541-d.csv.partial", "other.csv")
        assertEquals(2, names.count(AplRecordingCsv::isRecording))
    }

    @Test fun countsRowsAndUsesRelativeTimeRatherThanTriggerTime() {
        val csv = "local_time,relative_ms,session,event_end_reason,horsepower_raw\r\n" +
            (0..98).joinToString("\r\n") { i ->
                val time = java.time.OffsetDateTime.parse("2026-12-10T14:20:33.541-05:00").plusNanos(i * 200_000_000L)
                "$time,${-10000 + i * 200},2,event_complete,0"
            } + "\r\n"
        val result = AplRecordingCsv.summarize(csv.reader())
        assertEquals(99, result.samples)
        assertEquals(19600L, result.durationMs)
        assertEquals(java.time.OffsetDateTime.parse("2026-12-10T14:20:53.141-05:00").toInstant().toEpochMilli(), result.lastSampleMs)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsHeaderOnlyFile() {
        AplRecordingCsv.summarize("local_time,relative_ms,session,event_end_reason\n".reader())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsReversedRelativeTime() {
        AplRecordingCsv.summarize(("local_time,relative_ms,session,event_end_reason\n" +
            "2026-12-10T14:20:33.541-05:00,0,2,event_complete\n" +
            "2026-12-10T14:20:33.741-05:00,-200,2,event_complete\n").reader())
    }
}
