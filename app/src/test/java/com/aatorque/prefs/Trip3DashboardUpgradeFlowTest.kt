package com.aatorque.prefs

import com.aatorque.datastore.Display
import com.aatorque.datastore.Screen
import com.aatorque.datastore.UserPreference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class Trip3DashboardUpgradeFlowTest {
    private fun display(id: String) = Display.newBuilder().setPid(id).build()
    private val original = UserPreference.newBuilder().addScreens(Screen.newBuilder().setTitle("TRIP 3")
        .addGauges(display("vs_VS_ROLLING_MPG")).addGauges(display("vs_VS_TRIP3_AVG_SPEED"))
        .addGauges(display("vs_VS_SPEED_LIMIT_DELTA"))
        .setHorizontalGauge(display("vs_VS_TRIP3_MPG_DELTA"))).build()

    private class Harness(var data: UserPreference) {
        var stage = ""
        var updates = 0
        var exports = 0
        var exported: UserPreference? = null
        var failUpdate = false
        var failExport = false
        suspend fun run() = Trip3DashboardUpgradeFlow.run(
            stage = { stage },
            saveStage = { stage = it },
            update = { transform ->
                updates++
                val changed = transform(data)
                if (failUpdate) error("interrupted before commit")
                data = changed
            },
            export = {
                exports++
                if (failExport) error("export failed")
                exported = UserPreference.parseFrom(data.toByteArray())
            }
        )
    }

    @Test fun freshInstallWaitsForRestoreAndExportsOnlyOnce() = runBlocking {
        val h = Harness(UserPreference.getDefaultInstance())
        assertEquals(Trip3DashboardUpgradeFlow.Result.NO_MATCH, h.run())
        assertEquals("", h.stage)
        assertEquals(0, h.exports)
        h.data = original
        assertEquals(Trip3DashboardUpgradeFlow.Result.EXPORTED, h.run())
        assertEquals("done", h.stage)
        assertEquals(h.data, h.exported)
        assertEquals("vs_VS_TRIP3_MPG_DELTA", h.data.getScreens(0).getGauges(2).pid)
        assertEquals(Trip3DashboardUpgradeFlow.Result.ALREADY_DONE, h.run())
        assertEquals(2, h.updates)
        assertEquals(1, h.exports)
    }

    @Test fun failedExportRetriesWithoutReapplyingLayout() = runBlocking {
        val h = Harness(original)
        h.failExport = true
        assertTrue(runCatching { h.run() }.isFailure)
        assertEquals("export", h.stage)
        val changed = h.data
        h.failExport = false
        assertEquals(Trip3DashboardUpgradeFlow.Result.EXPORTED, h.run())
        assertSame(changed, h.data)
        assertEquals(1, h.updates)
        assertEquals(2, h.exports)
        assertEquals("done", h.stage)
    }

    @Test fun pendingWriteIsSafeToRetryAfterInterruptedDataStoreCommit() = runBlocking {
        val h = Harness(original)
        h.failUpdate = true
        assertTrue(runCatching { h.run() }.isFailure)
        assertEquals("pending", h.stage)
        assertEquals(original, h.data)
        assertEquals(0, h.exports)
        h.failUpdate = false
        assertEquals(Trip3DashboardUpgradeFlow.Result.EXPORTED, h.run())
        assertEquals("done", h.stage)
        assertEquals(1, h.exports)
    }
}
