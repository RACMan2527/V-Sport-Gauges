package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import com.aatorque.stats.AplPlaybackNavigation.Direction

class AplPlaybackNavigationTest {
    @Test fun defaultScrubAndControls() {
        val n = AplPlaybackNavigation
        assertEquals(1, n.move(n.SCRUB, Direction.UP))
        assertEquals(n.SCRUB, n.move(1, Direction.DOWN))
        assertEquals(3, n.move(n.SCRUB, Direction.LEFT))
        assertEquals(5, n.move(n.SCRUB, Direction.RIGHT))
        assertEquals(6, n.move(1, Direction.UP))
        assertEquals(0, n.move(6, Direction.DOWN))
    }
    @Test fun rotaryScrubsInCorrectDirectionAndClamps() {
        val n = AplPlaybackNavigation
        assertEquals(6000L, n.scrub(5000L,-1,19600L))
        assertEquals(4000L, n.scrub(5000L,1,19600L))
        assertEquals(19600L, n.scrub(19500L,-1,19600L))
        assertEquals(0L, n.scrub(200L,1,19600L))
    }
    @Test fun pidOptionsNavigationBounded() {
        assertEquals(3,AplPlaybackNavigation.moveOption(0,Direction.DOWN))
        assertEquals(12,AplPlaybackNavigation.moveOption(10,Direction.DOWN))
        assertEquals(12,AplPlaybackNavigation.moveOption(12,Direction.RIGHT))
    }
}
