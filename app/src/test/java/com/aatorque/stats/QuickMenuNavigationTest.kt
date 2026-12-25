package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickMenuNavigationTest {
    @Test fun clockwiseAdvancesAllMenuSizes() {
        for (count in 1..QuickMenuNavigation.MainItem.values().size) {
            assertEquals(1 % count, QuickMenuNavigation.rotate(0, -1, count))
            assertEquals(count - 1, QuickMenuNavigation.rotate(0, 1, count))
            assertEquals(0, QuickMenuNavigation.rotate(count - 1, -1, count))
        }
    }
    @Test fun timingSlidersFollowMenuDirectionAndClamp() {
        assertEquals(105, QuickMenuNavigation.sliderProgress(100, -1, 450))
        assertEquals(95, QuickMenuNavigation.sliderProgress(100, 1, 450))
        assertEquals(450, QuickMenuNavigation.sliderProgress(448, -1, 450))
        assertEquals(0, QuickMenuNavigation.sliderProgress(2, 1, 450))
    }
    @Test fun mainOrderAndFooterAreStable() {
        val items = QuickMenuNavigation.MainItem.values().toList()
        assertEquals(listOf("Resets", "Fuel Summary Preview", "APL", "Speed Limit",
            "Gauge Sizes", "Polling & Refresh", "Battery Stats", "Live Diagnostics", "Close Menu", "Version"),
            items.map { it.label })
        val close = QuickMenuNavigation.initialIndex("main", true, items.size)
        assertEquals(QuickMenuNavigation.MainItem.CLOSE, items[close])
        assertEquals(QuickMenuNavigation.MainItem.DIAGNOSTICS,
            items[QuickMenuNavigation.rotate(close, 1, items.size)])
        assertEquals(QuickMenuNavigation.MainItem.VERSION,
            items[QuickMenuNavigation.rotate(close, -1, items.size)])
        assertEquals(QuickMenuNavigation.MainItem.RESET,
            items[QuickMenuNavigation.rotate(items.lastIndex, -1, items.size)])
    }
    @Test fun resetsKeepExistingRecordsAndAddManualActions() {
        assertEquals(listOf("Reset TRIP 3", "Reset MIN/MAX", "Recover PID Communication", "Restart Torque", "Back"),
            QuickMenuNavigation.ResetItem.values().map { it.label })
        assertEquals(1, QuickMenuNavigation.initialIndex("confirm", false, 5))
    }

    @Test fun onlyReturningToMainSelectsClose() {
        assertEquals(0, QuickMenuNavigation.initialIndex("main", false, 9))
        assertEquals(7, QuickMenuNavigation.initialIndex("main", true, 9))
        assertEquals(8, QuickMenuNavigation.rotate(7, -1, 9))
        assertEquals(7, QuickMenuNavigation.rotate(8, 1, 9))
        assertEquals(1, QuickMenuNavigation.initialIndex("confirm", false, 8))
        assertEquals(1, QuickMenuNavigation.initialIndex("confirm", true, 8))
        for (page in listOf("apl", "aplStats", "aplLive", "reset", "dailyReset",
            "timing", "sizes", "fonts", "fontLevels", "fontOffset",
            "diagnostics", "battery")) {
            assertEquals(0, QuickMenuNavigation.initialIndex(page, true, 8))
        }
    }
}
