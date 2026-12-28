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
            // Advancing runtime can establish a different physical session even
            // when the last shutdown was inferred and never recorded as confirmed.
            // A reconnect into the previous running period is NOT a new start.
            runningAt > 0L && stoppedAt < runningAt && startWall <= runningAt + 5_000L -> "existing_engine_session"
            runningAt > 0L && startWall <= runningAt + 2_000L -> "existing_engine_session"
            qualifiedStop != null && startWall <= stoppedAt + 2_000L -> "runtime_predates_shutdown"
            qualifiedStop != null -> "new_engine_session"
            runningAt > 0L && startWall > runningAt + 5_000L -> "new_engine_session"
            else -> "no_confirmed_prior_shutdown"
        }
        fun fallbackEligible(epoch: Long): Boolean =
            qualifiedStop?.let { it < epoch } == true
        // Runtime compensation must be called only after independently advancing
        // fresh samples. Keep the no-runtime fallback tied to a unique confirmed stop.
        fun canCompensate(epoch: Long, lastAppliedStop: Long, runtimeStart: Long, lastAppliedStart: Long): Boolean {
            if (runtimeStart == 0L)
                return fallbackEligible(epoch) && (qualifiedStop ?: 0L) > lastAppliedStop
            return epoch > 0L && runtimeStart <= epoch + 2_000L &&
                runtimeReason(runtimeStart) == "new_engine_session" &&
                runtimeStart > lastAppliedStart + 5_000L &&
                runtimeStart > lastAppliedStop + 2_000L &&
                (qualifiedStop == null || (fallbackEligible(epoch) && stoppedAt > lastAppliedStop))
        }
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
        if (changed) {
            SessionDeliveryHistory.process.reset("confirmed_new_engine_session")
            NativeFuelAverages.process.reset()
        }
        latest = latest.copy(runningAt = token)
        persist(force = changed)
    }

    /** Persist physical session identity after independently fresh, advancing runtime evidence. */
    @Synchronized fun runtimeRunning(startWall: Long, sourceToken: Long) {
        if (startWall <= 0L || sourceToken <= startWall || sourceToken <= latest.stoppedAt) return
        if (latest.runtimeStartAt > 0L && kotlin.math.abs(latest.runtimeStartAt - startWall) <= 5_000L) return
        if (latest.runtimeReason(startWall) == "new_engine_session") {
            SessionDeliveryHistory.process.reset("runtime_confirmed_new_engine_session")
            NativeFuelAverages.process.reset()
        }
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
