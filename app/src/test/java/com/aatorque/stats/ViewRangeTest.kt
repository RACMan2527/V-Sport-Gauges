package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewRangeTest {
    @Test fun clipsOnlyTheDisplayedNumber() {
        assertEquals(99.0, ViewRange.bound(250.0, 0, 99), 0.0)
        assertEquals(23.5, ViewRange.bound(23.5, 0, 99), 0.0)
        assertEquals(0.0, ViewRange.bound(-2.0, 0, 99), 0.0)
        assertEquals(-5.0, ViewRange.bound(-15.0, -5, 20), 0.0)
        assertEquals(250.0, ViewRange.bound(250.0, 0, 0), 0.0)
    }
}
