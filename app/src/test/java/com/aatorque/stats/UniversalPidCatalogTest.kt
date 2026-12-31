package com.aatorque.stats

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class UniversalPidCatalogTest {
    private val raw = listOf("src/main/assets/", "app/src/main/assets/")
        .map { File(it + UniversalPidCatalog.ASSET) }.first { it.isFile }.readText()
    private val catalog = UniversalPidCatalog.parse(raw)

    @Test fun allCurrentSourcesResolveAndRoundTrip() {
        assertEquals(27 + VirtualPid.definitions.size,catalog.signals.size)
        assertEquals(catalog.signals,UniversalPidCatalog.parse(catalog.export()).signals)
        catalog.signals.forEach { s ->
            assertSame(s,catalog.resolve(s.id))
            if (s.alias.isNotEmpty()) assertSame(s,catalog.resolve(s.alias))
            if (s.kind == UniversalPidCatalog.Kind.STANDARD) {
                assertSame(s,catalog.resolve("torque_"+s.request+",0"))
                assertEquals(s.bytes,requireNotNull(NativeObd.Pid.from(s)).bytes)
            } else assertTrue(s.request.isEmpty())
        }
        assertEquals(NativeObd.Pid.values().map { it.command }.toSet() - setOf("0100","010F","015C") + "015E",
            catalog.signals.map { it.request }.filter { it.isNotEmpty() }.toSet())
        (AplPidInventory.ids + TripSnapshot.ids.toList() + CorePidInventory.ids +
            NativeFeed.additional.keys).forEach { assertNotNull(it,catalog.resolve("torque_"+it)) }
        assertNull(catalog.resolve("e15b07,0"))
        assertNull(catalog.resolve("22207e,0"))
        assertNull(catalog.resolve("2220d0,65"))
        assertEquals(UniversalPidCatalog.Kind.UNVERIFIED,catalog.resolve("22199a,65")?.kind)
    }

    @Test fun crankHorsepowerAndTorqueShareOneRpm() {
        val plan = catalog.ordered(listOf("torque_e15b07,-2138499810","e1a236,1880094478","0c,0"))
        assertEquals(listOf("0162","018E","0163","010C"),plan.map { it.request }.filter { it.isNotEmpty() })
        assertEquals(listOf("Crank Torque","Crank Horsepower"),plan.takeLast(2).map { it.label })
        assertEquals("torque*rpm/5252",plan.last().formula)
    }

    @Test fun invalidReplacementLeavesTheWorkingCatalogIntact() {
        val manager = SourceCatalog(PidDataManager())
        manager.loadDefinitions(raw)
        val original = manager.definitions
        for (bad in listOf(
            raw.replace("vs-pid-catalog|1","vs-pid-catalog|2"),
            raw.replace("e15b07,-2138499810","e1a236,1880094478"),
            raw.replace("torque=engine.crank_torque","torque=engine.crank_horsepower"),
            raw.replace("rpm=engine.rpm","rpm=engine.unknown"),
            raw.replace("010C|2","ATZ|2"),
            raw.replace("0|7000|FAST","7001|7000|FAST"),
            raw.replace("22199a,65","2220d0,65"),
            raw.replace("torque*rpm","missing*rpm")
        )) {
            try { manager.loadDefinitions(bad); fail("Accepted malformed catalog") }
            catch (_: IllegalArgumentException) { assertSame(original,manager.definitions) }
        }
    }
}
