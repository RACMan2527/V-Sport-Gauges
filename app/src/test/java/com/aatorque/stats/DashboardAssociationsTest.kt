package com.aatorque.stats

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class DashboardAssociationsTest {
    private fun asset(path: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val raw = asset(UniversalPidCatalog.ASSET)
    private val catalog = UniversalPidCatalog.parse(raw)
    private val rules = asset("pids/torque-associations.psv")

    @Test fun savedSlotsRetainIdsAcrossDashboardChangesAndCatalogReload() {
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        val saved = listOf("e15b07,-2138499810","e1a236,1880094478","221c1b,-318725782","04,0")
        val foreground = manager.subscribe("gauge:foreground",saved)
        val background = manager.subscribe("gauge:background",listOf("04,0","05,0"))
        source.loadDefinitions(raw)
        val plan = requireNotNull(source.associations)
        val frame = ObdFrame(1200.0,10.0,90.0,35.0,210.0,48.0,mapOf("0105" to 93.0))
        fun read(id: String) = plan.bindings.getValue(id).read(frame)
        assertEquals(48.0,read(saved[0])!!,0.0)
        assertEquals(210.0,read(saved[1])!!,0.0)
        assertNull(read(saved[2]))
        assertEquals(35.0,read(saved[3])!!,0.0)
        assertEquals(93.0,read("05,0")!!,0.0)
        foreground.replacePids(listOf("0c,0","0105,0","05,0"))
        assertEquals(setOf(NativeObd.Pid.COOLANT),source.associations!!.additional)
        assertFalse(source.associations!!.bindings.containsKey(saved[0]))
        foreground.replacePids(saved)
        source.loadDefinitions(raw)
        assertEquals(saved.toSet()+"05,0",manager.activeGaugePids())
        assertEquals(plan.bindings,source.associations!!.bindings)
        foreground.close()
        background.close()
        assertTrue(source.associations!!.bindings.isEmpty())
    }

    @Test fun catalogRemapChangesBothRequestAndDeliveryWithoutAnotherAdapterRead() {
        val modified = UniversalPidCatalog.parse(raw.replace("05,0|0105","aa,0|01AA"))
        val unsupported = DashboardAssociations(modified,setOf("aa,0"))
        assertTrue(unsupported.additional.isEmpty())
        assertFalse(unsupported.bindings.getValue("aa,0").available)
        val ids = setOf("torque_0105,0","05,0","engine.coolant","62,0","63,0","8e,0","engine.rpm")
        val plan = DashboardAssociations(catalog,ids)
        val reader = NativeObd(OfflineElm(),false,{0L},drive=true,plan={plan}) { _,_,_ -> }
        reader.initialize()
        val sample = reader.read()
        assertEquals(setOf(NativeObd.Pid.COOLANT),plan.additional)
        for (id in ids.take(3)) assertEquals(50.0,plan.bindings.getValue(id).read(sample)!!,0.0)
        assertEquals(40.0,plan.bindings.getValue("62,0").read(sample)!!,0.0)
        assertEquals(528.0,plan.bindings.getValue("63,0").read(sample)!!,0.0)
        assertEquals(10.0,plan.bindings.getValue("8e,0").read(sample)!!,0.0)
        assertNull(plan.bindings.getValue("engine.rpm").read(sample.copy(rpm=8000.0)))
    }

    @Test fun metadataRequiresExactMethodAndDistinctId() {
        val names = mapOf("221940,12" to "[GM]Transmission Fluid Temp (GM Method 1)",
            "221940,13" to "[GM]Transmission Fluid Temp (GM Method 2)",
            "221154,14" to "[GM]Oil Temperature (Engine)")
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        source.associateMetadata(names)
        val sub = manager.subscribe("gauge:foreground",names.keys)
        source.loadDefinitions(raw,rules)
        val plan = source.associations!!
        assertEquals(DashboardAssociations.State.UNVERIFIED,plan.bindings.getValue("221940,12").state)
        assertEquals(DashboardAssociations.State.UNKNOWN,plan.bindings.getValue("221940,13").state)
        assertTrue(plan.additional.isEmpty())
        assertEquals(DashboardAssociations.State.UNVERIFIED,plan.bindings.getValue("221154,14").state)
        source.associateMetadata(names + ("221154,15" to names.getValue("221154,14")))
        assertTrue(source.associations!!.additional.isEmpty())
        sub.close()
    }

    @Test fun localUnverifiedAndUnknownIdsCannotLeakNativeValues() {
        val ids = setOf("vs_VS_DAILY_MPG","22199a,65","e1a236,1","ff1271,0","22207e,0","2220d0,0")
        val plan = DashboardAssociations(catalog,ids)
        val sample = ObdFrame(900.0,1.0,extra=ids.associateWith { 12.0 })
        assertTrue(plan.additional.isEmpty())
        assertTrue(plan.bindings.values.all { it.read(sample) == null })
        assertEquals(DashboardAssociations.State.LOCAL,plan.bindings.getValue("vs_VS_DAILY_MPG").state)
    }

    @Test fun installedGmTemperatureAliasesNeedNoTorqueMetadata() {
        val oil = "221154,1981320"
        val trans = "221940,1981320"
        val plan = DashboardAssociations(catalog,setOf("torque_"+oil,trans,"221154,99","221940,99"))
        assertEquals(setOf("engine.oil_temp","transmission.temperature"),plan.gmDemand)
        val frame = ObdFrame(800.0,0.0,enhanced=mapOf("engine.oil_temp" to 91.0,"transmission.temperature" to 75.0))
        assertEquals(91.0,plan.bindings.getValue("torque_"+oil).read(frame)!!,0.0)
        assertEquals(75.0,plan.bindings.getValue(trans).read(frame)!!,0.0)
        assertNull(plan.bindings.getValue("221154,99").read(frame))
        assertNull(plan.bindings.getValue("221940,99").read(frame))
    }

    @Test fun nativePublicationIncludesNonAplGaugePids() {
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        source.loadDefinitions(raw)
        val sub = manager.subscribe("gauge:foreground",setOf("05,0","221940,1981320"))
        val wall = 1_780_000_000_000L
        val session = manager.data.beginSession(100L,wall)
        val frame = NativeFeed.Frame(ObdFrame(800.0,0.0,extra=mapOf("0105" to 32.0),
            enhanced=mapOf("transmission.temperature" to 75.0),
            sampledAt=mapOf("0105" to 150L,"transmission.temperature" to 150L)),150L,wall+50L)
        val plan = requireNotNull(source.nativePlan)
        val ids = arrayOf("05,0","221940,1981320")
        val good = SourceBatch(plan,frame)
        assertArrayEquals(doubleArrayOf(32.0,75.0),good.values(ids),0.0)
        assertArrayEquals(longArrayOf(wall+50,wall+50),good.times(ids))
        val bad = SourceBatch(plan,frame.copy(sample=frame.sample.copy(enhanced=emptyMap())))
        assertTrue(bad.values(ids)[1].isNaN())
        assertEquals(0L,bad.times(ids)[1])
        assertEquals(32.0,bad.values(ids)[0],0.0)
        assertNull(manager.data.state(session,ids[0]))
        sub.close()
    }

    @Test fun redundantOwnersKeepInFlightPlan() {
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        source.loadDefinitions(raw)
        val original = requireNotNull(source.nativePlan)
        val owner = manager.subscribe("extra",listOf("1f,0"))
        assertSame(original,source.nativePlan)
        owner.replacePids(listOf("05,0"))
        assertNotSame(original,source.nativePlan)
        owner.close()
    }

    @Test fun nativeCoreAndRecordingDoNotAlterDashboardDemand() {
        val manager = PidDataManager()
        val source = SourceCatalog(manager)
        source.loadDefinitions(raw)
        val recording = manager.subscribe("apl",AplPidInventory.ids)
        val plan = requireNotNull(source.nativePlan)
        assertTrue(plan.bindings.keys.containsAll(AplPidInventory.ids))
        assertTrue(plan.bindings.getValue("e15b07,-2138499810").available)
        assertTrue(manager.activeGaugePids().isEmpty())
        recording.close()
        assertEquals(CorePidInventory.ids + TripSnapshot.ids.toList() + setOf("1f,0","2f,0"),requireNotNull(source.nativePlan).bindings.keys)
    }
}
