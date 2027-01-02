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
    CONNECTING_SOURCE, CONNECTING_ECU, CONNECTED, SETUP_GAUGE
}

class GaugeRefresher(private val pollingOwner: String = "foreground") {
    private val backgroundStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    internal fun combinedRequestDiagnostics(now: Long): GaugeRequestDiagnostics.Summary {
        return AcquisitionDiagnostics.monitor.summary(now)
    }
    internal fun hasTerminatedTimers(): Boolean = pollingEnabled &&
        (gaugeSubscription?.hasTerminated() == true || data.values.any {
            it.refreshTimer?.let { timer -> timer.isDone || timer.isCancelled } == true
        })
    val data = HashMap<Int, GaugeData>()
    private val executor = ScheduledThreadPoolExecutor(7)
    private val rpmValidationExecutor = ScheduledThreadPoolExecutor(1)
    private data class PendingMinimum(val date: String, val id: Long, val startMs: Long, var lowest: Double? = null, var collecting: Boolean = false, var samples: Int = 0, var task: ScheduledFuture<*>? = null)
    private data class PeakCandidate(val value: Double, val token: Long, val elapsedMs: Long)
    private val pendingPeaks = java.util.concurrent.ConcurrentHashMap<GaugeData, PeakCandidate>()
    private fun clearPeak(gauge: GaugeData, reason: String) {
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
    private val pendingMinimums = ConcurrentHashMap<GaugeData, PendingMinimum>()
    val handler = Handler(Looper.getMainLooper())
    @Volatile private var pollingEnabled = false
    @Volatile private var activeService: TelemetryService? = null
    private var gaugeSubscription: PidDataManager.GaugeOwner? = null
    private var localDemand: PidDataManager.Subscription? = null
    private val nativeSlots = mutableMapOf<Int,String>()
    private val gaugeTargets = HashMap<Int, GaugePidTarget>()
    private val gaugeTargetData = HashMap<Int, GaugeData>()

    /** Called by dashboard configuration on the main thread. Only the manager
     * schedules physical PID acquisition; these targets receive its readings. */
    private fun updateGaugeDemand(service: TelemetryService) {
        if (!pollingEnabled) return
        val owner = gaugeSubscription ?: PidDataManager.process.registerGaugeOwner(pollingOwner)
            .also { gaugeSubscription = it }
        nativeSlots.clear()
        val desired = HashMap<Int, GaugePidTarget>()
        val desiredData = HashMap<Int, GaugeData>()
        for ((slot, gauge) in data) {
            if (VirtualPid.retired(gauge.display.pid)) continue
            val pid = gauge.pid ?: continue
            val local = VirtualPid.find(gauge.display.pid)
            if (local != null) {
                if (!gauge.display.disabled && VirtualPid.nativeOnly(local.id)) nativeSlots[slot] = gauge.display.pid
                continue
            }
            val existing = gaugeTargets[slot]
            val target = if (existing != null && existing.active && existing.pid == pid &&
                existing.service === service && gaugeTargetData[slot] === gauge) existing
            else GaugePidTarget(pid, service, pollingOwner) { recipient, delivery ->
                consumePhysicalGauge(service, slot, gauge, recipient, delivery)
            }
            desired[slot] = target
            desiredData[slot] = gauge
        }
        if (nativeSlots.isNotEmpty() && localDemand == null)
            localDemand = PidDataManager.process.subscribe("native_virtual:$pollingOwner")
        localDemand?.replacePids(nativeSlots.values.toList())
        val added = desired.filter { (slot,target) -> gaugeTargets[slot] !== target }.values
        owner.replace(desired.values.toList())
        gaugeTargets.clear()
        gaugeTargets.putAll(desired)
        gaugeTargetData.clear()
        gaugeTargetData.putAll(desiredData)
        // Push mode otherwise wakes only on a new source token.
        val batch = NativeSource.batch
        if (added.isNotEmpty() && batch != null && NativeFeed.active && !NativeFeed.standby) {
            val now = android.os.SystemClock.elapsedRealtime()
            val ready = added.map { it.pid }.filterTo(linkedSetOf()) { batch.freshForGauge(it,now) }
            DiagnosticLog.event("GAUGE_ATTACH","owner=$pollingOwner pids=${added.map { it.pid }} fresh=$ready")
            if (ready.isNotEmpty()) PidDataManager.process.nativePublished(ready)
        }
    }

    private fun retireGaugeTarget(slot: Int) {
        if (nativeSlots.remove(slot) != null) localDemand?.replacePids(nativeSlots.values.toList())
        gaugeTargets.remove(slot)?.retire()
        gaugeTargetData.remove(slot)
        gaugeSubscription?.replace(gaugeTargets.values.toList())
    }
    private lateinit var appContext: Context
    private var conWatcher = MutableStateFlow(ConnectStatus.CONNECTING_SOURCE)
    val connectStatus = conWatcher.asStateFlow()

    // Background monitoring already checks actual ECU connectivity every second.
    // Only complete startup here; normal disconnect and fault handling is unchanged.
    fun reconcileStartupConnection(service: TelemetryService) {
        if (pollingEnabled && activeService === service && service.sourceApi != null &&
            EngineState.connectionKnown() && EngineState.state() != EngineState.State.DISCONNECTED) {
            conWatcher.compareAndSet(ConnectStatus.CONNECTING_ECU, ConnectStatus.CONNECTED)
        }
    }
    private val failedPolls = ConcurrentHashMap<GaugeData, Int>()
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

    private fun ecuUnavailable(service: TelemetryService): Boolean =
        !runCatching { service.sourceApi?.isConnectedToECU == true }.getOrDefault(false)

    private fun suspendPhysicalPolling() {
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

    private fun markPollResult(gauge: GaugeData, successful: Boolean) {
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
    val cache = mutableMapOf<Int, HashMap<Int, GaugeData>>()
    companion object {
        internal fun activePhysicalPids(): Set<String> =
            PidDataManager.process.activeGaugePids()

        /** Called on the main thread before an APK replacement. */
        private var queenPausedForeground: List<Pair<GaugeRefresher, TelemetryService>> = emptyList()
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
            java.util.WeakHashMap<GaugeRefresher, Boolean>()
        )

        fun setGlobalPollingInterval(context: Context, interval: Long, persist: Boolean = true) {
            val value = interval.coerceIn(50L, 500L)
            SAMPLE_INTERVAL = value
            PidDataManager.process.setGaugePollingInterval(value)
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

    private fun diagnosticPid(gauge: GaugeData): String = "gauge=\"${gauge.display.label}\" pid=${gauge.display.pid}"

    private fun cancelPendingMinimums() {
        synchronized(pendingMinimums) {
            pendingMinimums.forEach { (gauge, pending) ->
                DiagnosticLog.event("MIN_CANCEL", "id=${pending.id} ${diagnosticPid(gauge)} reason=screen_or_polling_change")
                pending.task?.cancel(false)
            }
            pendingMinimums.clear()
        }
    }

    fun populateQuery(pos: Int, screen: Int, query: Display): GaugeData {
        if (activeScreen != screen) {
            diagLastResponseMs.set(-1L)
            diagLastSuccessAtMs.set(0L)
            cancelPendingMinimums()
            clearPeaks("screen_change")
            activeScreen = screen
        }
        data[pos]?.let { old ->
            clearPeak(old, "gauge_replaced")
            accessoryPeaks.remove(old)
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
        val gaugeData = if (cacheItem?.display?.equals(query) == true) {
            cacheItem
        } else {
            GaugeData(query)
        }
        cache.getOrPut(screen) {
            HashMap()
        }[pos] = gaugeData
        if (AccessoryPids.owns(query.pid)) gaugeData.updateAccessory(null)
        else if (VirtualPid.isSpeedLimitDelta(query.pid) || VirtualPid.find(query.pid)?.let { VirtualPid.nativeOnly(it.id) } == true) gaugeData.invalidateGpsReading()
        // Cached gauges retain their statistical samples until a fresh source update.
        data[pos] = gaugeData
        slotScreens[pos] = screen
        Timber.i("Setting query: $query for pos $pos on screen $screen")
        return gaugeData
    }

    suspend fun makeExecutors(service: TelemetryService) {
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
            conWatcher.value = ConnectStatus.CONNECTING_SOURCE
        }
        service.addConnectCallback {
            conWatcher.compareAndSet(ConnectStatus.CONNECTING_SOURCE, ConnectStatus.CONNECTING_ECU)
        }

        // SAMPLE_INTERVAL is the persisted manual PID polling period.
        // REFRESH_INTERVAL is the separate user-controlled gauge animation duration.
        data.entries.forEachIndexed { index, entry ->
            val slot = entry.key
            val gaugeData = entry.value
            // Physical gauges are driven exclusively by PidDataManager.
            val virtual = VirtualPid.find(gaugeData.display.pid) ?: return@forEachIndexed
            // Accessories publish independently; no virtual or physical OBD timer.
            if (AccessoryPids.owns(gaugeData.display.pid)) return@forEachIndexed
            val period = when {
                VirtualPid.isSpeedLimitDelta(gaugeData.display.pid) -> 250L
                VirtualPid.isRollingFuel(virtual.id) -> Mpg60Window.SLOT_MS
                else -> SAMPLE_INTERVAL
            }
            val refreshOffset = (period / data.size) * index
            if (gaugeData.pid != null) {
                if (gaugeData.refreshTimer == null) {
                    Timber.i("Scheduled item in position $index with $refreshOffset delay")
                    // The scheduled task must survive initial connection/API failures.
                    val physical = VirtualPid.isSpeedLimitDelta(gaugeData.display.pid)
                    gaugeData.refreshTimer = executor.scheduleWithFixedDelay({
                        if (!TelemetryReadGate.enter()) return@scheduleWithFixedDelay
                        try {

                        val timing = if (physical) PollTiming() else null
                        try {
                            refreshVirtualGauge(service, gaugeData, timing)
                        } catch (e: Exception) {
                            Timber.e("Refresh failed in pos $index", e)
                            if (VirtualPid.isSpeedLimitDelta(gaugeData.display.pid)) {
                                if (gaugeData.invalidateGpsReading()) handler.post { gaugeData.sendNotifyUpdate() }
                                DiagnosticLog.event("SPEED_LIMIT_PID_ERROR", e.javaClass.simpleName)
                            } else if (ecuUnavailable(service)) suspendPhysicalPolling()
                            else markPollResult(gaugeData, false)
                        }
                        } finally { TelemetryReadGate.leave() }
                    }, refreshOffset, period, TimeUnit.MILLISECONDS)
                }
            } else {
                Timber.i("No reason to schedule item in position $index")
            }
        }
    }

    private val accessoryPeaks = HashMap<GaugeData, PeakCandidate>()
    private var accessoryUnsubscribe: (() -> Unit)? = null
    private var accessorySubscriptionGeneration = 0L

    /** Subscribe independently of OBD service health, polling, and selected dashboard. */
    internal fun startAccessoryViews() {
        if (pollingOwner != "foreground" || accessoryUnsubscribe != null) return
        val generation = ++accessorySubscriptionGeneration
        accessoryUnsubscribe = AccessoryDistribution.subscribe { snapshot ->
            handler.post {
                if (accessorySubscriptionGeneration == generation && accessoryUnsubscribe != null) {
                    consumeAccessorySnapshot(snapshot)
                }
            }
        }
    }

    internal fun stopAccessoryViews() {
        ++accessorySubscriptionGeneration
        accessoryUnsubscribe?.invoke()
        accessoryUnsubscribe = null
        accessoryPeaks.clear()
        data.values.filter { AccessoryPids.owns(it.display.pid) }.forEach {
            it.updateAccessory(null)
            accessoryPeaks.remove(it)
        }
    }

    private fun consumeAccessorySnapshot(snapshot: AccessoryDistribution.Snapshot) {
        for ((slot, gauge) in data) {
            val pid = gauge.display.pid
            if (gauge.pid == null || !snapshot.source.owns(pid)) continue
            val value = snapshot.value(pid)
            if (!gauge.updateAccessory(value)) continue
            if (value == null) accessoryPeaks.remove(gauge)
            else if (value.number != null && !gauge.modifierWindowIncomplete) {
                // Numeric accessory records use source-validated samples, not ECU reads
                // or repeated copies of the last BLE notification.
                val display = gauge.display
                val horizontal = slot == 7
                val mode = display.maxMarksActive
                val legacyMax = horizontal && mode == MaxControl.OFF &&
                    (!display.hasHorizontalDailyMaxEnabled() || display.horizontalDailyMaxEnabled)
                if (mode == MaxControl.MAX || mode == MaxControl.BOTH || legacyMax)
                    DailyPeakStore.recordMaximum(appContext, display, gauge.lastData, horizontalBar = horizontal)
                if (mode == MaxControl.MIN || mode == MaxControl.BOTH)
                    DailyPeakStore.recordMinimum(appContext, display, gauge.lastData, LocalDate.now().toString())
                if (slot in 0..2) {
                    val at = value.sourceTimes.maxOrNull()
                    if (at != null) {
                        val previous = AllTimePeakStore.get(appContext, display)
                        val candidate = accessoryPeaks[gauge]
                        if (previous == null || gauge.lastData > previous) {
                            if (candidate != null && at - candidate.token in 1L..2_000L) {
                                val confirmed = minOf(candidate.value, gauge.lastData)
                                accessoryPeaks.remove(gauge)
                                synchronized(AllTimePeakStore) {
                                    val latest = AllTimePeakStore.get(appContext, display)
                                    if (latest == null || confirmed > latest)
                                        AllTimePeakStore.set(appContext, display, confirmed)
                                }
                            } else if (candidate == null || at > candidate.token)
                                accessoryPeaks[gauge] = PeakCandidate(gauge.lastData, at, at)
                        } else accessoryPeaks.remove(gauge)
                    }
                }
            }
            gauge.sendNotifyUpdate()
        }
    }

    class PollTiming(var responseMs: Long? = null)

    private fun refreshVirtualGauge(service: TelemetryService, gaugeData: GaugeData, timing: PollTiming? = null) {
        // GPS and fuel virtual readings never contact Torque.
        val virtual = VirtualPid.find(gaugeData.display.pid)
        if (virtual != null) {
            if (virtual.id == VirtualPid.SPEED_LIMIT_DELTA) {
                refreshSpeedLimitDelta(service, gaugeData, timing)
                return
            }
            val value = when {
                VirtualPid.isFuelComparison(virtual.id) -> {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (NativeFeed.fresh(now) != null) NativeFuelAverages.process.comparisonValue(virtual.id,now)
                    else null
                }
                VirtualPid.isRollingFuel(virtual.id) -> FuelMonitor.rollingValue(virtual.id)
                virtual.id.startsWith("VS_TRIP3_") -> FuelMonitor.trip3Value(virtual.id)
                virtual.id.startsWith("VS_TANK_") -> FuelMonitor.tankValue(virtual.id)
                else -> FuelMonitor.dailyValue(virtual.id)
            }
            if (value == null) {
                if ((VirtualPid.isFuelComparison(virtual.id) || VirtualPid.isRollingFuel(virtual.id) || gaugeData.virtualRollingUnavailable) && gaugeData.invalidateGpsReading())
                    handler.post { gaugeData.sendNotifyUpdate() }
                return
            }
            if (gaugeData.updateReading(value)) {
                gaugeData.hasReceivedReading = true
                gaugeData.hasReceivedNonZero = gaugeData.hasReceivedNonZero || value != 0.0
                handler.post { gaugeData.sendNotifyUpdate() }
            }
            return
        }
    }

    /** Runs on the manager's per-PID worker. No normal gauge PID IPC here. */
    private fun consumePhysicalGauge(service: TelemetryService, slot: Int, gaugeData: GaugeData,
                                     target: GaugePidTarget, delivery: GaugePidDelivery) {
        if (!target.active || !pollingEnabled || activeService !== service || data[slot] !== gaugeData) return
        if (!delivery.connected) {
            suspendPhysicalPolling()
            return
        }
        conWatcher.value = ConnectStatus.CONNECTED
        val observation = delivery.observation ?: return
        if (observation.generation != PidSampleCache.generation() ||
            observation.recoveryEpoch != TelemetryReadGate.generation) return
        val response = observation.responseMs.takeIf { delivery.acquisitionPerformed }
        response?.let { diagLastResponseMs.set(it) }
        try {
            applyPhysicalObservation(service, gaugeData, target.pid, observation)
        } catch (e: Exception) {
            Timber.w(e, "Gauge processing failed in slot %s", slot)
            if (target.active && pollingEnabled && activeService === service) markPollResult(gaugeData, false)
        }
    }

    private fun applyPhysicalObservation(service: TelemetryService, gaugeData: GaugeData,
                                         pid: String, observation: GaugePidObservation) {
        val quality = gaugeData.consumeGaugeQuality(observation.quality, observation.generation)
        val modifierEnabled = gaugeData.display.modifierEnabled && gaugeData.display.modifierType in 1..2
        // A cached repeat remains a usable transport response. Each gauge keeps
        // its own source-token cursor for modifiers and corroborated peaks.
        markPollResult(gaugeData, !quality.requestFailed)
        if (quality.suspectReason == "response_size") {
            DiagnosticLog.event("PID_RESPONSE_MISSING", diagnosticPid(gaugeData))
        }
        val value = observation.value
        if (quality.quality == PidValidator.Quality.SUSPECT) {
            clearPeak(gaugeData, "suspect")
            return
        }
        if (value == null) return
        if (modifierEnabled && quality.quality != PidValidator.Quality.VALID) {
            return
        }
        // The first observed timestamp may belong to Torque's old cache.
        // Wait for a subsequent distinct source timestamp before seeding history.
        if (modifierEnabled && gaugeData.modifierAwaitingFreshSample) {
            gaugeData.modifierAwaitingFreshSample = false
            return
        }
        if (modifierEnabled) gaugeData.resumeModifierHistory()
        if (!gaugeData.updateReading(value)) {
            clearPeak(gaugeData, "reading_rejected")
            DiagnosticLog.event("PID_REJECTED", "${diagnosticPid(gaugeData)} raw=$value")
            return
        }
        gaugeData.hasReceivedReading = true
        if (pollingOwner == "background" && quality.quality == PidValidator.Quality.VALID &&
            !PidValidator.sourceExpired(pid, quality.updateTime) &&
            backgroundStarted.compareAndSet(false, true)) {
            DiagnosticLog.event("BACKGROUND_OP_START", "op=dashboard_1 stage=first_valid_physical_read pid=$pid token=${quality.updateTime}")
        }
        // All-time PEAK must persist even when no gauge view exists.
        if (quality.quality == PidValidator.Quality.VALID && !gaugeData.modifierWindowIncomplete &&
            data.entries.any { it.key in 0..2 && it.value === gaugeData }) {
            val display = gaugeData.display
            val previous = AllTimePeakStore.get(appContext, display)
            val powerPeak = !modifierEnabled && PowerPeakPolicy.applies(display.pid)
            val above = previous == null || gaugeData.lastData > previous
            val candidate = pendingPeaks[gaugeData]
            if (powerPeak && (quality.updateTime <= 0L || PidValidator.sourceExpired(pid, quality.updateTime))) {
                clearPeak(gaugeData, "source_not_fresh")
            } else if (display.pid.isNotBlank() && (above || (powerPeak && candidate != null))) {
                val bounds = PidValidator.bounds(display.pid)
                val context = "recordedAt=${java.time.ZonedDateTime.now()} " +
                    "raw=$value nativeUnit=${bounds?.unit ?: "unknown"} " +
                    "pidMin=${bounds?.minimum ?: "unknown"} pidMax=${bounds?.maximum ?: "unknown"} " +
                    "tolerance=1 sourceTimestamp=${quality.updateTime} quality=VALID " +
                    "dashboard=${activeScreen ?: "unknown"} " +
                    "mode=unspecified"
                val now = android.os.SystemClock.elapsedRealtime()
                if (powerPeak) {
                    val sample = gaugeData.lastData
                    val token = quality.updateTime
                    val details = "$context peakTolerancePct=${PowerPeakPolicy.PERCENT}"
                    val confirmed = candidate?.let {
                        PowerPeakPolicy.confirmedValue(it.value, sample, it.token, token, now - it.elapsedMs)
                    }
                    if (candidate != null && confirmed != null) {
                        pendingPeaks.remove(gaugeData)
                        synchronized(AllTimePeakStore) {
                            val latest = AllTimePeakStore.get(appContext, display)
                            if (latest == null || confirmed > latest) {
                                AllTimePeakStore.set(appContext, display, confirmed, display.label,
                                    "$details candidate=${candidate.value} candidateToken=${candidate.token} corroborated=$sample")
                            }
                        }
                    } else if (candidate == null || token > candidate.token) {
                        val reason = if (candidate != null && now - candidate.elapsedMs > 2_000L)
                            "expired" else "outside_tolerance"
                        clearPeak(gaugeData, "$reason next=$sample nextToken=$token peakTolerancePct=${PowerPeakPolicy.PERCENT}")
                        if (above) {
                            pendingPeaks[gaugeData] = PeakCandidate(sample, token, now)
                            DiagnosticLog.event("PEAK_CANDIDATE", "${diagnosticPid(gaugeData)} value=$sample $details")
                        }
                    }
                } else if (candidate != null && quality.updateTime > candidate.token &&
                    now - candidate.elapsedMs <= 2_000L) {
                    // Commit the lower of two corroborating readings, not an isolated spike.
                    val confirmed = minOf(candidate.value, gaugeData.lastData)
                    pendingPeaks.remove(gaugeData)
                    synchronized(AllTimePeakStore) {
                        val latest = AllTimePeakStore.get(appContext, display)
                        if (latest == null || confirmed > latest) {
                            AllTimePeakStore.set(appContext, display, confirmed, display.label,
                                "$context candidate=${candidate.value} candidateToken=${candidate.token} corroborated=${gaugeData.lastData}")
                        }
                    }
                } else if (candidate == null || quality.updateTime != candidate.token) {
                    clearPeak(gaugeData, "expired_or_reordered")
                    pendingPeaks[gaugeData] = PeakCandidate(gaugeData.lastData, quality.updateTime, now)
                    DiagnosticLog.event("PEAK_CANDIDATE", "${diagnosticPid(gaugeData)} value=${gaugeData.lastData} $context")
                }
            } else clearPeak(gaugeData, "not_above_record")
        }
        if (quality.quality == PidValidator.Quality.VALID && !gaugeData.modifierWindowIncomplete && data[7] === gaugeData) {
            val mode = gaugeData.display.maxMarksActive
            val legacyMax = mode == MaxControl.OFF &&
                (!gaugeData.display.hasHorizontalDailyMaxEnabled() || gaugeData.display.horizontalDailyMaxEnabled)
            if (mode == MaxControl.MAX || mode == MaxControl.BOTH || legacyMax) {
                DailyPeakStore.recordMaximum(appContext, gaugeData.display, gaugeData.lastData, horizontalBar = true)
            }
            if (mode == MaxControl.MIN || mode == MaxControl.BOTH) {
                validateMinimumIfNeeded(service, gaugeData, gaugeData.lastData)
            }
        } else if (quality.quality == PidValidator.Quality.VALID && !gaugeData.modifierWindowIncomplete) when (gaugeData.display.maxMarksActive) {
            MaxControl.MAX -> DailyPeakStore.recordMaximum(appContext, gaugeData.display, gaugeData.lastData)
            MaxControl.MIN -> validateMinimumIfNeeded(service, gaugeData, gaugeData.lastData)
            MaxControl.BOTH -> {
                DailyPeakStore.recordMaximum(appContext, gaugeData.display, gaugeData.lastData)
                validateMinimumIfNeeded(service, gaugeData, gaugeData.lastData)
            }
            else -> Unit
        }
        Timber.d("Got valid $value from torque for ${gaugeData.display.label}")
        if (value != 0.0) {
            gaugeData.hasReceivedNonZero = true
        }
        if (value != 0.0 || gaugeData.hasReceivedNonZero || gaugeData.allowInitialZeroUpdates) {
            handler.post {
                gaugeData.sendNotifyUpdate()
            }
        }
    }

    private var lastDeltaComparisonMs = 0L
    private fun refreshSpeedLimitDelta(service: TelemetryService, gauge: GaugeData, timing: PollTiming? = null) {
        if (!pollingEnabled) return
        val reading = SpeedLimitController.currentForDelta(appContext)
        val manager = PidDataManager.process
        val purpose = SpecializedCoreRequest.LIMIT_DELTA
        val cached = if (reading != null) manager.cachedSpecializedCore(purpose, SAMPLE_INTERVAL) else null
        fun mph(sample: SpecializedCoreReading?): Double? =
            if (sample?.usable == true && manager.specializedReadingCurrent(sample))
                SpecializedCorePidPolicy.speedMph(sample.value, sample.sourceToken,
                    PidValidator.bounds(purpose.pid)?.unit, sample.connectionEpoch, System.currentTimeMillis())
            else null
        var obdMph = mph(cached)
        var speedToken = cached?.sourceToken ?: 0L
        if (reading != null && obdMph == null) {
            service.runIfConnected { ts ->
                val sample = manager.readSpecializedCore(ts, purpose, SAMPLE_INTERVAL) ?: return@runIfConnected
                if (!pollingEnabled || activeService !== service || !manager.specializedReadingCurrent(sample))
                    return@runIfConnected
                // Only count actual IPC, not a shared cached result or GPS.
                sample.responseMs?.let { response ->
                    timing?.responseMs = response
                    recordDiagnosticResponse(sample.value != null && !sample.requestFailed, response)
                }
                obdMph = mph(sample)
                if (obdMph != null) speedToken = sample.sourceToken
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
    private fun validateMinimumIfNeeded(service: TelemetryService, gauge: GaugeData, candidate: Double) {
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
        // UNKNOWN or disconnected global state must not prevent manager RPM validation.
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
                    var initialEvidence: SpecializedCoreReading? = null
                    val manager = PidDataManager.process
                    val initialStarted = android.os.SystemClock.elapsedRealtime()
                    service.runIfConnected { ts ->
                        // A newly attached source may have no RPM timestamp yet.
                        // Retry briefly off the gauge thread; never accept a stale or
                        // engine-off RPM, and never start collecting before validation.
                        val deadline = android.os.SystemClock.elapsedRealtime() + 1000L
                        var initialAgeMs: Long? = null
                        do {
                            if (TelemetryReadGate.paused || !ts.isConnectedToECU || !pollingEnabled || activeService !== service || EngineState.minimumBlocked()) break
                            val sample = manager.readSpecializedCore(ts, SpecializedCoreRequest.RPM_MINIMUM, SAMPLE_INTERVAL)
                            val rpm = sample?.value
                            initialRpm = rpm
                            initialRpmUpdate = sample?.sourceToken ?: 0L
                            val wall = System.currentTimeMillis()
                            initialAgeMs = SpecializedCorePidPolicy.age(initialRpmUpdate, wall)
                            rpmValid = sample?.usable == true && manager.specializedReadingCurrent(sample) &&
                                ts.isConnectedToECU && SpecializedCorePidPolicy.runningRpm(rpm, initialRpmUpdate, wall)
                            if (rpmValid) initialEvidence = sample
                            if (rpmValid || !pollingEnabled || activeService !== service ||
                                android.os.SystemClock.elapsedRealtime() >= deadline) break
                            Thread.sleep(200L)
                        } while (true)
                        DiagnosticLog.event("MIN_RPM_INITIAL",
                            "id=${pending.id} ${diagnosticPid(gauge)} rpm=$initialRpm rpmUpdateMs=$initialRpmUpdate ageMs=$initialAgeMs valid=$rpmValid ecu=${ts.isConnectedToECU} durationMs=${android.os.SystemClock.elapsedRealtime() - initialStarted}")
                    }

                    synchronized(pendingMinimums) {
                        if (pendingMinimums[gauge] !== pending) return@initialCheck
                        if (!rpmValid || initialEvidence?.let(manager::specializedReadingCurrent) != true ||
                            !pollingEnabled || activeService !== service ||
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
                                // Atomically close the sampling window before the final RPM check.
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
                                    var finalEvidence: SpecializedCoreReading? = null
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
                                            if (initialEvidence?.let(manager::specializedReadingCurrent) != true || TelemetryReadGate.paused ||
                                                !ts.isConnectedToECU || !pollingEnabled || activeService !== service || EngineState.minimumBlocked()) break
                                            val sample = manager.readSpecializedCore(ts, SpecializedCoreRequest.RPM_MINIMUM, SAMPLE_INTERVAL)
                                            val rpm = sample?.value
                                            finalRpm = rpm
                                            finalUpdate = sample?.sourceToken ?: 0L
                                            val wall = System.currentTimeMillis()
                                            finalAgeMs = SpecializedCorePidPolicy.age(finalUpdate, wall)
                                            finalRpmValid = sample?.usable == true &&
                                                initialEvidence?.sameSessionAs(sample) == true &&
                                                manager.specializedReadingCurrent(sample) && ts.isConnectedToECU &&
                                                SpecializedCorePidPolicy.runningRpm(rpm, finalUpdate, wall, initialRpm, initialRpmUpdate)
                                            if (finalRpmValid) finalEvidence = sample
                                            if (finalRpmValid || !pollingEnabled || activeService !== service ||
                                                android.os.SystemClock.elapsedRealtime() >= deadline) break
                                            Thread.sleep(200L)
                                        } while (true)
                                        DiagnosticLog.event("MIN_RPM_FINAL", "id=${pending.id} ${diagnosticPid(gauge)} rpm=$finalRpm rpmUpdateMs=$finalUpdate ageMs=$finalAgeMs initialRpmUpdateMs=$initialRpmUpdate valid=$finalRpmValid ecu=${ts.isConnectedToECU} candidate=$minimum samples=${pending.samples} elapsedMs=${android.os.SystemClock.elapsedRealtime() - pending.startMs} durationMs=${android.os.SystemClock.elapsedRealtime() - finalStarted}")
                                    }
                                    if (!finalQueried) DiagnosticLog.event("MIN_RPM_FINAL", "id=${pending.id} ${diagnosticPid(gauge)} error=torque_unbound")
                                    synchronized(pendingMinimums) {
                                        finalRpmValid = finalRpmValid && finalEvidence?.let(manager::specializedReadingCurrent) == true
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
            data.values.forEach { it.stopRefreshing() }
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
                if (pollingEnabled) makeExecutors(service)
            }
        }
    }

    fun stopExecutors() {
        pollingEnabled = false
        localDemand?.close()
        localDemand = null
        nativeSlots.clear()
        gaugeSubscription?.close()
        gaugeSubscription = null
        gaugeTargets.clear()
        gaugeTargetData.clear()
        backgroundStarted.set(false)
        diagLastResponseMs.set(-1L)
        diagLastSuccessAtMs.set(0L)
        clearPeaks("polling_stopped")
        failedPolls.clear()
        commFaultState.value = false
        cancelPendingMinimums()
        activeService = null
        Timber.i("Telling Torque refreshers to stop")
        for (td in data.values) {
            if (AccessoryPids.owns(td.display.pid)) continue
            td.pauseModifierHistory()
            if (VirtualPid.isSpeedLimitDelta(td.display.pid) || VirtualPid.find(td.display.pid)?.let { VirtualPid.nativeOnly(it.id) } == true) td.invalidateGpsReading()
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
        accessoryPeaks.remove(old)
        synchronized(pendingMinimums) { pendingMinimums.remove(old)?.task?.cancel(false) }
        old.pauseModifierHistory()
        old.stopRefreshing(true)
        slotScreens.remove(pos)
    }

    fun hasChanged(idx: Int, otherScreen: Display?, screen: Int? = null): Boolean {
        if (!data.containsKey(idx) || (screen != null && slotScreens[idx] != screen)) return true
        return data[idx]?.display?.equals(otherScreen) != true
    }

    fun updateIfNeeded(pos: Int, screen: Int, query: Display): GaugeData {
        return if (hasChanged(pos, query, screen)) {
            populateQuery(pos, screen, query)
        } else {
            data[pos]!!
        }
    }

}
