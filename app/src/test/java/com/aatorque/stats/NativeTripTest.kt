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
        assertEquals(10.0,step().trip.getValue("fuel.flow"),0.0)
        now = 100
        assertNull(step().trip["trip.fuel"])
        now = 300
        assertEquals(10.0*300/3600000,step().trip.getValue("trip.fuel"),1e-9)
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
