package com.aatorque.stats

import android.content.Context
import android.content.SharedPreferences

/** Separate physical engine evidence from the transient Torque/AA connection.
 * Only confirmed RPM or runtime-confirmed shutdown may update this checkpoint. */
internal object EngineSessionHistory {
    data class Checkpoint(val runningAt: Long = 0L, val stoppedAt: Long = 0L,
                          val runtimeStartAt: Long = 0L) {
        val qualifiedStop: Long? get() = stoppedAt.takeIf { it > 0L && it >= runningAt }
        fun runtimeReason(startWall: Long): String = when {
            startWall <= 0L -> "invalid_runtime"
            runtimeStartAt > 0L && kotlin.math.abs(startWall - runtimeStartAt) <= 5_000L -> "existing_engine_session"
            // A runtime counter can restart at zero after a real shutdown; the prior
            // running checkpoint must not be treated as a new remote-start session.
            runningAt > 0L && stoppedAt < runningAt && startWall <= runningAt + 5_000L -> "existing_engine_session"
            runningAt > 0L && startWall <= runningAt + 2_000L -> "existing_engine_session"
            qualifiedStop == null -> "no_confirmed_prior_shutdown"
            startWall <= stoppedAt + 2_000L -> "runtime_predates_shutdown"
            else -> "new_engine_session"
        }
        fun fallbackEligible(epoch: Long): Boolean =
            qualifiedStop?.let { it < epoch } == true
        fun canCompensate(epoch: Long, lastAppliedStop: Long, runtimeStart: Long, lastAppliedStart: Long): Boolean =
            fallbackEligible(epoch) && (qualifiedStop ?: 0L) > lastAppliedStop &&
                (runtimeStart == 0L || (runtimeReason(runtimeStart) == "new_engine_session" &&
                    runtimeStart > lastAppliedStart + 2_000L))
    }

    private var prefs: SharedPreferences? = null
    private var latest = Checkpoint()
    private var persisted = Checkpoint()
    private var epoch = 0L
    private var prior = Checkpoint()

    @Synchronized fun initialize(context: Context) {
        if (prefs != null) return
        val storage = context.applicationContext.getSharedPreferences("physical_engine_session", Context.MODE_PRIVATE)
        latest = Checkpoint(storage.getLong("running_at", 0L), storage.getLong("stopped_at", 0L),
            storage.getLong("runtime_start_at", 0L))
        persisted = latest
        prefs = storage
    }

    @Synchronized fun connection(newEpoch: Long) {
        // Persist the last confirmed state before snapshotting a new connection.
        persist(force = true)
        epoch = newEpoch
        prior = if (newEpoch > 0L) latest else Checkpoint()
    }

    @Synchronized fun beforeConnection(connectionEpoch: Long): Checkpoint =
        if (connectionEpoch > 0L && epoch == connectionEpoch) prior else Checkpoint()

    @Synchronized fun running(token: Long) {
        if (token <= latest.runningAt || token <= latest.stoppedAt) return
        val changed = latest.qualifiedStop != null || latest.runningAt == 0L
        latest = latest.copy(runningAt = token)
        persist(force = changed)
    }

    /** Persist physical session identity after independently fresh, advancing runtime evidence. */
    @Synchronized fun runtimeRunning(startWall: Long, sourceToken: Long) {
        if (startWall <= 0L || sourceToken <= startWall || sourceToken <= latest.stoppedAt) return
        if (latest.runtimeStartAt > 0L && kotlin.math.abs(latest.runtimeStartAt - startWall) <= 5_000L) return
        latest = latest.copy(runtimeStartAt = startWall)
        persist(force = true)
        DiagnosticLog.event("ENGINE_SESSION_RUNTIME_IDENTITY", "startWall=$startWall sourceToken=$sourceToken")
    }

    @Synchronized fun stopped(token: Long) {
        if (token <= latest.stoppedAt || token < latest.runningAt) return
        val changed = latest.qualifiedStop == null
        latest = latest.copy(stoppedAt = token)
        persist(force = changed)
    }

    private fun persist(force: Boolean) {
        val storage = prefs ?: return
        if (latest == persisted) return
        val last = maxOf(latest.runningAt, latest.stoppedAt)
        val saved = maxOf(persisted.runningAt, persisted.stoppedAt)
        if (!force && last - saved < 30_000L) return
        // apply updates the process snapshot immediately and queues disk I/O.
        // State transitions are committed synchronously, not once per RPM read,
        // so a package replacement cannot lose the new physical session.
        val edit = storage.edit().putLong("running_at", latest.runningAt)
            .putLong("stopped_at", latest.stoppedAt)
            .putLong("runtime_start_at", latest.runtimeStartAt)
        if (force) {
            if (!edit.commit()) {
                DiagnosticLog.event("ENGINE_SESSION_PERSIST_ERROR", "runningAt=${latest.runningAt} stoppedAt=${latest.stoppedAt}")
                return
            }
        } else edit.apply()
        persisted = latest
    }
}
