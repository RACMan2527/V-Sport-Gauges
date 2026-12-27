package com.aatorque.stats

import org.json.JSONObject

/** Keep cumulative Torque counters separate from incremental Native Drive observations. */
internal object NativeTotals {
    fun detachTorque(state: JSONObject, today: JSONObject) {
        state.put("tripAccounting",JSONObject())
        for (key in listOf("tripBaselineMiles","tripBaselineSeconds","tripBaselineGallons",
            "tripFuelBaselineMiles","tripSampleEpochMs")) today.remove(key)
    }

    fun add(scope: JSONObject, deltas: List<NativeAccounting.Delta>, cutoff: Long) {
        val miles = scope.optDouble("miles",0.0)
        var distance = miles
        var matched = scope.optDouble("mpgMiles",miles)
        var seconds = scope.optDouble("seconds",0.0)
        var gallons = scope.optDouble("gallons",0.0)
        var covered = scope.optLong("nativeFuelMs",0L)
        for (part in deltas) {
            val d = part.after(cutoff)
            distance += d.miles
            seconds += d.seconds
            gallons += d.gallons
            matched += d.mpgMiles
            covered += d.fuelMs
        }
        scope.put("miles",distance).put("mpgMiles",matched).put("seconds",seconds)
            .put("gallons",gallons).put("nativeFuelMs",covered)
        if (covered > 0L) scope.put("fuelRateSeen",true)
    }
}
