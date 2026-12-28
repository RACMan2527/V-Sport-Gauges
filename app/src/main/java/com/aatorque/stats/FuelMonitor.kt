package com.aatorque.stats

import android.content.Context

/** Exactly one fuel sampler and file writer per app process. */
object FuelMonitor {
    private var tracker: FuelTracker? = null
    @Volatile private var suspended = false
    private var witnessedDisconnect = false
    fun workerPermitted(): Boolean = !suspended
    @Synchronized fun connectionChanged(connected: Boolean) {
        if (!connected) witnessedDisconnect = true
        if (suspended == !connected) return
        suspended = !connected
        if (connected) {
            tracker?.let {
                witnessedDisconnect = false
                it.start()
            }
        } else tracker?.suspendDisconnected()
    }
    @Synchronized fun active(): Boolean = tracker != null
    @Synchronized fun ensureWorkerRunning() {
        if (suspended) return
        val current = tracker ?: return
        if (!current.workerRunning()) {
            DiagnosticLog.event("BACKGROUND_WORKER_RESTART", "op=fuel_monitor reason=worker_terminated")
            current.start()
        }
    }

    @Synchronized fun rollingValue(id: String): Double? = tracker?.rollingValue(id)
    @Synchronized fun dailyValue(id: String): Double? = tracker?.dailyValue(id)
    @Synchronized fun trip3Value(id: String): Double? = tracker?.trip3Value(id)
    @Synchronized fun tankValue(id: String): Double? = tracker?.tankValue(id)
    @Synchronized fun resetTrip3() { tracker?.resetTrip3() }
    private var dashboardSource: TelemetryService? = null
    private var backgroundSource: TelemetryService? = null

    @Synchronized fun dashboardOpen(context: Context, source: TelemetryService): FuelTracker {
        dashboardSource = source
        return ensure(context)
    }

    @Synchronized fun dashboardClosed() {
        dashboardSource = null
        updateSourcesOrClose()
    }

    @Synchronized fun backgroundOpen(context: Context, source: TelemetryService) {
        backgroundSource = source
        ensure(context)
    }

    @Synchronized fun backgroundClosed() {
        backgroundSource = null
        updateSourcesOrClose()
    }

    private fun updateSourcesOrClose() {
        if (backgroundSource != null || dashboardSource != null) {
            tracker?.setTelemetrySources(backgroundSource, dashboardSource)
        } else {
            tracker?.close()
            tracker = null
        }
    }

    private fun ensure(context: Context): FuelTracker {
        val active = tracker ?: FuelTracker(context.applicationContext,
            checkNotNull(backgroundSource ?: dashboardSource)).also {
            tracker = it
            it.setTelemetrySources(backgroundSource, dashboardSource)
            if (witnessedDisconnect) it.armRemoteStartAfterDisconnect()
            if (!suspended) {
                witnessedDisconnect = false
                it.start()
            }
        }
        active.setTelemetrySources(backgroundSource, dashboardSource)
        return active
    }
}
