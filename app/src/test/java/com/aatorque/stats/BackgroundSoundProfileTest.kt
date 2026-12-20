package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class BackgroundSoundProfileTest {
    @Test fun localSystemSoundPreferredWithoutMediaOrAlarm() {
        assertEquals(BackgroundSoundProfile.Channel.SYSTEM,
            BackgroundSoundProfile.channel(7, false, 5, false))
        assertEquals(BackgroundSoundProfile.Channel.NOTIFICATION,
            BackgroundSoundProfile.channel(7, false, 0, false))
        assertEquals(BackgroundSoundProfile.Channel.NOTIFICATION,
            BackgroundSoundProfile.channel(7, false, 5, true))
        assertNull(BackgroundSoundProfile.channel(0, false, 5, false))
        assertNull(BackgroundSoundProfile.channel(7, true, 5, true))
    }

    @Test fun tonesRemainDistinctAndDoNotClip() {
        val healthy = BackgroundSoundProfile.pcm(true)
        val failed = BackgroundSoundProfile.pcm(false)
        assertEquals(11520, healthy.size)
        assertEquals(healthy.size, failed.size)
        assertFalse(healthy.contentEquals(failed))
        for (tone in listOf(healthy, failed)) {
            assertTrue(tone.maxOf { abs(it.toInt()) } in 26000..28000)
            assertEquals(0, tone.first().toInt())
            assertEquals(0, tone.last().toInt())
            assertTrue(tone.sliceArray(4160 until 5760).all { it.toInt() == 0 })
        }
    }
}
