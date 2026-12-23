package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.Locale

/** Reused by the existing single acquisition worker. Both runtime consumers
 * can be due in one worker cycle; even a failed attempt is shared, not retried. */
internal class RuntimeReadCycle<T> {
    private var attempted = false
    private var result: T? = null
    fun reset() { attempted = false; result = null }
    fun readOnce(read: () -> T?): T? {
        if (!attempted) {
            attempted = true
            result = read()
        }
        return result
    }
}

/** Manager-owned runtime acquisition interface, on the existing core worker.
 * No worker, timer or additional runtime reads. Source validation and metadata
 * are shared while the startup and diagnostic policies remain separate. */
internal class RuntimePidReader(private val manager: PidDataManager) {
    data class Observation(val raw: Double?, val before: Long, val after: Long, val wall: Long,
                           val error: String, val sample: EngineRuntimeEvidence.Reading?)
    private val cycle = RuntimeReadCycle<Observation>()
    private val ids = arrayOf(EngineRuntimeEvidence.PID)
    private var generation = 0L
    private var epoch = 0L
    private var metadataEpoch = 0L
    private var metadataGeneration = 0L
    private var metadataVerified = false
    private var metadataReported = false

    fun beginCycle(generation: Long, epoch: Long) {
        this.generation = generation
        this.epoch = epoch
        cycle.reset()
    }

    fun read(ts: ITorqueService, epoch: Long, owner: String, stillCurrent: () -> Boolean): Observation? {
        if (this.epoch != epoch || !stillCurrent()) return null
        val session = manager.data.activeSession()?.takeIf { it.generation == generation } ?: return null
        return cycle.readOnce {
            val demand = manager.subscribe("runtime-probe", ids.asList())
            try { readActual(ts, session, epoch, owner, stillCurrent) } finally { demand.close() }
        }?.takeIf { manager.data.activeSession() == session }
    }

    private fun readActual(ts: ITorqueService, session: PidDataStore.Session, epoch: Long,
                           owner: String, stillCurrent: () -> Boolean): Observation? {
        val started = SystemClock.elapsedRealtime()
        var raw: Double? = null
        var before = 0L
        var after = 0L
        var wall = System.currentTimeMillis()
        var error = "none"
        var sample: EngineRuntimeEvidence.Reading? = null
        var outcome = PidDataStore.Outcome.MISSING
        var attemptedRead = false
        try {
            if (metadataEpoch != epoch || metadataGeneration != session.generation) {
                metadataEpoch = epoch
                metadataGeneration = session.generation
                metadataVerified = false
                metadataReported = false
            }
            if (!metadataVerified) {
                val fields = TorquePidSource.readMetadata(ts, ids).singleOrNull()?.split(",")
                if (!stillCurrent()) return null
                val name = fields?.take(2)?.joinToString(" ")?.lowercase(Locale.US).orEmpty()
                val unit = fields?.getOrNull(2)?.trim()?.lowercase(Locale.US).orEmpty()
                metadataVerified = name.contains("engine") && name.contains("run") && name.contains("time") &&
                    unit in setOf("s", "sec", "secs", "second", "seconds")
                if (!metadataReported || metadataVerified) {
                    DiagnosticLog.event("ENGINE_RUNTIME_PID_CHECK",
                        "pid=${ids[0]} epoch=$epoch name=$name unit=$unit supported=$metadataVerified")
                    metadataReported = true
                }
                if (metadataVerified) manager.data.describe(ids[0], fields?.getOrNull(0), fields?.getOrNull(2))
            }
            if (metadataVerified) {
                attemptedRead = true
                val associated = manager.readAssociated(ts, ids, owner)
                raw = associated.values.singleOrNull()
                before = associated.before.singleOrNull() ?: 0L
                after = associated.after.singleOrNull() ?: 0L
                wall = System.currentTimeMillis()
                val valid = EngineRuntimeEvidence.validResponse(raw, before, after, epoch, wall)
                outcome = if (valid) PidDataStore.Outcome.VALID else if (raw == null || after == 0L)
                    PidDataStore.Outcome.MISSING else PidDataStore.Outcome.INVALID
                if (EngineRuntimeEvidence.valid(raw, before, after, epoch, wall)) {
                    sample = EngineRuntimeEvidence.Reading(epoch, raw!!.toLong(), after,
                        SystemClock.elapsedRealtime(), wall - after, false)
                }
            } else if (!metadataVerified) error = "unsupported"
        } catch (e: Exception) {
            error = e.javaClass.simpleName
            outcome = PidDataStore.Outcome.UNRESPONSIVE
        }
        if (!stillCurrent()) return null
        val published = manager.data.publish(session, ids[0], started, SystemClock.elapsedRealtime(), wall,
            outcome, raw, after, error.takeUnless { it == "none" }, requireStableValueForToken = true)
        // The manager may retire the session or reject conflicting/out-of-order evidence.
        val canonical = if (published && outcome == PidDataStore.Outcome.VALID)
            manager.data.currentReading(session, ids[0]) else null
        val qualified = canonical != null && canonical.sourceToken == after && canonical.value == raw
        if (!qualified) sample = null
        if (attemptedRead) {
            AcquisitionDiagnostics.validated(ids[0], after, qualified, owner, EngineRuntimeEvidence.MAX_SOURCE_AGE_MS)
            if (sample != null) AcquisitionDiagnostics.fresh(ids[0], after, true, owner)
        }
        return Observation(raw, before, after, wall, error, sample)
    }
}
