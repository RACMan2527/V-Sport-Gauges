package com.aatorque.stats

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE,application=android.app.Application::class)
class NativeTotalsTest {
    @Test fun interruptedNativeSessionCannotSupplyTorqueBaselines() {
        val tank = JSONObject().put("miles",100.0).put("gallons",5.0)
            .put("nativeTripActive",true).put("tripAccounting",JSONObject().put("tripBaselineMiles",42.0))
        val daily = JSONObject().put("tripBaselineGallons",7.0).put("miles",15.0)
        val restored = JSONObject(tank.toString())
        assertTrue(NativeTotals.resumeTorque(restored,daily))
        assertFalse(NativeTotals.resumeTorque(restored,daily))
        assertEquals(0,restored.getJSONObject("tripAccounting").length())
        assertFalse(daily.has("tripBaselineGallons"))
        assertEquals(100.0,restored.getDouble("miles"),0.0)
        assertEquals(5.0,restored.getDouble("gallons"),0.0)
        assertEquals(15.0,daily.getDouble("miles"),0.0)
    }

    @Test fun originalFuelInterfaceReadsLitersAndPairsTokensAcrossFrameChanges() {
        val raw = listOf("src/main/assets/","app/src/main/assets/").map {
            java.io.File(it+UniversalPidCatalog.ASSET)
        }.first { it.isFile }.readText()
        val plan = DashboardAssociations(UniversalPidCatalog.parse(raw),TripSnapshot.ids.toSet())
        val wall = 1780000000000L
        fun batch(at: Long,liters: Double) = SourceBatch(plan,NativeFeed.Frame(
            ObdFrame(800.0,0.0,trip=mapOf("trip.fuel" to liters,"trip.distance" to 1.0,
                "trip.time" to 10.0,"trip.mpg" to 20.0,"fuel.flow" to 2.5)),at,wall+at))
        val prior = NativeFeed.active
        try {
            NativeFeed.active = true
            NativeSource.batch = batch(1000L,0.5)
            val api = NativeSource.client()
            val ids = TripSnapshot.ids
            val values = TorquePidSource.readValues(api,ids)
            NativeSource.batch = batch(2000L,0.6)
            assertEquals(0.5,values[3],0.0)
            assertEquals(wall+1000L,TorquePidSource.readUpdateTimes(api,ids)[3])
            assertEquals(wall+2000L,TorquePidSource.readUpdateTimes(api,ids)[3])
            assertEquals("L",TorquePidSource.readMetadata(api,ids)[3].split(",")[2])
            assertEquals("L/h",TorquePidSource.readMetadata(api,ids)[4].split(",")[2])
            assertFalse(FuelTracker::class.java.declaredMethods.any { it.name.startsWith("nativeBatch") })
            NativeFeed.active = false
            assertFalse(api.isConnectedToECU)
        } finally {
            NativeSource.batch = null
            NativeFeed.active = prior
        }
    }
}
