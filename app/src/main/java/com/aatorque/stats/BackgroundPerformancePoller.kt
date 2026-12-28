package com.aatorque.stats

import android.content.Context
import com.aatorque.prefs.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Polls only the saved first dashboard when Dashboard 1 is not visible. */
class BackgroundPerformancePoller(
    private val context: Context,
    private val telemetry: TelemetryService,
    private val scope: CoroutineScope
) {
    private var refresher: GaugeRefresher? = null
    private var startup: Job? = null
    private var active = false

    fun requiredPids(): Set<String> = refresher?.data?.values?.mapNotNull { it.pid }
        ?.filter { VirtualPid.find(it) == null }?.toSet().orEmpty()

    fun isActive(): Boolean = active

    fun ensureHealthy() {
        if (active && refresher?.hasTerminatedTimers() == true) {
            DiagnosticLog.event("BACKGROUND_WORKER_RESTART", "op=dashboard_one reason=timer_terminated")
            stop("timer_terminated")
        }
    }

    fun start(reason: String) {
        if (active || startup != null || !PerformancePollingOwnership.shouldPollDashboardOne()) return
        startup = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val settings = context.dataStore.data.first()
                if (!PerformancePollingOwnership.shouldPollDashboardOne()) return@launch
                val first = settings.screensList.firstOrNull() ?: return@launch
                val polling = GaugeRefresher("background")
                polling.initialize(context)
                first.gaugesList.forEachIndexed { index, display ->
                    polling.populateQuery(index, 0, display)
                }
                first.displaysList.forEachIndexed { index, display ->
                    polling.populateQuery(index + DashboardFragment.DISPLAY_OFFSET, 0, display)
                }
                val horizontal = first.horizontalGauge
                if (!horizontal.disabled && horizontal.pid.isNotBlank()) {
                    polling.populateQuery(7, 0, horizontal)
                }
                if (!PerformancePollingOwnership.shouldPollDashboardOne()) return@launch
                refresher = polling
                active = true
                polling.makeExecutors(telemetry)
                DiagnosticLog.event("BACKGROUND_PERFORMANCE_START", "reason=$reason dashboard=1 pids=${polling.data.values.count { it.pid != null }}")
            } catch (e: Exception) {
                refresher?.closeBackground()
                refresher = null
                active = false
                DiagnosticLog.event("BACKGROUND_PERFORMANCE_ERROR", e.javaClass.simpleName)
            } finally {
                startup = null
            }
        }
        startup?.start()
    }

    fun stop(reason: String) {
        val wasStarting = startup != null
        startup?.cancel()
        startup = null
        if (active || wasStarting) DiagnosticLog.event("BACKGROUND_PERFORMANCE_STOP", "reason=$reason")
        active = false
        refresher?.closeBackground()
        refresher = null
    }
}
