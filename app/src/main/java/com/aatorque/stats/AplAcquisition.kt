package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Keep uninitialized PIDs out of batches; the guard's single-read mode is mandatory. */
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
            (pid !in setOf("49,0", "11,0", "04,0") || value in 0.0..100.0)

    fun stable(before: Long, after: Long): Boolean = before > 0L && before == after
}

/** One supplemental worker, fixed delay, no request backlog and no gauge-thread waits.
 * Recording has its own clock; lifecycle owner supplies an active cache generation. */
class AplAcquisition(private val torque: TorqueService, private val catalogCheckpoint: () -> Unit = {}) {
    companion object {
        private val workers = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<AplAcquisition, Boolean>()
        )
        fun allQueenWorkersStopped(): Boolean =
            synchronized(workers) { workers.toList() }.all { it.worker.isTerminated }
    }
    init { synchronized(workers) { workers.add(this) } }
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "V-Sport-APL-acquisition").apply { isDaemon = true }
    }
    @Volatile private var generation: Long? = null
    // Restricted readiness is independent of optional APL and its polling guard.
    private enum class Operation { RESTRICTED, CORE, RECORDING }
    @Volatile private var operation = Operation.RESTRICTED
    private var lastOperation: Operation? = null
    private var loggedUsableOperation: Operation? = null
    private var verifiedWanted = emptySet<String>()
    fun setOperation(full: Boolean, recording: Boolean) {
        operation = if (!full) Operation.RESTRICTED else if (recording) Operation.RECORDING else Operation.CORE
    }
    private var task: ScheduledFuture<*>? = null
    @Volatile private var metadataGeneration: Long? = null
    @Volatile private var verified = emptySet<String>()
    fun triggerVerified(session: Long): Boolean = metadataGeneration == session &&
        verified.containsAll(AplPidInventory.triggerIds)
    @Volatile private var inventory = emptyMap<String, String>()
    private var lastVerifyAt = 0L
    private var cursor = 0
    @Volatile private var requested = 0L
    @Volatile private var calls = 0L
    @Volatile private var skipped = 0L
    @Volatile private var failures = 0L
    private var lastReport = 0L
    @Volatile private var recentRate = 0.0
    private var rateAt = SystemClock.elapsedRealtime()
    private var rateCount = 0L
    private var optionalAt = 0L
    private val lastAttempt = HashMap<String, Long>()
    private var metricsAt = SystemClock.elapsedRealtime()
    private val individuallyVerified = mutableSetOf<String>()
    private var batchQuarantined = false
    private val lastRejectedAt = HashMap<String, Long>()
    private val manager = PidDataManager.process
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
    @Volatile private var mode = "baseline"
    data class Stats(val mode: String, val requestsPerSec: Double, val calls: Long, val skipped: Long, val failures: Long, val inventory: Map<String, String>)
    fun stats() = Stats(mode, recentRate,
        calls, skipped, failures, inventory)

    @Synchronized fun isRunning(session: Long): Boolean = generation == session && task?.let { !it.isDone && !it.isCancelled } == true

    @Synchronized fun start(session: Long) {
        if (isRunning(session)) return
        stop()
        generation = session
        individuallyVerified.clear()
        lastOperation = null
        loggedUsableOperation = null
        verifiedWanted = emptySet()
        batchQuarantined = false
        lastRejectedAt.clear()
        if (operation != Operation.RESTRICTED) AplPollingGuard.start(SystemClock.elapsedRealtime())
        task = worker.scheduleWithFixedDelay({
            if (!TorqueRecoveryGate.enter()) return@scheduleWithFixedDelay
            try {
                cycle(session)
                if (current(session)) {
                    val epoch = EngineState.connectionStartedAt()
                    val api = torque.torqueService
                    if (api != null && epoch > 0L) {
                        val engine = EngineState.state()
                        val stillCurrent = {
                            current(session) && EngineState.connectionStartedAt() == epoch &&
                                torque.torqueService === api && runCatching { api.isConnectedToECU }.getOrDefault(false)
                        }
                        runtimeReader.beginCycle(session, epoch)
                        engineRuntime.poll(api, epoch, engine, stillCurrent, runtimeReader)
                        runtimeDiagnostic.poll(api, epoch, engine,
                            EngineState.pendingRuntimeShutdownEpisode(), stillCurrent, runtimeReader)
                    }
                }
            }
            catch (e: Exception) {
                failures++
                if (operation != Operation.RESTRICTED) AplPollingGuard.batchFailed(SystemClock.elapsedRealtime())
            } finally { TorqueRecoveryGate.leave() }
        }, 0L, 100L, TimeUnit.MILLISECONDS)
    }

    @Synchronized fun stop() {
        generation = null
        task?.cancel(false)
        task = null
        AplPollingGuard.stop()
    }

    @Synchronized fun close() {
        stop()
        worker.shutdown()
    }

    private fun current(session: Long): Boolean =
        generation == session && PidSampleCache.generation() == session

    private fun verify(ts: ITorqueService, session: Long, required: Set<String>, restricted: Boolean) {
        val ids = TorquePidSource.availablePidIds(ts)
        val wanted = AplPidInventory.requirements.map { it.id }.filter { it in ids && it in required }.toTypedArray()
        val info = TorquePidSource.readMetadata(ts, wanted)
        val keys = AplPidInventory.requirements.filter { it.id in required }.map { it.key }.toSet()
        val statuses = AplPidInventory.verify(wanted.toList(), info.toList()).filterKeys { it in keys }
        if (!current(session)) return
        if (wanted.size == info.size) wanted.indices.forEach { i ->
            if (wanted[i] in CorePidInventory.ids) {
                val fields = info[i].split(",")
                manager.data.describe(wanted[i], fields.getOrNull(0), fields.getOrNull(2))
            }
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

    private fun cycle(session: Long) {
        if (!current(session)) return
        val ts = torque.torqueService ?: return
        if (!ts.isConnectedToECU) return
        val now = SystemClock.elapsedRealtime()
        updateRate(now)
        val currentOperation = operation
        val restricted = currentOperation == Operation.RESTRICTED
        val recordingEnabled = currentOperation == Operation.RECORDING
        if (currentOperation != lastOperation) {
            if (restricted) AplPollingGuard.stop()
            else if (lastOperation == null || lastOperation == Operation.RESTRICTED) AplPollingGuard.start(now)
            lastOperation = currentOperation
            loggedUsableOperation = null
        }
        val decision = if (restricted) AplPollingGuard.Decision(true, false, "restricted") else AplPollingGuard.decide(now)
        mode = decision.reason
        val wanted = when (currentOperation) {
            Operation.RESTRICTED -> CorePidInventory.ids
            Operation.CORE -> CorePidInventory.ids
            Operation.RECORDING -> AplPidInventory.ids
        }
        if (!decision.allowed) skipped++
        if (metadataGeneration != session || verifiedWanted != wanted ||
            (!verified.containsAll(wanted) && now - lastVerifyAt >= 10_000L)) {
            verify(ts, session, wanted, restricted)
            return
        }
        val samples = PidSampleCache.snapshot(session)
        val due = AplPidInventory.requirements.map { it.id }.filter { id ->
            if (id !in wanted || id !in verified ||
                (!decision.allowed && id !in CorePidInventory.ids) ||
                (PidSampleCache.regularPolling(session, id, now, TorqueRefresher.SAMPLE_INTERVAL) &&
                    samples[id]?.let { it.quality != PidValidator.Quality.SUSPECT &&
                        (it.ageMs(now) ?: Long.MAX_VALUE) <= it.freshnessLimitMs } == true)) false
            else {
                val sample = samples[id]
                val interval = sample?.sourceIntervalMs
                val cadence = if (restricted) 2000L else if (id in AplPidInventory.triggerIds) (interval?.div(3) ?: 100L).coerceIn(100L, 250L)
                    else (interval?.div(2) ?: 500L).coerceIn(200L, 1000L)
                val age = sample?.ageMs(now)
                val needs = sample == null || sample.quality == PidValidator.Quality.SUSPECT ||
                    age == null || age >= cadence
                needs && now - (lastAttempt[id] ?: -10_000L) >= cadence
            }
        }
        // Mandatory core observations keep using this worker even in APL backoff.
        // Oldest attempts first prevents starvation when singleton reads fill the budget.
        val selected = due.filter { it in CorePidInventory.ids }
            .sortedBy { lastAttempt[it] ?: Long.MIN_VALUE }.toMutableList()
        val optional = due.filter { it !in CorePidInventory.ids }
            .sortedBy { lastAttempt[it] ?: Long.MIN_VALUE }
        val allowBatch = decision.allowed && decision.batch && !batchQuarantined
        val optionalPeriod = if (allowBatch) 200L else 1000L
        if (recordingEnabled && decision.allowed && decision.reason != "baseline" && optional.isNotEmpty() && now - optionalAt >= optionalPeriod) {
            selected.addAll(optional.take(if (allowBatch) 2 else 1))
            optionalAt = now
        }
        if (selected.isEmpty()) { report(now, "cache"); return }
        // A recently attempted gauge read is not proof of usable telemetry.
        // Suppress a supplemental read only while a regular producer has fresh data.
        fun freshRegular(id: String): Boolean {
            val at = SystemClock.elapsedRealtime()
            if (!PidSampleCache.regularPolling(session, id, at, TorqueRefresher.SAMPLE_INTERVAL)) return false
            val sample = PidSampleCache.snapshot(session)[id] ?: return false
            return sample.quality != PidValidator.Quality.SUSPECT &&
                (sample.ageMs(at) ?: Long.MAX_VALUE) <= sample.freshnessLimitMs
        }
        selected.removeAll { freshRegular(it) }
        if (selected.isEmpty()) { report(now, "cache"); return }
        // Group only already proven PIDs. During baseline/backoff recovery and
        // on first contact with a PID, request each ID by itself.
        val groups = AplReadPolicy.groups(selected, allowBatch, individuallyVerified)
        val cycleStarted = SystemClock.elapsedRealtime()
        for (group in groups) {
            if (!current(session) || !ts.isConnectedToECU || operation != currentOperation) break
            val ids = group.filterNot {
                freshRegular(it)
            }.toTypedArray()
            if (ids.isNotEmpty()) readGroup(ts, session, ids)
            // Do not let a sequence of singleton reads create a worker backlog.
            if (SystemClock.elapsedRealtime() - cycleStarted >= 100L) break
        }
        val ended = SystemClock.elapsedRealtime()
        updateRate(ended)
        report(ended, decision.reason)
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

    private fun readGroup(ts: ITorqueService, session: Long, ids: Array<String>) {
        val started = SystemClock.elapsedRealtime()
        val batch = ids.size > 1
        val diagnosticOwner = if (operation == Operation.RESTRICTED) "core" else "apl"
        fun reject(reason: String, values: DoubleArray?, before: LongArray?, after: LongArray?) {
            if (!current(session) || !ts.isConnectedToECU) return
            val now = SystemClock.elapsedRealtime()
            logRejected(reason, ids, values, before, after, now)
            if (batch && !batchQuarantined) {
                // A malformed or contaminated batch cannot safely associate any
                // of its values with individual PIDs. Use singleton reads until
                // the next ECU/APL session, without disabling the recorder.
                batchQuarantined = true
                DiagnosticLog.event("APL_BATCH_QUARANTINED", "session=$session reason=$reason")
            }
            for (i in ids.indices) {
                individuallyVerified.remove(ids[i])
                AcquisitionDiagnostics.validated(ids[i], after?.getOrNull(i) ?: 0L, false, diagnosticOwner)
                PidSampleCache.publish(session, ids[i], null,
                    after?.getOrNull(i) ?: 0L, PidValidator.Quality.SUSPECT,
                    suspectReason = reason)
            }
        }
        try {
            if (!current(session) || !ts.isConnectedToECU) return
            for (id in ids) {
                lastAttempt[id] = started
                PidSampleCache.request(session, id, "apl", started)
            }
            calls++
            requested += ids.size
            // A value and its timestamp are separate Torque API transactions.
            // Require a stable timestamp on both sides for every PID, not just
            // the trigger PIDs. A newly arriving value can be read next cycle.
            val (before, values, tokens) = manager.readAssociated(ts, ids, diagnosticOwner)
            if (!current(session) || !ts.isConnectedToECU) return
            if (values.size != ids.size || tokens.size != ids.size || before.size != ids.size) {
                failures++
                reject("response_size", values, before, tokens)
                AplPollingGuard.batchFailed(SystemClock.elapsedRealtime())
                return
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
            if (batch && ids.indices.any { before[it] <= 0L || !acceptable(it) }) {
                reject("untrusted_batch", values, before, tokens)
                return
            }
            for (i in ids.indices) {
                val pid = ids[i]
                val value = values[i]
                val token = tokens[i]
                if (token <= 0L) {
                    reject("missing_timestamp", values, before, tokens)
                    return
                }
                if (!AplReadPolicy.stable(before[i], token)) {
                    AcquisitionDiagnostics.validated(pid, token, false, diagnosticOwner)
                    continue
                }
                if (!acceptable(i)) {
                    reject(if (!batch && !valueAcceptable(i)) "invalid_value" else "invalid_or_conflicting_value",
                        values, before, tokens)
                    return
                }
                if (!current(session) || !ts.isConnectedToECU) return
                if (!batch) individuallyVerified.add(pid)
                PidSampleCache.publish(session, pid, value, token, PidValidator.Quality.VALID)
                if (pid == CorePidInventory.RPM) {
                    val dataSession = manager.data.activeSession()?.takeIf { it.generation == session }
                    val rpm = dataSession?.let { manager.data.currentReading(it, pid) }
                    if (rpm != null) EngineState.observe(rpm.value, rpm.sourceToken,
                        SystemClock.elapsedRealtime(), System.currentTimeMillis())
                }
                AcquisitionDiagnostics.fresh(pid, token, true, diagnosticOwner)
                val phase = operation
                if (loggedUsableOperation != phase && BackgroundCoreReadiness.current(token,
                    EngineState.connectionStartedAt(), System.currentTimeMillis())) {
                    loggedUsableOperation = phase
                    DiagnosticLog.event("BACKGROUND_OP_START", "op=core_apl_acquisition stage=first_fresh_read mode=$phase session=$session pid=$pid token=$token")
                }
            }
        } catch (e: Exception) {
            ids.forEach { AcquisitionDiagnostics.validated(it, 0L, false, diagnosticOwner) }
            failures++
            if (current(session)) {
                if (batch && !batchQuarantined) {
                    batchQuarantined = true
                    DiagnosticLog.event("APL_BATCH_QUARANTINED",
                        "session=$session reason=exception_${e.javaClass.simpleName}")
                }
                AplPollingGuard.batchFailed(SystemClock.elapsedRealtime())
            }
        } finally {
            val ended = SystemClock.elapsedRealtime()
            if (current(session)) {
                ids.forEach { PidSampleCache.completed(session, it, ended - started) }
                AplPollingGuard.completed(ended, ended - started, batch)
            }
        }
    }

    private fun report(now: Long, mode: String) {
        val session = generation
        if (session != null && now - metricsAt >= 60_000L) {
            PidSampleCache.drainMetrics(session, now, now - metricsAt).forEach { DiagnosticLog.event("APL_PID_METRICS", it) }
            metricsAt = now
            catalogCheckpoint()
        }
        if (now - lastReport < 60_000L) return
        lastReport = now
        DiagnosticLog.event("APL_ACQUISITION", "mode=$mode calls=$calls requested=$requested skipped=$skipped failures=$failures")
    }
}
