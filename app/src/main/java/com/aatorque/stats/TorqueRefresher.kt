package com.aatorque.stats

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.aatorque.datastore.Display
import com.aatorque.datastore.MaxControl
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

enum class ConnectStatus {
    CONNECTING_TORQUE, CONNECTING_ECU, CONNECTED, SETUP_GAUGE
}

class TorqueRefresher(private val pollingOwner: String = "foreground") {
    private val performanceMonitor = PollingPerformanceMonitor()
    private val backgroundStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    internal fun performanceSnapshot(): PollingPerformanceMonitor.Snapshot {
        // A foreground virtual-only dashboard must still report the active
        // Dashboard 1 background polling. Use the least performant active owner
        // so a healthy owner cannot conceal another owner's degradation.
        val active = synchronized(instances) { instances.toList() }.filter { it.pollingEnabled }
        return active.map { it.performanceMonitor.snapshot() }
            .filter { it.percent != null }.minByOrNull { it.percent!! }
            ?: PollingPerformanceMonitor.Snapshot()
    }
    internal fun combinedRequestDiagnostics(now: Long): GaugeRequestDiagnostics.Summary {
        return AcquisitionDiagnostics.monitor.summary(now)
    }
    private fun observeRequest(pid: String, responseMs: Double, quality: PidValidator.Result) {
        if (!pollingEnabled) return
        AcquisitionDiagnostics.fresh(pid, quality.updateTime, quality.quality != PidValidator.Quality.SUSPECT, pollingOwner)
    }
    internal fun hasTerminatedTimers(): Boolean = pollingEnabled &&
        (gaugeSubscription?.hasTerminated() == true || data.values.any {
            it.refreshTimer?.let { timer -> timer.isDone || timer.isCancelled } == true
        })
    val data = HashMap<Int, TorqueData>()
    private val executor = ScheduledThreadPoolExecutor(7)
    private val rpmValidationExecutor = ScheduledThreadPoolExecutor(1)
    private data class PendingMinimum(val date: String, val id: Long, val startMs: Long, var lowest: Double? = null, var collecting: Boolean = false, var samples: Int = 0, var task: ScheduledFuture<*>? = null)
    private val maxRpmAgeMs = 2000L
    private fun rpmAgeMs(updateMs: Long, nowMs: Long): Long? =
        if (updateMs <= 0L || updateMs > nowMs) null else nowMs - updateMs
    private data class PeakCandidate(val value: Double, val token: Long, val elapsedMs: Long)
    private val pendingPeaks = java.util.concurrent.ConcurrentHashMap<TorqueData, PeakCandidate>()
    private fun clearPeak(gauge: TorqueData, reason: String) {
        pendingPeaks.remove(gauge)?.let {
            DiagnosticLog.event("PEAK_REJECT", "${diagnosticPid(gauge)} candidate=${it.value} sourceTimestamp=${it.token} reason=$reason")
        }
    }
    private fun clearPeaks(reason: String) {
        pendingPeaks.keys.toList().forEach { clearPeak(it, reason) }
    }
    private val minSequence = java.util.concurrent.atomic.AtomicLong()
    private var activeScreen: Int? = null
    private val slotScreens = HashMap<Int, Int>()
    private val pendingMinimums = ConcurrentHashMap<TorqueData, PendingMinimum>()
    val handler = Handler(Looper.getMainLooper())
    @Volatile private var pollingEnabled = false
    @Volatile private var activeService: TorqueService? = null
    private var gaugeSubscription: PidDataManager.GaugeOwner? = null
    private val gaugeTargets = HashMap<Int, GaugePidTarget>()
    private val gaugeTargetData = HashMap<Int, TorqueData>()

    /** Called by dashboard configuration on the main thread. Only the manager
     * schedules physical PID acquisition; these targets receive its readings. */
    private fun updateGaugeDemand(service: TorqueService) {
        if (!pollingEnabled) return
        val owner = gaugeSubscription ?: PidDataManager.process.registerGaugeOwner(pollingOwner)
            .also { gaugeSubscription = it }
        val desired = HashMap<Int, GaugePidTarget>()
        val desiredData = HashMap<Int, TorqueData>()
        for ((slot, gauge) in data) {
            val pid = gauge.pid ?: continue
            if (VirtualPid.find(gauge.display.pid) != null) continue
            val existing = gaugeTargets[slot]
            val target = if (existing != null && existing.active && existing.pid == pid &&
                existing.service === service && gaugeTargetData[slot] === gauge) existing
            else GaugePidTarget(pid, service, pollingOwner) { recipient, delivery ->
                consumePhysicalGauge(service, slot, gauge, recipient, delivery)
            }
            desired[slot] = target
            desiredData[slot] = gauge
        }
        owner.replace(desired.values.toList())
        gaugeTargets.clear()
        gaugeTargets.putAll(desired)
        gaugeTargetData.clear()
        gaugeTargetData.putAll(desiredData)
    }

    private fun retireGaugeTarget(slot: Int) {
        gaugeTargets.remove(slot)?.retire()
        gaugeTargetData.remove(slot)
        gaugeSubscription?.replace(gaugeTargets.values.toList())
    }
    private lateinit var appContext: Context
    private var conWatcher = MutableStateFlow(ConnectStatus.CONNECTING_TORQUE)
    val connectStatus = conWatcher.asStateFlow()

    // Background monitoring already checks actual ECU connectivity every second.
    // Only complete startup here; normal disconnect and fault handling is unchanged.
    fun reconcileStartupConnection(service: TorqueService) {
        if (pollingEnabled && activeService === service && service.torqueService != null &&
            EngineState.connectionKnown() && EngineState.state() != EngineState.State.DISCONNECTED) {
            conWatcher.compareAndSet(ConnectStatus.CONNECTING_ECU, ConnectStatus.CONNECTED)
        }
    }
    private val failedPolls = ConcurrentHashMap<TorqueData, Int>()
    private val commFaultState = MutableStateFlow(false)
    val communicationFault = commFaultState.asStateFlow()

    // Passive diagnostics: no extra PID requests and no changes to scheduling.
    data class DiagnosticsSnapshot(
        val successfulPolls: Long,
        val failedPolls: Long,
        val lastResponseMs: Long,
        val lastSuccessAtMs: Long,
        val quality: PidValidator.Snapshot
    )
    private val diagSuccess = java.util.concurrent.atomic.AtomicLong()
    private val diagFailures = java.util.concurrent.atomic.AtomicLong()
    private val diagLastResponseMs = java.util.concurrent.atomic.AtomicLong(-1L)
    private val diagLastSuccessAtMs = java.util.concurrent.atomic.AtomicLong(0L)
    fun diagnosticsSnapshot(): DiagnosticsSnapshot = DiagnosticsSnapshot(
        diagSuccess.get(), diagFailures.get(),
        diagLastResponseMs.get(), diagLastSuccessAtMs.get(), PidValidator.snapshot()
    )

    private fun ecuUnavailable(service: TorqueService): Boolean =
        !runCatching { service.torqueService?.isConnectedToECU == true }.getOrDefault(false)

    private fun suspendPhysicalPolling() {
        performanceMonitor.reset()
        clearPeaks("ecu_disconnected")
        cancelPendingMinimums()
        failedPolls.clear()
        commFaultState.value = false
    }

    private fun recordDiagnosticResponse(successful: Boolean, responseMs: Long? = null) {
        if (!pollingEnabled) return
        if (responseMs != null) diagLastResponseMs.set(responseMs)
        if (successful) {
            diagSuccess.incrementAndGet()
            diagLastSuccessAtMs.set(android.os.SystemClock.elapsedRealtime())
        }
    }

    private fun markPollResult(gauge: TorqueData, successful: Boolean) {
        if (!pollingEnabled) return
        recordDiagnosticResponse(successful)
        if (!successful) {
            diagFailures.incrementAndGet()
            DiagnosticLog.event("PID_POLL_FAILURE", diagnosticPid(gauge))
        }
        if (successful) failedPolls.remove(gauge)
        else failedPolls.compute(gauge) { _, count -> ((count ?: 0) + 1).coerceAtMost(3) }
        commFaultState.value = data.values.any { (failedPolls[it] ?: 0) >= 3 }
    }
    val cache = mutableMapOf<Int, HashMap<Int, TorqueData>>()
    companion object {
        internal fun activePhysicalPids(): Set<String> =
            PidDataManager.process.activeGaugePids()

        /** Called on the main thread before an APK replacement. */
        private var queenPausedForeground: List<Pair<TorqueRefresher, TorqueService>> = emptyList()
        fun pauseAllForQueenUpdate(): Int {
            val owners = synchronized(instances) { instances.toList() }
            queenPausedForeground = owners.filter { it.pollingOwner == "foreground" && it.pollingEnabled }
                .mapNotNull { owner -> owner.activeService?.let { owner to it } }
            owners.forEach { it.stopExecutors() }
            return owners.size
        }

        fun restoreAfterQueenCancel() {
            val owners = queenPausedForeground
            queenPausedForeground = emptyList()
            owners.forEach { (owner, service) ->
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                    if (!QueenUpdateShutdown.isPreparing()) owner.makeExecutors(service)
                }
            }
        }

        /** Scheduled workers can still finish an in-flight IPC read after cancellation. */
        fun allQueenWorkersIdle(): Boolean =
            PidDataManager.process.gaugeWorkersIdle() && synchronized(instances) { instances.toList() }.all {
                it.executor.activeCount == 0 && it.rpmValidationExecutor.activeCount == 0
            }

        const val DEFAULT_SAMPLE_INTERVAL = 200L
        const val PREFS_NAME = "pid_polling_settings"
        const val KEY_INTERVAL_MS = "sample_interval_ms"
        @Volatile
        var SAMPLE_INTERVAL = DEFAULT_SAMPLE_INTERVAL

        @Volatile
        var REFRESH_INTERVAL = 300L

        private val instances = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<TorqueRefresher, Boolean>()
        )

        fun setGlobalPollingInterval(context: Context, interval: Long, persist: Boolean = true) {
            val value = interval.coerceIn(50L, 500L)
            SAMPLE_INTERVAL = value
            PidDataManager.process.setGaugePollingInterval(value)
            AcquisitionDiagnostics.health.settingChanged(android.os.SystemClock.elapsedRealtime())
            if (persist) context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putLong(KEY_INTERVAL_MS, value)
                .putBoolean("manual_polling_initialized", true).apply()
            val targets = synchronized(instances) { instances.toList() }
            targets.forEach { it.reschedulePolling() }
        }
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
        synchronized(instances) { instances.add(this) }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // Ignore any interval produced by the removed automatic calibration.
        if (!prefs.getBoolean("manual_polling_initialized", false)) {
            prefs.edit().putLong(KEY_INTERVAL_MS, DEFAULT_SAMPLE_INTERVAL)
                .putBoolean("manual_polling_initialized", true).apply()
        }
        SAMPLE_INTERVAL = prefs.getLong(KEY_INTERVAL_MS, DEFAULT_SAMPLE_INTERVAL).coerceIn(50L, 500L)
        PidDataManager.process.setGaugePollingInterval(SAMPLE_INTERVAL)
    }

    private fun diagnosticPid(gauge: TorqueData): String = "gauge=\"${gauge.display.label}\" pid=${gauge.display.pid}"

    private fun cancelPendingMinimums() {
        synchronized(pendingMinimums) {
            pendingMinimums.forEach { (gauge, pending) ->
                DiagnosticLog.event("MIN_CANCEL", "id=${pending.id} ${diagnosticPid(gauge)} reason=screen_or_polling_change")
                pending.task?.cancel(false)
            }
            pendingMinimums.clear()
        }
    }

    fun populateQuery(pos: Int, screen: Int, query: Display): TorqueData {
        performanceMonitor.reset()
        if (activeScreen != screen) {
            diagLastResponseMs.set(-1L)
            diagLastSuccessAtMs.set(0L)
            cancelPendingMinimums()
            clearPeaks("screen_change")
            activeScreen = screen
        }
        data[pos]?.let { old ->
            clearPeak(old, "gauge_replaced")
            synchronized(pendingMinimums) {
                pendingMinimums.remove(old)?.let { pending ->
                    DiagnosticLog.event("MIN_CANCEL", "id=${pending.id} ${diagnosticPid(old)} reason=gauge_replaced")
                    pending.task?.cancel(false)
                }
            }
        }
        retireGaugeTarget(pos)
        data[pos]?.pauseModifierHistory()
        data[pos]?.stopRefreshing(true)
        val cacheItem = cache[screen]?.get(pos)
        val torqueData = if (cacheItem?.display?.equals(query) == true) {
            cacheItem
        } else {
            TorqueData(query)
        }
        cache.getOrPut(screen) {
            HashMap()
        }[pos] = torqueData
        if (VirtualPid.isSpeedLimitDelta(query.pid)) torqueData.invalidateGpsReading()
        // Cached gauges retain their statistical samples until a fresh source update.
        data[pos] = torqueData
        slotScreens[pos] = screen
        Timber.i("Setting query: $query for pos $pos on screen $screen")
        return torqueData
    }

    suspend fun makeExecutors(service: TorqueService) {
        if (QueenUpdateShutdown.isPreparing()) return
        pollingEnabled = true
        activeService = service
        failedPolls.clear()
        commFaultState.value = false
        updateGaugeDemand(service)
        val foundValid = data.values.any { it.pid != null }
        if (!foundValid) {
            conWatcher.value = ConnectStatus.SETUP_GAUGE
            return
        }
        if (conWatcher.value == ConnectStatus.SETUP_GAUGE) {
            conWatcher.value = ConnectStatus.CONNECTING_TORQUE
        }
        service.addConnectCallback {
            conWatcher.compareAndSet(ConnectStatus.CONNECTING_TORQUE, ConnectStatus.CONNECTING_ECU)
        }

        // SAMPLE_INTERVAL is the persisted manual PID polling period.
        // REFRESH_INTERVAL is the separate user-controlled gauge animation duration.
        data.entries.forEachIndexed { index, entry ->
            val slot = entry.key
            val torqueData = entry.value
            // Physical gauges are driven exclusively by PidDataManager.
            if (VirtualPid.find(torqueData.display.pid) == null) return@forEachIndexed
            val period = if (VirtualPid.isSpeedLimitDelta(torqueData.display.pid)) 250L else SAMPLE_INTERVAL
            val refreshOffset = (period / data.size) * index
            if (torqueData.pid != null) {
                if (torqueData.refreshTimer == null) {
                    Timber.i("Scheduled item in position $index with $refreshOffset delay")
                    // The scheduled task must survive initial connection/API failures.
                    val physical = VirtualPid.isSpeedLimitDelta(torqueData.display.pid)
                    torqueData.refreshTimer = executor.scheduleWithFixedDelay({
                        if (!TorqueRecoveryGate.enter()) return@scheduleWithFixedDelay
                        try {
                        val monitorEpoch = performanceMonitor.generation()
                        val monitorStart = android.os.SystemClock.elapsedRealtime()
                        val timing = if (physical) PollTiming() else null
                        try {
                            refreshVirtualGauge(service, torqueData, timing)
                        } catch (e: Exception) {
                            Timber.e("Refresh failed in pos $index", e)
                            if (VirtualPid.isSpeedLimitDelta(torqueData.display.pid)) {
                                if (torqueData.invalidateGpsReading()) handler.post { torqueData.sendNotifyUpdate() }
                                DiagnosticLog.event("SPEED_LIMIT_PID_ERROR", e.javaClass.simpleName)
                            } else if (ecuUnavailable(service)) suspendPhysicalPolling()
                            else markPollResult(torqueData, false)
                        } finally {
                            if (physical && pollingEnabled && activeService === service) {
                                // Observational only; never let diagnostics terminate a polling task.
                                runCatching {
                                    val end = android.os.SystemClock.elapsedRealtime()
                                    val change = if (timing?.responseMs != null)
                                        performanceMonitor.record(monitorEpoch, slot, monitorStart, end,
                                            period, timing.responseMs, conWatcher.value == ConnectStatus.CONNECTED &&
                                                (!EngineState.connectionKnown() || EngineState.state(end) != EngineState.State.DISCONNECTED))
                                    else {
                                        performanceMonitor.skip(monitorEpoch, slot)
                                        null
                                    }
                                    if (change != null) DiagnosticLog.event("POLL_PERFORMANCE_" + change.mode.name,
                                        "owner=$pollingOwner dashboard=${activeScreen?.plus(1)} targetDelayMs=$period " +
                                        "percent=${change.percent} actualMs=${change.actualMs} expectedMs=${change.expectedMs} " +
                                        "workMs=${change.workMs} schedulerMs=${change.schedulerMs} " +
                                        "responseMs=${change.responseMs} slots=${change.slots} rate=${change.rate}")
                                }
                            }
                        }
                        } finally { TorqueRecoveryGate.leave() }
                    }, refreshOffset, period, TimeUnit.MILLISECONDS)
                }
            } else {
                Timber.i("No reason to schedule item in position $index")
            }
        }
    }

    class PollTiming(var responseMs: Long? = null)

    private fun refreshVirtualGauge(service: TorqueService, torqueData: TorqueData, timing: PollTiming? = null) {
        // GPS and fuel virtual readings never contact Torque.
        val virtual = VirtualPid.find(torqueData.display.pid)
        if (virtual != null) {
            if (virtual.id == VirtualPid.SPEED_LIMIT_DELTA) {
                refreshSpeedLimitDelta(service, torqueData, timing)
                return
            }
            val value = when {
                VirtualPid.isRollingFuel(virtual.id) -> FuelMonitor.rollingValue(virtual.id)
                virtual.id.startsWith("VS_TRIP3_") -> FuelMonitor.trip3Value(virtual.id)
                virtual.id.startsWith("VS_TANK_") -> FuelMonitor.tankValue(virtual.id)
                else -> FuelMonitor.dailyValue(virtual.id)
            }
            if (value == null) {
                if ((VirtualPid.isRollingFuel(virtual.id) || torqueData.smoothingEnabled) && torqueData.invalidateGpsReading())
                    handler.post { torqueData.sendNotifyUpdate() }
                return
            }
            if (torqueData.updateReading(value)) {
                torqueData.hasReceivedReading = true
                torqueData.hasReceivedNonZero = torqueData.hasReceivedNonZero || value != 0.0
                handler.post { torqueData.sendNotifyUpdate() }
            }
            return
        }
    }

    /** Runs on the manager's per-PID worker. No normal gauge PID IPC here. */
    private fun consumePhysicalGauge(service: TorqueService, slot: Int, torqueData: TorqueData,
                                     target: GaugePidTarget, delivery: GaugePidDelivery) {
        if (!target.active || !pollingEnabled || activeService !== service || data[slot] !== torqueData) return
        if (!delivery.connected) {
            suspendPhysicalPolling()
            return
        }
        conWatcher.value = ConnectStatus.CONNECTED
        val observation = delivery.observation ?: return
        if (observation.generation != PidSampleCache.generation() ||
            observation.recoveryEpoch != TorqueRecoveryGate.generation) return
        val monitorEpoch = performanceMonitor.generation()
        val response = observation.responseMs.takeIf { delivery.acquisitionPerformed }
        response?.let { diagLastResponseMs.set(it) }
        try {
            applyPhysicalObservation(service, torqueData, target.pid, observation)
        } catch (e: Exception) {
            Timber.w(e, "Gauge processing failed in slot %s", slot)
            if (target.active && pollingEnabled && activeService === service) markPollResult(torqueData, false)
        } finally {
            if (target.active && pollingEnabled && activeService === service) runCatching {
                val end = android.os.SystemClock.elapsedRealtime()
                val period = delivery.periodMs
                val change = if (response != null)
                    performanceMonitor.record(monitorEpoch, slot, delivery.startedAtMs, end,
                        period, response, conWatcher.value == ConnectStatus.CONNECTED &&
                            (!EngineState.connectionKnown() || EngineState.state(end) != EngineState.State.DISCONNECTED))
                else {
                    performanceMonitor.skip(monitorEpoch, slot)
                    null
                }
                if (change != null) DiagnosticLog.event("POLL_PERFORMANCE_" + change.mode.name,
                    "owner=$pollingOwner dashboard=${activeScreen?.plus(1)} targetDelayMs=$period " +
                    "percent=${change.percent} actualMs=${change.actualMs} expectedMs=${change.expectedMs} " +
                    "workMs=${change.workMs} schedulerMs=${change.schedulerMs} " +
                    "responseMs=${change.responseMs} slots=${change.slots} rate=${change.rate}")
            }
        }
    }

    private fun applyPhysicalObservation(service: TorqueService, torqueData: TorqueData,
                                         pid: String, observation: GaugePidObservation) {
        val quality = torqueData.consumeGaugeQuality(observation.quality, observation.generation)
        val modifierEnabled = torqueData.display.modifierEnabled && torqueData.display.modifierType in 1..2
        // A cached repeat remains a usable transport response. Each gauge keeps
        // its own source-token cursor for modifiers and corroborated peaks.
        markPollResult(torqueData, !quality.requestFailed)
        if (quality.suspectReason == "response_size") {
            DiagnosticLog.event("PID_RESPONSE_MISSING", diagnosticPid(torqueData))
        }
        val value = observation.value
        if (quality.quality == PidValidator.Quality.SUSPECT) {
            clearPeak(torqueData, "suspect")
            return
        }
        if (value == null) return
        if (modifierEnabled && quality.quality != PidValidator.Quality.VALID) {
            return
        }
        // The first observed timestamp may belong to Torque's old cache.
        // Wait for a subsequent distinct source timestamp before seeding history.
        if (modifierEnabled && torqueData.modifierAwaitingFreshSample) {
            torqueData.modifierAwaitingFreshSample = false
            return
        }
        if (modifierEnabled) torqueData.resumeModifierHistory()
        if (!torqueData.updateReading(value)) {
            clearPeak(torqueData, "reading_rejected")
            DiagnosticLog.event("PID_REJECTED", "${diagnosticPid(torqueData)} raw=$value")
            return
        }
        torqueData.hasReceivedReading = true
        if (pollingOwner == "background" && quality.quality == PidValidator.Quality.VALID &&
            !PidValidator.sourceExpired(pid, quality.updateTime) &&
            backgroundStarted.compareAndSet(false, true)) {
            DiagnosticLog.event("BACKGROUND_OP_START", "op=dashboard_1 stage=first_valid_physical_read pid=$pid token=${quality.updateTime}")
        }
        // All-time PEAK must persist even when no gauge view exists.
        if (quality.quality == PidValidator.Quality.VALID && !torqueData.modifierWindowIncomplete &&
            data.entries.any { it.key in 0..2 && it.value === torqueData }) {
            val display = torqueData.display
            val previous = AllTimePeakStore.get(appContext, display)
            if (display.pid.isNotBlank() && (previous == null || torqueData.lastData > previous)) {
                val bounds = PidValidator.bounds(display.pid)
                val context = "recordedAt=${java.time.ZonedDateTime.now()} " +
                    "raw=$value nativeUnit=${bounds?.unit ?: "unknown"} " +
                    "pidMin=${bounds?.minimum ?: "unknown"} pidMax=${bounds?.maximum ?: "unknown"} " +
                    "tolerance=1 sourceTimestamp=${quality.updateTime} quality=VALID " +
                    "dashboard=${activeScreen ?: "unknown"} " +
                    "mode=unspecified"
                val now = android.os.SystemClock.elapsedRealtime()
                val candidate = pendingPeaks[torqueData]
                if (candidate != null && quality.updateTime > candidate.token &&
                    now - candidate.elapsedMs <= 2_000L) {
                    // Commit the lower of two corroborating readings, not an isolated spike.
                    val confirmed = minOf(candidate.value, torqueData.lastData)
                    pendingPeaks.remove(torqueData)
                    synchronized(AllTimePeakStore) {
                        val latest = AllTimePeakStore.get(appContext, display)
                        if (latest == null || confirmed > latest) {
                            AllTimePeakStore.set(appContext, display, confirmed, display.label,
                                "$context candidate=${candidate.value} candidateToken=${candidate.token} corroborated=${torqueData.lastData}")
                        }
                    }
                } else if (candidate == null || quality.updateTime != candidate.token) {
                    clearPeak(torqueData, "expired_or_reordered")
                    pendingPeaks[torqueData] = PeakCandidate(torqueData.lastData, quality.updateTime, now)
                    DiagnosticLog.event("PEAK_CANDIDATE", "${diagnosticPid(torqueData)} value=${torqueData.lastData} $context")
                }
            } else clearPeak(torqueData, "not_above_record")
        }
        if (quality.quality == PidValidator.Quality.VALID && !torqueData.modifierWindowIncomplete && data[7] === torqueData) {
            val mode = torqueData.display.maxMarksActive
            val legacyMax = mode == MaxControl.OFF &&
                (!torqueData.display.hasHorizontalDailyMaxEnabled() || torqueData.display.horizontalDailyMaxEnabled)
            if (mode == MaxControl.MAX || mode == MaxControl.BOTH || legacyMax) {
                DailyPeakStore.recordMaximum(appContext, torqueData.display, torqueData.lastData, horizontalBar = true)
            }
            if (mode == MaxControl.MIN || mode == MaxControl.BOTH) {
                validateMinimumIfNeeded(service, torqueData, torqueData.lastData)
            }
        } else if (quality.quality == PidValidator.Quality.VALID && !torqueData.modifierWindowIncomplete) when (torqueData.display.maxMarksActive) {
            MaxControl.MAX -> DailyPeakStore.recordMaximum(appContext, torqueData.display, torqueData.lastData)
            MaxControl.MIN -> validateMinimumIfNeeded(service, torqueData, torqueData.lastData)
            MaxControl.BOTH -> {
                DailyPeakStore.recordMaximum(appContext, torqueData.display, torqueData.lastData)
                validateMinimumIfNeeded(service, torqueData, torqueData.lastData)
            }
            else -> Unit
        }
        Timber.d("Got valid $value from torque for ${torqueData.display.label}")
        if (value != 0.0) {
            torqueData.hasReceivedNonZero = true
        }
        if (value != 0.0 || torqueData.hasReceivedNonZero || torqueData.allowInitialZeroUpdates) {
            handler.post {
                torqueData.sendNotifyUpdate()
            }
        }
    }

    private var lastDeltaComparisonMs = 0L
    private fun refreshSpeedLimitDelta(service: TorqueService, gauge: TorqueData, timing: PollTiming? = null) {
        if (!pollingEnabled) return
        val reading = SpeedLimitController.currentForDelta(appContext)
        var obdMph: Double? = PidValidator.cachedObdMph()
        var speedToken = PidSampleCache.generation()?.let { PidSampleCache.coreSnapshot(it).latest[CorePidInventory.OBD_SPEED]?.sourceToken } ?: 0L
        if (reading != null && obdMph == null) {
            service.runIfConnected { ts ->
                if (!ts.isConnectedToECU) return@runIfConnected
                val pid = CorePidInventory.OBD_SPEED
                val generation = PidSampleCache.generation()
                val requestStarted = android.os.SystemClock.elapsedRealtime()
                PidSampleCache.request(generation, pid, "gauge", requestStarted)
                val apiStartNs = System.nanoTime()
                val raw = AcquisitionDiagnostics.read(ts, arrayOf(pid), pollingOwner).firstOrNull()
                val apiResponseMs = (System.nanoTime() - apiStartNs) / 1_000_000.0
                val responseMs = android.os.SystemClock.elapsedRealtime() - requestStarted
                timing?.responseMs = responseMs
                val checked = PidValidator.inspect(ts, pid, raw, minimum = 0.0, maximum = 255.0,
                    consumer = "limit_delta")
                // This virtual gauge actually reads OBD speed. Count the existing
                // transport response, not GPS or local virtual calculations.
                // Do not route through markPollResult: road availability is not a link fault.
                PidSampleCache.completed(generation, pid, android.os.SystemClock.elapsedRealtime() - requestStarted)
                if (pollingEnabled && activeService === service && ts.isConnectedToECU) {
                    PidSampleCache.publish(generation, pid, raw, checked.updateTime, checked.quality,
                        suspectReason = checked.suspectReason)
                    recordDiagnosticResponse(raw != null && !checked.requestFailed, responseMs)
                    if (raw != null) observeRequest(pid, apiResponseMs, checked)
                }
                val unit = PidValidator.bounds(pid)?.unit?.trim()?.lowercase(java.util.Locale.US)
                if (raw != null && raw in 0.0..255.0 && checked.quality != PidValidator.Quality.SUSPECT &&
                    BackgroundCoreReadiness.current(checked.updateTime, EngineState.connectionStartedAt(), System.currentTimeMillis()) && ts.isConnectedToECU) {
                    obdMph = when (unit) {
                        "km/h", "kph", "kmh" -> raw / 1.609344
                        "mph" -> raw
                        else -> null
                    }
                    speedToken = checked.updateTime
                }
            }
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (reading != null && (lastDeltaComparisonMs == 0L || now - lastDeltaComparisonMs >= 60_000L)) {
            lastDeltaComparisonMs = now
            DiagnosticLog.event("LIMIT_DELTA_SPEED", "obdMph=$obdMph gpsMph=${reading.deltaMph?.plus(reading.postedMph)} limit=${reading.postedMph} retained=${reading.retained} assumed=${reading.assumed} obdToken=$speedToken")
        }
        val value = if (reading != null) obdMph?.minus(reading.postedMph) else null
        if (reading == null || value == null || !value.isFinite()) {
            clearPeak(gauge, "gps_unavailable")
            if (gauge.invalidateGpsReading()) handler.post { gauge.sendNotifyUpdate() }
            return
        }
        val newSource = gauge.lastGpsFixMs != reading.fixMs
        if (!gauge.updateReading(value)) return
        gauge.lastGpsFixMs = reading.fixMs
        gauge.hasReceivedReading = true
        gauge.hasReceivedNonZero = gauge.hasReceivedNonZero || value != 0.0
        if (newSource && !reading.retained && !reading.assumed && !gauge.modifierWindowIncomplete) {
            val display = gauge.display
            val horizontal = data[7] === gauge
            val mode = display.maxMarksActive
            val legacyMax = horizontal && mode == MaxControl.OFF &&
                (!display.hasHorizontalDailyMaxEnabled() || display.horizontalDailyMaxEnabled)
            if (mode == MaxControl.MAX || mode == MaxControl.BOTH || legacyMax)
                DailyPeakStore.recordMaximum(appContext, display, gauge.lastData, horizontalBar = horizontal)
            if (mode == MaxControl.MIN || mode == MaxControl.BOTH)
                DailyPeakStore.recordMinimum(appContext, display, gauge.lastData, LocalDate.now().toString())
            // GPS source already requires a confirmed road; still require two distinct
            // fixes for a new all-time peak, just as for the physical round gauges.
            if (horizontal || data.entries.any { it.key in 0..2 && it.value === gauge }) {
                val prior = AllTimePeakStore.get(appContext, display)
                val candidate = pendingPeaks[gauge]
                if (prior == null || gauge.lastData > prior) {
                    if (candidate != null && reading.fixMs - candidate.token in 1L..2500L) {
                        val confirmed = minOf(candidate.value, gauge.lastData)
                        pendingPeaks.remove(gauge)
                        synchronized(AllTimePeakStore) {
                            val latest = AllTimePeakStore.get(appContext, display)
                            if (latest == null || confirmed > latest)
                                AllTimePeakStore.set(appContext, display, confirmed)
                        }
                    } else {
                        pendingPeaks[gauge] = PeakCandidate(gauge.lastData, reading.fixMs, reading.fixMs)
                    }
                } else clearPeak(gauge, "not_above_record")
            }
        }
        if (reading.retained || reading.assumed) clearPeak(gauge, if (reading.assumed) "limit_assumed" else "limit_retained")
        handler.post { gauge.sendNotifyUpdate() }
    }

    /**
     * Validate each new daily minimum over one fixed five-second window.
     * Subsequent lower readings update the candidate without resetting its timer.
     * RPM is checked only at the beginning and end of the window.
     */
    private fun validateMinimumIfNeeded(service: TorqueService, gauge: TorqueData, candidate: Double) {
        if (!pollingEnabled || gauge.modifierWindowIncomplete || ecuUnavailable(service)) return
        if (EngineState.minimumBlocked()) {
            cancelPendingMinimums()
            return
        }
        val engine = EngineState.state()
        if (engine == EngineState.State.OFF) {
            if (DailyPeakStore.isNewMinimum(appContext, gauge.display, candidate))
                DiagnosticLog.recordChange("MIN_BLOCKED", "${activeScreen}:${gauge.display.pid}", null, candidate, gauge.display.label, "reason=engine_off dashboard=$activeScreen")
            return
        }
        // UNKNOWN or disconnected global state must not prevent direct RPM validation.
        synchronized(pendingMinimums) {
            // Existing windows consume only readings from this gauge's normal PID polling.
            val existing = pendingMinimums[gauge]
            if (existing != null) {
                if (existing.collecting && candidate.isFinite()) {
                    existing.samples++
                    val previous = existing.lowest
                    if (previous == null || candidate < previous) {
                        existing.lowest = candidate
                        DiagnosticLog.event("MIN_CANDIDATE", "id=${existing.id} ${diagnosticPid(gauge)} value=$candidate sample=${existing.samples}")
                    }
                }
                return
            }
            if (!DailyPeakStore.isNewMinimum(appContext, gauge.display, candidate)) return
            val date = LocalDate.now().toString()
            // The triggering reading is deliberately NOT a validated candidate.
            val pending = PendingMinimum(date, minSequence.incrementAndGet(), android.os.SystemClock.elapsedRealtime())
            pendingMinimums[gauge] = pending
            pending.task = rpmValidationExecutor.schedule(initialCheck@{
                try {
                    var rpmValid = false
                    var initialRpm: Double? = null
                    var initialRpmUpdate = 0L
                    val initialStarted = android.os.SystemClock.elapsedRealtime()
                    val initialQueried = service.runIfConnected { ts ->
                        // A freshly connected Torque service may have no RPM timestamp yet.
                        // Retry briefly off the gauge thread; never accept a stale or
                        // engine-off RPM, and never start collecting before validation.
                        val deadline = android.os.SystemClock.elapsedRealtime() + 1000L
                        var initialAgeMs: Long? = null
                        do {
                            if (!ts.isConnectedToECU || !pollingEnabled || activeService !== service || EngineState.minimumBlocked()) break
                            val aplGeneration = PidSampleCache.generation()
                            val aplRpmStarted = android.os.SystemClock.elapsedRealtime()
                            PidSampleCache.request(aplGeneration, AplPidInventory.RPM, "minimum", aplRpmStarted)
                            val rpm = AcquisitionDiagnostics.read(ts, arrayOf("0c,0"), "minimum").firstOrNull()
                            initialRpm = rpm
                            initialRpmUpdate = TorquePidSource.readUpdateTimes(ts, arrayOf("0c,0")).firstOrNull() ?: 0L
                            PidSampleCache.completed(aplGeneration, AplPidInventory.RPM, android.os.SystemClock.elapsedRealtime() - aplRpmStarted)
                            initialAgeMs = rpmAgeMs(initialRpmUpdate, System.currentTimeMillis())
                            rpmValid = ts.isConnectedToECU && rpm != null && rpm.isFinite() &&
                                rpm > 300.0 && rpm <= 7000.0 &&
                                initialAgeMs != null && initialAgeMs <= maxRpmAgeMs
                            AcquisitionDiagnostics.fresh(AplPidInventory.RPM, initialRpmUpdate,
                                rpm != null && rpm.isFinite() && rpm in 0.0..7000.0 && initialAgeMs != null && initialAgeMs <= maxRpmAgeMs, "minimum")
                            if (rpmValid) PidSampleCache.publish(aplGeneration, AplPidInventory.RPM, rpm, initialRpmUpdate, PidValidator.Quality.VALID)
                            if (rpmValid || !pollingEnabled || activeService !== service ||
                                android.os.SystemClock.elapsedRealtime() >= deadline) break
                            Thread.sleep(200L)
                        } while (true)
                        DiagnosticLog.event("MIN_RPM_INITIAL",
                            "id=${pending.id} ${diagnosticPid(gauge)} rpm=$initialRpm rpmUpdateMs=$initialRpmUpdate ageMs=$initialAgeMs valid=$rpmValid ecu=${ts.isConnectedToECU} durationMs=${android.os.SystemClock.elapsedRealtime() - initialStarted}")
                    }

                    synchronized(pendingMinimums) {
                        if (pendingMinimums[gauge] !== pending) return@initialCheck
                        if (!rpmValid || !pollingEnabled || activeService !== service ||
                            gauge !in data.values || date != LocalDate.now().toString()) {
                            if (!rpmValid) DiagnosticLog.repeatedMinReject(gauge.display.pid.toString(), "initial_rpm_invalid", "id=${pending.id} ${diagnosticPid(gauge)} rpmValid=false")
                            else DiagnosticLog.event("MIN_REJECT", "id=${pending.id} ${diagnosticPid(gauge)} reason=initial_state_changed")
                            pendingMinimums.remove(gauge)
                            return@initialCheck
                        }
                        DiagnosticLog.event("MIN_TRIGGER", "id=${pending.id} ${diagnosticPid(gauge)} candidate=$candidate")
                        // Only subsequent normal polling samples can initialize lowest.
                        pending.collecting = true
                        pending.task = rpmValidationExecutor.schedule({
                            try {
                                // Atomically close the sampling window before the final RPM IPC.
                                val minimum = synchronized(pendingMinimums) {
                                    if (pendingMinimums[gauge] !== pending || !pending.collecting) null
                                    else {
                                        pending.collecting = false
                                        pending.lowest
                                    }
                                }
                                if (minimum != null) {
                                    var finalRpmValid = false
                                    var finalRpm: Double? = null
                                    val finalStarted = android.os.SystemClock.elapsedRealtime()
                                    val finalQueried = service.runIfConnected { ts ->
                                        // Torque can return a cached RPM that is already over two seconds old.
                                        // Close the candidate window at five seconds (above), then allow a
                                        // bounded asynchronous retry for a genuinely fresh RPM timestamp.
                                        // This does not block gauge polling or relax the freshness requirement.
                                        val deadline = android.os.SystemClock.elapsedRealtime() + 2500L
                                        var finalUpdate = 0L
                                        var finalAgeMs: Long? = null
                                        do {
                                            if (!ts.isConnectedToECU || !pollingEnabled || activeService !== service || EngineState.minimumBlocked()) break
                                            val aplGeneration = PidSampleCache.generation()
                            val aplRpmStarted = android.os.SystemClock.elapsedRealtime()
                            PidSampleCache.request(aplGeneration, AplPidInventory.RPM, "minimum", aplRpmStarted)
                            val rpm = AcquisitionDiagnostics.read(ts, arrayOf("0c,0"), "minimum").firstOrNull()
                                            finalRpm = rpm
                                            finalUpdate = TorquePidSource.readUpdateTimes(ts, arrayOf("0c,0")).firstOrNull() ?: 0L
                                            PidSampleCache.completed(aplGeneration, AplPidInventory.RPM, android.os.SystemClock.elapsedRealtime() - aplRpmStarted)
                                            finalAgeMs = rpmAgeMs(finalUpdate, System.currentTimeMillis())
                                            finalRpmValid = ts.isConnectedToECU && rpm != null && rpm.isFinite() &&
                                                rpm > 300.0 && rpm <= 7000.0 && rpm != initialRpm &&
                                                finalAgeMs != null && finalAgeMs <= maxRpmAgeMs &&
                                                finalUpdate != initialRpmUpdate
                                            AcquisitionDiagnostics.fresh(AplPidInventory.RPM, finalUpdate,
                                                rpm != null && rpm.isFinite() && rpm in 0.0..7000.0 && finalAgeMs != null && finalAgeMs <= maxRpmAgeMs, "minimum")
                                            if (finalRpmValid) PidSampleCache.publish(aplGeneration, AplPidInventory.RPM, rpm, finalUpdate, PidValidator.Quality.VALID)
                                            if (finalRpmValid || !pollingEnabled || activeService !== service ||
                                                android.os.SystemClock.elapsedRealtime() >= deadline) break
                                            Thread.sleep(200L)
                                        } while (true)
                                        DiagnosticLog.event("MIN_RPM_FINAL", "id=${pending.id} ${diagnosticPid(gauge)} rpm=$finalRpm rpmUpdateMs=$finalUpdate ageMs=$finalAgeMs initialRpmUpdateMs=$initialRpmUpdate valid=$finalRpmValid ecu=${ts.isConnectedToECU} candidate=$minimum samples=${pending.samples} elapsedMs=${android.os.SystemClock.elapsedRealtime() - pending.startMs} durationMs=${android.os.SystemClock.elapsedRealtime() - finalStarted}")
                                    }
                                    if (!finalQueried) DiagnosticLog.event("MIN_RPM_FINAL", "id=${pending.id} ${diagnosticPid(gauge)} error=torque_unbound")
                                    synchronized(pendingMinimums) {
                                        if (!finalRpmValid) DiagnosticLog.event("MIN_REJECT", "id=${pending.id} ${diagnosticPid(gauge)} value=$minimum reason=${if (initialRpm != null && finalRpm == initialRpm) "unchanged_rpm" else "final_rpm"}")
                                        if (finalRpmValid && (pendingMinimums[gauge] !== pending || !pollingEnabled || activeService !== service || gauge !in data.values || date != LocalDate.now().toString())) DiagnosticLog.event("MIN_REJECT", "id=${pending.id} ${diagnosticPid(gauge)} reason=state_changed")
                                        if (finalRpmValid && pendingMinimums[gauge] === pending &&
                                            pollingEnabled && !gauge.modifierWindowIncomplete && activeService === service &&
                                            gauge in data.values && date == LocalDate.now().toString()) {
                                            DiagnosticLog.event("MIN_ACCEPT", "id=${pending.id} ${diagnosticPid(gauge)} value=$minimum")
                                            DailyPeakStore.recordMinimum(appContext, gauge.display, minimum, date)
                                            handler.post { if (pollingEnabled) gauge.sendNotifyUpdate() }
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                DiagnosticLog.event("MIN_REJECT", "id=${pending.id} ${diagnosticPid(gauge)} reason=final_exception type=${e.javaClass.simpleName}")
                                Timber.w(e, "RPM minimum validation failed; candidate rejected")
                            } finally {
                                synchronized(pendingMinimums) {
                                    if (pendingMinimums[gauge] === pending) pendingMinimums.remove(gauge)
                                }
                            }
                        }, 5, TimeUnit.SECONDS)
                    }
                } catch (e: Exception) {
                    DiagnosticLog.event("MIN_REJECT", "id=${pending.id} ${diagnosticPid(gauge)} reason=initial_exception type=${e.javaClass.simpleName}")
                    Timber.w(e, "Initial RPM minimum validation failed; candidate rejected")
                    synchronized(pendingMinimums) {
                        if (pendingMinimums[gauge] === pending) pendingMinimums.remove(gauge)
                    }
                }
            }, 0, TimeUnit.MILLISECONDS)
        }
    }

    private fun reschedulePolling() {
        handler.post {
            val service = activeService ?: return@post
            if (!pollingEnabled) return@post
            performanceMonitor.reset()
            data.values.forEach { it.stopRefreshing() }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                if (pollingEnabled) makeExecutors(service)
            }
        }
    }

    fun stopExecutors() {
        pollingEnabled = false
        gaugeSubscription?.close()
        gaugeSubscription = null
        gaugeTargets.clear()
        gaugeTargetData.clear()
        backgroundStarted.set(false)
        diagLastResponseMs.set(-1L)
        diagLastSuccessAtMs.set(0L)
        performanceMonitor.reset()
        clearPeaks("polling_stopped")
        failedPolls.clear()
        commFaultState.value = false
        cancelPendingMinimums()
        activeService = null
        Timber.i("Telling Torque refreshers to stop")
        for (td in data.values) {
            td.pauseModifierHistory()
            if (VirtualPid.isSpeedLimitDelta(td.display.pid)) td.invalidateGpsReading()
            td.stopRefreshing()
        }
    }

    fun closeBackground() {
        stopExecutors()
        executor.shutdown()
        rpmValidationExecutor.shutdown()
        synchronized(instances) { instances.remove(this) }
    }

    fun removeQuery(pos: Int) {
        val old = data.remove(pos) ?: return
        retireGaugeTarget(pos)
        clearPeak(old, "gauge_removed")
        synchronized(pendingMinimums) { pendingMinimums.remove(old)?.task?.cancel(false) }
        old.pauseModifierHistory()
        old.stopRefreshing(true)
        slotScreens.remove(pos)
    }

    fun hasChanged(idx: Int, otherScreen: Display?, screen: Int? = null): Boolean {
        if (!data.containsKey(idx) || (screen != null && slotScreens[idx] != screen)) return true
        return data[idx]?.display?.equals(otherScreen) != true
    }

    fun updateIfNeeded(pos: Int, screen: Int, query: Display): TorqueData {
        return if (hasChanged(pos, query, screen)) {
            populateQuery(pos, screen, query)
        } else {
            data[pos]!!
        }
    }

}
