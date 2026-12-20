package com.aatorque.stats

import android.content.Context
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class EcuContactJournalTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("ecu_contact_evidence", Context.MODE_PRIVATE)

    @Before fun reset() { prefs.edit().clear().commit() }

    @Test fun connectionEvidenceDoesNotMoveWhenMonitoringResumes() {
        val log = EcuContactJournal(context)
        log.connected(1_000L)
        log.connected(50_000L)
        assertEquals(1_000L, prefs.getLong("open_start", 0L))
        log.disconnected(80_000L, "ECU_DISCONNECTED")
        assertEquals(1_000L, prefs.getLong("last_start", 0L))
        assertEquals(80_000L, prefs.getLong("last_end", 0L))
        assertFalse(prefs.contains("open_start"))
    }

    @Test fun processLossPreservesStartWithoutInventingShutdownTime() {
        EcuContactJournal(context).connected(1_000L)
        val recreated = EcuContactJournal(context)
        assertEquals(1_000L, prefs.getLong("interrupted_start", 0L))
        assertFalse(prefs.contains("last_end"))
        recreated.connected(50_000L)
        assertEquals(50_000L, prefs.getLong("open_start", 0L))
        assertEquals(1_000L, prefs.getLong("interrupted_start", 0L))
    }
}
