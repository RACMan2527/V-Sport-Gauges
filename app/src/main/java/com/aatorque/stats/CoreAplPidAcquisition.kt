package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Keep uninitialized or quarantined PIDs out of batches. */
internal object AplReadPolicy {
    fun groups(ids: List<String>, batchAllowed: Boolean, individuallyVerified: Set<String>): List<List<String>> =
        if (ids.isEmpty()) emptyList()
        else if (batchAllowed && ids.all { it in individuallyVerified }) listOf(ids)
        else ids.map { listOf(it) }

    fun plausible(pid: String, value: Double?, token: Long): Boolean =
        token > 0L && value != null && value.isFinite() &&
            kotlin.math.abs(value) < Float.MAX_VALUE.toDouble() &&
            (pid != CorePidInventory.RPM || value in 0.0..7000.0) &&
            (pid != CorePidInventory.OBD_SPEED || value in 0.0..255.0) &&
            (pid != "49,0" && pid != "11,0" && pid != "04,0" || value in 0.0..100.0)

    fun nativeGap(native: Boolean, token: Long, value: Double): Boolean =
        native && token == 0L && value.isNaN()

    fun stable(before: Long, after: Long): Boolean = before > 0L && before == after
}

/** Manager-owned core/APL supplemental transport. Existing recorder and engine
 * policies consume accepted PID data; no additional acquisition worker. */
class CoreAplPidAcquisition internal constructor(
    private val manager: PidDataManager,
    private val telemetry: TelemetryService,
    private val catalogCheckpoint: () -> Unit
) {
    companion object {
        private val workers = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<CoreAplPidAcquisition, Boolean>()
        )
        fun allQueenWorkersStopped(): Boolean =
            synchronized(workers) { workers.toList() }.all { it.worker.isTerminated }
    }
    init { synchronized(workers) { workers.add(this) } }
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "V-Sport-Core-APL-PID").apply { isDaemon = true }
    }
    @Volatile private var generation: Long? = null
    // Restricted readiness is independent of optional APL recording.
    private enum class Operation { RESTRICTED, CORE, RECORDING }
    @Volatile private var operation = Operation.RESTRICTED
    private var lastOperation: Operation? = null
    private var loggedUsableOperation: Operation? = null
    private var verifiedWanted = emptySet<String>()
    private var recordingDemand: PidDataManager.Subscription? = null
    @Volatile private var activation = 0L
    @Synchronized fun setOperation(full: Boolean, recording: Boolean) {
        val next = if (!full) Operation.RESTRICTED else if (recording) Operation.RECORDING else Operation.CORE
        if (operation == next) return
        operation = next
        recordingDemand?.replacePids(if (next == Operation.RECORDING) AplPidInventory.ids else emptySet())
    }
    private var task: ScheduledFuture<*>? = null
    @Volatile private var metadataGeneration: Long? = null
    @Volatile private var verified = emptySet<String>()
    fun triggerVerified(session: Long): Boolean = metadataGeneration == session &&
        verified.containsAll(AplPidInventory.triggerIds)
    @Volatile private var inventory = emptyMap<String, String>()
    private var lastVerifyAt = 0L
    @Volatile private var requested = 0L
    @Volatile private var calls = 0L
    @Volatile private var skipped = 0L
    @Volatile private var failures = 0L
    private var lastReport = 0L
    @Volatile private var recentRate = 0.0
    private var rateAt = SystemClock.elapsedRealtime()
    private var rateCount = 0L
    private val lastAttempt = HashMap<String, Long>()
    private var metricsAt = SystemClock.elapsedRealtime()
    private val individuallyVerified = mutableSetOf<String>()
    private var batchQuarantined = false
    private val lastRejectedAt = HashMap<String, Long>()
    private val runtimeReader = manager.runtimeReader()
    private val engineRuntime = EngineRuntimeProbe()
    private val runtimeDiagnostic = RuntimeDiagnosticProbe()
    private fun updateRate(now: Long) {
        if (now - rateAt >= 1000L) {
            recentRate = (requested - rateCount) * 1000.0 / (now - rateAt)
            rateCount = requested
            rateAt = now
        }
    }
    @Volatile private var mode = "manual"
    data class Stats(val mode: String, val requestsPerSec: Double, val calls: Long, val skipped: Long, val failures: Long, val inventory: Map<String, String>)
    fun stats() = Stats(mode, recentRate,
        calls, skipped, failures, inventory)

    @Synchronized fun isRunning(session: Long): Boolean = generation == session && task?.let { !it.isDone && !it.isCancelled } == true

    @Synchronized fun start(session: Long) {
        if (isRunning(session)) return
        stop()
        generation = session
        val run = ++activation
        recordingDemand = manager.subscribe("apl", if (operation == Operation.RECORDING)
            AplPidInventory.ids else emptySet())
        individuallyVerified.clear()
        lastAttempt.clear()
        lastOperation = null
        loggedUsableOperation = null
        verifiedWanted = emptySet()
        batchQuarantined = false
        lastRejectedAt.clear()
        schedule(session, run, 0L)
    }

    @Synchronized private fun schedule(session: Long, run: Long, delay: Long) {
        if (!current(session, run)) return
        task = worker.schedule(runCycle@ {
            try {
                if (!current(session, run) || !TorqueRecoveryGate.enter()) return@runCycle
                try {
                    cycle(session, run)
                    if (current(session, run)) {
                        val epoch = EngineState.connectionStartedAt()
                        val recovery = TorqueRecoveryGate.generation
                        val api = telemetry.sourceApi
                        if (api != null && epoch > 0L) {
                            val engine = EngineState.state()
                            val stillCurrent = {
                                current(session, run) && !TorqueRecoveryGate.paused &&
                                    TorqueRecoveryGate.generation == recovery &&
                                    EngineState.connectionStartedAt() == epoch &&
                                    telemetry.sourceApi === api &&
                                    runCatching { api.isConnectedToECU }.getOrDefault(false)
                            }
                            runtimeReader.beginCycle(session, epoch)
                            engineRuntime.poll(api, epoch, engine, stillCurrent, runtimeReader)
                            runtimeDiagnostic.poll(api, epoch, engine,
                                EngineState.pendingRuntimeShutdownEpisode(), stillCurrent, runtimeReader)
                        }
                    }
                } finally { TorqueRecoveryGate.leave() }
            } catch (e: Exception) {
                failures++
            } finally {
                // Honor the current user setting, with a fixed delay after the
                // previous cycle. Restricted runtime/readiness heartbeat is unchanged.
                val period = if (operation == Operation.RESTRICTED) 100L else GaugeRefresher.SAMPLE_INTERVAL
                schedule(session, run, period)
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    @Synchronized fun stop() {
        activation++
        generation = null
        task?.cancel(false)
        task = null
        recordingDemand?.close()
        recordingDemand = null
    }

    @Synchronized fun close() {
        stop()
        worker.shutdown()
    }

    private fun current(session: Long, run: Long): Boolean =
        activation == run && generation == session && PidSampleCache.generation() == session

    private fun verify(ts: ITorqueService, session: Long, run: Long, required: Set<String>, restricted: Boolean) {
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        val ids = PidSource.availablePidIds(ts)
        val wanted = AplPidInventory.requirements.map { it.id }.filter { it in ids && it in required }.toTypedArray()
        val info = PidSource.readMetadata(ts, wanted)
        val keys = AplPidInventory.requirements.filter { it.id in required }.map { it.key }.toSet()
        val statuses = AplPidInventory.verify(wanted.toList(), if (wanted.size == info.size) info.toList() else emptyList()).filterKeys { it in keys }
        if (!current(session, run) || TorqueRecoveryGate.paused ||
            connection != EngineState.connectionStartedAt() || recovery != TorqueRecoveryGate.generation ||
            telemetry.sourceApi?.asBinder() != ts.asBinder() || !ts.isConnectedToECU) return
        if (wanted.size == info.size) wanted.indices.forEach { i ->
            val fields = info[i].split(",")
            manager.data.describe(wanted[i], fields.getOrNull(0), fields.getOrNull(2))
        }
        verified = AplPidInventory.requirements.filter {
            statuses[it.key] == "metadata_present"
        }.map { it.id }.toSet()
        inventory = statuses
        lastVerifyAt = SystemClock.elapsedRealtime()
        metadataGeneration = session
        verifiedWanted = required
        DiagnosticLog.event(if (restricted) "CORE_READINESS_INVENTORY" else "APL_PID_INVENTORY", statuses.entries.joinToString(" ") { it.key + "=" + it.value })
    }

    private fun cycle(session: Long, run: Long) {
        if (!current(session, run) || TorqueRecoveryGate.paused) return
        val ts = telemetry.sourceApi ?: return
        if (!ts.isConnectedToECU) return
        val now = SystemClock.elapsedRealtime()
        updateRate(now)
        val currentOperation = operation
        val restricted = currentOperation == Operation.RESTRICTED
        if (currentOperation != lastOperation) {
            lastOperation = currentOperation
            loggedUsableOperation = null
        }
        mode = when {
            restricted -> "restricted"
            batchQuarantined -> "singleton_quarantine"
            else -> "manual"
        }
        val wanted = if (currentOperation == Operation.RECORDING) AplPidInventory.ids else CorePidInventory.ids
        if (metadataGeneration != session || verifiedWanted != wanted ||
            (!verified.containsAll(wanted) && now - lastVerifyAt >= 10_000L)) {
            verify(ts, session, run, wanted, restricted)
            return
        }
        val manualPeriod = GaugeRefresher.SAMPLE_INTERVAL
        val interval = SupplementalPidPolicy.period(restricted, manualPeriod)
        val selected = AplPidInventory.requirements.asSequence().map { it.id }.filter { id ->
            id in wanted && id in verified &&
                SupplementalPidPolicy.due(now, lastAttempt[id], interval,
                    manager.regularPidOwned(session, id, now, manualPeriod))
        }.sortedBy { lastAttempt[it] ?: Long.MIN_VALUE }.toList()
        if (selected.isEmpty()) { report(now, "cache"); return }
        // The original stability check and quarantine survive. Cold PIDs and
        // restricted readiness use singletons. There is no learned cadence.
        val groups = AplReadPolicy.groups(selected, !restricted && !batchQuarantined, individuallyVerified)
        val cycleStarted = SystemClock.elapsedRealtime()
        for (group in groups) {
            if (!current(session, run) || TorqueRecoveryGate.paused ||
                !ts.isConnectedToECU || operation != currentOperation) break
            val admitted = manager.readSupplementalGroup(ts, session, group, interval, manualPeriod) { ids, started ->
                readGroup(ts, session, run, ids.toTypedArray(), started, currentOperation)
            }
            skipped += group.size - admitted
            // Never backlog singleton reads behind a blocked Torque transaction.
            // Oldest attempt first gives unserved IDs the next opportunity.
            if (SystemClock.elapsedRealtime() - cycleStarted >= minOf(100L, manualPeriod)) break
        }
        val ended = SystemClock.elapsedRealtime()
        updateRate(ended)
        report(ended, mode)
    }

    private fun logRejected(reason: String, ids: Array<String>, values: DoubleArray?,
                            before: LongArray?, after: LongArray?, now: Long) {
        // Preserve raw API evidence without flooding diagnostics during startup.
        val key = reason + ":" + if (ids.size == 1) ids[0] else "batch"
        if (now - (lastRejectedAt[key] ?: -60_000L) < 10_000L) return
        lastRejectedAt[key] = now
        DiagnosticLog.event(if (operation == Operation.RESTRICTED) "CORE_PID_READINESS_WAIT" else "APL_PID_RESPONSE_REJECTED",
            "reason=$reason mode=${if (ids.size > 1) "batch" else "single"}" +
                " ids=${ids.joinToString(";")} raw=${values?.joinToString(";")}" +
                " before=${before?.joinToString(";")} after=${after?.joinToString(";")}")
    }

    private fun readGroup(ts: ITorqueService, session: Long, run: Long, ids: Array<String>,
                          started: Long, requestedOperation: Operation): Map<String, GaugePidObservation?> {
        val results = LinkedHashMap<String, GaugePidObservation?>()
        val batch = ids.size > 1
        val recovery = TorqueRecoveryGate.generation
        val connection = EngineState.connectionStartedAt()
        val diagnosticOwner = if (requestedOperation == Operation.RESTRICTED) "core" else "apl"
        fun stillCurrent(): Boolean = current(session, run) && !TorqueRecoveryGate.paused &&
            recovery == TorqueRecoveryGate.generation && connection == EngineState.connectionStartedAt() &&
            operation == requestedOperation && telemetry.sourceApi?.asBinder() == ts.asBinder() && ts.isConnectedToECU
        fun record(pid: String, value: Double?, token: Long, quality: PidValidator.Quality, reason: String? = null) {
            val observed = SystemClock.elapsedRealtime()
            val sample = PidSampleCache.publish(session, pid, value, token, quality,
                observed, System.currentTimeMillis(), reason, requestedAtMs = started)
            results[pid] = sample?.let {
                GaugePidObservation(it.value, PidValidator.Result(it.quality, it.sourceToken,
                    reason?.startsWith("exception_") == true, it.suspectReason), null, session, recovery)
            }
        }
        fun quarantine(reason: String) {
            if (batch && !batchQuarantined) {
                batchQuarantined = true
                DiagnosticLog.event("APL_BATCH_QUARANTINED", "session=$session reason=$reason")
            }
        }
        fun reject(reason: String, values: DoubleArray?, before: LongArray?, after: LongArray?) {
            if (!stillCurrent()) return
            logRejected(reason, ids, values, before, after, SystemClock.elapsedRealtime())
            quarantine(reason)
            for (i in ids.indices) {
                val pid = ids[i]
                individuallyVerified.remove(pid)
                val token = after?.getOrNull(i) ?: 0L
                record(pid, null, token, PidValidator.Quality.SUSPECT, reason)
            }
        }
        try {
            if (!stillCurrent()) return results
            for (id in ids) {
                lastAttempt[id] = started
                results[id] = null
            }
            calls++
            requested += ids.size
            // Preserve the before/value/after association for every supplemental PID.
            val (before, values, tokens) = manager.readAssociated(ts, ids, diagnosticOwner)
            if (!stillCurrent()) return results
            if (values.size != ids.size || tokens.size != ids.size || before.size != ids.size) {
                failures++
                reject("response_size", values, before, tokens)
                return results
            }
            fun valueAcceptable(i: Int): Boolean {
                val pid = ids[i]
                val value = values[i]
                val bounds = PidValidator.bounds(pid)
                return AplReadPolicy.plausible(pid, value, tokens[i]) &&
                    (bounds == null || value >= bounds.minimum - 1.0 && value <= bounds.maximum + 1.0)
            }
            fun acceptable(i: Int): Boolean = valueAcceptable(i) &&
                (!AplReadPolicy.stable(before[i], tokens[i]) ||
                    !PidSampleCache.conflictingValue(session, ids[i], values[i], tokens[i]))
            // NativeSource maps values by PID from an immutable frame. An absent
            // entry (NaN and zero token) cannot shift another PID's position.
            fun nativeGap(i: Int) = AplReadPolicy.nativeGap(ts is NativeSource,tokens[i],values[i])
            if (batch && ids.indices.any {
                    !nativeGap(it) && ((before[it] <= 0L && ts !is NativeSource) || !acceptable(it))
                }) {
                reject("untrusted_batch", values, before, tokens)
                return results
            }
            for (i in ids.indices) {
                val pid = ids[i]
                val value = values[i]
                val token = tokens[i]
                if (batch && nativeGap(i)) {
                    logRejected("missing_timestamp", arrayOf(pid), doubleArrayOf(value),
                        longArrayOf(before[i]),longArrayOf(token),SystemClock.elapsedRealtime())
                    record(pid,null,token,PidValidator.Quality.SUSPECT,"missing_timestamp")
                    continue
                }
                if (token <= 0L) {
                    reject("missing_timestamp", values, before, tokens)
                    return results
                }
                if (!AplReadPolicy.stable(before[i], token)) {
                    // The source advanced during the transaction; preserve the prior
                    // accepted value, and retry only on the next scheduled cycle.
                    continue
                }
                if (!acceptable(i)) {
                    reject(if (!batch && !valueAcceptable(i)) "invalid_value" else "invalid_or_conflicting_value",
                        values, before, tokens)
                    return results
                }
                if (!stillCurrent()) return results
                if (!batch) individuallyVerified.add(pid)
                record(pid, value, token, PidValidator.Quality.VALID)
                val accepted = results[pid]?.quality?.quality?.let { it != PidValidator.Quality.SUSPECT } == true
                if (pid == CorePidInventory.RPM && accepted) {
                    val dataSession = manager.data.activeSession()?.takeIf { it.generation == session }
                    val rpm = dataSession?.let { manager.data.currentReading(it, pid) }
                    if (rpm != null) EngineState.observe(rpm.value, rpm.sourceToken,
                        SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
                if (accepted && loggedUsableOperation != requestedOperation && BackgroundCoreReadiness.current(token,
                    connection, System.currentTimeMillis())) {
                    loggedUsableOperation = requestedOperation
                    DiagnosticLog.event("BACKGROUND_OP_START", "op=core_apl_acquisition stage=first_fresh_read mode=$requestedOperation session=$session pid=$pid token=$token")
                }
            }
        } catch (e: Exception) {
            failures++
            if (runCatching { stillCurrent() }.getOrDefault(false)) {
                val reason = "exception_${e.javaClass.simpleName}"
                quarantine(reason)
                ids.forEach { record(it, null, 0L, PidValidator.Quality.SUSPECT, reason) }
            }
        }
        return results
    }

    private fun report(now: Long, mode: String) {
        val session = generation
        if (session != null && now - metricsAt >= 60_000L) {
            metricsAt = now
            catalogCheckpoint()
        }
        if (now - lastReport < 60_000L) return
        lastReport = now
        DiagnosticLog.event("APL_ACQUISITION", "mode=$mode calls=$calls requested=$requested skipped=$skipped failures=$failures")
    }
}
