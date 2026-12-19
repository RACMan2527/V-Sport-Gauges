package com.aatorque.stats

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import com.aatorque.prefs.QueenInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One SUCCESSFUL Queen release lookup per process. Connectivity changes wake pending work;
 * transient server failures use bounded backoff, never a tight polling loop.
 */
object StartupReleaseMonitor {
    @Volatile var updateAvailable: Boolean = false
        private set
    @Volatile var detectedAtMs: Long = -1L
        private set
    @Volatile var completed: Boolean = false
        private set
    private var started = false
    private var appContext: Context? = null
    private var worker: Job? = null
    private var retryDelayMs = 5_000L
    private lateinit var connectivity: ConnectivityManager

    @Synchronized
    fun start(context: Context, scope: CoroutineScope) {
        if (started) return
        started = true
        appContext = context.applicationContext
        DiagnosticLog.event("STARTUP_RELEASE", "pending installed=${BuildConfig.VERSION_NAME}")
        connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        connectivity.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = schedule(scope)
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) schedule(scope)
            }
        })
        schedule(scope)
    }

    @Synchronized
    private fun schedule(scope: CoroutineScope) {
        if (completed || worker?.isActive == true) return
        worker = scope.launch(Dispatchers.IO) {
            while (!completed) {
                val network = connectivity.activeNetwork
                val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
                if (capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) break
                DiagnosticLog.event("STARTUP_RELEASE", "checking installed=${BuildConfig.VERSION_NAME}")
                when (val result = QueenInstaller.checkLatestRelease()) {
                    is QueenInstaller.ReleaseState.Available -> {
                        updateAvailable = !result.reinstall
                        if (updateAvailable) detectedAtMs = SystemClock.elapsedRealtime()
                        completed = true
                        DiagnosticLog.event("STARTUP_RELEASE", "success installed=${BuildConfig.VERSION_NAME} release=${result.versionName} update=$updateAvailable")
                    }
                    is QueenInstaller.ReleaseState.NoUpdate -> {
                        updateAvailable = false
                        completed = true
                        DiagnosticLog.event("STARTUP_RELEASE", "success installed=${BuildConfig.VERSION_NAME} release=${result.versionName} update=false")
                    }
                    is QueenInstaller.ReleaseState.Failed -> {
                        DiagnosticLog.event("STARTUP_RELEASE", "retry reason=${result.reason}")
                        delay(retryDelayMs)
                        retryDelayMs = (retryDelayMs * 2).coerceAtMost(300_000L)
                    }
                }
            }
        }
    }
}
