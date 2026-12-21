package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class QuickSliderSpecTest {
    @Test fun allRotarySlidersMatchPollingDirectionAndClamp() {
        for (spec in QuickSliderSpec.values()) {
            val initial = spec.minimum + (spec.maximum - spec.minimum) / 2
            assertEquals(initial + spec.step, spec.rotate(initial, -1))
            assertEquals(initial - spec.step, spec.rotate(initial, 1))
            assertEquals(spec.minimum, spec.rotate(spec.minimum, 1))
            assertEquals(spec.maximum, spec.rotate(spec.maximum, -1))
            assertEquals(spec.minimum, spec.touch(spec.minimum))
            assertEquals(spec.maximum, spec.touch(spec.maximum))
        }
        assertEquals(5, QuickSliderSpec.VOLUME.step)
        assertEquals(1, QuickSliderSpec.AMOUNT.step)
        assertEquals(1, QuickSliderSpec.TICK_OFFSET.step)
    }

    @Test fun currentSpeedSwitchPreservesThreeStateSemantics() {
        assertEquals(OverspeedDisplayMode.ON, OverspeedDisplayMode.OFF.toggleEnabled())
        assertEquals(OverspeedDisplayMode.OFF, OverspeedDisplayMode.ON.toggleEnabled())
        assertEquals(OverspeedDisplayMode.OFF, OverspeedDisplayMode.WITHOUT_DELTA.toggleEnabled())
        assertEquals(OverspeedDisplayMode.WITHOUT_DELTA, OverspeedDisplayMode.ON.toggleHideDelta())
        assertEquals(OverspeedDisplayMode.ON, OverspeedDisplayMode.WITHOUT_DELTA.toggleHideDelta())
        assertEquals(OverspeedDisplayMode.OFF, OverspeedDisplayMode.OFF.toggleHideDelta())
    }

    @Test fun conditionalRowCannotDisplaceAnotherAction() {
        val off = QuickMenuNavigation.speedItems(false)
        val on = QuickMenuNavigation.speedItems(true)
        assertEquals(9, off.size)
        assertEquals(10, on.size)
        assertEquals(off, on.filter { it != QuickMenuNavigation.SpeedItem.HIDE_DELTA })
        assertEquals(QuickMenuNavigation.SpeedItem.CURRENT, off[4])
        assertEquals(QuickMenuNavigation.SpeedItem.CURRENT, on[4])
        assertEquals(QuickMenuNavigation.SpeedItem.HIDE_DELTA, on[5])
        assertEquals(QuickMenuNavigation.SpeedItem.BACK, off.last())
        assertEquals(QuickMenuNavigation.SpeedItem.BACK, on.last())
    }
}
