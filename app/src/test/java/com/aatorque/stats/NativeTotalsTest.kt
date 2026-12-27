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
    @Test fun handoffClearsOnlyAnchorsAndCutoffsSplitIndependentScopes() {
        val tank = JSONObject().put("miles",100.0).put("gallons",5.0)
            .put("tripAccounting",JSONObject().put("tripBaselineMiles",42.0))
        val daily = JSONObject().put("tripBaselineGallons",7.0).put("miles",15.0)
        val road = JSONObject().put("fuelCutoffEpochMs",1500L)
        NativeTotals.detachTorque(tank,daily)
        val deltas = listOf(NativeAccounting.Delta(1000,2000,0.02,1.0),
            NativeAccounting.Delta(1000,2000,gallons=0.001,mpgMiles=0.01,fuelMs=1000))
        NativeTotals.add(tank,deltas,0)
        NativeTotals.add(road,deltas,1500)
        NativeTotals.add(daily,deltas,2000)
        val restored = JSONObject(tank.toString())
        assertEquals(0,restored.getJSONObject("tripAccounting").length())
        assertFalse(daily.has("tripBaselineGallons"))
        assertEquals(100.02,restored.getDouble("miles"),1e-9)
        assertEquals(100.01,restored.getDouble("mpgMiles"),1e-9)
        assertEquals(5.001,restored.getDouble("gallons"),1e-9)
        assertEquals(0.0005,road.getDouble("gallons"),1e-9)
        assertEquals(0.5,road.getDouble("seconds"),1e-9)
        assertEquals(500L,road.getLong("nativeFuelMs"))
        assertEquals(15.0,daily.getDouble("miles"),0.0)
        assertFalse(daily.optBoolean("fuelRateSeen"))
    }
}
