package com.aatorque.stats

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeTripTest {
    private val catalog = UniversalPidCatalog.parse(listOf("src/main/assets/","app/src/main/assets/")
        .map { File(it+UniversalPidCatalog.ASSET) }.first { it.isFile }.readText())
    private val command = catalog.resolve(NativeTrip.rateId)!!.request
    private fun frame(at: Long, flow: Double = 10.0, speed: Double = 100.0) =
        ObdFrame(1500.0,speed,extra=mapOf(command to flow),sampledAt=mapOf(command to at))

    @Test fun catalogDeliveryUsesExistingCounterIdsAndUnits() {
        val plan = DashboardAssociations(catalog,(TripSnapshot.ids.toList()+"ff1201,0").toSet())
        assertEquals("015E",plan.rate!!.request)
        assertEquals(10.0,plan.rate!!.decode(intArrayOf(0,200))!!,0.0)
        assertNull(plan.rate!!.decode(intArrayOf(255,255)))
        val trip = NativeTrip()
        var sample = frame(0)
        for (i in 0L..36L) sample = trip.observe(frame(i*1000),i*1000,command)
        fun check(id: String, expected: Double) {
            assertEquals(expected,plan.bindings.getValue(id).read(sample)!!,0.00001)
        }
        check("ff1204,0",1.0)
        check("ff1266,0",36.0)
        check("ff1271,0",0.1)
        check("ff1205,0",23.521458)
        check("ff125d,0",10.0)
        check("ff1201,0",23.521458)
        assertNull(plan.bindings.getValue("ff1271,0").read(frame(0)))
    }

    @Test fun noFuelAcrossMissingIntervalsOrCachedSamples() {
        val trip = NativeTrip()
        trip.observe(frame(0),0,command)
        assertNull(trip.observe(frame(0),500,command).trip["trip.fuel"])
        val missing = trip.observe(ObdFrame(900.0,100.0),1000,command)
        assertEquals(1.0,missing.trip.getValue("trip.time"),0.0)
        assertNull(missing.trip["fuel.flow"])
        assertNull(trip.observe(frame(1500),1500,command).trip["trip.fuel"])
        val ok = trip.observe(frame(2500),2500,command)
        assertEquals(10.0/3600,ok.trip.getValue("trip.fuel"),1e-9)
        assertEquals(23.521458,ok.trip.getValue("trip.mpg"),0.00001)
        trip.gap()
        val resumed = trip.observe(frame(3500),3500,command)
        assertEquals(ok.trip["trip.fuel"],resumed.trip["trip.fuel"])
        assertEquals(ok.trip["trip.distance"],resumed.trip["trip.distance"])
        assertTrue(trip.observe(frame(4500).copy(rpm=0.0),4500,command).trip.isEmpty())
        assertEquals(0.0,NativeTrip().observe(frame(5000),5000,command).trip.getValue("trip.time"),0.0)
    }

    @Test fun nativeDriveGetsRateWithoutVisibleTripSlot() {
        val plan = DashboardAssociations(catalog,emptySet(),trackTrip=true)
        var now = 0L
        val reader = NativeObd(OfflineElm(),true,{now},drive=true,plan={plan}) { _,_,_ -> }
        val trip = NativeTrip()
        fun step() = trip.observe(reader.read(),now,command)
        val blend = (10.0 + NativeFuelRate.estimate(10.0,0)!!.litersPerHour)/2
        assertEquals(blend,step().trip.getValue("fuel.flow"),1e-9)
        now = 100
        assertEquals(blend*100/3600000,step().trip.getValue("trip.fuel"),1e-9)
        now = 300
        assertEquals(blend*300/3600000,step().trip.getValue("trip.fuel"),1e-9)
    }

    @Test fun bothRatesGetDedicatedRequestsAndPublishBlend() {
        val plan = DashboardAssociations(catalog,setOf("5e,0"),trackTrip=true)
        val elm = OfflineElm()
        val calls = mutableListOf<String>()
        var now = 0L
        val link = object : com.aatorque.stats.obd.ObdTransport by elm {
            override fun exchange(command: String, timeoutMs: Long): String {
                calls += command
                return elm.exchange(command,timeoutMs)
            }
        }
        val reader = NativeObd(link,true,{now},drive=true,plan={plan}) { _,_,_ -> }
        repeat(5) {
            now += 500
            val frame = reader.read()
            val expected = (10.0 + NativeFuelRate.estimate(10.0,now)!!.litersPerHour)/2
            assertEquals(NativeFuelRate.Source.BLEND,frame.fuelRate?.source)
            assertEquals(expected,frame.fuelRate!!.litersPerHour,1e-9)
            assertEquals(expected,plan.bindings.getValue("5e,0").read(frame)!!,1e-9)
            assertEquals(10.0,frame.ecuFuelRate!!.litersPerHour,0.0)
            assertEquals(10.0,frame.extra.getValue("0110"),0.0)
        }
        assertEquals(5,calls.count { it == "0110" || it == "01101" })
        assertEquals(5,calls.count { it == "015E" || it == "015E1" })
    }

    @Test fun noDataFallsBackToStandardMafForAllExistingFuelCounters() {
        val plan = DashboardAssociations(catalog,setOf("5e,0","ff125d,0","ff1271,0","ff1205,0","ff1201,0","05,0","0f,0","46,0","2f,0"),trackTrip=true)
        val elm = OfflineElm()
        val calls = mutableListOf<String>()
        var now = 0L
        var directReply = "NO DATA"
        var mafReply = "7E804411003E8" // 10.00 g/s
        val link = object : com.aatorque.stats.obd.ObdTransport by elm {
            override fun exchange(command: String, timeoutMs: Long): String {
                calls += command
                // A moving live reader must first complete protocol discovery.
                // Also emulate the counted-request optimization after discovery.
                return when {
                    command == "ATDPN" -> "6"
                    command.startsWith("AT") -> "OK"
                    command == "015E" || command == "015E1" -> directReply
                    command == "0110" || command == "01101" -> mafReply
                    command == "010D" -> "7E803410D32"
                    command == "010F" || command == "010F1" -> "7E803410F50"
                    command == "0146" || command == "01461" -> "7E803414650"
                    command == "012F" || command == "012F1" -> "7E803412F80"
                    command.length == 5 && command.endsWith("1") ->
                        elm.exchange(command.dropLast(1),timeoutMs)
                    else -> elm.exchange(command,timeoutMs)
                }
            }
        }
        val reader = NativeObd(link,true,{now},pause={},drive=true,plan={plan}) { _,_,_ -> }
        reader.initialize()
        reader.awaitEngine { _,_,_ -> }
        calls.clear()
        val accounting = NativeAccounting()
        val trip = NativeTrip(accounting)
        fun step(): ObdFrame {
            now += 500L
            return trip.observe(reader.read(),now,command)
        }
        val first = step()
        val expected = 10.0*3600/(14.7*745.0)
        assertEquals(NativeFuelRate.Source.ESTIMATED_MAF_0110,first.fuelRate?.source)
        assertEquals(expected,plan.bindings.getValue("5e,0").read(first)!!,1e-9)
        assertEquals(expected,plan.bindings.getValue("ff125d,0").read(first)!!,1e-9)
        assertEquals(now,plan.bindings.getValue("5e,0").sampledAt(first))
        assertEquals(now,plan.bindings.getValue("ff125d,0").sampledAt(first))
        assertEquals(10.0,first.extra.getValue("0110"),0.0)
        assertFalse(first.extra.containsKey("015E"))
        assertNull(first.trip["trip.fuel"])
        var frame = first
        repeat(6) { frame = step() }
        assertEquals(expected*3.0/3600,frame.trip.getValue("trip.fuel"),1e-9)
        assertEquals(50.0*3.785411784/1.609344/expected,frame.trip.getValue("trip.mpg"),1e-9)
        assertEquals(frame.trip["trip.mpg"]!!,frame.trip["fuel.instant_mpg"]!!,1e-9)
        assertTrue(accounting.qualified)
        assertTrue(accounting.drain().any { it.seed })
        assertTrue(calls.count { it == "015E" || it == "015E1" } in 3..6)
        assertTrue(calls.count { it == "0110" || it == "01101" } >= 3)
        assertFalse(calls.any { it.startsWith("22") })
        mafReply = "NO DATA"
        val held = step()
        assertEquals(frame.fuelRate!!.at,held.fuelRate!!.at)
        assertEquals(expected,held.trip.getValue("fuel.flow"),1e-9)
        repeat(3) { assertNotNull(step().fuelRate) }
        val unavailable = step()
        assertNull(unavailable.fuelRate)
        assertNull(unavailable.trip["fuel.flow"])
        assertFalse(accounting.qualified)
        // An unavailable method is retried, not permanently demoted.
        directReply = "7E804415E00C8"
        repeat(24) { frame = step() }
        assertEquals(NativeFuelRate.Source.DIRECT_015E,frame.fuelRate?.source)
        mafReply = "7E804411003E8"
        repeat(24) { frame = step() }
        assertEquals(NativeFuelRate.Source.BLEND,frame.fuelRate?.source)
        assertTrue(accounting.qualified)
    }

    @Test fun integrationGapLogsOriginalCauseWithoutAddingFuelAcrossGap() {
        val events = mutableListOf<String>()
        val trip = NativeTrip(reportGap = { events.add(it) })
        trip.observe(frame(0),0,command)
        val before = trip.observe(frame(1000),1000,command).trip.getValue("trip.fuel")
        trip.observe(ObdFrame(1500.0,100.0,fuelGapCause="expired_after_request_failure:0110"),3500,command)
        val resumed = trip.observe(frame(4000),4000,command)
        assertEquals(before,resumed.trip.getValue("trip.fuel"),1e-9)
        val next = trip.observe(frame(4500),4500,command)
        assertEquals(before+10.0*500/3600000,next.trip.getValue("trip.fuel"),1e-9)
        assertTrue(events.any { it.contains("expired_after_request_failure") })
        assertTrue(events.any { it.contains("durationMs=3000") })
    }

    @Test fun diagnosticFuelRateShowsActualUnitsAndRejectsStaleSamples() {
        val direct = NativeFuelRate.direct(3.785411784,1000L)!!
        val estimated = NativeFuelRate.estimate(10.0,1000L)!!
        assertEquals(1.0,direct.gallonsPerHour,1e-9)
        assertEquals(estimated.litersPerHour/3.785411784,estimated.gallonsPerHour,1e-9)
        assertEquals("ECU reported · 015E",direct.sourceLabel)
        assertEquals("MAF estimate · 0110",estimated.sourceLabel)
        assertFalse(direct.fresh(999L))
        assertTrue(estimated.fresh(3000L))
        assertFalse(estimated.fresh(3001L))
    }

    @Test fun continuousIntegrationAcrossMethodChangesAndInvalidMafRejected() {
        val trip = NativeTrip()
        trip.observe(frame(0),0,command)
        val direct = trip.observe(frame(1000),1000,command)
        val firstMaf = trip.observe(ObdFrame(1500.0,100.0,
            fuelRate=NativeFuelRate.estimate(10.0,2000)),2000,command)
        val maf = NativeFuelRate.estimate(10.0,2000)!!
        assertEquals(direct.trip.getValue("trip.fuel")+(10.0+maf.litersPerHour)/2/3600,
            firstMaf.trip.getValue("trip.fuel"),1e-9)
        assertEquals(0L,trip.gapCount)
        val next = trip.observe(ObdFrame(1500.0,100.0,
            fuelRate=NativeFuelRate.estimate(10.0,3000)),3000,command)
        assertTrue(next.trip.getValue("trip.fuel") > firstMaf.trip.getValue("trip.fuel"))
        val back = trip.observe(frame(4000),4000,command)
        assertTrue(back.trip.getValue("trip.fuel") > next.trip.getValue("trip.fuel"))
        assertEquals(0L,trip.gapCount)
        for (bad in listOf(-1.0,0.0,Double.NaN,655.36,Double.POSITIVE_INFINITY))
            assertNull(NativeFuelRate.estimate(bad,4000))
        assertNull(NativeFuelRate.estimate(10.0,null))
    }

    @Test fun tinyFlowBoundsOnlyTheInstantReading() {
        val trip = NativeTrip()
        trip.observe(frame(0,0.02),0,command)
        val sample = trip.observe(frame(1000,0.02),1000,command).trip
        assertEquals(99.0,sample.getValue("fuel.instant_mpg"),0.0)
        assertEquals(0.02,sample.getValue("fuel.flow"),0.0)
        assertEquals(0.02/3600.0,sample.getValue("trip.fuel"),1e-12)
        assertTrue(sample.getValue("trip.mpg") > 99.0)
    }

    @Test fun idleBurnAndFuelCut() {
        val trip = NativeTrip()
        trip.observe(frame(0,3.6,0.0),0,command)
        val idle = trip.observe(frame(1000,3.6,0.0),1000,command)
        assertEquals(0.001,idle.trip.getValue("trip.fuel"),1e-9)
        assertEquals(0.0,idle.trip.getValue("fuel.instant_mpg"),0.0)
        val cut = trip.observe(frame(2000,0.0),2000,command)
        assertNull(cut.trip["fuel.instant_mpg"])
        assertEquals(0.0015,cut.trip.getValue("trip.fuel"),1e-9)
        assertEquals(cut.trip["trip.time"],trip.observe(frame(5000),5000,command).trip["trip.time"])
    }
}
