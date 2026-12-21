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
 * One successful lookup at process startup and once per new AA projection.
 * Overlapping requests coalesce. Network availability and bounded backoff wake
 * pending work; there is no periodic check after success and no PID dependency.
 * All coordination and notice state are confined to the main thread.
 */
object StartupReleaseMonitor {
    private val status = StartupReleaseStatus()
    private var started = false
    private var worker: Job? = null
    private var retryDelayMs = 5_000L
    private var waitingForNetwork = false
    private lateinit var scope: CoroutineScope
    private lateinit var connectivity: ConnectivityManager

    fun start(context: Context, scope: CoroutineScope) {
        if (started) return
        started = true
        this.scope = scope
        connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = schedule()
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = schedule()
        }, Handler(Looper.getMainLooper()))
        request("process")
    }

    fun projectionStarted() {
        if (started) request("projection")
    }

    private fun request(source: String) {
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
    }

    fun manualResult(result: QueenInstaller.ReleaseState) {
        when (result) {
            is QueenInstaller.ReleaseState.Available -> status.manualResult(result.versionName, !result.reinstall)
            is QueenInstaller.ReleaseState.NoUpdate -> status.manualResult(result.versionName, false)
            is QueenInstaller.ReleaseState.Failed -> Unit
        }
    }

    fun visible(now: Long) = status.visible(now)
    fun pulsing(now: Long) = status.pulsing(now)
    fun description() = if (status.updateAvailable) "Update available: ${status.versionName}" else "No newer release available"
    fun displayed(now: Long) {
        if (status.displayed(now)) {
            DiagnosticLog.event("STARTUP_RELEASE", "icon_displayed release=${status.versionName} update=${status.updateAvailable}")
        }
    }
}
