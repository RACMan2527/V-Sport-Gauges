package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EscaladeCandidatesTest {
    private fun asset(path: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val data = asset(EscaladeCandidates.DATA)
    private val vectors = asset(EscaladeCandidates.CASES)
    private val catalog = EscaladeCandidates.load(data,vectors)

    @Test fun gmSensorsRequireMatchingRepliesAndRecoverAfterBackoff() {
        val acquisition = GmAcquisition(catalog)
        val ids = setOf("engine.oil_pressure","engine.oil_temp","transmission.temperature",
            "transmission.gear","fuel.volume_rate")
        val replies = mutableMapOf("221C1B" to "18DAF11104621C1B28",
            "221154" to "18DAF111046211548C","221940" to "18DAF1180462194079")
        val calls = mutableListOf<String>()
        fun poll(now: Long = 0L) =
            acquisition.poll(ids,now,{ calls.add(it); replies.getValue(it) },{ _,_ -> })
        assertTrue(poll().isEmpty())
        assertEquals(listOf("221C1B"),calls)
        assertEquals(setOf("engine.oil_pressure","engine.oil_temp","transmission.temperature"),
            acquisition.eligible(ids,1L).toSet())
        assertEquals(23.206,poll(1L).getValue("engine.oil_pressure"),0.0001)
        assertEquals(listOf("221C1B","221C1B"),calls)
        repeat(5) { poll() }
        val result = poll()
        assertEquals(3,result.size)
        assertEquals(23.206,result.getValue("engine.oil_pressure"),0.0001)
        assertEquals(100.0,result.getValue("engine.oil_temp"),0.0)
        assertEquals(81.0,result.getValue("transmission.temperature"),0.0)
        assertEquals(result,poll())
        replies["221C1B"] = "18DAF11804621C1B28"
        replies["221154"] = "18DAF11104621154FF"
        replies["221940"] = "NO DATA"
        assertTrue(poll().isEmpty())
        calls.clear()
        assertTrue(poll(99).isEmpty())
        assertTrue(calls.isEmpty())
        replies["221154"] = "18DAF111046211548C"
        replies["221940"] = "18DAF1180462194079"
        val resumed = poll(200)
        assertEquals(100.0,resumed.getValue("engine.oil_temp"),0.0)
        assertEquals(81.0,resumed.getValue("transmission.temperature"),0.0)
        assertFalse(calls.contains("221C1B"))
        replies["221C1B"] = "18DAF11104621C1B28"
        assertFalse("engine.oil_pressure" in poll(10000L))
        assertEquals(23.206,poll(10001L).getValue("engine.oil_pressure"),0.0001)
    }

    @Test fun movingNativeDriveDeliversQualifiedOilToExactSavedSlot() {
        val saved = "221c1b,-318725782"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(saved,"221c1b,99"))
        val link = object : ObdTransport by OfflineElm() {
            override fun exchange(command: String, timeoutMs: Long): String = when {
                command == "0100" -> "4100BE3FA813"
                command == "ATDPN" -> "7"
                command.startsWith("AT") -> "OK"
                command == "010D" || command == "010D1" -> "18DAF11103410D32"
                command == "221C1B" -> "18DAF11104621C1B28"
                command.length > 4 -> "NO DATA"
                else -> OfflineElm().exchange(command,timeoutMs).replace("7E8","18DAF111")
            }
        }
        val reader = NativeObd(link,true,{0L},pause={},drive=true,plan={plan},
            gm=GmAcquisition(catalog)) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        assertNull(plan.bindings.getValue(saved).read(reader.read()))
        val frame = reader.read()
        assertEquals(50.0,frame.kph!!,0.0)
        assertEquals(23.206,plan.bindings.getValue(saved).read(frame)!!,0.0001)
        assertNull(plan.bindings.getValue("221c1b,99").read(frame))
    }

    @Test fun exactSavedTemperatureIdsAcquireBothGmValuesWithoutTorqueOrStandardOilReply() {
        // These are the exact previously UNKNOWN identifiers in the Dec 27
        // 3.34.0 vehicle log, not synthetic or learned Torque aliases.
        val oil = "221154,1981320"
        val trans = "221940,1981320"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(oil,trans))
        val calls = mutableListOf<String>()
        val elm = OfflineElm()
        var now = 0L
        val link = object : ObdTransport by elm {
            override fun exchange(command: String, timeoutMs: Long): String {
                calls += command
                return when {
                    command == "0100" -> "4100BE3FA813"
                    command == "ATDPN" -> "7"
                    command.startsWith("AT") -> "OK"
                    command == "010D" || command == "010D1" -> "18DAF11103410D32"
                    command == "015C" -> "NO DATA"
                    command == "221154" -> "18DAF111046211548C"
                    command == "221940" -> "18DAF1180462194079"
                    command.length > 4 -> "NO DATA"
                    else -> elm.exchange(command,timeoutMs).replace("7E8","18DAF111")
                }
            }
        }
        val reader = NativeObd(link,true,{now},pause={},drive=true,plan={plan},
            gm=GmAcquisition(catalog)) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        val delivered = mutableMapOf<String,Double>()
        repeat(20) {
            now += 1000L
            val frame = reader.read()
            assertEquals(50.0,frame.kph!!,0.0)
            for (id in listOf(oil,trans)) plan.bindings.getValue(id).read(frame)?.let {
                delivered[id] = it
            }
        }
        assertEquals(100.0,delivered.getValue(oil),0.0)
        assertEquals(81.0,delivered.getValue(trans),0.0)
        assertTrue(calls.containsAll(listOf("221154","221940")))
        assertFalse("015C" in calls)
        assertFalse(calls.any { SourceIgnition.retired(it) })
    }

    @Test fun gearUsesOwnerDefinitionAndRejectsAmbiguousOrInvalidReplies() {
        val acquisition = GmAcquisition(catalog)
        val demand = setOf("transmission.gear")
        assertFalse(acquisition.gearEligible(emptySet(),0L))
        assertTrue(acquisition.gearEligible(demand,0L))
        fun poll(raw: String, now: Long = 0L) = acquisition.pollGear(now,{ cmd ->
            assertEquals("22199A",cmd)
            raw
        },{ _,_ -> })
        assertEquals(4.0,poll("18DAF1180462199A04")!!,0.0)
        assertEquals(10.0,poll("18DAF1180462199A0A")!!,0.0)
        assertNull(poll("18DAF1180462199A0B"))
        assertFalse(acquisition.gearEligible(demand,9999L))
        assertTrue(acquisition.gearEligible(demand,10000L))
        assertNull(poll("18DAF1180462199AFF",10000L))
        assertNull(poll("18DAF1180462199A01\r18DAF1110462199A02",20000L))
        assertNull(poll("18DAF1400462199A01",30000L))
        assertNull(poll("18DAF11804621B300D",40000L))
        assertEquals(0.0,poll("18DAF1110462199A00",50000L)!!,0.0)
        assertNull(poll("18DAF1180462199A02",51000L))
    }

    @Test fun gearDeliveredToExactSavedGaugeWhileMovingWithoutHeaderChanges() {
        val saved = "22199a,65"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(saved,"22199a,999"))
        assertEquals(setOf("transmission.gear"),plan.gmDemand)
        val calls = mutableListOf<String>()
        val elm = OfflineElm()
        var now = 1000L
        var gearByte = "0A"
        val link = object : ObdTransport by elm {
            override fun exchange(command: String, timeoutMs: Long): String {
                calls += command
                return when {
                    command == "0100" -> "4100BE3FA813"
                    command == "ATDPN" -> "7"
                    command.startsWith("AT") -> "OK"
                    command == "22199A" -> "18DAF1180462199A"+gearByte
                    command == "010D" || command == "010D1" -> "18DAF11103410D32"
                    command.length > 4 -> "NO DATA"
                    else -> elm.exchange(command,timeoutMs).replace("7E8","18DAF111")
                }
            }
        }
        val reader = NativeObd(link,true,{now},pause={},drive=true,plan={plan},
            gm=GmAcquisition(catalog)) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        calls.clear()
        repeat(3) {
            now += 1000L
            val frame = reader.read()
            assertEquals(50.0,frame.kph!!,0.0)
            assertNull(plan.bindings.getValue("22199a,999").read(frame))
            assertEquals(10.0,plan.bindings.getValue(saved).read(frame)!!,0.0)
            assertEquals(now,plan.bindings.getValue(saved).sampledAt(frame))
        }
        now += 1000L
        gearByte = "09"
        assertEquals(9.0,plan.bindings.getValue(saved).read(reader.read())!!,0.0)
        assertEquals(4,calls.count { it == "22199A" })
        assertFalse(calls.any { it == "221B30" || it.startsWith("ATSH") || it.startsWith("ATCRA") })
    }

    @Test fun legacyOilTemperatureAliasUsesOnlyEnhancedReading() {
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf("5c,0","221940,12"),mapOf("221940,12" to "transmission.temperature"))
        val frame = ObdFrame(800.0,0.0,extra=mapOf("015C" to 90.0))
        val gm = frame.copy(enhanced=mapOf("engine.oil_temp" to 91.0,"transmission.temperature" to 75.0))
        assertEquals(91.0,plan.bindings.getValue("5c,0").read(gm)!!,0.0)
        assertNull(plan.bindings.getValue("5c,0").read(frame))
        assertEquals(75.0,plan.bindings.getValue("221940,12").read(gm)!!,0.0)
        assertNull(plan.bindings.getValue("221940,12").read(frame))
    }

    @Test fun offlineQualification() {
        assertEquals(25,vectors.trim().lines().size)
        assertEquals(12,catalog.entries.count { it.origin != "Torque" })
        val odometer = catalog.entries.single { it.origin == "ESC_ODO" }
        assertNull(odometer.sample("142AF11A0762448F0FFFFFFF"))
        assertEquals(123305.0,odometer.sample("142AF11A0762448F00786A40")!!,0.0)
        try { EscaladeCandidates.load(data,vectors.replace("123305","123306")); fail() }
        catch (_: IllegalArgumentException) {}
        try { EscaladeCandidates.load(data.replace("221C1B","22207E"),vectors); fail() }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun ownerDefinitionsFirstAndRejectAmbiguousFrames() {
        val (oil,temp,trans) = catalog.entries.take(3)
        assertTrue(catalog.entries.take(3).all { it.route == null })
        assertEquals(23.206,oil.sample("18DAF11104621C1B28")!!,0.0001)
        assertEquals(100.0,temp.sample("18DAF111046211548C")!!,0.0)
        assertEquals(81.0,trans.sample("18DAF1180462194079")!!,0.0)
        assertNull(trans.sample("18DAF1180462194079\r18DAF1110462194079"))
        assertNull(trans.sample("18DAF1180462194179"))
        assertNull(trans.sample("18DAF1180362194079"))
    }

    @Test fun oilQualifiesDuringMissingSpeedAndRpm() {
        val saved = "221c1b,-318725782"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(saved))
        var now = 0L
        val link = object : ObdTransport by OfflineElm() {
            override fun exchange(command: String, timeoutMs: Long) = when {
                command == "0100" -> "4100BE3FA813"
                command == "ATDPN" -> "7"
                command.startsWith("AT") -> "OK"
                command == "221C1B" -> "18DAF11104621C1B28"
                else -> "NO DATA"
            }
        }
        val reader = NativeObd(link,true,{now},pause={},drive=true,plan={plan},
            gm=GmAcquisition(catalog)) { _,_,_ -> }
        reader.initialize()
        assertNull(reader.awaitEngine { _,_,_ -> })
        assertNull(plan.bindings.getValue(saved).read(reader.read()))
        repeat(4) {
            now += 1000L
            val frame = reader.read()
            assertNull(frame.rpm)
            assertNull(frame.kph)
            assertEquals(23.206,plan.bindings.getValue(saved).read(frame)!!,0.0001)
        }
    }

    @Test fun transmissionUsesOnlyIdentifiableTcmRepliesInEitherOrder() {
        val gm = GmAcquisition(catalog,true)
        val id = "transmission.temperature"
        val tcm = "18DAF1180462194057"
        val ecm = "18DAF1110462194056"
        fun read(at: Long,raw: String) = gm.poll(setOf(id),at,{ cmd ->
            assertEquals("221940",cmd)
            raw
        },{ _,_ -> })[id]
        assertNull(read(0,"$tcm $ecm"))
        assertEquals(47.0,read(500,"$ecm\r$tcm")!!,0.0)
        assertNull(read(1500,"$tcm\r18DAF1180462194058"))
        assertNull(read(2500,ecm))
        assertNull(read(3500,"18DAF11804621940FF"))
    }

    @Test fun temperatureFallbackRequiresTwoMatchingTcmRepliesAndRestoresHeader() {
        val gm = GmAcquisition(catalog,true)
        val id = "transmission.temperature"
        val calls = mutableListOf<String>()
        fun read(now: Long) = gm.poll(setOf(id),now,{ cmd ->
            calls += cmd
            when {
                cmd.startsWith("AT") -> "OK"
                "ATSHDA18F1" in calls -> "142AF1180462194079"
                else -> "NO DATA"
            }
        },{ _,_ -> })[id]
        assertNull(read(0))
        assertNull(read(1000))
        assertFalse("ATSHDA18F1" in calls)
        assertNull(read(2000))
        assertTrue("ATSHDA18F1" in calls)
        assertEquals("ATSHDB33F1",calls.last())
        assertEquals(81.0,read(2200)!!,0.0)
        assertEquals(81.0,read(3300)!!,0.0)
        assertEquals("ATSHDB33F1",calls.last())
    }
}
