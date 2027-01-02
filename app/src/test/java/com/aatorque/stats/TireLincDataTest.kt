package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class TireLincDataTest {
    private fun packet(type: Int,id: Int,index: Int=0,psi: Int=66,temp: Int=90) = ByteArray(16).apply {
        this[0]=type.toByte(); this[1]=14; this[2]=0x20; this[3]=id.toByte(); this[4]=0x31
        this[7]=temp.toByte(); this[8]=(psi shr 8).toByte(); this[9]=psi.toByte()
        this[14]=(index shr 8).toByte(); this[15]=index.toByte()
    }
    @Test fun fullMappingAndPairedTextForBothIndexBases() {
        for (base in 0..1) {
            val d=TireLincData()
            for (i in 0..3) {
                d.accept(packet(2,i,i+base),100)
                d.accept(packet(0,i,psi=66+i,temp=90+i),110)
            }
            val samples=d.snapshot(200)
            assertEquals(4,samples.size)
            assertEquals("66 / 90", TireLincPids.value("vs_VS_TRL_FL_PAIR",samples)?.text)
            assertNull(TireLincPids.value("vs_VS_TRL_FL_PAIR",samples)?.number)
            assertEquals(68.0,TireLincPids.value("vs_VS_TRL_FR_PSI",samples)!!.number!!,0.0)
            assertEquals("66",TireLincPids.value("vs_VS_TRL_MIN_PSI",samples)?.text)
            assertEquals("93",TireLincPids.value("vs_VS_TRL_MAX_TEMP",samples)?.text)
            assertTrue(d.snapshot(TireLincData.FRESH_MS+111).isEmpty())
            d.clear(); assertTrue(d.snapshot(200).isEmpty())
        }
    }
    @Test fun incompleteAmbiguousMalformedAndOutOfOrderFramesDoNotInventValues() {
        val d=TireLincData()
        d.accept(packet(0,0),100)
        assertTrue(d.snapshot(101).isEmpty())
        for(i in 0..3) d.accept(packet(2,i,i),100)
        d.accept(packet(0,0,psi=70),120)
        d.accept(packet(0,0,psi=60),110)
        d.accept(packet(0,0,psi=999),130)
        d.accept(packet(0,0).copyOf(9),140)
        assertEquals(70,d.snapshot(150)["FL"]?.psi)
        assertNull(TireLincPids.value("vs_VS_TRL_MIN_PSI",d.snapshot(150)))
        d.accept(packet(2,1,0),150)
        assertTrue(d.snapshot(151).isEmpty())
    }
    @Test fun catalogUsesLocalVirtualIdsWithNoObdRequest() {
        val pairs=TireLincPids.definitions.filter { TireLincPids.isPair(it.id) }
        assertEquals(4,pairs.size)
        pairs.forEach { assertEquals("",it.unit); assertEquals(it,VirtualPid.find("vs_"+it.id)) }
        assertEquals(14,TireLincPids.definitions.size)
    }
}
