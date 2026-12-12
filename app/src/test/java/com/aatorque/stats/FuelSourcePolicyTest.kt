package com.aatorque.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuelSourcePolicyTest {
    @Test fun healthyBackgroundDoesNotConsultDashboard() {
        val selected = FuelSourcePolicy.select({ "background" }, { error("fallback consulted") })
        assertEquals(FuelSourcePolicy.Owner.BACKGROUND, selected.owner)
        assertEquals("background", selected.source)
    }

    @Test fun dashboardIsFallbackOnlyUntilBackgroundRecovers() {
        var primary: String? = null
        val fallback = { "dashboard" }
        assertEquals(FuelSourcePolicy.Owner.DASHBOARD_FALLBACK,
            FuelSourcePolicy.select({ primary }, fallback).owner)
        primary = "background"
        assertEquals(FuelSourcePolicy.Owner.BACKGROUND,
            FuelSourcePolicy.select({ primary }, fallback).owner)
        assertEquals(FuelSourcePolicy.Owner.BACKGROUND,
            FuelSourcePolicy.select({ primary }, { null }).owner)
    }

    @Test fun noConnectedApiMeansNoOwner() {
        val selected = FuelSourcePolicy.select<String>({ null }, { null })
        assertEquals(FuelSourcePolicy.Owner.NONE, selected.owner)
        assertNull(selected.source)
    }
}
