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

    @Test fun autoDriveNeedsTwoStationaryRepliesAndDropsFailedSamples() {
        val acquisition = GmAcquisition(catalog)
        val ids = setOf("engine.oil_pressure","engine.oil_temp","transmission.temperature",
            "transmission.gear","fuel.volume_rate")
        val replies = mutableMapOf("221C1B" to "18DAF11104621C1B28",
            "221154" to "18DAF111046211548C","221940" to "18DAF1180462194079")
        val calls = mutableListOf<String>()
        fun poll(stopped: Boolean, now: Long = 0L) =
            acquisition.poll(ids,stopped,now,{ calls.add(it); replies.getValue(it) },{ _,_ -> })
        assertTrue(poll(false).isEmpty())
        assertTrue(calls.isEmpty())
        assertTrue(poll(true).isEmpty())
        assertEquals(listOf("221C1B"),calls)
        assertTrue(poll(false).isEmpty())
        repeat(5) { poll(true) }
        val result = poll(true)
        assertEquals(3,result.size)
        assertEquals(23.206,result.getValue("engine.oil_pressure"),0.0001)
        assertEquals(100.0,result.getValue("engine.oil_temp"),0.0)
        assertEquals(81.0,result.getValue("transmission.temperature"),0.0)
        assertEquals(result,poll(false))
        replies["221C1B"] = "18DAF11804621C1B28"
        replies["221154"] = "18DAF11104621154FF"
        replies["221940"] = "NO DATA"
        assertTrue(poll(false).isEmpty())
        calls.clear()
        assertTrue(poll(true,9999).isEmpty())
        assertTrue(poll(false,11000).isEmpty())
        assertTrue(calls.isEmpty())
    }

    @Test fun nativeDriveDeliversQualifiedOilToExactSavedSlot() {
        val saved = "221c1b,-318725782"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(saved,"221c1b,99"))
        val link = object : ObdTransport by OfflineElm() {
            override fun exchange(command: String, timeoutMs: Long): String = when {
                command == "0100" -> "4100BE3FA813"
                command == "ATDPN" -> "7"
                command.startsWith("AT") -> "OK"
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
            for (id in listOf(oil,trans)) plan.bindings.getValue(id).read(frame)?.let {
                delivered[id] = it
            }
        }
        assertEquals(100.0,delivered.getValue(oil),0.0)
        assertEquals(81.0,delivered.getValue(trans),0.0)
        assertTrue(calls.containsAll(listOf("015C","221154","221940")))
        assertFalse(calls.any { IgnitionDiagnostics.retired(it) })
    }

    @Test fun gearAcceptsOnlyBoundedTransmissionReplies() {
        val acquisition = GmAcquisition(catalog)
        val demand = setOf("transmission.gear")
        assertFalse(acquisition.gearEligible(emptySet(),0L))
        assertTrue(acquisition.gearEligible(demand,0L))
        fun poll(raw: String) = acquisition.pollGear(0L,true,{ raw },
            { route,cmd ->
                assertEquals(com.aatorque.stats.obd.GmRoute.TRANSMISSION,route)
                assertEquals("221B30",cmd)
                raw
            },{ _,_ -> })
        // Functional 29-bit transmission reply, then wrong ECU must not bind.
        assertEquals(4.0,poll("18DAF11804621B3007")!!,0.0)
        assertNull(poll("18DAF11104621B3007"))
        // Published TCM example, tenth gear.
        assertEquals(10.0,poll("142AF11804621B300D")!!,0.0)
        assertNull(poll("142AF11804621B300E"))
        assertFalse(acquisition.gearEligible(demand,9999L))
        assertTrue(acquisition.gearEligible(demand,10000L))
        assertNull(poll("142AF11804621B30FF"))
        assertNull(poll("142AF11804621B3002"))
    }

    @Test fun gearDeliveredToExactSavedGaugeWhileMovingAndRestoresCoreRoute() {
        val saved = "22199a,65"
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf(saved,"22199a,999"))
        assertEquals(setOf("transmission.gear"),plan.gmDemand)
        val calls = mutableListOf<String>()
        val elm = OfflineElm()
        var now = 1000L
        var directed = false
        val link = object : ObdTransport by elm {
            override fun exchange(command: String, timeoutMs: Long): String {
                calls += command
                return when {
                    command == "0100" -> "4100BE3FA813"
                    command == "ATDPN" -> "7"
                    command == "ATSHDA18F1" -> { directed = true; "OK" }
                    command == "ATSHDB33F1" -> { directed = false; "OK" }
                    command.startsWith("AT") -> "OK"
                    command == "221B30" -> if (directed) "142AF11804621B300D" else "NO DATA"
                    command == "010D" || command == "010D1" -> {
                        check(!directed)
                        "18DAF11103410D32"
                    }
                    command.length > 4 -> "NO DATA"
                    else -> {
                        check(!directed)
                        elm.exchange(command,timeoutMs).replace("7E8","18DAF111")
                    }
                }
            }
        }
        val reader = NativeObd(link,true,{now},pause={},drive=true,plan={plan},
            gm=GmAcquisition(catalog),stationary={error("Moving gear cannot require parking")}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        calls.clear()
        var delivered = false
        repeat(10) {
            now += 1000L
            val frame = reader.read()
            assertEquals(50.0,frame.kph!!,0.0)
            assertNull(plan.bindings.getValue("22199a,999").read(frame))
            val value = plan.bindings.getValue(saved).read(frame)
            if (value != null) {
                delivered = true
                assertEquals(10.0,value,0.0)
                assertNotNull(plan.bindings.getValue(saved).sampledAt(frame))
                assertFalse(directed)
            }
        }
        assertTrue(delivered)
        val first = calls.indexOf("221B30")
        assertTrue(first >= 0)
        assertTrue(first < calls.indexOf("ATSHDA18F1"))
        val enter = calls.indexOf("ATCP14")
        assertEquals(listOf("ATCP14","ATSHDA18F1","ATCRA142AF118","ATFCSH14DA18F1",
            "ATFCSD300000","ATFCSM1","221B30","ATFCSM0","ATCRA","ATCP18","ATSHDB33F1"),
            calls.subList(enter,enter+11))
    }

    @Test fun standardTemperatureSurvivesMissingEnhancedReading() {
        val plan = DashboardAssociations(UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET)),
            setOf("5c,0","221940,12"),mapOf("221940,12" to "transmission.temperature"))
        val frame = ObdFrame(800.0,0.0,extra=mapOf("015C" to 90.0))
        val gm = frame.copy(enhanced=mapOf("engine.oil_temp" to 91.0,"transmission.temperature" to 75.0))
        assertEquals(91.0,plan.bindings.getValue("5c,0").read(gm)!!,0.0)
        assertEquals(90.0,plan.bindings.getValue("5c,0").read(frame)!!,0.0)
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

    @Test fun oneProbePerStationaryFrameAndNeverInDrive() {
        for (drive in listOf(true,false)) {
            var queries = 0
            val link = object : ObdTransport by OfflineElm() {
                override fun exchange(command: String, timeoutMs: Long): String = when {
                    command == "0100" -> "4100BE3FA813"
                    command == "ATDPN" -> "7"
                    command.startsWith("AT") -> "OK"
                    command == "221C1B" -> { queries++; "18DAF11104621C1B28" }
                    else -> OfflineElm().exchange(command,timeoutMs).replace("7E8","18DAF111")
                }
            }
            val reader = NativeObd(link,true,{0L},pause={},drive=drive) { _,_,_ -> }
            reader.initialize()
            reader.awaitEngine { _,_,_ -> }
            val oil = catalog.entries.first()
            try { reader.parkedProbe(oil); fail() } catch (_: IllegalStateException) {}
            reader.read()
            if (!drive) assertNotNull(oil.sample(reader.parkedProbe(oil)))
            try { reader.parkedProbe(oil); fail() } catch (_: IllegalStateException) {}
            assertEquals(if (drive) 0 else 1,queries)
        }
    }
}
