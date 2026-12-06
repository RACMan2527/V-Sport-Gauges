package com.aatorque.stats

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import androidx.lifecycle.LiveData

/**
 * Owns projected display selection, Android Auto launch IPC, and launch lifecycle.
 * Shares the host service's existing connection observation and main-thread handler.
 * One instance per service lifetime; start/stop follow the service lifecycle.
 */
internal class AndroidAutoDisplayController(
    private val service: Service,
    private val handler: Handler,
    private val projection: LiveData<Int>
) {
    // Opt-in. Never attempt on an unsupported Android Auto host version.
    companion object {
        internal const val LAUNCH_PREFS = "aa_auto_launch"
        internal const val LAUNCH_ENABLED = "enabled"
        internal const val LAUNCH_RESPECT_LAST = "respect_last_display"

        fun autoLaunchRespectLast(context: android.content.Context): Boolean =
            context.getSharedPreferences(LAUNCH_PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean(LAUNCH_RESPECT_LAST, true)

        fun setAutoLaunchRespectLast(context: android.content.Context, enabled: Boolean) {
            context.getSharedPreferences(LAUNCH_PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(LAUNCH_RESPECT_LAST, enabled).apply()
            AppStateStore.changed(context)
        }

        fun autoLaunchEnabled(context: android.content.Context): Boolean =
            context.getSharedPreferences(LAUNCH_PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean(LAUNCH_ENABLED, false)
        fun setAutoLaunchEnabled(context: android.content.Context, enabled: Boolean) {
            context.getSharedPreferences(LAUNCH_PREFS, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(LAUNCH_ENABLED, enabled).apply()
            AppStateStore.changed(context)
        }
    }
    private val launchPrefs by lazy { service.getSharedPreferences(LAUNCH_PREFS, android.content.Context.MODE_PRIVATE) }
    private val launchPreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LAUNCH_ENABLED && !autoLaunchEnabled(service)) {
            cancelPendingLaunch()
        }
    }
    private fun cancelPendingLaunch() {
        launchGeneration++
        handler.removeCallbacks(launchRequest)
        handler.removeCallbacks(launchTimeout)
        releaseLaunchBinding()
    }
    private var launchAttempted = false
    @Volatile private var launchGeneration = 0
    private var launchBinding: android.content.ServiceConnection? = null
    private val launchWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private fun launchLog(message: String) {
        android.util.Log.i("VSportAutoLaunch", message)
        DiagnosticLog.event("AA_AUTO_LAUNCH", message)
    }
    private fun releaseLaunchBinding() {
        val connection = launchBinding ?: return
        launchBinding = null
        runCatching { service.unbindService(connection) }
    }
    private val launchTimeout = Runnable {
        launchGeneration++
        releaseLaunchBinding()
        launchLog("timeout; no retry this session")
    }
    private val launchRequest = Runnable {
        if (autoLaunchEnabled(service) &&
            projection.value == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_PROJECTION &&
            !PerformancePollingOwnership.isForeground() &&
            !AutoLaunchDisplayHistory.isForeground()) {
            launchOnce()
        } else {
            launchLog("skipped; projection ended or dashboard already foreground")
        }
    }
    private val projectionObserver = androidx.lifecycle.Observer<Int> { type ->
        if (type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_PROJECTION) {
            if (!launchAttempted) {
                SpeedLimitController.projectionStarted()
                SharedRoadGps.projectionStarted(service)
                launchAttempted = true
                val previous = AutoLaunchDisplayHistory.projectionStarted(service)
                if (previous != null && autoLaunchEnabled(service)) {
                    val respectLast = autoLaunchRespectLast(service)
                    if (AutoLaunchDisplayHistory.shouldLaunch(respectLast, previous.lastDisplayed)) {
                        launchLog("projection detected; scheduling one launch attempt delayMs=0 respectLast=$respectLast lastDisplayed=${previous.lastDisplayed ?: "unknown"}")
                        handler.post(launchRequest)
                    } else {
                        launchLog("skipped; Respect Last Display enabled; Gauges were not last displayed")
                    }
                }
            }
        } else if (type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_NOT_CONNECTED) {
            SpeedLimitController.projectionEnded()
            SharedRoadGps.projectionEnded()
            AutoLaunchDisplayHistory.projectionEnded(service)
            launchAttempted = false
            cancelPendingLaunch()
        }
    }

    private fun launchOnce() {
        val hostVersion = try {
            @Suppress("DEPRECATION")
            service.packageManager.getPackageInfo("com.google.android.projection.gearhead", 0).versionName
        } catch (e: Exception) {
            launchLog("host version unavailable: ${e.javaClass.simpleName}")
            return
        }
        if (hostVersion != "18.0.664264-release") {
            launchLog("unsupported host version=$hostVersion; stopped")
            return
        }
        val hostUid = try {
            @Suppress("DEPRECATION")
            service.packageManager.getApplicationInfo("com.google.android.projection.gearhead", 0).uid
        } catch (e: Exception) {
            launchLog("host UID unavailable: ${e.javaClass.simpleName}")
            return
        }
        val generation = ++launchGeneration
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName, binder: IBinder) {
                if (generation != launchGeneration || launchBinding !== this) return
                launchWorker.execute {
                    try {
                        if (generation != launchGeneration || !autoLaunchEnabled(service)) return@execute
                        requestAppDecorReady(binder, generation, hostUid)
                    } catch (e: Exception) {
                        completeLaunch(generation, "provider rejected: ${e.javaClass.simpleName}: ${e.message}")
                    }
                }
            }
            override fun onServiceDisconnected(name: android.content.ComponentName) {
                if (launchBinding === this) {
                    launchGeneration++
                    handler.removeCallbacks(launchTimeout)
                    releaseLaunchBinding()
                    launchLog("host disconnected; no retry")
                }
            }
            override fun onNullBinding(name: android.content.ComponentName) {
                onServiceDisconnected(name)
            }
            override fun onBindingDied(name: android.content.ComponentName) {
                onServiceDisconnected(name)
            }
        }
        val intent = Intent().setComponent(android.content.ComponentName(
            "com.google.android.projection.gearhead",
            "com.google.android.gearhead.appdecor.AppDecorService"))
        try {
            launchBinding = connection
            if (service.bindService(intent, connection, android.content.Context.BIND_AUTO_CREATE)) {
                launchLog("AppDecorService bind requested")
                handler.postDelayed(launchTimeout, 10000L)
            } else {
                launchBinding = null
                launchLog("AppDecorService bind returned false")
            }
        } catch (e: Exception) {
            launchBinding = null
            launchLog("bind rejected: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun completeLaunch(generation: Int, result: String) {
        handler.post {
            if (generation == launchGeneration) {
                cancelPendingLaunch()
                launchLog(result)
            }
        }
    }

    // AppDecorService.onBind returns the provider, not IAppDecorService.
    // APK's provider and ready callback both use transaction 1, one-way.
    private fun requestAppDecorReady(provider: IBinder, generation: Int, hostUid: Int) {
        val providerDescriptor = "com.google.android.gms.car.IAppDecorServiceProvider"
        val callbackDescriptor = "com.google.android.gms.car.IAppDecorServiceReadyCallback"
        val actual = provider.interfaceDescriptor
        launchLog("bound interface=$actual")
        if (actual != providerDescriptor) {
            completeLaunch(generation, "unexpected provider interface=$actual; stopped")
            return
        }
        val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
        val callback = object : android.os.Binder() {
            init { attachInterface(null, callbackDescriptor) }
            override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
                data.enforceInterface(callbackDescriptor)
                if (android.os.Binder.getCallingUid() != hostUid) return false
                val host = data.readStrongBinder()
                if (data.dataAvail() != 0) return false
                if (generation != launchGeneration || !delivered.compareAndSet(false, true)) return true
                // Move outbound calls off the Binder callback thread; cancellation and
                // executor shutdown are serialized with service lifecycle on the main thread.
                handler.post {
                    if (generation == launchGeneration && autoLaunchEnabled(service)) {
                        if (host == null) {
                            completeLaunch(generation, "provider returned null AppDecorService; stopped")
                        } else {
                            launchWorker.execute {
                                val result = try {
                                    if (generation != launchGeneration || !autoLaunchEnabled(service)) return@execute
                                    launchLog("AppDecorService ready callback received")
                                    requestProjectedLaunch(host, generation)
                                } catch (e: Exception) {
                                    "launch rejected: ${e.javaClass.simpleName}: ${e.message}"
                                }
                                completeLaunch(generation, result)
                            }
                        }
                    }
                }
                return true
            }
        }
        val request = android.os.Parcel.obtain()
        try {
            request.writeInterfaceToken(providerDescriptor)
            request.writeStrongBinder(callback)
            if (generation != launchGeneration || !autoLaunchEnabled(service)) return
            launchLog("requesting AppDecorService ready callback")
            if (!provider.transact(IBinder.FIRST_CALL_TRANSACTION, request, null, IBinder.FLAG_ONEWAY)) {
                completeLaunch(generation, "provider callback registration unsupported; stopped")
            }
        } finally {
            request.recycle()
        }
    }

    // Host protocol inspected in installed Android Auto 18.0.664264.
    // No UID impersonation, permission changes, or alternate region probing.
    private fun requestProjectedLaunch(host: IBinder, generation: Int): String {
        val appDecor = "com.google.android.gms.car.IAppDecorService"
        val systemUi = "com.google.android.gms.car.ISystemUiService"
        val actualHost = host.interfaceDescriptor
        if (actualHost != appDecor) return "unexpected AppDecor interface=$actualHost; stopped"
        launchLog("AppDecor interface verified; requesting primary region")
        val data = android.os.Parcel.obtain()
        val reply = android.os.Parcel.obtain()
        val ui = try {
            data.writeInterfaceToken(appDecor)
            data.writeInt(0) // primary car display from DHU log
            data.writeInt(0) // primary app region from DHU log
            if (!host.transact(11, data, reply, 0)) return "region transaction unsupported"
            reply.readException()
            reply.readStrongBinder()
        } finally {
            data.recycle()
            reply.recycle()
        } ?: return "no primary region controller; stopped"
        val actualUi = ui.interfaceDescriptor
        if (actualUi != systemUi) return "unexpected SystemUi interface=$actualUi; stopped"
        launchLog("SystemUi interface verified")
        if (generation != launchGeneration || !autoLaunchEnabled(service) ||
            PerformancePollingOwnership.isForeground() ||
            AutoLaunchDisplayHistory.isForeground()) return "cancelled or dashboard already foreground; stopped"
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory("com.google.android.gms.car.category.CATEGORY_PROJECTION")
            .setComponent(android.content.ComponentName(service, CarService::class.java))
            .putExtra(Intent.EXTRA_PACKAGE_NAME, service.packageName)
        val request = android.os.Parcel.obtain()
        val response = android.os.Parcel.obtain()
        try {
            request.writeInterfaceToken(systemUi)
            request.writeInt(1) // non-null Parcelable
            launch.writeToParcel(request, 0)
            launchLog("requesting startCarActivity for ${service.packageName}")
            if (!ui.transact(1, request, response, 0)) return "startCarActivity transaction unsupported"
            response.readException()
            return "startCarActivity request returned; check DHU for actual foreground result"
        } finally {
            request.recycle()
            response.recycle()
        }
    }

    fun start() {
        launchPrefs.registerOnSharedPreferenceChangeListener(launchPreferenceListener)
        projection.observeForever(projectionObserver)
    }

    fun stop() {
        projection.removeObserver(projectionObserver)
        SpeedLimitController.projectionEnded()
            SharedRoadGps.projectionEnded()
        launchPrefs.unregisterOnSharedPreferenceChangeListener(launchPreferenceListener)
        cancelPendingLaunch()
        launchWorker.shutdownNow()
    }
}
