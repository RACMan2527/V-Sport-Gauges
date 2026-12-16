package com.aatorque.stats

import com.aatorque.prefs.QueenInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueenReleaseVersionTest {
    @Test fun sameReleaseCanBeReinstalled() {
        assertEquals(0, QueenInstaller.compareReleaseVersions("3.27.2", "3.27.2"))
    }

    @Test fun newerAndOlderVersionsAreDistinguishedNumerically() {
        assertEquals(1, QueenInstaller.compareReleaseVersions("3.27.10", "3.27.2"))
        assertEquals(-1, QueenInstaller.compareReleaseVersions("3.26.99", "3.27.2"))
        assertEquals(1, QueenInstaller.compareReleaseVersions("4.0.0", "3.27.2"))
        assertNull(QueenInstaller.compareReleaseVersions("latest", "3.27.2"))
    }
}
