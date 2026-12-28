package com.aatorque.stats

/** Independent of APL session lifetime. A repeated cached RPM never renews its age. */
object EngineState {
    enum class State { DISCONNECTED, UNKNOWN, OFF, RUNNING }
    private var connected = false
    private var known = false
    private var connectionWall = 0L
    private var connectionElapsed = 0L
    @Synchronized fun connectionStartedAt(): Long = connectionWall
    /** Monotonic age for header presentation; unaffected by wall-clock changes or dashboard recreation. */
    @Synchronized internal fun connectionAgeMs(now: Long): Long? =
        if (connected) (now - connectionElapsed).coerceAtLeast(0L) else null
    @Synchronized fun connectionKnown(): Boolean = known
    private var confirmedStopped = false
    private var inferredStopped = false
    private var runtimeConfirmedStopped = false
    private var runtimeAccConfirmed = false
    private var runtimeAccObservedAt = 0L
    private var runtimeRunningObservedAt = 0L
    private var runtimeRunningSourceAge = 0L
    private var runtimeShutdownCandidateAt = 0L
    private var runtimeShutdownCandidateToken = 0L
    private var runtimeShutdownCandidateCount = 0
    /** ACC requires two distinct fresh frozen runtime readings, not ECU presence alone. */
    @Synchronized internal fun observeRuntimeMode(
        epoch: Long, mode: RuntimeEngineClassifier.Mode, sample: EngineRuntimeEvidence.Reading,
        now: Long
    ) {
        if (!connected || epoch != connectionWall || sample.epoch != epoch ||
            sample.saturated || now - sample.observedElapsed + sample.sourceAgeMs >
            EngineRuntimeEvidence.MAX_SOURCE_AGE_MS) return
        // ACC is an observed electrical mode, not a physical engine-stop event.
        // Do not mutate confirmedStopped or session/fuel history for an initial ACC session.
        runtimeAccConfirmed = mode == RuntimeEngineClassifier.Mode.OFF_ACC &&
            state(now) != State.RUNNING &&
            !(hasFreshRpm(now) && rpm > 0.0) &&
            (!previouslyRunning || confirmedStopped)
        runtimeAccObservedAt = if (runtimeAccConfirmed) now else 0L
    }
    /** Runtime can temporarily establish running when RPM is missing; a fresh zero RPM
     * or confirmed shutdown always wins. No remote-start or fuel side effects. */
    @Synchronized internal fun observeRuntimeRunning(
        epoch: Long, sample: EngineRuntimeEvidence.Reading, now: Long
    ): Boolean {
        if (!connected || epoch != connectionWall || sample.epoch != epoch ||
            !sample.increasing || sample.saturated || sample.seconds == 0L ||
            sample.token < connectionWall ||
            now - sample.observedElapsed + sample.sourceAgeMs > EngineRuntimeEvidence.MAX_SOURCE_AGE_MS ||
            (confirmedStopped && (!runtimeConfirmedStopped || inferredStopped)) ||
            hasFreshRpm(now)) return false
        // Only a runtime-only OFF may recover without RPM. An independently
        // confirmed RPM stop or inferred stop retains its original recovery path.
        if (confirmedStopped) {
            confirmedStopped = false
            runtimeConfirmedStopped = false
        }
        runtimeShutdownCandidateAt = 0L
        runtimeShutdownCandidateToken = 0L
        runtimeShutdownCandidateCount = 0
        previouslyRunning = true
        runtimeRunningObservedAt = now
        runtimeRunningSourceAge = sample.sourceAgeMs
        runtimeAccConfirmed = false
        return true
    }
    /** A frozen counter is a shutdown candidate only after this connection has
     * independently established running, without contradictory fresh RPM. It does
     * not persist a physical stop or modify remote-start fuel accounting. */
    @Synchronized internal fun observeRuntimeShutdownCandidate(
        epoch: Long, sample: EngineRuntimeEvidence.Reading, now: Long
    ): Boolean {
        if (!connected || epoch != connectionWall || sample.epoch != epoch ||
            sample.saturated || sample.token < connectionWall ||
            now - sample.observedElapsed + sample.sourceAgeMs > EngineRuntimeEvidence.MAX_SOURCE_AGE_MS ||
            !RuntimeEngineClassifier.shutdownCandidate(RuntimeEngineClassifier.Mode.OFF_ACC,
                previouslyRunning, confirmedStopped, hasFreshRpm(now)) ||
            sample.token <= runtimeShutdownCandidateToken) return false
        // Require another independent frozen-runtime comparison before OFF.
        // The first candidate is not a physical stop, and cannot affect fuel.
        val consecutive = runtimeShutdownCandidateAt > 0L &&
            now - runtimeShutdownCandidateAt in 2_000L..45_000L
        runtimeShutdownCandidateCount = if (consecutive) runtimeShutdownCandidateCount + 1 else 1
        runtimeShutdownCandidateAt = now
        runtimeShutdownCandidateToken = sample.token
        runtimeRunningObservedAt = 0L
        if (runtimeShutdownCandidateCount >= 2) {
            confirmedStopped = true
            runtimeConfirmedStopped = true
            inferredStopped = false
            runtimeAccConfirmed = true
            runtimeAccObservedAt = now
            // Deliberately do not call EngineSessionHistory.stopped: a runtime-only
            // stop lacks independent RPM corroboration for fuel/session accounting.
        }
        return true
    }
    @Synchronized fun runtimeShutdownCandidate(): Boolean =
        connected && runtimeShutdownCandidateAt > 0L &&
            android.os.SystemClock.elapsedRealtime() - runtimeShutdownCandidateAt <= 45_000L
    @Synchronized fun accConfirmed(): Boolean {
        val power = NativeFeed.freshIgnition(android.os.SystemClock.elapsedRealtime())
        if (power?.expectsPids != null) return connected && power.byte == 1 && state() != State.RUNNING &&
            !(hasFreshRpm(android.os.SystemClock.elapsedRealtime()) && rpm > 0.0)
        return connected && runtimeAccConfirmed &&
            android.os.SystemClock.elapsedRealtime() - runtimeAccObservedAt <= 45_000L &&
            state() != State.RUNNING &&
            !(hasFreshRpm(android.os.SystemClock.elapsedRealtime()) && rpm > 0.0)
    }
    private var inferredEpisode = 0L
    private var previouslyRunning = false
    private var zeroCount = 0
    @Synchronized fun stopReason(): String = when {
        runtimeConfirmedStopped && confirmedStopped -> "OFF_CONFIRMED"
        inferredStopped -> "OFF_INFERRED"
        confirmedStopped -> "OFF_CONFIRMED"
        else -> "none"
    }
    @Synchronized fun stopConfirmationSource(): String = when {
        !connected || !confirmedStopped -> "none"
        runtimeConfirmedStopped -> "ENGINE_RUNTIME"
        inferredStopped -> "none"
        else -> "RPM"
    }
    // Keep RPM-specific recovery and fuel logic independent of runtime promotion.
    @Synchronized fun shutdownOriginInferred(): Boolean = connected && inferredStopped
    @Synchronized fun freshConfirmedZeroRpm(now: Long): Boolean =
        connected && confirmedStopped && !inferredStopped && rpm == 0.0 && hasFreshRpm(now)
    @Synchronized fun pendingRuntimeShutdownEpisode(): Long? =
        inferredEpisode.takeIf { connected && inferredStopped && !runtimeConfirmedStopped }

    @Synchronized internal fun confirmInferredShutdownByRuntime(
        epoch: Long, episode: Long, sample: EngineRuntimeEvidence.Reading, now: Long, wall: Long
    ): Boolean {
        if (!connected || epoch != connectionWall || pendingRuntimeShutdownEpisode() != episode ||
            sample.epoch != epoch || sample.saturated || sample.token !in epoch..wall ||
            wall - sample.token > EngineRuntimeEvidence.MAX_SOURCE_AGE_MS ||
            (hasFreshRpm(now) && rpm > 0.0)) return false
        // Preserve the original inferred-state restart/recovery semantics.
        runtimeConfirmedStopped = true
        EngineSessionHistory.stopped(sample.token)
        return true
    }
    @Synchronized fun stoppedForDisplay(): Boolean = confirmedStopped
    private var token = 0L
    private var rpm = 0.0
    private var runningCount = 0
    private var observedAt = 0L
    private var sourceAge = 0L
    @Synchronized fun connection(value: Boolean) {
        known = true
        if (connected == value) return
        connected = value
        connectionWall = if (value) System.currentTimeMillis() else 0L
        val connectionNow = android.os.SystemClock.elapsedRealtime()
        connectionElapsed = if (value) connectionNow else 0L
        EngineSessionHistory.connection(connectionWall)
        AcquisitionDiagnostics.monitor.connection(value, android.os.SystemClock.elapsedRealtime(), connectionWall)
        PidDataManager.process.health.reset()
        runtimeConfirmedStopped = false
        runtimeAccConfirmed = false
        runtimeRunningObservedAt = 0L
        runtimeRunningSourceAge = 0L
        runtimeShutdownCandidateAt = 0L
        runtimeShutdownCandidateToken = 0L
        runtimeShutdownCandidateCount = 0
        if (value) { confirmedStopped = false; inferredStopped = false }
        previouslyRunning = false
        zeroCount = 0
        token = 0L
        runningCount = 0
        observedAt = 0L
    }
    @Synchronized fun observe(value: Double?, timestamp: Long, now: Long, wall: Long) {
        if (!connected || value == null || !value.isFinite() || value !in 0.0..7000.0 ||
            timestamp < 1_000_000_000_000L || timestamp > wall) return
        // Repeated cached RPM alone is not evidence of engine shutdown.
        if (timestamp == token || timestamp < connectionWall) return
        if (timestamp < token || wall - timestamp > 2000L) return
        if (token == 0L || now - observedAt + sourceAge > 5000L) {
            runningCount = 0
            zeroCount = 0
        }
        token = timestamp
        rpm = value
        observedAt = now
        sourceAge = wall - timestamp
        if (inferredStopped) {
            inferredStopped = false
            confirmedStopped = false
            runtimeConfirmedStopped = false
        }
        runtimeRunningObservedAt = 0L
        runtimeShutdownCandidateAt = 0L
        runtimeShutdownCandidateCount = 0
        if (value > 0.0) runtimeAccConfirmed = false
        if (value == 0.0) {
            zeroCount = (zeroCount + 1).coerceAtMost(2)
            runningCount = 0
            if (zeroCount >= 2) {
                confirmedStopped = true
                inferredStopped = false
                // Fresh RPM-confirmed OFF supersedes runtime-only OFF.
                runtimeConfirmedStopped = false
                runtimeAccConfirmed = false
                EngineSessionHistory.stopped(timestamp)
            }
        } else {
            zeroCount = 0
            confirmedStopped = false
            inferredStopped = false
            runningCount = if (value > 300.0) (runningCount + 1).coerceAtMost(2) else 0
            if (runningCount >= 2) {
                previouslyRunning = true
                EngineSessionHistory.running(timestamp)
            }
        }
    }
    /** Only the shared core observations may infer shutdown; never a cached RPM alone. */
    @Synchronized fun shutdownEvidence(samples: PidSampleCache.CoreSnapshot, now: Long, wall: Long): Boolean {
        if (!connected || !previouslyRunning) return false
        // Do not infer an electrical shutdown from PID loss with known key-on power.
        if (NativeFeed.freshIgnition(now)?.expectsPids == true) return false
        val rpmSample = samples.lastUsable[CorePidInventory.RPM] ?: return false
        val speed = samples.lastUsable[CorePidInventory.OBD_SPEED] ?: return false
        if (rpmSample.value?.let { it in 0.0..800.0 } != true || speed.value != 0.0) return false
        val required = CorePidInventory.ids - CorePidInventory.OBD_SPEED
        val history = required.map { samples.lastUsable[it] ?: return false }
        if ((history + speed).any { it.sourceToken < connectionWall || it.sourceToken > wall }) return false
        // Last RPM and speed must have been current at the onset of loss, not necessarily now.
        val lastSource = (history + speed).maxOf { it.sourceToken }
        if (PidValidator.sourceExpired(CorePidInventory.RPM, rpmSample.sourceToken, now, lastSource) ||
            PidValidator.sourceExpired(CorePidInventory.OBD_SPEED, speed.sourceToken, now, lastSource)) return false
        return required.all { id ->
            val latest = samples.latest[id] ?: return@all false
            val previous = samples.lastUsable[id] ?: return@all false
            val invalid = latest.quality == PidValidator.Quality.SUSPECT &&
                latest.suspectReason in setOf("invalid_value", "null_value", "nonfinite_value", "sentinel_value", "out_of_range")
            invalid || PidValidator.sourceExpired(id, previous.sourceToken, now, wall)
        }
    }

    @Synchronized fun markInferredStopped() {
        if (!connected || confirmedStopped) return
        confirmedStopped = true
        inferredStopped = true
        runtimeConfirmedStopped = false
        inferredEpisode++
        runtimeAccConfirmed = false
        runtimeRunningObservedAt = 0L
        runtimeShutdownCandidateAt = 0L
        runtimeShutdownCandidateCount = 0
        runningCount = 0
        zeroCount = 0
    }

    @Synchronized fun diagnosticRpm(now: Long): Int? = if (hasFreshRpm(now)) rpm.toInt() else null
    @Synchronized fun hasFreshRpm(now: Long): Boolean =
        connected && token != 0L && now - observedAt + sourceAge <= 2500L
    // Preserve startup direct validation; suppress retries on known expired RPM.
    @Synchronized fun minimumBlocked(now: Long = android.os.SystemClock.elapsedRealtime()): Boolean =
        confirmedStopped || (connected && token != 0L && now - observedAt + sourceAge > 2000L)
    @Synchronized fun state(now: Long = android.os.SystemClock.elapsedRealtime()): State {
        val fallback = rpmRuntimeState(now)
        return SourceIgnition.engineState(NativeFeed.freshIgnition(now),fallback,rpm.takeIf { hasFreshRpm(now) })
    }
    private fun rpmRuntimeState(now: Long): State {
        if (!connected) return State.DISCONNECTED
        if (confirmedStopped) return State.OFF
        if (token == 0L || now - observedAt + sourceAge > 5000L) {
            return if (runtimeRunningObservedAt > 0L &&
                now - runtimeRunningObservedAt + runtimeRunningSourceAge <= 10_000L) State.RUNNING
            else State.UNKNOWN
        }
        return when {
            rpm > 300.0 && runningCount >= 2 -> State.RUNNING
            else -> State.UNKNOWN
        }
    }
}
