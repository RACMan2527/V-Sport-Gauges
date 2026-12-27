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

    @Test fun realTrackerSplitsCutoffsAndUsesIndependentDirectAndDerivedCounters() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val file = java.io.File(app.filesDir,"Fuel-Tracker.json")
        val epoch = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli()+3600000L
        val state = JSONObject().put("schema",3).put("completed",org.json.JSONArray())
            .put("miles",100.0).put("seconds",3600).put("gallons",5.0)
            .put("trip3",JSONObject().put("fuelCutoffEpochMs",epoch+1500L))
            .put("tripAccounting",JSONObject().put("tripBaselineMiles",42.0))
        file.writeText(state.toString())
        val tracker = FuelTracker(app,null)
        fun point(t: Long, miles: Double, gal: Double) = NativeAccounting.Counters(
            t,miles/0.621371192,t/1000.0,gal*3.785411784,20.0,miles/0.621371192,t,t==1000L)
        val points = listOf(point(1000L,0.02,0.001),point(2000L,0.04,0.003))
        tracker.nativeBatch(points,epoch,false)
        tracker.nativeBatch(points,epoch,true)
        val saved = JSONObject(file.readText())
        assertEquals(100.02,saved.getDouble("miles"),1e-9)
        assertEquals(5.002,saved.getDouble("gallons"),1e-9)
        assertEquals(0.001,saved.getJSONObject("daily").getDouble("gallons"),1e-9)
        val road = saved.getJSONObject("trip3")
        assertEquals(0.0005,road.getDouble("gallons"),1e-9)
        assertEquals(0.5,road.getDouble("seconds"),1e-9)
        assertEquals(0,saved.getJSONObject("tripAccounting").length())
        assertFalse(saved.has("nativeTripActive"))
    }
}
