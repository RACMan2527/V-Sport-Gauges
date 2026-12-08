package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class RoadDisagreementBufferTest {
    private val pair = RoadDisagreementBuffer.Key("DE", 55, 45)
    @Test fun bothThresholdsRequired() {
        val b = RoadDisagreementBuffer()
        assertFalse(b.observe(pair, 0, 0.0).confirmed)
        assertFalse(b.observe(pair, 3000, 91.44).confirmed)
        assertTrue(b.observe(pair, 5000, 91.44).confirmed)
        assertTrue(b.observe(pair, 6000, 100.0).confirmed)
        assertFalse(b.observe(null, 7000, 120.0).confirmed)
    }
    @Test fun stationaryAndShortTransitionRemainPending() {
        val b = RoadDisagreementBuffer()
        for (i in 0..10) assertFalse(b.observe(pair, i*1000L, 0.0).confirmed)
        assertFalse(b.observe(pair, 11000, 90.0).confirmed)
        assertFalse(b.observe(null, 12000, 90.0).confirmed)
        assertFalse(b.observe(pair, 13000, 100.0).confirmed)
    }
    @Test fun newPairOrGapResetsEpisode() {
        val b = RoadDisagreementBuffer()
        b.observe(pair, 0, 0.0)
        b.observe(pair, 3000, 70.0)
        assertFalse(b.observe(pair.copy(osmMph=35), 5000, 100.0).confirmed)
        assertFalse(b.observe(pair.copy(osmMph=35), 9000, 200.0).confirmed)
        b.reset()
        assertFalse(b.observe(pair, 10000, 300.0).confirmed)
    }
}
