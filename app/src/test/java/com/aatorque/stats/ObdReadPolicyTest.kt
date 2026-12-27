package com.aatorque.stats

import com.aatorque.stats.obd.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.File

class ObdReadPolicyTest {
    @Test fun readOnlyTransport() {
        for (cmd in listOf("ATZ","ATD","ATTP7","ATSP0","ATAT1","ATDPN","010C1","01628E","221940","22F085","ATSHDA40F1","ATCRA142AF140","ATFCSH14DA40F1"))
            assertTrue(cmd,ReadOnlyGuard.allowed(cmd))
        for (cmd in listOf("","04","2E123400","1003","ATWM00","ATSH000","STPX","010D\r04",
            "010C\n","01","010C2","22","22207E","2220D0","22194000"))
            assertFalse(cmd,ReadOnlyGuard.allowed(cmd))
    }

    @Test fun capabilityPagesUnionModulesAndStopOnMissingContinuation() {
        val first = SupportedPages.bitmap(0,"410080000001\r4100BFDFB993\rNO DATA")
        val calls = mutableListOf<String>()
        val report = SupportedPages.discover(first) { cmd ->
            calls += cmd
            if (cmd == "0120") "18DAF11106412080000001AA\r7E806412040000000" else "NO DATA"
        }
        assertEquals(listOf("0120","0140"),calls)
        for (id in listOf(12,13,33,34)) assertEquals(true,report.advertised(id))
        assertEquals(false,report.advertised(35))
        assertNull(report.advertised(65))
        assertNull(SupportedPages.bitmap(0,"7E8034100FFFFFFFF\r4120FFFFFFFF"))
        assertEquals(1,SupportedPages.discover(0L) { error("continued") }.pages.size)
    }

    @Test fun routesRestoreOnFailureAndValidateResponseIdentity() {
        val calls = mutableListOf<String>()
        val route = GmRoute.TRANSMISSION
        try {
            route.read(7,"221940") { cmd ->
                calls += cmd
                if (cmd == "221940") throw IOException("Timeout")
                "OK"
            }
            fail()
        } catch (_: IOException) {}
        assertTrue("ATCRA142AF118" in calls)
        assertEquals(listOf("ATFCSM0","ATCRA","ATCP18","ATSHDB33F1"),calls.takeLast(4))
        assertArrayEquals(intArrayOf(121),route.data("221940","142AF1180462194079",1))
        assertNull(route.data("221940","142AF1110462194079",1))
        assertNull(route.data("221940","142AF1180462194079\r142AF1180462194080",1))
        try { route.read(6,"221940") { error("unexpected write") }; fail() }
        catch (_: IllegalArgumentException) {}
        try { route.read(7,"221940") { if (it=="ATCP18") "?" else "OK" }; fail() }
        catch (e: IOException) { assertTrue(e.message.orEmpty().contains("restore")) }
    }

    @Test fun catalogArithmeticAndBounds() {
        val input = listOf("src/main/assets/","app/src/main/assets/")
            .map { File(it+UniversalPidCatalog.ASSET) }.first { it.isFile }
        val catalog = UniversalPidCatalog.parse(input.readText())
        fun decode(id: String,vararg bytes: Int) = catalog.resolve(id)!!.decode(bytes)
        assertEquals(578.0,decode("0c,0",9,8)!!,0.0)
        assertEquals(528.0,decode("63,0",2,16)!!,0.0)
        assertEquals(-12.0,decode("0e,0",104)!!,0.0)
        assertNull(decode("0c,0",255,255))
        assertNull(decode("0c,0",9))
        assertNull(PidFormula.compile("A/B",2).evaluate(intArrayOf(2,0)))
        assertEquals(81.0,PidFormula.compile("A - 40",1).evaluate(intArrayOf(121))!!,0.0)
        for (bad in listOf("A+B","A+","A()","1 2","A;run","-".repeat(50)+"A")) {
            try { PidFormula.compile(bad,1); fail(bad) } catch (_: IllegalArgumentException) {}
        }
    }
}
