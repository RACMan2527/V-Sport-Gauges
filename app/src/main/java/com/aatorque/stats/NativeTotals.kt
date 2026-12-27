package com.aatorque.stats

import org.json.JSONObject

/** Fence provider changes, including a restart after an interrupted Native drive. */
internal object NativeTotals {
    fun resetAnchors(state: JSONObject, today: JSONObject) {
        state.put("tripAccounting",JSONObject())
        for (key in listOf("tripBaselineMiles","tripBaselineSeconds","tripBaselineGallons",
            "tripFuelBaselineMiles","tripSampleEpochMs")) today.remove(key)
    }

    fun resumeTorque(state: JSONObject, today: JSONObject): Boolean {
        if (!state.optBoolean("nativeTripActive",false)) return false
        resetAnchors(state,today)
        state.remove("nativeTripActive")
        return true
    }
}
