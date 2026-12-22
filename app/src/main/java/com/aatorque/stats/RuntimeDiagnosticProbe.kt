package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.Locale

/** Actual PID samples only; a stale or absent value is never displayed as zero. */
internal class DiagnosticRuntimeWindow {
    private var lastAttempt: Long? = null
    private var epoch = 0L
    private var reading: EngineRuntimeEvidence.Reading? = null

    @Synchronized fun due(connectionEpoch: Long, now: Long): Boolean {
        if (connectionEpoch <= 0L) return false
        if (epoch != connectionEpoch) {
            epoch = connectionEpoch
            lastAttempt = null
            reading = null
        }
        if (lastAttempt?.let { now - it < 1_000L } == true) return false
        lastAttempt = now
        return true
    }

    @Synchronized fun record(connectionEpoch: Long, sample: EngineRuntimeEvidence.Reading?) {
        if (epoch == connectionEpoch) reading = sample
    }

    @Synchronized fun display(connectionEpoch: Long, now: Long): String {
        val r = reading?.takeIf { it.epoch == connectionEpoch } ?: return ""
        if (now - r.observedElapsed + r.sourceAgeMs > EngineRuntimeEvidence.MAX_SOURCE_AGE_MS) return ""
        val seconds = r.seconds
        return String.format(Locale.US, "%02d:%02d:%02d",
            seconds / 3600L, (seconds / 60L) % 60L, seconds % 60L)
    }
}

/** Screen-owned demand; close/pause destroys the display sample and request window. */
internal object DiagnosticEngineRuntime {
    internal class Session(val owner: Any) {
        val window = DiagnosticRuntimeWindow()
    }
    @Volatile private var active: Session? = null

    @Synchronized fun open(owner: Any) {
        if (active?.owner !== owner) active = Session(owner)
    }
    @Synchronized fun close(owner: Any) {
        if (active?.owner === owner) active = null
    }
    fun session(): Session? = active
    fun isCurrent(session: Session): Boolean = active === session
    fun display(owner: Any, epoch: Long, now: Long): String =
        active?.takeIf { it.owner === owner }?.window?.display(epoch, now) ?: ""
}

/** At most three attempts per inferred-off episode. Only distinct post-inference
 * source timestamps can corroborate a frozen counter or zero. */
internal class RuntimeShutdownCheck {
    private var epoch = 0L
    private var episode = 0L
    private var startedWall = 0L
    private var lastAttempt: Long? = null
    private var attempts = 0
    private var previous: EngineRuntimeEvidence.Reading? = null
    private var finished = false

    fun due(connectionEpoch: Long, inferredOff: Boolean, now: Long, wall: Long, shutdownEpisode: Long = 1L): Boolean {
        if (!inferredOff || connectionEpoch <= 0L) {
            epoch = 0L
            return false
        }
        if (epoch != connectionEpoch || episode != shutdownEpisode) {
            epoch = connectionEpoch
            episode = shutdownEpisode
            startedWall = wall
            lastAttempt = null
            attempts = 0
            previous = null
            finished = false
        }
        if (finished || attempts >= 3 || lastAttempt?.let { now - it < 5_000L } == true) return false
        lastAttempt = now
        attempts++
        return true
    }

    fun observe(sample: EngineRuntimeEvidence.Reading?): String {
        if (sample == null || sample.epoch != epoch || sample.token < startedWall)
            return if (attempts >= 3) "inconclusive" else "unavailable_or_pre_inference"
        if (sample.saturated) { previous = null; return "saturated" }
        val prior = previous
        if (prior != null && sample.token <= prior.token) return "cached_timestamp"
        if (prior != null && sample.token - prior.token >= 2_000L) {
            if (sample.seconds == prior.seconds) {
                finished = true
                return if (sample.seconds == 0L) "zero_corroborates_off" else "frozen_corroborates_off"
            }
            if (sample.seconds > prior.seconds) {
                finished = true
                return "increasing_conflicts_with_off"
            }
        }
        previous = sample
        return if (attempts >= 3) "inconclusive" else "awaiting_second_sample"
    }
}

/** Existing supplemental worker only. Screen and shutdown checks share a read
 * when due together; neither publishes to startup evidence or fuel accounting. */
internal class RuntimeDiagnosticProbe {
    private val shutdown = RuntimeShutdownCheck()
    private var metadataEpoch = 0L
    private var supported = false

    fun poll(ts: ITorqueService, epoch: Long, engine: EngineState.State, shutdownEpisode: Long?,
             stillCurrent: () -> Boolean) {
        val now = SystemClock.elapsedRealtime()
        val offDue = shutdown.due(epoch, shutdownEpisode != null, now, System.currentTimeMillis(), shutdownEpisode ?: 0L)
        val screen = DiagnosticEngineRuntime.session()
        val screenDue = screen?.window?.due(epoch, now) == true
        if ((!offDue && !screenDue) || !stillCurrent()) return
        val ids = arrayOf(EngineRuntimeEvidence.PID)
        var raw: Double? = null
        var before = 0L
        var after = 0L
        var wall = System.currentTimeMillis()
        var error = "none"
        var sample: EngineRuntimeEvidence.Reading? = null
        try {
            if (metadataEpoch != epoch) {
                metadataEpoch = epoch
                supported = false
            }
            if (!supported) {
                val fields = TorquePidSource.readMetadata(ts, ids).singleOrNull()?.split(",")
                val name = fields?.take(2)?.joinToString(" ")?.lowercase(Locale.US).orEmpty()
                val unit = fields?.getOrNull(2)?.trim()?.lowercase(Locale.US).orEmpty()
                supported = name.contains("engine") && name.contains("run") && name.contains("time") &&
                    unit in setOf("s", "sec", "secs", "second", "seconds")
            }
            if (supported && stillCurrent() && (offDue || (screen != null && DiagnosticEngineRuntime.isCurrent(screen)))) {
                before = TorquePidSource.readUpdateTimes(ts, ids).singleOrNull() ?: 0L
                raw = AcquisitionDiagnostics.read(ts, ids, "runtime_diagnostic").singleOrNull()
                after = TorquePidSource.readUpdateTimes(ts, ids).singleOrNull() ?: 0L
                wall = System.currentTimeMillis()
                AcquisitionDiagnostics.validated(ids[0], after, EngineRuntimeEvidence.validResponse(raw, before, after, epoch, wall), "runtime_diagnostic", EngineRuntimeEvidence.MAX_SOURCE_AGE_MS)
                if (EngineRuntimeEvidence.valid(raw, before, after, epoch, wall)) {
                    sample = EngineRuntimeEvidence.Reading(epoch, raw!!.toLong(), after,
                        SystemClock.elapsedRealtime(), wall - after, false)
                    AcquisitionDiagnostics.fresh(ids[0], after, true, "runtime_diagnostic")
                }
            } else if (!supported) error = "unsupported"
        } catch (e: Exception) {
            error = e.javaClass.simpleName
        }
        if (!stillCurrent()) return
        val screenCurrent = screenDue && screen != null && DiagnosticEngineRuntime.isCurrent(screen)
        if (screenCurrent) screen?.window?.record(epoch, sample)
        val offCurrent = offDue && shutdownEpisode != null &&
            EngineState.pendingRuntimeShutdownEpisode() == shutdownEpisode &&
            EngineState.connectionStartedAt() == epoch
        if (!screenCurrent && !offCurrent) return
        val result = if (offCurrent) shutdown.observe(sample) else "screen_only"
        val confirmed = offCurrent && shutdownEpisode != null && sample != null &&
            (result == "zero_corroborates_off" || result == "frozen_corroborates_off") &&
            EngineState.confirmInferredShutdownByRuntime(epoch, shutdownEpisode, sample,
                SystemClock.elapsedRealtime(), System.currentTimeMillis())
        if (confirmed) DiagnosticLog.event("ENGINE_SHUTDOWN_CONFIRMED",
            "source=ENGINE_RUNTIME epoch=$epoch episode=$shutdownEpisode result=$result")
        DiagnosticLog.event("ENGINE_RUNTIME_DIAGNOSTIC",
            "epoch=$epoch engine=$engine stopReason=${EngineState.stopReason()} screen=$screenCurrent shutdownCheck=$offCurrent " +
                "raw=$raw before=$before after=$after ageMs=${wall - after} valid=${sample != null} " +
                "result=$result confirmed=$confirmed error=$error accounting=diagnostic_only")
    }
}
