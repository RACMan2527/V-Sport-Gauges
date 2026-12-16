package com.aatorque.stats

import com.aatorque.prefs.QueenAutoApprovePolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueenAutoApprovePolicyTest {
    private val dialog = listOf(
        "V-Sport Gauges",
        "Do you want to update this app?",
        "Cancel",
        "Update"
    )

    @Test fun permitsOnlyExactArmedInstallerAndDialog() {
        assertTrue(QueenAutoApprovePolicy.permits(100, 200, "installer", "installer", dialog))
        assertFalse(QueenAutoApprovePolicy.permits(201, 200, "installer", "installer", dialog))
        assertFalse(QueenAutoApprovePolicy.permits(100, 200, "installer", "other", dialog))
        assertFalse(QueenAutoApprovePolicy.permits(100, 200, "installer", "installer", listOf("Update")))
        assertFalse(QueenAutoApprovePolicy.permits(
            100, 200, "installer", "installer",
            listOf("Another App", "Do you want to update this app?", "Cancel", "Update")
        ))
    }
}
