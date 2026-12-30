package com.aatorque.stats

import org.junit.Assert.*
import org.junit.Test

class QueenPostInstallPolicyTest {
    @Test fun onlyVerifiedReplacementMatchesInstallReceipt() {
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
}
