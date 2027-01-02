package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class AccessoryDistributionTest {
    @Test fun sourceSnapshotsAreIndependentAndKeepPhysicalTimestamps() {
        assertEquals(1000L, AccessoryDistribution.PERIOD_MS)
        val tires = mapOf("FL" to TireLincData.Reading(66,90,15L))
        val first = AccessoryDistribution.Snapshot.tires(tires)
        assertEquals(66.0, first.value("vs_VS_TRL_FL_PSI")!!.number!!, 0.0)
        assertEquals("66 / 90", first.value("vs_VS_TRL_FL_PAIR")?.text)
        assertEquals(listOf(15L), first.value("vs_VS_TRL_FL_PSI")?.sourceTimes)
        assertEquals(first, AccessoryDistribution.Snapshot.tires(tires))
        assertNull(first.value("vs_VS_LVL_SIDE"))
        assertNull(first.value("vs_VS_TRL_MIN_PSI"))
        val level = AccessoryDistribution.Snapshot.level(LevelMateData.Snapshot(1.25,-0.75,null,20L,21L))
        assertEquals(1.25, level.value("vs_VS_LVL_SIDE")!!.number!!,0.0)
        assertEquals(listOf(20L,21L), level.value("vs_VS_LVL_FL")?.sourceTimes)
        assertNull(level.value("vs_VS_TRL_FL_PSI"))
        assertTrue(AccessoryDistribution.Snapshot.level(LevelMateData.EMPTY).values.isEmpty())
        assertTrue(AccessoryDistribution.Snapshot.tires(emptyMap()).values.isEmpty())
    }
}
