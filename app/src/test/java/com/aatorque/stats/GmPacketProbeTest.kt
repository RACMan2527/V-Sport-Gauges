package com.aatorque.stats

import com.aatorque.stats.obd.ReadOnlyGuard
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class GmPacketProbeTest {
    private fun asset(path:String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val catalog = EscaladeCandidates.load(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES))
    private val packets = GmPacketProbe.available(catalog,true).associateBy { it.command }
    private val fuel = packets.getValue("22005E009D")
    private val first = "142AF111100B62005E00FF00"
    private val last = "142AF111219D00E300E3AAAA"

    @Test fun onlyApprovedRequestsAndActiveMembers() {
        assertEquals(setOf("221C1B1154","22199A1940","22005E009D","221C1B1154005E"),packets.keys)
        packets.keys.forEach { assertTrue(ReadOnlyGuard.allowed(it)) }
        listOf("221C1B207E","22199A20D0","22005E009D00","221C1B1154\r04","2E1C1B1154")
            .forEach { assertFalse(ReadOnlyGuard.allowed(it)) }
        val gm=GmAcquisition(catalog,true,true)
        val singles=fuel.fields.map { ProbeTarget(it.request,listOf(it.signal),enhanced=it.signal) }
        assertTrue(ProbeTarget.experiments(singles.take(1),gm).isEmpty())
        assertTrue(ProbeTarget.experiments(singles,GmAcquisition(catalog,true,false)).isEmpty())
        assertEquals(fuel,ProbeTarget.experiments(singles,gm).single().gmPacket)
    }

    @Test fun twoSingleFramePairsRejectMissingDuplicateAndWrongResponders() {
        val trans=packets.getValue("22199A1940")
        val reply="18DAF1180762199A06194079"
        assertEquals(listOf(6.0,81.0),trans.decode(reply).values)
        assertNull(trans.decode(reply.replace("F118","F111")).values)
        assertNull(trans.decode(reply+"\r"+reply).values)
        assertNull(trans.decode(reply.dropLast(2)).values)
        assertNull(trans.decode(reply.replace("9A06","9AFF")).values)
        assertNull(trans.decode(reply.replace("9A06","9A0B")).values)
        assertEquals("NRC 31",trans.decode("18DAF118037F2231").reason)
        val oil=packets.getValue("221C1B1154")
        val values=oil.decode("18DAF11107621C1B6411548C").values!!
        assertEquals(58.015,values[0],0.0001)
        assertEquals(100.0,values[1],0.0)
    }

    @Test fun reassembleTwoFrameFuelAndTripleWithCorrectWidthsAndPadding() {
        val response=fuel.decode(first+"\r"+last)
        assertEquals(2,response.frames)
        assertEquals(12.75,response.values!![0],0.0001)
        assertEquals(4.54,response.values!![1],0.0001)
        assertEquals(response.values,fuel.decode(first+" "+last.dropLast(4)).values)
        val triple=packets.getValue("221C1B1154005E")
        val values=triple.decode("142AF111100B621C1B641154\r142AF111218C005E00FF").values!!
        assertEquals(3,values.size)
        assertEquals(12.75,values[2],0.001)
    }

    @Test fun noPartialValuesOrCrossTransactionReassembly() {
        for (raw in listOf(first,last,first+"\r"+last.replace("1121","1122"),
            first+"\r"+last.replace("F111","F118"),first+"\r"+last.dropLast(6),
            first.replace("100B","100A")+"\r"+last,first.replace("005E","005D")+"\r"+last,
            first+"\r"+last+"\r"+last,"NO DATA","TIMEOUT","142AF111037F2278"))
            assertNull(raw,fuel.decode(raw).values)
    }

    @Test fun distinguishRouteCostAndNeverContinueOnFailedRestore() {
        val calls=mutableListOf<String>()
        var now=0L
        val result=fuel.measure({now}) { cmd ->
            calls.add(cmd)
            now+=if(cmd==fuel.command) 45L else 10L
            if (cmd==fuel.command) first+"\r"+last else "OK"
        }
        assertEquals(45L,result.wireMs!!)
        assertEquals(145L,now)
        assertEquals(listOf("ATFCSM0","ATCRA","ATCP18","ATSHDB33F1"),calls.takeLast(4))
        try {
            fuel.measure({now}) { if (it=="ATCP18") "?" else "OK" }
            fail("failed restore must reconnect")
        } catch (_: GmAcquisition.FuelRouteRestoreException) {}
    }

    @Test fun compareOncePerRequestAndKeepIndividualChangeMetrics() {
        val singles=fuel.fields.map { ProbeTarget(it.request,listOf(it.signal),enhanced=it.signal) }
        val plan=singles+ProbeTarget.experiments(singles,GmAcquisition(catalog,true,true))
        val log=mutableListOf<String>()
        PidPerformance.start()
        try {
            val run=PidPerformance.run!!
            for (target in plan) repeat(3) {
                assertEquals(target,run.next(plan,true,1000L))
                val rows=(0..2).map { i ->
                    if (target.gmPacket==null) PidPerformance.Reading(1000L+i*60,60L,listOf(1.0))
                    else PidPerformance.Reading(1000L+i*90,90L,listOf(1.0,i.toDouble()),
                        GmPacketProbe.Reply(listOf(1.0,i.toDouble()),"OK",42L,2))
                }
                run.finish(rows,true) { line -> log.add(line) }
            }
            val pair=PidPerformance.screen.results.takeLast(2)
            assertEquals(listOf(0,6),pair.map { it.changes })
            assertTrue(pair.all { it.comparison=="Save 30 ms" })
            assertEquals(1,log.count { "wireMedianMs=42" in it && "singlesSumMs=120" in it })
        } finally { PidPerformance.stop("cleanup") }
    }
}
