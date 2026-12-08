package com.aatorque.stats

import com.aatorque.datastore.RoadDatabaseOptions
import com.aatorque.datastore.UserPreference
import org.junit.Assert.*
import org.junit.Test

class RoadDatabaseOptionsTest {
    @Test fun explicitFalseAndCustomIntervalSurviveExport() {
        val options = RoadDatabaseOptions.newBuilder()
            .putEnabledStates("DE", false)
            .putEnabledStates("PA", true)
            .setAutomaticUpdates(false)
            .setUpdateIntervalDays(14)
            .build()
        val file = UserPreference.newBuilder().setRoadDatabaseOptions(options).build()
        val imported = UserPreference.parseFrom(file.toByteArray())
        assertTrue(imported.hasRoadDatabaseOptions())
        assertEquals(false, imported.roadDatabaseOptions.enabledStatesMap["DE"])
        assertEquals(true, imported.roadDatabaseOptions.enabledStatesMap["PA"])
        assertTrue(imported.roadDatabaseOptions.hasAutomaticUpdates())
        assertFalse(imported.roadDatabaseOptions.automaticUpdates)
        assertTrue(imported.roadDatabaseOptions.hasUpdateIntervalDays())
        assertEquals(14, imported.roadDatabaseOptions.updateIntervalDays)
    }

    @Test fun legacyAndPartialExportsDistinguishAbsentSettings() {
        assertFalse(UserPreference.parseFrom(UserPreference.newBuilder().build().toByteArray()).hasRoadDatabaseOptions())
        val partial = RoadDatabaseOptions.newBuilder().putEnabledStates("PA", false).build()
        val parsed = RoadDatabaseOptions.parseFrom(partial.toByteArray())
        assertFalse(parsed.enabledStatesMap.containsKey("DE"))
        assertEquals(false, parsed.enabledStatesMap["PA"])
        assertFalse(parsed.hasAutomaticUpdates())
        assertFalse(parsed.hasUpdateIntervalDays())
    }
}
