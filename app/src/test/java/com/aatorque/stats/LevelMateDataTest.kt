package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class LevelMateDataTest {
    private fun raw(value: Int) = byteArrayOf(value.toByte(), (value shr 8).toByte())
    private fun data(side: Int, front: Int): LevelMateData = LevelMateData().apply {
        assertTrue(accept(LevelMateData.Channel.SIDE, raw(side), 100L))
        assertTrue(accept(LevelMateData.Channel.FRONT, raw(front), 105L))
    }
    @Test fun signedQuarterInchAndAllQuadrants() {
        assertEquals(listOf(0.0,1.5,0.5,2.0),data(6,-2).snapshot(110L).corners())
        assertEquals(listOf(1.5,0.0,2.0,0.5),data(-6,-2).snapshot(110L).corners())
        assertEquals(listOf(0.5,2.0,0.0,1.5),data(6,2).snapshot(110L).corners())
        assertEquals(listOf(2.0,0.5,1.5,0.0),data(-6,2).snapshot(110L).corners())
        assertEquals(listOf(0.0,0.0,0.0,0.0), data(0,0).snapshot(110L).corners())
        assertEquals(-0.25, data(-1,1).snapshot(110L).sideIn!!,0.0)
        assertEquals(0.25, data(-1,1).snapshot(110L).frontIn!!,0.0)
    }
    @Test fun timestampsMalformedAndDisconnected() {
        val d=data(5,-3)
        assertFalse(d.accept(LevelMateData.Channel.SIDE, raw(0),99L))
        assertFalse(d.accept(LevelMateData.Channel.SIDE, byteArrayOf(0),110L))
        assertFalse(d.accept(LevelMateData.Channel.TEMPERATURE, byteArrayOf(0,0,128.toByte(),127),111L))
        assertEquals(1.25,d.snapshot(112L).sideIn!!,0.0)
        assertEquals(-0.75,d.snapshot(112L).frontIn!!,0.0)
        assertNull(d.snapshot(101L).corners())
        assertNull(d.snapshot(LevelMateData.FRESH_MS+101L).sideIn)
        assertNull(d.snapshot(LevelMateData.FRESH_MS+101L).corners())
        assertTrue(d.accept(LevelMateData.Channel.TEMPERATURE,byteArrayOf(0,0,200.toByte(),65),121L))
        assertEquals(77.0,d.snapshot(122L).tempF!!,0.001)
        d.clear()
        assertEquals(LevelMateData.EMPTY,d.snapshot(122L))
    }
    @Test fun virtualCatalogAndPrecisionAreIndependentOfTireLinc() {
        val sample=data(5,-3).snapshot(120L)
        LevelMatePids.definitions.forEach {
            assertEquals(it,VirtualPid.find(VirtualPid.PREFIX+it.id))
            assertTrue(AccessoryPids.owns(VirtualPid.PREFIX+it.id))
            assertFalse(TireLincPids.isTrailer(it.id))
        }
        assertEquals(9,LevelMatePids.definitions.size)
        assertEquals("1.25",LevelMatePids.value("vs_VS_LVL_SIDE",sample)?.text)
        assertEquals("R 1.25",LevelMatePids.value("vs_VS_LVL_SIDE_RAISE",sample)?.text)
        assertNull(LevelMatePids.value("vs_VS_LVL_SIDE_RAISE",sample)?.number)
        assertEquals("REAR 0.75",LevelMatePids.value("vs_VS_LVL_END_RAISE",sample)?.text)
        assertEquals(2,LevelMatePids.decimals("vs_VS_LVL_FL"))
        assertEquals(1,LevelMatePids.decimals("vs_VS_LVL_TEMP"))
        assertNull(LevelMatePids.decimals("vs_VS_TRL_FL_PSI"))
        assertNull(LevelMatePids.value("vs_VS_LVL_FL",LevelMateData.EMPTY))
        assertTrue(AccessoryPids.isText("vs_VS_TRL_FL_PAIR"))
        assertTrue(AccessoryPids.isText("vs_VS_LVL_END_RAISE"))
        assertFalse(AccessoryPids.isText("vs_VS_LVL_SIDE"))
        assertEquals("-- / --",AccessoryPids.missingText("vs_VS_TRL_FL_PAIR"))
        assertEquals("--",AccessoryPids.missingText("vs_VS_LVL_FL"))
    }
}
