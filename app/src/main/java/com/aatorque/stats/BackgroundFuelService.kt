package com.aatorque.stats

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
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
    companion object {
        private var activeService: java.lang.ref.WeakReference<BackgroundFuelService>? = null

        /** Called on the main thread by the confirmed Quick Controls action. */
        internal fun requestManualReset(restartTorque: Boolean): String =
            activeService?.get()?.manualReset(restartTorque) ?: "Background monitor unavailable"
    }

    private val transportGuard get() = TorqueTransportCircuit.guard
    @Volatile private var confirmedRunningThisSession = false
    private val recoveryQualification = RecoveryMotionGate()
    private var loggedRecoveryQualification = RecoveryMotionGate.Source.NONE
    private val torque = TorqueService(quietReconnectLogs = true, unexpectedDisconnect = {
        // Explicit local unbinds do not generate this callback. Ignore intentional
        // transitions during the recovery gate or a verified package replacement.
        if (externalPower && confirmedRunningThisSession && !destroyed &&
            !TorqueRecoveryGate.paused && !QueenUpdateShutdown.isPreparing()) {
            val now = SystemClock.elapsedRealtime()
            val tripped = transportGuard.disconnected(now)
            DiagnosticLog.event("TORQUE_TRANSPORT_LOSS", "elapsedMs=$now circuitTripped=${transportGuard.tripped}")
            if (tripped) {
                recoveryFailedLinkUntil = 0L
                DiagnosticLog.event("TORQUE_TRANSPORT_LOOP", "state=blocked threeLossesWithinMs=120000 explicitRebindCooldownMs=120000")
            }
        }
    })
    private lateinit var monitorNotification: Notification
    private var locationForeground = false
    private var locationPermissionMissing = false
    private var nextLocationPromotion = 0L

    private fun foregroundTypes(location: Boolean): Int =
        (if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0) or
            (if (location) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)

    private fun reconcileRoadGps(connected: Boolean, now: Long) {
        val foreground = PerformancePollingOwnership.isForeground()
        val precise = SharedRoadGps.hasPreciseLocationPermission(this)
        val background = SharedRoadGps.hasBackgroundLocationPermission(this)
        val allowed = RoadGpsEligibility.allowed(connected, foreground, precise, background)
        if (!allowed) SharedRoadGps.setEligible(this, false)
        val missing = (connected || foreground) && !allowed
        if (missing != locationPermissionMissing) {
            locationPermissionMissing = missing
            if (missing) DiagnosticLog.event("ROAD_GPS_PERMISSION", "precise=$precise background=$background foreground=$foreground; grant Allow all the time for background GPS")
        }
        if (Build.VERSION.SDK_INT >= 29 && allowed != locationForeground &&
            (!allowed || now >= nextLocationPromotion)) {
            try {
                startForeground(39010, monitorNotification, foregroundTypes(allowed))
                locationForeground = allowed
                nextLocationPromotion = 0L
                DiagnosticLog.event("ROAD_GPS_SERVICE_TYPE", "location=$allowed")
            } catch (e: Exception) {
                nextLocationPromotion = now + 30_000L
                DiagnosticLog.event("ROAD_GPS_SERVICE_TYPE", "location=$allowed failed=" + e.javaClass.simpleName)
            }
        }
        if (allowed) SharedRoadGps.setEligible(this, Build.VERSION.SDK_INT < 29 || locationForeground)
    }
    private var sleeping = false
    @Volatile private var externalPower = false
    private var wakeUntil = 0L
    private var receiverRegistered = false
    private var lastMode: String? = null
    private val wakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED, Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> {
                    val before = externalPower
                    externalPower = readExternalPower()
                    BatteryStats.sample(this@BackgroundFuelService, true, lastState != "ECU_CONNECTED")
                    if (before != externalPower) {
                        if (!externalPower) {
                            recoveryFailedLinkUntil = 0L
                            confirmedRunningThisSession = false
                            recoveryGeneration++
                            recoveryQualification.reset()
                            logRecoveryQualification("external_power_lost")
                        }
                        recoveryPolicy.updateTargets(SystemClock.elapsedRealtime(), before && externalPower,
                            false, false, emptySet(), emptySet(), emptySet(), recoveryBusy.get())
                        requestCheck("power_changed")
                    }
                }
                "org.prowl.torque.OBD_CONNECTED" -> {
                    wakeUntil = SystemClock.elapsedRealtime() + 30_000L
                    requestCheck("torque_broadcast")
                }
                "org.prowl.torque.OBD_DISCONNECTED" -> DiagnosticLog.event("BACKGROUND_WAKE", "source=torque_disconnect_broadcast")
                "org.prowl.torque.APP_QUITTING", "org.prowl.torque.APP_LAUNCHED" -> {
                    if (manualTorqueResumeAt > 0L && intent.action == "org.prowl.torque.APP_QUITTING")
                        manualTorqueQuitObserved = true
                    val recovery = recoveryWaitingUntil > 0L || manualTorqueResumeAt > 0L
                    DiagnosticLog.event(if (recovery) "PID_RECOVERY_TORQUE_LIFECYCLE" else "TORQUE_LIFECYCLE",
                        "action=${intent.action} recovery=$recovery " +
                            "queen=${QueenPostInstallRestart.suppressesConnectionFault(SystemClock.elapsedRealtime())}")
                }
            }
        }
    }
    private fun readExternalPower(): Boolean =
        (registerReceiver(null, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
    private fun requestCheck(reason: String) {
        DiagnosticLog.event("BACKGROUND_WAKE", "source=$reason")
        handler.removeCallbacks(check)
        handler.post(check)
    }
    private fun mayScreen(now: Long): Boolean = externalPower || PerformancePollingOwnership.isForeground() || now < wakeUntil
    private fun sleepIfIdle(now: Long): Boolean {
        if (lastState == "ECU_CONNECTED" || mayScreen(now)) return false
        reconcileRecoverySession(ended = true, running = false, now = now)
        // Foreground-only GPS must stop even if this cycle exits early for battery-only mode.
        reconcileRoadGps(false, now)
        if (!sleeping) {
            sleeping = true
            recoveryGeneration++
            FuelMonitor.connectionChanged(false)
            torque.onDestroy(this)
            DiagnosticLog.event("BACKGROUND_MODE", "mode=BATTERY_MONITOR_ONLY")
        }
        return true
    }
    private val performanceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val performance by lazy { BackgroundPerformancePoller(this, torque, performanceScope) }
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: String? = null
    private var lastAcquisitionReport = 0L
    private val watchdog = PidAvailabilityWatchdog()
    private val operating = BackgroundOperatingStateController()
    private var loggedOperatingState: BackgroundOperatingStateController.State? = null
    private var loggedReadiness: String? = null
    private val projection by lazy { androidx.car.app.connection.CarConnection(this).type }
    private val displayController by lazy { AndroidAutoDisplayController(this, handler, projection) }
    private val recoveryWorker = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val recoveryBusy = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var recoveryGeneration = 0L
    private var requiredGaugePids = emptySet<String>()
    private var serviceStartLogged = false
    private val serviceRunId = java.util.UUID.randomUUID().toString()
    private val lifecyclePrefs by lazy { getSharedPreferences("background_service_lifecycle", MODE_PRIVATE) }
    private val recoveryPolicy = TorqueRecoveryPolicy()
    private val contactJournal by lazy { EcuContactJournal(this) }
    @Volatile private var destroyed = false
    private var recoveryWaitingUntil = 0L
    private var manualTorqueResumeAt = 0L
    private var manualTorqueQuitObserved = false
    private var lastRecoveryWasManual = false
    private var recoveryEarliestCheck = 0L
    private var recoveryFailedLinkUntil = 0L
    private var recoveryStarted = 0L
    private var recoveryTimeoutLogged = false
    private var lastRecoveryStep: TorqueRecoveryPolicy.Step? = null
    private var lastRecoveryAttemptAt = 0L
    private var recoveryOutcomeLogged = false
    private var recoveryBaseline = emptyMap<String, Long?>()
    private var recoveryAttemptId = 0L
    private var lastRecoveryDecision: String? = null
    private var lastRecoveryDecisionAt = 0L
    private val recoveryPrefs by lazy { getSharedPreferences("torque_recovery_limits", MODE_PRIVATE) }
    private var savedCustom = emptySet<String>()
    private fun saveCustomHistory() {
        val learned = pidManager.data.learnedCustom()
        if (learned != savedCustom) {
            recoveryPrefs.edit().putStringSet("learned_custom", learned).apply()
            savedCustom = learned
        }
    }
    private fun reserveHardReset(step: TorqueRecoveryPolicy.Step): Boolean {
        if (step != TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER &&
            step != TorqueRecoveryPolicy.Step.RESTART_TORQUE) return true
        val key = step.name
        val wall = System.currentTimeMillis()
        val last = recoveryPrefs.getLong(key, 0L)
        if (last > 0 && wall - last < 15 * 60_000L) {
            DiagnosticLog.event("PID_RECOVERY_RATE_LIMIT", "step=$step reason=persisted_15min_cooldown")
            return false
        }
        // If persistent rate limiting cannot be saved, fail closed for this action.
        return recoveryPrefs.edit().putLong(key, wall).commit()
    }

    private fun recoveryBlockReason(manual: Boolean = false): String? = when {
        !externalPower -> "no_external_power"
        destroyed -> "service_destroyed"
        QueenUpdateShutdown.isPreparing() -> "queen_update"
        QueenPostInstallRestart.suppressesConnectionFault(SystemClock.elapsedRealtime()) -> "queen_restart"
        AplStatus.state() == AplRecorder.State.RECORDING -> "apl_recording"
        !manual && transportGuard.tripped -> "transport_disconnect_loop"
        !manual && EngineState.accConfirmed() -> "confirmed_acc"
        !manual && EngineState.shutdownOriginInferred() -> "inferred_shutdown"
        !manual && EngineState.state() == EngineState.State.OFF && EngineState.stopReason() == "OFF_CONFIRMED" -> "confirmed_off"
        !manual && (!recoveryQualification.qualified ||
            SharedRoadGps.recoveryMotionFix(SystemClock.elapsedRealtime()) == null) -> "awaiting_stable_gps_movement"
        else -> null
    }
    private fun recoveryAllowedNow(manual: Boolean = false): Boolean = recoveryBlockReason(manual) == null

    private fun manualReset(restartTorque: Boolean): String {
        val block = recoveryBlockReason(manual = true)
        if (block != null) return "Action unavailable: " + block.replace('_', ' ')
        if (recoveryBusy.get() || TorqueRecoveryGate.paused) return "Recovery already in progress"
        if (!restartTorque && !runCatching { torque.torqueService?.isConnectedToECU == true }.getOrDefault(false))
            return "ECU not connected"
        val targets = (CorePidInventory.ids + pidManager.demandSnapshot().activePidIds)
            .filterNotTo(linkedSetOf()) { TorqueRecoveryPolicy.isDerivedTorquePid(it) }
        recoveryPolicy.updateTargets(SystemClock.elapsedRealtime(), externalPower, false, false,
            emptySet(), emptySet(), emptySet(), false)
        // An explicit Torque reset supersedes the old incident. The persisted
        // adapter cooldown and automatic quit prohibition remain in force.
        if (restartTorque) recoveryPolicy.vehicleSessionEnded()
        val step = if (restartTorque) TorqueRecoveryPolicy.Step.RESTART_TORQUE else TorqueRecoveryPolicy.Step.REFRESH
        recoverPids(step, targets, manual = true)
        return if (restartTorque) "Torque restart requested; verifying delivery" else "PID communication recovery requested"
    }

    private fun logRecoveryQualification(reason: String) {
        val source = recoveryQualification.source
        if (source != loggedRecoveryQualification) {
            // A previously queued action must not survive loss and rapid
            // re-establishment of qualification, even within one connection.
            if (source == RecoveryMotionGate.Source.NONE && !lastRecoveryWasManual) recoveryGeneration++
            DiagnosticLog.event("PID_RECOVERY_QUALIFICATION", "old=$loggedRecoveryQualification new=$source reason=$reason")
            loggedRecoveryQualification = source
        }
    }

    private fun reconcileRecoverySession(ended: Boolean, running: Boolean, now: Long) {
        if (ended) {
            if (transportGuard.tripped) DiagnosticLog.event("TORQUE_TRANSPORT_LOOP", "state=cleared reason=vehicle_session_ended")
            transportGuard.reset()
            confirmedRunningThisSession = false
            recoveryQualification.reset()
            logRecoveryQualification("vehicle_session_ended")
        }
        val indicator = RecoveryLinkStatus.indicator
        if (!indicator.session(ended, running)) return
        recoveryPolicy.vehicleSessionEnded()
        recoveryFailedLinkUntil = 0L
        if (indicator.state != RecoveryLinkState.State.RED && lastRecoveryStep != null && !recoveryOutcomeLogged)
            logRecoveryOutcome("vehicle_session_ended", now, emptySet())
    }

    private val pidManager get() = PidDataManager.process
    private fun recoveryEvidence(ids: Set<String>, now: Long) =
        pidManager.evidence(ids, now, System.currentTimeMillis(), EngineState.connectionStartedAt())

    private fun logRecoveryOutcome(result: String, now: Long, pending: Set<String>) {
        DiagnosticLog.event("PID_RECOVERY_RESULT", "attempt=$recoveryAttemptId step=$lastRecoveryStep result=$result " +
            "elapsedMs=${now-lastRecoveryAttemptAt} pending=${pending.sorted().joinToString(";")} " +
            "evidence=${recoveryEvidence(recoveryBaseline.keys, now).describe(recoveryBaseline.keys)}")
        recoveryOutcomeLogged = true
    }

    private fun finishRecovery(reason: String) {
        recoveryWaitingUntil = 0L
        recoveryEarliestCheck = 0L
        TorqueRecoveryGate.end(SystemClock.elapsedRealtime())
        recoveryBusy.set(false)
        if (!destroyed) {
            val targets = recoveryBaseline.keys.toSet()
            val phase = "after_${lastRecoveryStep?.name ?: "recovery"}"
            handler.postDelayed({
                if (!destroyed && !TorqueRecoveryGate.paused)
                    recoveryWorker.execute {
                        torque.refreshMetadataAfterRecovery()
                        if (!destroyed && TorqueRecoveryGate.enter()) try {
                            torque.torqueService?.let { logRecoveryTransport(it, phase, targets) }
                        } finally { TorqueRecoveryGate.leave() }
                    }
            }, 200L)
            DiagnosticLog.event("PID_RECOVERY_RESUME", "attempt=$recoveryAttemptId step=$lastRecoveryStep reason=$reason")
            // Existing main-loop check remains scheduled.
        }
    }

    private fun waitForReconnect(now: Long) {
        recoveryEarliestCheck = now + 5_000L
        recoveryWaitingUntil = now + 25_000L
        recoveryBusy.set(false)
        if (destroyed) finishRecovery("service_destroyed")
        else requestCheck("pid_recovery_reconnect")
    }

    /** Main-thread lifecycle owner. No false ECU disconnect from our own bounded reset. */
    private fun recoveryHold(now: Long): Boolean {
        if (!TorqueRecoveryGate.paused) return false
        RecoveryLinkStatus.indicator.interrupted()
        RecoveryLinkStatus.indicator.observeStream(false)
        if (manualTorqueResumeAt > 0L) {
            if (now < manualTorqueResumeAt && externalPower && !QueenUpdateShutdown.isPreparing()) return true
            manualTorqueResumeAt = 0L
            TorqueService.resumeAfterRecovery()
            DiagnosticLog.event("PID_MANUAL_TORQUE_RESET",
                "state=bindings_restored quitObserved=$manualTorqueQuitObserved")
            if (manualTorqueQuitObserved) RecoveryLinkStatus.indicator.restartRequested()
            if (!externalPower || QueenUpdateShutdown.isPreparing()) {
                finishRecovery("manual_reset_interrupted")
                return false
            }
            recoveryEarliestCheck = now + 5000L
            recoveryWaitingUntil = now + 25_000L
            recoveryBusy.set(false)
            return true
        }
        if (recoveryBusy.get()) {
            if (!recoveryTimeoutLogged && now - recoveryStarted >= 20_000L) {
                recoveryTimeoutLogged = true
                DiagnosticLog.event("PID_RECOVERY_TIMEOUT", "waiting_for_inflight_ipc=true no_parallel_reset=true")
            }
            if (!externalPower) contactJournal.disconnected(System.currentTimeMillis(), "power_lost_during_recovery")
            return true
        }
        if (recoveryWaitingUntil > 0L) {
            if (!externalPower) {
                contactJournal.disconnected(System.currentTimeMillis(), "power_lost_during_recovery")
                finishRecovery("power_lost")
                return false
            }
            if (now >= recoveryEarliestCheck &&
                runCatching { torque.torqueService?.isConnectedToECU == true }.getOrDefault(false)) {
                finishRecovery("ecu_link_returned_verify_pids")
                return false
            }
            if (now >= recoveryWaitingUntil) {
                if (lastRecoveryStep == TorqueRecoveryPolicy.Step.REBIND ||
                    lastRecoveryStep == TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER)
                    recoveryFailedLinkUntil = now + 60_000L
                else {
                    DiagnosticLog.event("PID_RECOVERY_MANUAL_REQUIRED", "reason=ecu_link_not_restored")
                    if (lastRecoveryWasManual && !manualTorqueQuitObserved)
                        RecoveryLinkStatus.indicator.manualRequired("torque_quit_unverified")
                    else RecoveryLinkStatus.indicator.exhausted("ecu_link_not_restored")
                }
                finishRecovery("reconnect_timeout")
                return false
            }
            return true
        }
        // A previous service instance may still be releasing an exclusive lock.
        return true
    }

    /** One snapshot per recovery phase, using Torque's read-only diagnostics.
     * No raw OBD commands, no added polling or timer. Binder errors remain distinguishable
     * from an empty active list. */
    private fun logRecoveryTransport(api: org.prowl.torque.remote.ITorqueService, phase: String, targets: Set<String>) {
        val active = runCatching { TorquePidSource.activePidIds(api).toSet() }.getOrNull()
        val tokens = runCatching { TorquePidSource.readUpdateTimes(api, targets.sorted().toTypedArray()).joinToString(";") }.getOrNull()
        DiagnosticLog.event("PID_RECOVERY_TRANSPORT",
            "phase=$phase activeCount=${active?.size} activeTargets=${active?.let { targets.intersect(it).sorted().joinToString(";") }} " +
                "targets=${targets.sorted().joinToString(";")} tokens=$tokens " +
                "adapterErrors=${runCatching { TorquePidSource.adapterErrorCount(api) }.getOrNull()} " +
                "adapterReadsPerSec=${runCatching { TorquePidSource.adapterReadRate(api) }.getOrNull()} " +
                "protocol=${runCatching { TorquePidSource.protocolNumber(api) }.getOrNull()}")
    }

    private fun recoverPids(step: TorqueRecoveryPolicy.Step, missing: Set<String>, manual: Boolean = false) {
        val block = recoveryBlockReason(manual)
        if (block != null || !recoveryBusy.compareAndSet(false, true)) {
            DiagnosticLog.event("PID_RECOVERY_SKIPPED", "step=$step reason=${block ?: "busy"}")
            return
        }
        val generation = recoveryGeneration
        val api = torque.torqueService
        if (api == null && step != TorqueRecoveryPolicy.Step.RESTART_TORQUE) {
            DiagnosticLog.event("PID_RECOVERY_SKIPPED", "step=$step reason=api_unavailable")
            recoveryBusy.set(false); return
        }
        if (step != TorqueRecoveryPolicy.Step.RESTART_TORQUE && !reserveHardReset(step)) {
            DiagnosticLog.event("PID_RECOVERY_SKIPPED", "step=$step reason=hard_reset_budget")
            recoveryBusy.set(false); return
        }
        val manualOnly = step == TorqueRecoveryPolicy.Step.RESTART_TORQUE && !manual
        val disruptive = step != TorqueRecoveryPolicy.Step.REFRESH && !manualOnly
        if (disruptive && !TorqueRecoveryGate.begin()) {
            DiagnosticLog.event("PID_RECOVERY_SKIPPED", "step=$step reason=gate_busy")
            recoveryBusy.set(false); return
        }
        recoveryStarted = SystemClock.elapsedRealtime()
        if (lastRecoveryStep != null && !recoveryOutcomeLogged) {
            logRecoveryOutcome("not_verified_before_escalation", recoveryStarted,
                recoveryEvidence(recoveryBaseline.keys, recoveryStarted).pending(recoveryBaseline, lastRecoveryAttemptAt))
        }
        val targets = if (missing.isEmpty()) recoveryBaseline.keys else missing
        recoveryBaseline = recoveryEvidence(targets, recoveryStarted).baseline(targets)
        recoveryAttemptId++
        lastRecoveryStep = step
        lastRecoveryWasManual = manual
        lastRecoveryAttemptAt = recoveryStarted
        recoveryOutcomeLogged = false
        RecoveryLinkStatus.indicator.begin(RecoveryLinkState.Attempt(recoveryAttemptId, step, recoveryStarted, recoveryBaseline))
        recoveryTimeoutLogged = false
        DiagnosticLog.event("PID_RECOVERY_ATTEMPT", "attempt=$recoveryAttemptId step=$step manual=$manual engine=${EngineState.state()} " +
            "missing=${targets.sorted().joinToString(";")} baseline=${recoveryEvidence(targets, recoveryStarted).describe(targets)}")
        if (manualOnly) {
            // REQUEST_TORQUE_QUIT did not produce confirmed shutdown in the
            // field. Escalate visibly, but do not repeat an unverified process
            // shutdown automatically. Normal IPC recovery can still prove fresh data.
            recoveryPolicy.abandon()
            RecoveryLinkStatus.indicator.manualRequired("torque_quit_unverified")
            DiagnosticLog.event("PID_RECOVERY_MANUAL_REQUIRED", "reason=torque_quit_unverified quitRequested=false")
            logRecoveryOutcome("manual_required_torque_quit_unverified", recoveryStarted,
                recoveryEvidence(targets, recoveryStarted).pending(recoveryBaseline, recoveryStarted))
            recoveryBusy.set(false)
            return
        }
        recoveryWorker.execute {
            try {
                if (!recoveryAllowedNow(manual) || generation != recoveryGeneration) {
                    handler.post { if (disruptive) finishRecovery("cancelled") else recoveryBusy.set(false) }
                    return@execute
                }
                if (!disruptive) {
                    if (!TorqueRecoveryGate.enter()) { recoveryBusy.set(false); return@execute }
                    try {
                        if (api == null || !api.isConnectedToECU) return@execute
                        // Read each exact Torque ID, including its custom/header suffix.
                        // Never construct raw ECU commands for extended sensors.
                        logRecoveryTransport(api, "before_refresh", missing)
                        (if (manual) missing.toList() else missing.take(12)).forEach { pid ->
                            if (generation != recoveryGeneration || !recoveryAllowedNow(manual)) return@forEach
                            val result = runCatching {
                                if (pid.matches(Regex("[0-9a-fA-F]{2},0")))
                                    TorquePidSource.requestStandardPidRefresh(api, ("01" + pid.substringBefore(',')).toLong(16))
                                else TorquePidSource.readValues(api, arrayOf(pid))
                            }
                            DiagnosticLog.event("PID_RECOVERY_REFRESH", "attempt=$recoveryAttemptId pid=$pid " +
                                "apiReturned=${result.isSuccess} error=${result.exceptionOrNull()?.javaClass?.simpleName ?: "none"}")
                        }
                        if (generation == recoveryGeneration && recoveryAllowedNow(manual))
                            logRecoveryTransport(api, "after_refresh", missing)
                    } finally { TorqueRecoveryGate.leave(); recoveryBusy.set(false) }
                    return@execute
                }
                // Drain existing readers (including RPM validation and metadata) before
                // a destructive transport action. Never queue a second reset behind a hung call.
                val deadline = SystemClock.elapsedRealtime() + 3_000L
                while (!TorqueRecoveryGate.idle() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(50L)
                DiagnosticLog.event("PID_RECOVERY_DRAIN", "attempt=$recoveryAttemptId idle=${TorqueRecoveryGate.idle()} " +
                    "eligible=${recoveryAllowedNow(manual)} generationMatches=${generation == recoveryGeneration}")
                if (!TorqueRecoveryGate.idle() || !recoveryAllowedNow(manual) || generation != recoveryGeneration) {
                    handler.post {
                        recoveryPolicy.abandon()
                        finishRecovery("reader_drain_or_eligibility_failed")
                    }
                    return@execute
                }
                if (manual && step == TorqueRecoveryPolicy.Step.RESTART_TORQUE) {
                    handler.post {
                        if (!recoveryAllowedNow(true) || generation != recoveryGeneration) {
                            finishRecovery("manual_reset_cancelled")
                            return@post
                        }
                        try {
                            // User-confirmed only. Release every existing client so Torque
                            // can quit; never send a second quit or claim a process restart
                            // solely on the broadcast request.
                            manualTorqueQuitObserved = false
                            manualTorqueResumeAt = SystemClock.elapsedRealtime() + 5000L
                            TorqueService.suspendForRecovery()
                            torque.requestQuit(this)
                            DiagnosticLog.event("PID_MANUAL_TORQUE_RESET", "state=quit_requested")
                            recoveryBusy.set(false)
                            requestCheck("manual_torque_reset")
                        } catch (e: Exception) {
                            manualTorqueResumeAt = 0L
                            TorqueService.resumeAfterRecovery()
                            DiagnosticLog.event("PID_MANUAL_TORQUE_RESET", "state=error type=${e.javaClass.simpleName}")
                            finishRecovery("manual_reset_failed")
                        }
                    }
                } else if (step == TorqueRecoveryPolicy.Step.REINITIALIZE_ADAPTER) {
                    if (api == null || !api.isConnectedToECU) {
                        handler.post { waitForReconnect(SystemClock.elapsedRealtime()) }
                        return@execute
                    }
                    val owner = "V-Sport Gauges recovery"
                    val outcome = TorqueAdapterReset.perform(
                        request = { api.requestExclusiveLock(owner) },
                        release = { reinitialize -> api.releaseExclusiveLock(owner, reinitialize) },
                        stillEligible = { recoveryAllowedNow(manual) && generation == recoveryGeneration }
                    )
                    DiagnosticLog.event("PID_RECOVERY_ADAPTER_LOCK", "result=${outcome.lock}")
                    DiagnosticLog.event("PID_RECOVERY_ADAPTER_RELEASE",
                        "released=${outcome.released} reinitialize=${outcome.reinitialize}")
                    handler.post {
                        if (!outcome.safeToContinue) {
                            recoveryPolicy.abandon()
                            finishRecovery("adapter_lock_not_safely_released_or_unavailable")
                        } else waitForReconnect(SystemClock.elapsedRealtime())
                    }
                } else handler.post {
                    if (!recoveryAllowedNow(manual) || generation != recoveryGeneration) {
                        finishRecovery("cancelled_before_binding_change")
                        return@post
                    }
                    try {
                        kotlin.check(step == TorqueRecoveryPolicy.Step.REBIND)
                        torque.onDestroy(this)
                        val bound = torque.startTorque(this)
                        DiagnosticLog.event("PID_RECOVERY_REBIND", "attempt=$recoveryAttemptId bindAccepted=$bound")
                        waitForReconnect(SystemClock.elapsedRealtime())
                    } catch (e: Exception) {
                        recoveryPolicy.abandon()
                        DiagnosticLog.event("PID_RECOVERY_ERROR", "step=$step type=${e.javaClass.simpleName}")
                        RecoveryLinkStatus.indicator.exhausted("binding_change_failed")
                        finishRecovery("binding_change_failed")
                    }
                }
            } catch (e: Exception) {
                DiagnosticLog.event("PID_RECOVERY_ERROR", "step=$step type=${e.javaClass.simpleName}")
                handler.post {
                    if (disruptive) {
                        recoveryPolicy.abandon()
                        finishRecovery("transport_exception")
                    } else recoveryBusy.set(false)
                }
            }
        }
    }

    private var attemptedAt = 0L
    private val apl by lazy { AplController(this, torque) }
    private var lastEngineDiagnostic: String? = null
    private fun monitorEngine(connected: Boolean, now: Long) {
        EngineState.connection(connected)
        if (!connected) return
        val data = PidDataManager.process.data
        val session = data.activeSession() ?: return
        val rpm = data.currentReading(session, CorePidInventory.RPM) ?: return
        EngineState.observe(rpm.value, rpm.sourceToken, now, System.currentTimeMillis())
    }
    private var fuelOpened = false
    private var firstServiceCycle = true
    private var fuelReadyCheckedAt = -30_000L
    private fun activateFuelIfReady(now: Long) {
        if (fuelOpened || now - fuelReadyCheckedAt < 30_000L) return
        fuelReadyCheckedAt = now
        if (!getSharedPreferences("background_fuel_activation", MODE_PRIVATE).getBoolean("test_dashboard_viewed", false)) return
        if (listOf("Fuel-Tracker.json", "Fuel-Up-History.csv").any { PublicDocuments.fuelAccessError(this, it) != null }) return
        FuelMonitor.backgroundOpen(this, torque)
        fuelOpened = true
        DiagnosticLog.event("BACKGROUND_OP_START", "op=fuel_monitor stage=attached")
    }
    /** One lifecycle decision for background fuel, readiness, Dashboard 1 and APL.
     * FuelMonitor retains its existing storage/activation prerequisites and ECU read guard. */
    private fun applyOperatingState(connected: Boolean, now: Long) {
        if (connected) activateFuelIfReady(now)
        val engine = EngineState.state(now)
        val previous = operating.state
        val wall = System.currentTimeMillis()
        val connectionEpoch = EngineState.connectionStartedAt()
        val missing = pidManager.evidence(CorePidInventory.ids, now, wall, connectionEpoch).readinessMissing()
        val coreReady = missing.isEmpty()
        if (connected && engine == EngineState.State.RUNNING && coreReady && EngineState.hasFreshRpm(now))
            confirmedRunningThisSession = true
        val state = operating.update(connected, engine, coreReady)
        val readiness = if (!connected || state == BackgroundOperatingStateController.State.FULL) null
            else "engine=$engine missing=${missing.joinToString(";")}"
        if (readiness != loggedReadiness) {
            if (readiness != null) DiagnosticLog.event("BACKGROUND_READINESS_WAIT", readiness)
            loggedReadiness = readiness
        }
        val full = state == BackgroundOperatingStateController.State.FULL
        if (state != loggedOperatingState) {
            DiagnosticLog.event("BACKGROUND_OPERATING_STATE",
                "old=${loggedOperatingState ?: "START"} new=$state engine=$engine connected=$connected coreReady=$coreReady")
            loggedOperatingState = state
        }
        if (previous != state) {
            recoveryGeneration++
            watchdog.reset()
            requiredGaugePids = emptySet()
        }
        apl.update(connected, full, engine)
        reconcileDashboardOne()
        if (fuelOpened && connected) FuelMonitor.ensureWorkerRunning()
        val gaugePids = if (full) pidManager.activeGaugePids() else emptySet()
        val demand = pidManager.demandSnapshot()
        val required = if (connected) demand.activePidIds.toSet() + CorePidInventory.ids else emptySet()
        val targets = RecoveryLinkStatus.indicator.attempt?.baseline?.keys.orEmpty()
        val evidence = pidManager.evidence(required + targets + recoveryBaseline.keys, now, wall, connectionEpoch)
        QueenPostInstallRestart.observeDelivery(now, connected && engine == EngineState.State.RUNNING,
            missing, gaugePids, evidence)
        val previousHealth = pidManager.health.latest()
        val health = pidManager.health.update(pidManager.data.activeSession()?.generation, evidence,
            if (connected) demand.ownersByPid else emptyMap(), gaugePids,
            connected && (full || recoveryQualification.qualified || EngineState.hasFreshRpm(now)) &&
                engine == EngineState.State.RUNNING)
        if (previousHealth.mode != health.mode) {
            val responsible = health.rows.filter { it.alertTracked && it.faultForMs >= 2000L }
                .joinToString(";") { "${it.id}:${it.status}:${it.reason}:${it.faultForMs}ms" }
            DiagnosticLog.event("PID_ALERT_TRANSITION", "indicator=delivery old=${previousHealth.mode} new=${health.mode} responsible=$responsible")
        }
        val deliveryFault = health.rows.any { it.alertTracked && it.faultForMs >= 2000L }
        val streamHealthy = connected && (full || recoveryQualification.qualified || EngineState.hasFreshRpm(now)) &&
            engine == EngineState.State.RUNNING && evidence.coreFaults().isEmpty() && !deliveryFault
        RecoveryLinkStatus.indicator.observeStream(streamHealthy)
        // Advisory measurement only. Compare the same manually scheduled cohort
        // during healthy moving operation; do not learn from restricted startup,
        // stationary cached signals, APL events or recovery.
        val pollingSession = pidManager.data.activeSession()
        val cadenceIds = gaugePids
            .filterNotTo(linkedSetOf()) { TorqueRecoveryPolicy.isDerivedTorquePid(it) || it == "2f,0" }
        val moving = evidence.states[CorePidInventory.OBD_SPEED]?.currentReading?.value?.let { it > 0.0 } == true
        val pollingScope = pollingSession?.let {
            PollingEffectivenessMonitor.Scope(it.generation, cadenceIds, gaugePids)
        }
        pidManager.pollingEffectiveness.observe(now, pollingScope, TorqueRefresher.SAMPLE_INTERVAL,
            full && streamHealthy && coreReady && moving && !TorqueRecoveryGate.paused &&
                AplStatus.state() != AplRecorder.State.RECORDING &&
                cadenceIds.isNotEmpty()) {
            pollingSession?.let { pidManager.data.pollingCounters(it, cadenceIds) }.orEmpty()
        }
        if (transportGuard.observe(now, streamHealthy && coreReady &&
                health.rows.none { it.alertTracked && it.status != PidHealthEvidence.Status.RESPONDING }))
            DiagnosticLog.event("TORQUE_TRANSPORT_LOOP", "state=cleared reason=60s_continuous_fresh_delivery")
        // Transient diagnostic/minimum subscriptions must not cancel a recovery.
        val recoveryInventory = if (connected) CorePidInventory.ids + gaugePids else emptySet()
        if (recoveryInventory != requiredGaugePids) {
            recoveryGeneration++
            requiredGaugePids = recoveryInventory
            DiagnosticLog.event("PID_WATCHDOG_INVENTORY", "state=$state required=${required.sorted().joinToString(";")}")
        }
        if (connected) {
            val coreMissing = evidence.coreFaults()
            val otherMissing = evidence.missing(required - CorePidInventory.ids)
            // Only continuous current GPS movement permits automatic actions.
            // Stationary health diagnostics are independent of recovery admission.
            val recoveryAllowed = RecoveryEngineEligibility.permits(engine, EngineState.accConfirmed(),
                EngineState.shutdownOriginInferred(), recoveryQualification.qualified)
            watchdog.update(now, true, engine == EngineState.State.OFF || EngineState.accConfirmed() ||
                (!full && !recoveryQualification.qualified && !EngineState.hasFreshRpm(now)), required, { _, _ -> },
                observedMissing = coreMissing + otherMissing, recoveryAllowed = recoveryAllowed, retryEnabled = false)
            saveCustomHistory()
            val customStalled = evidence.stalledCustom(gaugePids)
            // Keep derived trip/fuel values on their own diagnostic and retry path.
            // Only core and active ECU-backed gauge sensors are transport evidence.
            val activeGaugeMissing = otherMissing.intersect(gaugePids)
                .filterNotTo(linkedSetOf()) { TorqueRecoveryPolicy.isDerivedTorquePid(it) }
            val faults = coreMissing + activeGaugeMissing + customStalled
            val correlated = coreMissing.size >= 2 || customStalled.size >= 2
            val indicator = RecoveryLinkStatus.indicator
            val attempt = indicator.attempt
            if (attempt != null) {
                val idle = !recoveryBusy.get() && !TorqueRecoveryGate.paused
                val eligibleForVerification = (full || coreReady) && EngineState.hasFreshRpm(now) &&
                    engine == EngineState.State.RUNNING && !EngineState.accConfirmed() && idle
                // A failed restart can leave RPM unavailable and engine UNKNOWN.
                // Requiring RUNNING to declare failure would hide that very fault.
                val eligibleForFailure = idle && recoveryAllowedNow(lastRecoveryWasManual)
                val pending = evidence.pending(attempt.baseline, attempt.started)
                // An unrelated auxiliary PID must not make a recovered core link
                // appear broken. Verify the original targets and current shared delivery.
                val healthy = eligibleForVerification && coreMissing.isEmpty() && pending.isEmpty()
                val targetFaults = pending.intersect(faults)
                val stillDegraded = targetFaults.isNotEmpty() ||
                    (pending.isNotEmpty() && coreMissing.isNotEmpty())
                val currentAttempt = lastRecoveryStep == attempt.step && lastRecoveryAttemptAt == attempt.started
                if (indicator.delivery(now, healthy)) {
                    if (currentAttempt) logRecoveryOutcome("verified_fresh_delivery", now, emptySet())
                    DiagnosticLog.event("PID_RECOVERY_VERIFIED", "attempt=${attempt.id} step=${attempt.step} minimumHealthyMs=10000")
                } else if (eligibleForFailure && stillDegraded &&
                    now - attempt.started >= 60_000L) {
                    if (currentAttempt && !recoveryOutcomeLogged) {
                        logRecoveryOutcome("not_verified_after_60s", now, pending)
                        if (attempt.step == TorqueRecoveryPolicy.Step.RESTART_TORQUE)
                            DiagnosticLog.event("PID_RECOVERY_MANUAL_REQUIRED", "reason=still_degraded missing=${pending.joinToString(";")}")
                    }
                    indicator.exhausted("pid_delivery_not_restored")
                }
            }
            val block = recoveryBlockReason()
            val eligible = block == null && recoveryAllowed
            val decision = "engine=$engine eligible=$eligible qualification=${recoveryQualification.source} block=${block ?: "none"} correlated=$correlated " +
                "core=${coreMissing.sorted().joinToString(";")} custom=${customStalled.sorted().joinToString(";")} activeGauge=${activeGaugeMissing.sorted().joinToString(";")} auxiliary=${(otherMissing - activeGaugeMissing).sorted().joinToString(";")}"
            if (faults.isNotEmpty() && (decision != lastRecoveryDecision || now-lastRecoveryDecisionAt >= 60_000L)) {
                DiagnosticLog.event("PID_RECOVERY_DECISION", "$decision ${recoveryPolicy.diagnostic(now)}")
                lastRecoveryDecision = decision
                lastRecoveryDecisionAt = now
            } else if (faults.isEmpty() && lastRecoveryDecision != null) {
                DiagnosticLog.event("PID_RECOVERY_DECISION", "faults_cleared=true engine=$engine ${recoveryPolicy.diagnostic(now)}")
                lastRecoveryDecision = null
            }
            recoveryPolicy.updateTargets(now, externalPower, eligible, true, coreMissing, customStalled, activeGaugeMissing,
                recoveryBusy.get() || TorqueRecoveryGate.paused)?.let { recoverPids(it.step, it.targets) }
        }
    }
    // Dashboard performance is independent of fuel-file access and of AA visibility.
    private fun reconcileDashboardOne() {
        val full = operating.state == BackgroundOperatingStateController.State.FULL
        if (full && PerformancePollingOwnership.shouldPollDashboardOne()) {
            performance.ensureHealthy()
            performance.start("full_operation_background_owner")
        } else {
            performance.stop(if (!full) "restricted_or_disconnected" else "foreground_dashboard_one")
        }
    }

    private val check = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            recoveryQualification.observe(now, externalPower, SharedRoadGps.recoveryMotionFix(now))
            logRecoveryQualification("gps_movement")
            if (recoveryHold(now)) {
                handler.postDelayed(this, 1_000L)
                return
            }
            if (sleepIfIdle(now)) return
            if (sleeping) {
                sleeping = false
                attemptedAt = now
                torque.startTorque(this@BackgroundFuelService)
            }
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
            val connected = state == "ECU_CONNECTED"
            val changed = state != lastState
            if (connected) {
                recoveryFailedLinkUntil = 0L
                contactJournal.connected(System.currentTimeMillis())
            }
            else if (changed) contactJournal.disconnected(System.currentTimeMillis(), state)
            if (!connected) {
                // Ordinary disconnects require fresh qualification next time.
                // Preserve admission only for our own bounded failed-reconnect fallback.
                if (!externalPower || now >= recoveryFailedLinkUntil) recoveryQualification.reset()
                logRecoveryQualification("ecu_disconnected")
                recoveryPolicy.updateTargets(now, externalPower, false, false,
                    emptySet(), emptySet(), emptySet(), recoveryBusy.get())
            }
            if (connected || changed) monitorEngine(connected, now)
            val indicator = RecoveryLinkStatus.indicator
            if (!connected) {
                indicator.interrupted()
                indicator.observeStream(false)
                transportGuard.observe(now, false)
                QueenPostInstallRestart.observeUnavailable(now)
                pidManager.pollingEffectiveness.observe(now, null, TorqueRefresher.SAMPLE_INTERVAL, false) { emptyMap() }
            }
            reconcileRecoverySession(ended = EngineState.stopReason() == "OFF_CONFIRMED" || EngineState.shutdownOriginInferred() ||
                EngineState.accConfirmed() || (!connected && !externalPower),
                running = connected && EngineState.state(now) == EngineState.State.RUNNING, now = now)
            reconcileRoadGps(connected, now)
            FuelMonitor.connectionChanged(connected)
            if (connected || changed) {
            InstrumentLifecycle.evaluate(state == "ECU_CONNECTED", now)
            val engineDiagnostic = "state=${EngineState.state(now)} reason=${EngineState.stopReason()} confirmationSource=${EngineState.stopConfirmationSource()}"
            if (engineDiagnostic != lastEngineDiagnostic) {
                DiagnosticLog.event("ENGINE_STATE", engineDiagnostic)
                lastEngineDiagnostic = engineDiagnostic
            }
            applyOperatingState(connected, now)
            }
            if (!connected && now < recoveryFailedLinkUntil && recoveryAllowedNow()) {
                recoveryPolicy.linkLostFallback(now, true, recoveryBusy.get() || TorqueRecoveryGate.paused)?.let {
                    recoveryFailedLinkUntil = 0L
                    recoverPids(it, emptySet())
                }
            }
            val mode = if (connected) "CONNECTED" else "ECU_SCREENING"
            if (mode != lastMode) {
                lastMode = mode
                DiagnosticLog.event("BACKGROUND_MODE", "mode=$mode externalPower=$externalPower foreground=${PerformancePollingOwnership.isForeground()}")
            }
            if (state == "ECU_CONNECTED" && now - lastAcquisitionReport >= 60_000L) {
                lastAcquisitionReport = now
                DiagnosticLog.event("PID_ACQUISITION_THROUGHPUT", AcquisitionDiagnostics.monitor.report(now))
                AcquisitionDiagnostics.reportHealth(now)
                val polling = pidManager.pollingEffectiveness.latest()
                DiagnosticLog.event("PID_POLLING_EFFECTIVENESS",
                    "settingMs=${TorqueRefresher.SAMPLE_INTERVAL} mode=${polling.mode} capture=${polling.capturePercent} " +
                        "actualMs=${polling.actualMs} recommendedMs=${polling.recommendedMs} " +
                        "sourceMs=${polling.observedSourceMs} reference=${polling.referencePid} tested=${polling.testedSettings} " +
                        "timingReference=${polling.timingReferencePid} headroomMs=${polling.timing?.headroomMs}")
            }
            BatteryStats.sample(this@BackgroundFuelService, monitoring = true,
                ecuDisconnected = state != "ECU_CONNECTED")
            if (state != lastState) {
                DiagnosticLog.event("BACKGROUND_CONNECTION", "old=${lastState ?: "START"} new=$state")
                lastState = state
            }
            if (api == null && !TorqueRecoveryGate.paused && now - attemptedAt >= 30_000L &&
                transportGuard.allowRetry(now)) {
                attemptedAt = now
                if (torque.hasBound) torque.onDestroy(this@BackgroundFuelService)
                try { torque.startTorque(this@BackgroundFuelService) }
                catch (e: Exception) {
                    if (lastState != "TORQUE_UNAVAILABLE") DiagnosticLog.event("BACKGROUND_TORQUE_BIND_ERROR", e.javaClass.simpleName)
                }
            }
            if (firstServiceCycle) {
                firstServiceCycle = false
                DiagnosticLog.event("BACKGROUND_OP_START", "op=service_monitor stage=first_cycle_complete")
            }
            if (!sleepIfIdle(now)) handler.postDelayed(this, if (connected) 1_000L else 2_000L)
            else lastMode = null
        }
    }
    private val batteryReport = object : Runnable {
        override fun run() {
            BatteryStats.sample(this@BackgroundFuelService, true, lastState != "ECU_CONNECTED")
            DiagnosticLog.recordBattery(this@BackgroundFuelService, "background_hourly")
            handler.postDelayed(this, 3_600_000L)
        }
    }
    override fun onCreate() {
        super.onCreate()
        activeService = java.lang.ref.WeakReference(this)
        EngineSessionHistory.initialize(this)
        contactJournal
        savedCustom = recoveryPrefs.getStringSet("learned_custom", emptySet()).orEmpty().toSet()
        pidManager.data.restoreLearnedCustom(savedCustom)
        displayController.start()
        DiagnosticLog.event("BACKGROUND_OP_START", "op=android_auto_observer stage=registered")
        PerformancePollingOwnership.registerBackgroundChange {
            reconcileDashboardOne()
            requestCheck("foreground_ownership")
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            "fuel_monitor", "Fuel and trip monitoring", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, SettingsActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        monitorNotification = Notification.Builder(this, "fuel_monitor")
            .setContentTitle("V-Sport fuel monitoring")
            .setContentText("Monitoring when Torque and ECU data are available")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(39010, monitorNotification, foregroundTypes(false))
        else startForeground(39010, monitorNotification)
        DiagnosticLog.event("BACKGROUND_MONITOR_START", "runId=$serviceRunId previousUnclosed=${lifecyclePrefs.getBoolean("running", false)} previousRunId=${lifecyclePrefs.getString("run_id", null)}")
        lifecyclePrefs.edit().putBoolean("running", true).putString("run_id", serviceRunId).commit()
        try {
            externalPower = readExternalPower()
            wakeUntil = SystemClock.elapsedRealtime() + 5_000L
            FuelMonitor.connectionChanged(false)
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction("org.prowl.torque.OBD_CONNECTED")
                addAction("org.prowl.torque.OBD_DISCONNECTED")
                addAction("org.prowl.torque.APP_QUITTING")
                addAction("org.prowl.torque.APP_LAUNCHED")
            }
            androidx.core.content.ContextCompat.registerReceiver(this, wakeReceiver, filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
            receiverRegistered = true
            attemptedAt = SystemClock.elapsedRealtime()
            torque.startTorque(this)
            handler.post(check)
            handler.postDelayed(batteryReport, 3_600_000L)
        } catch (e: Exception) {
            DiagnosticLog.event("BACKGROUND_MONITOR_START_ERROR", "${e.javaClass.simpleName} ${e.message}")
            stopSelf()
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!serviceStartLogged) {
            serviceStartLogged = true
            DiagnosticLog.event("BACKGROUND_SERVICE_ENTRY", "runId=$serviceRunId reason=${if (intent == null) "system_sticky_restart" else "explicit_start"}")
        }
        if (QueenUpdateShutdown.isPreparing()) {
            stopSelf()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(check)
        handler.post(check)
        return START_STICKY
    }
    override fun onDestroy() {
        contactJournal.disconnected(System.currentTimeMillis(), "service_destroyed_unconfirmed")
        if (receiverRegistered) unregisterReceiver(wakeReceiver)
        receiverRegistered = false
        SharedRoadGps.setEligible(this, false)
        displayController.stop()
        recoveryGeneration++
        destroyed = true
        recoveryWorker.shutdown()
        if (activeService?.get() === this) activeService = null
        if (manualTorqueResumeAt > 0L) {
            manualTorqueResumeAt = 0L
            torque.onDestroy(this)
            TorqueService.resumeAfterRecovery()
            finishRecovery("service_destroyed_manual_reset")
        }
        // Do not interrupt a held or pending exclusive lock. Its worker releases it
        // in finally; no automatic Torque process shutdown is scheduled.
        if (!recoveryBusy.get() && recoveryWaitingUntil > 0L) finishRecovery("service_destroyed")
        watchdog.reset()
        BatteryStats.interrupted(this)
        handler.removeCallbacks(check)
        handler.removeCallbacks(batteryReport)
        EngineState.connection(false)
        InstrumentLifecycle.evaluate(false, SystemClock.elapsedRealtime())
        apl.close()
        PerformancePollingOwnership.unregisterBackgroundChange()
        performance.stop("service_destroyed")
        performanceScope.cancel()
        if (fuelOpened) FuelMonitor.backgroundClosed()
        torque.onDestroy(this)
        lifecyclePrefs.edit().putBoolean("running", false).commit()
        QueenUpdateShutdown.backgroundDestroyed()
        DiagnosticLog.event("BACKGROUND_MONITOR_STOP", "runId=$serviceRunId")
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
