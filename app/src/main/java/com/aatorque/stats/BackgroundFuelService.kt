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
    private val displayController by lazy { AndroidAutoDisplayController(this, handler, projection) }
    private val recoveryWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val recoveryBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var recoveryGeneration = 0L
    private var requiredGaugePids = emptySet<String>()
    private fun recoverPids(attempt: Int, missing: Set<String>) {
        if (!recoveryBusy.compareAndSet(false, true)) return
        val generation = recoveryGeneration
        val api = torque.torqueService ?: run { recoveryBusy.set(false); return }
        DiagnosticLog.event("PID_RECOVERY_ATTEMPT", "attempt=$attempt missing=${missing.joinToString(";")} method=standard_refresh")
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
        PerformancePollingOwnership.registerBackgroundStop { performance.stop("foreground_dashboard_one") }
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
            if (fuelOpened && state == "ECU_CONNECTED" && PerformancePollingOwnership.shouldPollDashboardOne()) performance.start("ecu_connected_background_owner")
            else performance.stop(if (!fuelOpened) "fuel_not_open" else if (state != "ECU_CONNECTED") "ecu_not_connected" else "foreground_dashboard_one")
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
        displayController.start()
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
        displayController.stop()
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
        performance.stop("service_destroyed")
        performanceScope.cancel()
        if (fuelOpened) FuelMonitor.backgroundClosed()
        torque.onDestroy(this)
        DiagnosticLog.event("BACKGROUND_MONITOR_STOP")
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
