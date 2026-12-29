package com.aatorque.stats

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativePidPickerTest {
    private fun asset(path: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val catalog = UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET))
    private val gm = EscaladeCandidates.load(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES))

    @Test fun completeInventoryPreservesAllExistingSelectionsAndExposesKnownGmAliases() {
        val list = NativePidPicker.entries(catalog,gm)
        val ids = list.associateBy { it.id }
        assertEquals(37,list.size)
        assertEquals(list.size,ids.size)
        assertEquals(31,list.count { it.selectable })
        assertEquals(6,list.count { !it.selectable })
        assertEquals(list.map { it.label }.sorted(),list.map { it.label })
        for (s in catalog.signals.filter { it.kind != UniversalPidCatalog.Kind.LOCAL && it.alias.isNotEmpty() }) {
            assertTrue(s.id,ids.containsKey(s.alias))
        }
        assertEquals("Transmission Fluid Temperature",ids.getValue("221940,1981320").label)
        assertTrue(ids.getValue("221940,1981320").selectable)
        assertEquals(listOf("Transmission Fluid Temperature","Transmission Fluid Temperature","C","215.0","-40.0","1"),
            ids.getValue("221940,1981320").metadata)
        assertTrue(ids.getValue("221154,1981320").selectable)
        assertTrue(ids.getValue("5c,0").selectable)
        assertTrue(ids.getValue("221c1b,-318725782").selectable)
        assertEquals("L/h",ids.getValue("ff125d,0").unit)
        assertEquals("L",ids.getValue("ff1271,0").unit)
        for (row in list) {
            assertFalse(SourceIgnition.retired(row.id))
            assertNull(VirtualPid.find(row.id))
        }
        assertFalse(ids.containsKey("22F085"))
    }

    @Test fun selectorListExcludesUnavailableNativeRows() {
        val all = NativePidPicker.entries(catalog,gm)
        val selector = NativePidPicker.selectableEntries(all)
        assertEquals(31,selector.size)
        assertTrue(selector.all { it.selectable })
        assertFalse(selector.any { it.id in setOf("engine.oil_life","fuel.volume_rate",
            "fuel.mass_rate","vehicle.odometer","transmission.filtered_temperature",
            "engine.desired_oil_pressure") })
    }

    @Test fun researchOnlyMeasurementsNeverBecomeUsableGaugeBindings() {
        val list = NativePidPicker.entries(catalog,gm)
        val unavailable = list.filterNot { it.selectable }
        assertEquals(setOf("engine.oil_life","fuel.volume_rate","fuel.mass_rate",
            "vehicle.odometer","transmission.filtered_temperature","engine.desired_oil_pressure"),
            unavailable.map { it.id }.toSet())
        for (entry in unavailable) assertTrue(entry.metadata.first().endsWith("unavailable in Native"))
        val gear = list.single { it.id == "22199a,65" }
        assertTrue(gear.selectable)
        assertEquals(listOf("Current Gear","Current Gear","gear","10.0","0.0","1"),gear.metadata)
        val plan = DashboardAssociations(catalog,list.filter { it.selectable }.map { "torque_"+it.id }.toSet())
        assertTrue(plan.bindings.values.all { it.available || it.state == DashboardAssociations.State.TRIP ||
            it.signal?.id in setOf("engine.oil_pressure","transmission.temperature","transmission.gear") })
    }

    @Test fun missingGmDefinitionsDoNotAdvertiseAnUnavailableReaderOrEraseSavedIds() {
        val entries = NativePidPicker.entries(catalog,null).associateBy { it.id }
        assertFalse(entries.getValue("22199a,65").selectable)
        assertFalse(entries.getValue("221940,1981320").selectable)
        assertFalse(entries.getValue("221c1b,-318725782").selectable)
        // An existing oil-temperature binding has a standard fallback.
        assertTrue(entries.getValue("221154,1981320").selectable)
        assertTrue(entries.getValue("5c,0").selectable)
    }
}
