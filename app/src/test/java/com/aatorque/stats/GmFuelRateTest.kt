package com.aatorque.stats

import com.aatorque.stats.obd.ObdTransport
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GmFuelRateTest {
    private fun asset(path: String) = listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+path) }.first { it.isFile }.readText()
    private val candidates = EscaladeCandidates.load(asset(EscaladeCandidates.DATA),
        asset(EscaladeCandidates.CASES))
    private val catalog = UniversalPidCatalog.parse(asset(UniversalPidCatalog.ASSET))
    private val plan = DashboardAssociations(catalog,setOf("5e,0","ff125d,0"),trackTrip=true)

    private class Elm : ObdTransport by OfflineElm() {
        private val elm = OfflineElm()
        val calls = mutableListOf<String>()
        var auto = "18DAF1110562005E00FF"
        var routed = "142AF1110562005E0407"
        var mass = "18DAF1110762009D00320032"
        var maf = "18DAF11104411003E8"
        var missingCore = false
        var dedicated = false
        var failRestore = false
        override fun exchange(command: String, timeoutMs: Long): String {
            calls += command
            return when (command) {
                "ATDPN" -> "7"
                "ATSHDA11F1" -> { dedicated = true; "OK" }
                "ATSHDB33F1" -> if (failRestore) "?" else { dedicated = false; "OK" }
                "22009D" -> mass
                "22005E" -> if (dedicated) routed else auto
                else -> when {
                    command.startsWith("AT") -> "OK"
                    command.startsWith("01") -> {
                        check(!dedicated) { "Mode 01 request while GM route still selected" }
                        when (val cmd = if (command.length == 5) command.dropLast(1) else command) {
                            "0100" -> "4100BE3FA813" // Initial support query is headerless (ATH0).
                            "010D" -> if (missingCore) "NO DATA" else "18DAF11103410D32"
                            "010C" -> if (missingCore) "NO DATA" else elm.exchange(cmd,timeoutMs).replace("7E8","18DAF111")
                            "0110" -> maf
                            "015E" -> error("Escalade must not poll 015E")
                            else -> elm.exchange(cmd,timeoutMs).replace("7E8","18DAF111")
                        }
                    }
                    else -> error("Unexpected request $command")
                }
            }
        }
    }

    private fun reader(elm: Elm, clock: () -> Long, allowRoute: Boolean = true) =
        NativeObd(elm,true,clock,pause={},drive=true,plan={plan},
            gm=GmAcquisition(candidates,allowFuelRoute=allowRoute)) { _,_,_ -> }
            .also { it.initialize(); it.awaitEngine { _,_,_ -> } }

    @Test fun demandOnlyMassIsIndependentOfTripAndCrankInputs() {
        val elm = Elm()
        var now = 1000L
        var active = plan
        val reader = NativeObd(elm,true,{now},pause={},drive=true,plan={active},
            gm=GmAcquisition(candidates)) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        val baseline = reader.read()
        assertFalse("22009D" in elm.calls)
        active = DashboardAssociations(catalog,plan.bindings.keys + (VirtualPid.PREFIX + VirtualPid.AFR),trackTrip=true)
        now += 500
        val frame = reader.read()
        assertEquals(10.0,requireNotNull(NativeFeed.calculated(VirtualPid.AFR,frame,now)).value,1e-8)
        assertEquals(baseline.fuelRate?.litersPerHour,frame.fuelRate?.litersPerHour)
        assertEquals(plan.calculations.group,active.calculations.group)
        assertNull(NativeFeed.calculated(VirtualPid.AFR,frame,now+2001))
        assertNull(NativeFeed.calculated(VirtualPid.AFR,frame.copy(
            sampledAt=frame.sampledAt + ("0110" to (now-201L))),now))
        elm.mass = "18DAF1110762009D00000000"
        now += 500
        assertNull(NativeFeed.calculated(VirtualPid.AFR,reader.read(),now))
        active = plan
        now += 500
        reader.read()
        assertEquals(2,elm.calls.count { it == "22009D" })
    }

    @Test fun boostUsesOnlyRequestedPressureInputs() {
        val active = DashboardAssociations(catalog,setOf(VirtualPid.PREFIX + VirtualPid.BOOST))
        assertFalse(active.needsAfr)
        assertEquals(setOf("010B","0133"),active.calculations.remaining.map { it.command }.toSet())
        assertTrue(active.calculations.group.isEmpty())
        val frame = ObdFrame(null,null,extra=mapOf("010B" to 40.0,"0133" to 100.0),
            sampledAt=mapOf("010B" to 1L,"0133" to 2L))
        assertEquals(-8.70226,requireNotNull(NativeFeed.calculated(VirtualPid.BOOST,frame,3L)).value,0.0001)
        assertNull(NativeFeed.calculated(VirtualPid.BOOST,frame.copy(extra=emptyMap()),3L))
    }

    @Test fun autoEcmAndMafBothFeedExistingConsumersAndAveragesWhileMoving() {
        val elm = Elm()
        var now = 1000L
        val native = reader(elm,{now})
        val averages = NativeFuelAverages()
        val trip = NativeTrip()
        val expected = (12.75 + NativeFuelRate.estimate(10.0,now)!!.litersPerHour)/2
        repeat(3) {
            now += 500
            val frame = trip.observe(native.read(),now,plan.rate!!.request)
            averages.observe(frame.ecuFuelRate,frame.mafFuelRate,now)
            assertEquals(NativeFuelRate.Source.BLEND,frame.fuelRate?.source)
            assertEquals(NativeFuelRate.Source.DIRECT_22005E,frame.ecuFuelRate?.source)
            assertEquals(12.75,frame.ecuFuelRate!!.litersPerHour,0.000001)
            assertEquals(expected,plan.bindings.getValue("5e,0").read(frame)!!,1e-9)
            assertEquals(expected,plan.bindings.getValue("ff125d,0").read(frame)!!,1e-9)
        }
        assertEquals(12.75,averages.snapshot().ecu.litersPerHour!!,1e-9)
        assertEquals(3,elm.calls.count { it == "22005E" })
        assertFalse(elm.calls.any { it.startsWith("015E") || it == "ATSHDA11F1" })
    }

    @Test fun directFlowRemainsAvailableDuringCoreGapWithoutInventingTripData() {
        val elm = Elm()
        var now = 1000L
        val native = reader(elm,{now})
        val trip = NativeTrip()
        elm.missingCore = true
        repeat(4) {
            now += 500L
            val frame = trip.observe(native.read(),now,plan.rate!!.request)
            assertNull(frame.rpm)
            assertNull(frame.kph)
            assertEquals(12.75,plan.bindings.getValue("ff125d,0").read(frame)!!,1e-9)
            assertEquals(setOf("fuel.flow"),frame.trip.keys)
            assertEquals(now,frame.sampledAt["fuel.flow"])
        }
        assertEquals(4,elm.calls.count { it == "22005E" })
        elm.missingCore = false
        now += 500L
        val resumed = trip.observe(native.read(),now,plan.rate!!.request)
        assertNull(resumed.trip["trip.fuel"])
        assertEquals(0.0,resumed.trip.getValue("trip.distance"),0.0)
    }

    @Test fun dedicatedFallbackRestoresAutoAndKeepsRealTokenThroughMisses() {
        val elm = Elm().apply { auto = "NO DATA" }
        var now = 1000L
        val native = reader(elm,{now})
        val trip = NativeTrip()
        fun step(at: Long): ObdFrame {
            now = at
            return trip.observe(native.read(),now,plan.rate!!.request)
        }
        val first = step(1000)
        assertEquals(NativeFuelRate.Source.ESTIMATED_MAF_0110,first.fuelRate?.source)
        val second = step(1750)
        assertEquals(51.55,second.ecuFuelRate!!.litersPerHour,1e-9)
        assertEquals(1750L,second.ecuFuelRate!!.at)
        assertFalse(elm.dedicated)
        assertTrue(elm.calls.containsAll(listOf("ATSHDA11F1","ATCRA142AF111","ATSHDB33F1")))
        val held = step(2000)
        assertEquals(1750L,held.ecuFuelRate!!.at)
        elm.routed = "NO DATA"
        val failed = step(2500)
        assertEquals(1750L,failed.ecuFuelRate!!.at)
        assertFalse(elm.dedicated)
        step(3000)
        step(3500)
        val expired = step(4000)
        assertNull(expired.ecuFuelRate)
        assertEquals(NativeFuelRate.Source.ESTIMATED_MAF_0110,expired.fuelRate?.source)
        assertEquals(0L,trip.gapCount)
        assertTrue(expired.trip.getValue("trip.fuel") > second.trip.getValue("trip.fuel"))
    }

    @Test fun onlyExpectedEcmAndExistingFuelBoundsAreAccepted() {
        val gm = GmAcquisition(candidates,allowFuelRoute=false)
        fun read(reply: String) = gm.pollFuel({1000L},{reply},{ _,_ -> })
        assertNull(read("18DAF1180562005E00FF"))
        assertNull(read("18DAF1110562005EFFFF"))
        assertNull(read("18DAF1110562005E00FF\r18DAF1110562005E0407"))
        assertNull(read("18DAF1110562009D00FF"))
        assertEquals(0.0,read("18DAF1110562005E0000")!!.litersPerHour,0.0)
    }

    @Test fun restoreFailureRequiresReconnectAndBlockedRouteContinuesMaf() {
        val elm = Elm().apply { auto = "NO DATA" }
        var now = 1000L
        val native = reader(elm,{now})
        assertNotNull(native.read().mafFuelRate)
        elm.failRestore = true
        now += 750
        try { native.read(); fail("A failed restore must interrupt normal acquisition") }
        catch (_: GmAcquisition.FuelRouteRestoreException) {}
        val recovered = Elm().apply { auto = "NO DATA" }
        val safe = reader(recovered,{now},allowRoute=false)
        repeat(5) {
            now += 1000
            assertEquals(NativeFuelRate.Source.ESTIMATED_MAF_0110,safe.read().fuelRate?.source)
        }
        assertFalse(recovered.calls.contains("ATSHDA11F1"))
    }
}
