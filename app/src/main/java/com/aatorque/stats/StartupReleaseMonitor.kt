package com.aatorque.stats

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.aatorque.prefs.QueenInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lookup at process startup and every new AA projection. While projected and
 * no update is known, recheck at five-minute intervals. Stop when an update is
 * found or projection ends; overlapping requests coalesce and network/backoff
 * wake pending work. No PID or dashboard dependency.
 * All coordination and notice state are confined to the main thread.
 */
object StartupReleaseMonitor {
    private val status = StartupReleaseStatus()
    private val handler = Handler(Looper.getMainLooper())
    private var started = false
    private var worker: Job? = null
    private var retryDelayMs = 5_000L
    private var waitingForNetwork = false
    private lateinit var scope: CoroutineScope
    private lateinit var connectivity: ConnectivityManager
    private val refresh = Runnable {
        if (status.requestRefresh()) {
            retryDelayMs = 5_000L
            waitingForNetwork = false
            DiagnosticLog.event("STARTUP_RELEASE", "pending source=projection_refresh installed=${BuildConfig.VERSION_NAME}")
            schedule()
        }
    }

    fun start(context: Context, scope: CoroutineScope) {
        if (started) return
        started = true
        this.scope = scope
        connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = schedule()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = schedule()
        }, handler)
        request("process")
    }

    fun projectionStarted() {
        if (started && status.projectionStarted()) request("projection")
    }

    fun projectionEnded() {
        handler.removeCallbacks(refresh)
        if (status.projectionEnded()) cancelRefreshWorker()
    }

    private fun scheduleRefresh() {
        handler.removeCallbacks(refresh)
        status.refreshDelayMs()?.let { handler.postDelayed(refresh, it) }
    }

    private fun cancelRefreshWorker() {
        worker?.cancel()
        worker = null
        waitingForNetwork = false
    }

    private fun request(source: String) {
        handler.removeCallbacks(refresh)
        if (status.request()) {
            retryDelayMs = 5_000L
            waitingForNetwork = false
            DiagnosticLog.event("STARTUP_RELEASE", "pending source=$source installed=${BuildConfig.VERSION_NAME}")
        } else {
            DiagnosticLog.event("STARTUP_RELEASE", "coalesced source=$source installed=${BuildConfig.VERSION_NAME}")
        }
        schedule()
    }

    private fun schedule() {
        if (!status.pending || worker?.isActive == true) return
        worker = scope.launch(Dispatchers.Main) {
            while (status.pending) {
                val capabilities = connectivity.activeNetwork?.let { connectivity.getNetworkCapabilities(it) }
                if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) {
                    if (!waitingForNetwork) DiagnosticLog.event("STARTUP_RELEASE", "waiting_for_validated_network")
                    waitingForNetwork = true
                    break
                }
                waitingForNetwork = false
                DiagnosticLog.event("STARTUP_RELEASE", "checking installed=${BuildConfig.VERSION_NAME}")
                when (val result = withContext(Dispatchers.IO) { QueenInstaller.checkLatestRelease() }) {
                    is QueenInstaller.ReleaseState.Available -> complete(result.versionName, !result.reinstall)
                    is QueenInstaller.ReleaseState.NoUpdate -> complete(result.versionName, false)
                    is QueenInstaller.ReleaseState.Failed -> {
                        // Mid-session checks stay low-frequency even when GitHub is unavailable.
                        if (status.cancelRefresh()) {
                            DiagnosticLog.event("STARTUP_RELEASE", "projection_refresh_failed reason=${result.reason}; next=300000ms")
                            scheduleRefresh()
                            break
                        }
                        DiagnosticLog.event("STARTUP_RELEASE", "retry reason=${result.reason}")
                        delay(retryDelayMs)
                        retryDelayMs = (retryDelayMs * 2).coerceAtMost(300_000L)
                    }
                }
            }
        }
    }

    private fun complete(version: String, available: Boolean) {
        status.complete(version, available)
        DiagnosticLog.event("STARTUP_RELEASE", "success installed=${BuildConfig.VERSION_NAME} release=$version update=$available")
        scheduleRefresh()
    }

    fun manualResult(result: QueenInstaller.ReleaseState) {
        val superseded = when (result) {
            is QueenInstaller.ReleaseState.Available -> status.manualResult(result.versionName, !result.reinstall)
            is QueenInstaller.ReleaseState.NoUpdate -> status.manualResult(result.versionName, false)
            is QueenInstaller.ReleaseState.Failed -> return
        }
        if (superseded) cancelRefreshWorker()
        scheduleRefresh()
    }

    fun visible() = status.visible()
    fun pulsing(now: Long) = status.pulsing(now)
    fun description() = if (status.updateAvailable) "Update available: ${status.versionName}" else "No newer release available"
    fun displayed(now: Long) {
        if (status.displayed(now)) {
            DiagnosticLog.event("STARTUP_RELEASE", "icon_displayed release=${status.versionName} update=${status.updateAvailable}")
        }
    }
}
