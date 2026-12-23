package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class QueenPostInstallPolicyTest {
    @Test fun onlyVerifiedReplacementCanTriggerRestart() {
        assertTrue(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.9", 200, 150))
        assertFalse(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.9", 100, 150))
        assertFalse(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.8", 200, 150))
        assertFalse(QueenPostInstallPolicy.verified(null, 100, "3.29.9", 200, 150))
        assertFalse(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.9", 125, 150))
        assertFalse(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.9",
            150 + QueenPostInstallPolicy.INSTALL_WINDOW_MS + 1, 150))
    }

    @Test fun legacyQuickTransactionAndSameVersionReinstallAreSupported() {
        assertTrue(QueenPostInstallPolicy.verified("3.29.9", 100, "3.29.9", 200))
        assertTrue(QueenPostInstallPolicy.unclaimed(200, 100))
        assertFalse(QueenPostInstallPolicy.unclaimed(200, 200))
        assertFalse(QueenPostInstallPolicy.unclaimed(100, 200))
        assertTrue(QueenPostInstallPolicy.unclaimed(300, 200))
    }

    @Test fun oldVerifiedQuickTransactionCannotAuthorizeUnrelatedReinstall() {
        assertTrue(QueenPostInstallPolicy.verifiedQuick("launched", "3.29.9", 100, "3.29.9", 200, 0))
        assertTrue(QueenPostInstallPolicy.verifiedQuick("verified", "3.29.9", 100, "3.29.9", 200, 200))
        assertFalse(QueenPostInstallPolicy.verifiedQuick("verified", "3.29.9", 100, "3.29.9", 300, 200))
        assertFalse(QueenPostInstallPolicy.verifiedQuick("cancelled", "3.29.9", 100, "3.29.9", 200, 0))
    }

    @Test fun freshCoreAloneDoesNotVerifyCustomDelivery() {
        val check = QueenPostInstallDelivery()
        assertNull(check.observe(0, false, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(1000, true, emptySet(), setOf("221000,0"), setOf("221000,0")))
        assertNull(check.observe(4000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(10000, true, emptySet(), setOf("221000,0"), setOf("221000,0")))
        assertNull(check.observe(11000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(20999, true, emptySet(), setOf("221000,0"), emptySet()))
        assertEquals("verified_fresh_core_and_custom",
            check.observe(21000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(22000, true, emptySet(), setOf("221000,0"), emptySet()))
    }

    @Test fun interruptedOrChangedCustomInventoryRequiresNewStableInterval() {
        val check = QueenPostInstallDelivery()
        assertNull(check.observe(1000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(9000, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(10000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertNull(check.observe(19000, true, emptySet(), setOf("221000,0", "e10000,0"), emptySet()))
        assertNull(check.observe(28999, true, emptySet(), setOf("221000,0", "e10000,0"), emptySet()))
        assertEquals("verified_fresh_core_and_custom", check.observe(29000, true, emptySet(),
            setOf("221000,0", "e10000,0"), emptySet()))
    }

    @Test fun recurring29SecondTransportLossCannotPostponeVerificationForever() {
        val check = QueenPostInstallDelivery()
        val core = setOf("0c,0")
        val custom = setOf("221000,0")
        assertNull(check.observe(0, true, core, custom, custom))
        assertNull(check.observe(12000, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(29000, true, core, custom, custom))
        assertNull(check.observe(41000, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(58000, true, core, custom, custom))
        assertEquals("not_verified_interrupted", check.observe(70000, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(99000, true, core, custom, custom))
    }

    @Test fun parkedInstallationAwaitsFirstEngineOperationWithoutFalseFailure() {
        val check = QueenPostInstallDelivery()
        assertNull(check.observe(0, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(600000, false, emptySet(), emptySet(), emptySet()))
        assertNull(check.observe(610000, true, emptySet(), setOf("221000,0"), emptySet()))
        assertEquals("verified_fresh_core_and_custom",
            check.observe(620000, true, emptySet(), setOf("221000,0"), emptySet()))
    }

    @Test fun boundedVerificationReportsMissingOrUnobservedCustomHonestly() {
        val missing = QueenPostInstallDelivery()
        assertNull(missing.observe(1000, true, setOf("0c,0"), setOf("221000,0"), setOf("221000,0")))
        assertEquals("not_verified", missing.observe(61000, true, emptySet(), setOf("221000,0"), setOf("221000,0")))
        val noCustom = QueenPostInstallDelivery()
        assertNull(noCustom.observe(1000, true, emptySet(), emptySet(), emptySet()))
        assertEquals("verified_core_custom_not_observed", noCustom.observe(61000, true, emptySet(), emptySet(), emptySet()))
    }
}
