package com.aatorque.stats

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformancePollingOwnershipTest {
    @After fun cleanup() {
        PerformancePollingOwnership.unregisterBackgroundChange()
        PerformancePollingOwnership.foregroundClosed()
    }

    @Test fun foregroundVisibilityWithoutConfiguredPollingDoesNotStopBackground() {
        PerformancePollingOwnership.foregroundOpened()
        PerformancePollingOwnership.foregroundDashboardChanged(0)
        assertTrue(PerformancePollingOwnership.shouldPollDashboardOne())
        PerformancePollingOwnership.foregroundPollingStarting()
        assertFalse(PerformancePollingOwnership.shouldPollDashboardOne())
    }

    @Test fun otherDashboardAndPauseImmediatelyReleaseOwnership() {
        PerformancePollingOwnership.foregroundOpened()
        PerformancePollingOwnership.foregroundDashboardChanged(0)
        PerformancePollingOwnership.foregroundPollingStarting()
        PerformancePollingOwnership.foregroundDashboardChanged(3)
        PerformancePollingOwnership.foregroundPollingStarting()
        assertTrue(PerformancePollingOwnership.shouldPollDashboardOne())
        PerformancePollingOwnership.foregroundDashboardChanged(0)
        PerformancePollingOwnership.foregroundPollingStarting()
        assertFalse(PerformancePollingOwnership.shouldPollDashboardOne())
        var released = false
        PerformancePollingOwnership.registerBackgroundChange {
            released = PerformancePollingOwnership.shouldPollDashboardOne()
        }
        PerformancePollingOwnership.foregroundClosed()
        assertTrue(released)
    }
}
