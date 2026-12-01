package com.aatorque.stats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.aatorque.prefs.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Phone foreground service: independent of Android Auto dashboard lifecycle. */
class BackgroundFuelService : Service() {
    private val torque = TorqueService(quietReconnectLogs = true)
    private val performanceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val performance by lazy { BackgroundPerformancePoller(this, torque, performanceScope) }
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: String? = null
    private val watchdog = PidAvailabilityWatchdog()
    private val projection by lazy { androidx.car.app.connection.CarConnection(this).type }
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
    private val launchPrefs by lazy { getSharedPreferences(LAUNCH_PREFS, MODE_PRIVATE) }
    private val launchPreferenceListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == LAUNCH_ENABLED && !autoLaunchEnabled(this)) {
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
        runCatching { unbindService(connection) }
    }
    private val launchTimeout = Runnable {
        launchGeneration++
        releaseLaunchBinding()
        launchLog("timeout; no retry this session")
    }
    private val launchRequest = Runnable {
        if (autoLaunchEnabled(this) &&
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
                launchAttempted = true
                val previous = AutoLaunchDisplayHistory.projectionStarted(this)
                if (previous != null && autoLaunchEnabled(this)) {
                    val respectLast = autoLaunchRespectLast(this)
                    if (AutoLaunchDisplayHistory.shouldLaunch(respectLast, previous.lastDisplayed)) {
                        launchLog("projection detected; scheduling one launch attempt delayMs=0 respectLast=$respectLast lastDisplayed=${previous.lastDisplayed ?: "unknown"}")
                        handler.post(launchRequest)
                    } else {
                        launchLog("skipped; Respect Last Display enabled; Gauges were not last displayed")
                    }
                }
            }
        } else if (type == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_NOT_CONNECTED) {
            AutoLaunchDisplayHistory.projectionEnded(this)
            launchAttempted = false
            cancelPendingLaunch()
        }
    }

    private fun launchOnce() {
        val hostVersion = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo("com.google.android.projection.gearhead", 0).versionName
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
            packageManager.getApplicationInfo("com.google.android.projection.gearhead", 0).uid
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
                        if (generation != launchGeneration || !autoLaunchEnabled(this@BackgroundFuelService)) return@execute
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
            if (bindService(intent, connection, BIND_AUTO_CREATE)) {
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
                    if (generation == launchGeneration && autoLaunchEnabled(this@BackgroundFuelService)) {
                        if (host == null) {
                            completeLaunch(generation, "provider returned null AppDecorService; stopped")
                        } else {
                            launchWorker.execute {
                                val result = try {
                                    if (generation != launchGeneration || !autoLaunchEnabled(this@BackgroundFuelService)) return@execute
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
            if (generation != launchGeneration || !autoLaunchEnabled(this)) return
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
        if (generation != launchGeneration || !autoLaunchEnabled(this) ||
            PerformancePollingOwnership.isForeground() ||
            AutoLaunchDisplayHistory.isForeground()) return "cancelled or dashboard already foreground; stopped"
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory("com.google.android.gms.car.category.CATEGORY_PROJECTION")
            .setComponent(android.content.ComponentName(this, CarService::class.java))
            .putExtra(Intent.EXTRA_PACKAGE_NAME, packageName)
        val request = android.os.Parcel.obtain()
        val response = android.os.Parcel.obtain()
        try {
            request.writeInterfaceToken(systemUi)
            request.writeInt(1) // non-null Parcelable
            launch.writeToParcel(request, 0)
            launchLog("requesting startCarActivity for $packageName")
            if (!ui.transact(1, request, response, 0)) return "startCarActivity transaction unsupported"
            response.readException()
            return "startCarActivity request returned; check DHU for actual foreground result"
        } finally {
            request.recycle()
            response.recycle()
        }
    }
    private val recoveryWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val recoveryBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var recoveryGeneration = 0L
    private var requiredGaugePids = emptySet<String>()
    private fun recoverPids(attempt: Int, missing: Set<String>) {
        if (!recoveryBusy.compareAndSet(false, true)) return
        val generation = recoveryGeneration
        val api = torque.torqueService ?: run { recoveryBusy.set(false); return }
        DiagnosticLog.event("PID_RECOVERY_ATTEMPT", "attempt=$attempt missing=${missing.joinToString(";")} method=standard_refresh")
        if (PerformancePollingOwnership.shouldPollDashboardOne()) { performance.stop(); performance.start() }
        recoveryWorker.execute {
            try {
                if (generation != recoveryGeneration || !api.isConnectedToECU) return@execute
                // Torque AIDL documents this legacy call as requesting ECU refresh.
                // Only standard Mode 01 PIDs with header 0 are unambiguous here.
                val active = runCatching { api.listActivePIDs().toSet() }.getOrDefault(emptySet())
                DiagnosticLog.event("PID_RECOVERY_INVENTORY", "missingActive=${missing.filter { it in active }.joinToString(";")}")
                missing.filter { it.matches(Regex("[0-9a-fA-F]{2},0")) }.forEach { pid ->
                    if (generation == recoveryGeneration && api.isConnectedToECU)
                        runCatching { api.getValueForPid(("01" + pid.substringBefore(',')).toLong(16), true) }
                }
            } catch (e: Exception) { DiagnosticLog.event("PID_RECOVERY_ERROR", e.javaClass.simpleName) }
            finally { recoveryBusy.set(false) }
        }
    }
    private var attemptedAt = 0L
    private val apl by lazy { AplController(this, torque) }
    private val engineWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val engineBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    private var lastEnginePoll = -2000L
    private var lastEngineDiagnostic: String? = null
    @Volatile private var engineConnectionGeneration = 0L
    private fun monitorEngine(connected: Boolean, now: Long) {
        EngineState.connection(connected)
        if (!connected) { engineConnectionGeneration++; return }
        if ((FuelMonitor.active() && EngineState.hasFreshRpm(now)) || now - lastEnginePoll < 2000L || !engineBusy.compareAndSet(false, true)) return
        lastEnginePoll = now
        val generation = engineConnectionGeneration
        engineWorker.execute {
            try {
                val ts = torque.torqueService
                if (ts != null && ts.isConnectedToECU) {
                    val rpm = ts.getPIDValuesAsDouble(arrayOf("0c,0")).firstOrNull()
                    val token = ts.getPIDUpdateTime(arrayOf("0c,0")).firstOrNull() ?: 0L
                    if (generation == engineConnectionGeneration && ts.isConnectedToECU)
                        EngineState.observe(rpm, token, SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
            } catch (_: Exception) { } finally { engineBusy.set(false) }
        }
    }
    private var fuelOpened = false
    private var fuelReadyCheckedAt = -30_000L
    private fun activateFuelIfReady(now: Long) {
        if (fuelOpened || now - fuelReadyCheckedAt < 30_000L) return
        fuelReadyCheckedAt = now
        if (!getSharedPreferences("background_fuel_activation", MODE_PRIVATE).getBoolean("test_dashboard_viewed", false)) return
        if (listOf("Fuel-Tracker.json", "Fuel-Up-History.csv").any { PublicDocuments.fuelAccessError(this, it) != null }) return
        FuelMonitor.backgroundOpen(this, torque)
        fuelOpened = true
        PerformancePollingOwnership.registerBackgroundStop { performance.stop() }
    }
    private val check = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val api = torque.torqueService
            val state = when {
                api == null -> "TORQUE_UNAVAILABLE"
                try { api.isConnectedToECU } catch (_: Exception) { false } -> "ECU_CONNECTED"
                else -> "ECU_DISCONNECTED"
            }
            if (state != lastState) {
                recoveryGeneration++
                watchdog.reset()
                requiredGaugePids = emptySet()
            }
            activateFuelIfReady(now)
            monitorEngine(state == "ECU_CONNECTED", now)
            val engineDiagnostic = "state=${EngineState.state(now)} reason=${EngineState.stopReason()}"
            if (engineDiagnostic != lastEngineDiagnostic) {
                DiagnosticLog.event("ENGINE_STATE", engineDiagnostic)
                lastEngineDiagnostic = engineDiagnostic
            }
            apl.update(state == "ECU_CONNECTED")
            if (fuelOpened && state == "ECU_CONNECTED" && PerformancePollingOwnership.shouldPollDashboardOne()) performance.start()
            else performance.stop()
            if (performance.isActive()) requiredGaugePids = performance.requiredPids()
            if (fuelOpened && requiredGaugePids.isNotEmpty()) {
                val engine = EngineState.state(now)
                val required = requiredGaugePids + setOf("0c,0", "2f,0", "ff1204,0", "ff1266,0", "ff1271,0")
                watchdog.update(now, state == "ECU_CONNECTED", engine == EngineState.State.RUNNING,
                    engine == EngineState.State.OFF, required, { healthy ->
                        if (projection.value == androidx.car.app.connection.CarConnection.CONNECTION_TYPE_NOT_CONNECTED &&
                            !PerformancePollingOwnership.isForeground())
                            BackgroundSounds.play(this@BackgroundFuelService, healthy, false)
                    }, ::recoverPids)
            }
            BatteryStats.sample(this@BackgroundFuelService, monitoring = true,
                ecuDisconnected = state != "ECU_CONNECTED")
            if (state != lastState) {
                DiagnosticLog.event("BACKGROUND_CONNECTION", "old=${lastState ?: "START"} new=$state")
                lastState = state
            }
            if (api == null && now - attemptedAt >= 30_000L) {
                attemptedAt = now
                if (torque.hasBound) torque.onDestroy(this@BackgroundFuelService)
                try { torque.startTorque(this@BackgroundFuelService) }
                catch (e: Exception) {
                    if (lastState != "TORQUE_UNAVAILABLE") DiagnosticLog.event("BACKGROUND_TORQUE_BIND_ERROR", e.javaClass.simpleName)
                }
            }
            handler.postDelayed(this, 1_000L)
        }
    }
    private val batteryReport = object : Runnable {
        override fun run() {
            DiagnosticLog.recordBattery(this@BackgroundFuelService, "background_hourly")
            handler.postDelayed(this, 3_600_000L)
        }
    }
    override fun onCreate() {
        super.onCreate()
        launchPrefs.registerOnSharedPreferenceChangeListener(launchPreferenceListener)
        projection.observeForever(projectionObserver)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            "fuel_monitor", "Fuel and trip monitoring", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, "fuel_monitor")
            .setContentTitle("V-Sport fuel monitoring")
            .setContentText("Monitoring when Torque and ECU data are available")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(open).setOngoing(true).build()
        startForeground(39010, notification)
        DiagnosticLog.event("BACKGROUND_MONITOR_START")
        try {
            attemptedAt = SystemClock.elapsedRealtime()
            torque.startTorque(this)
            activateFuelIfReady(SystemClock.elapsedRealtime())
            handler.post(check)
            handler.postDelayed(batteryReport, 3_600_000L)
        } catch (e: Exception) {
            DiagnosticLog.event("BACKGROUND_MONITOR_START_ERROR", "${e.javaClass.simpleName} ${e.message}")
            stopSelf()
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        handler.removeCallbacks(check)
        handler.post(check)
        return START_STICKY
    }
    override fun onDestroy() {
        projection.removeObserver(projectionObserver)
        launchPrefs.unregisterOnSharedPreferenceChangeListener(launchPreferenceListener)
        cancelPendingLaunch()
        launchWorker.shutdownNow()
        recoveryGeneration++
        recoveryWorker.shutdownNow()
        watchdog.reset()
        BatteryStats.interrupted(this)
        handler.removeCallbacks(check)
        handler.removeCallbacks(batteryReport)
        engineConnectionGeneration++
        engineWorker.shutdownNow()
        EngineState.connection(false)
        apl.close()
        if (fuelOpened) PerformancePollingOwnership.unregisterBackgroundStop()
        performance.stop()
        performanceScope.cancel()
        if (fuelOpened) FuelMonitor.backgroundClosed()
        torque.onDestroy(this)
        DiagnosticLog.event("BACKGROUND_MONITOR_STOP")
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
