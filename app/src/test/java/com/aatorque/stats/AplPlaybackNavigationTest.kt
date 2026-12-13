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
        val run = AplPlayback.Run(listOf(1000L, 1200L, 1430L, 1610L).map {
            AplPlayback.Row(it, emptyMap())
        })
        assertEquals(430L, n.scrub(200L,-1,run))
        assertEquals(0L, n.scrub(200L,1,run))
        assertEquals(430L, n.scrub(250L,-1,run))
        assertEquals(610L, n.scrub(610L,-1,run))
        assertEquals(0L, n.scrub(0L,1,run))
        assertEquals(610L, n.scrub(0L,-3,run))
        val single = AplPlayback.Run(listOf(AplPlayback.Row(1000L, emptyMap())))
        assertEquals(0L, n.scrub(0L,-1,single))
    }
    @Test fun pidOptionsNavigationBounded() {
        assertEquals(3,AplPlaybackNavigation.moveOption(0,Direction.DOWN))
        assertEquals(12,AplPlaybackNavigation.moveOption(10,Direction.DOWN))
        assertEquals(12,AplPlaybackNavigation.moveOption(12,Direction.RIGHT))
    }
}
