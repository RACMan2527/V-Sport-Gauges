package com.aatorque.stats

/** Pure, observational engine-state assessment. Not connected to fuel accounting or ECU readiness. */
internal object RuntimeEngineClassifier {
    enum class Mode { RUNNING, OFF_ACC, OFF_INACTIVE, UNKNOWN }
    enum class Session { SAME, NEW, UNDETERMINED }

    /** A fresh advancing counter is positive running evidence; a frozen counter needs
     * two distinct fresh source timestamps and a gap exceeding its one-second resolution. */
    fun mode(previous: EngineRuntimeEvidence.Reading?, current: EngineRuntimeEvidence.Reading?,
             ecuResponding: Boolean, rpmRunning: Boolean): Mode {
        if (!ecuResponding) return Mode.UNKNOWN
        if (rpmRunning) return Mode.RUNNING
        if (previous == null || current == null || previous.epoch != current.epoch ||
            previous.saturated || current.saturated || current.token <= previous.token) return Mode.UNKNOWN
        if (current.seconds > previous.seconds &&
            EngineRuntimeEvidence.increasing(previous, current.seconds, current.token)) return Mode.RUNNING
        if (current.seconds == previous.seconds && current.token - previous.token >= 2_000L)
            return Mode.OFF_ACC
        return Mode.UNKNOWN
    }

    /** Candidate only: this must never itself persist an engine stop. */
    fun shutdownCandidate(mode: Mode, previouslyRunning: Boolean,
                          confirmedStopped: Boolean, freshRpm: Boolean): Boolean =
        mode == Mode.OFF_ACC && previouslyRunning && !confirmedStopped && !freshRpm

    fun session(prior: EngineSessionHistory.Checkpoint, startWall: Long): Session =
        when (prior.runtimeReason(startWall)) {
            "existing_engine_session" -> Session.SAME
            "new_engine_session" -> Session.NEW
            else -> Session.UNDETERMINED
        }
}
