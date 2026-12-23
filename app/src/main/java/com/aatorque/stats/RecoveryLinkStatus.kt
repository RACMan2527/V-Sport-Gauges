package com.aatorque.stats

/** Main-thread, process-wide indicator. It survives dashboard and service recreation.
 * No IPC, polling, engine-state or recovery-policy side effects. */
internal class RecoveryLinkState(
    private val changed: (State, State, String) -> Unit = { _, _, _ -> }
) {
    enum class State { NONE, AMBER, GREEN, RED }
    data class Attempt(val id: Long, val step: TorqueRecoveryPolicy.Step,
                       val started: Long, val baseline: Map<String, Long?>)

    var state = State.NONE
        private set
    var attempt: Attempt? = null
        private set
    private var restartIssued = false
    private var healthyAt = -1L
    private var sessionEnded = false
    var streamHealthy = false
        private set

    /** Use the existing normalized delivery assessment and current core readiness,
     * not a second scoring window. Does not change the ten-second proof of recovery. */
    fun observeStream(healthy: Boolean) { streamHealthy = healthy }

    private fun transition(next: State, reason: String) {
        if (state == next) return
        val previous = state
        state = next
        changed(previous, next, reason)
    }

    fun begin(value: Attempt) {
        attempt = value
        restartIssued = false
        healthyAt = -1L
        // Once exhausted, keep RED until fresh delivery actually proves recovery.
        if (state != State.RED) transition(State.AMBER, "recovery_started attempt=${value.id} step=${value.step}")
    }

    /** Final escalation is manual until Torque's shutdown can be confirmed.
     * Red is justified by exhausted permitted recovery, not a claimed quit. */
    fun manualRequired(reason: String) {
        if (attempt?.step == TorqueRecoveryPolicy.Step.RESTART_TORQUE)
            transition(State.RED, "attempt=${attempt?.id} step=RESTART_TORQUE reason=$reason")
    }

    fun restartRequested() {
        if (attempt?.step == TorqueRecoveryPolicy.Step.RESTART_TORQUE) restartIssued = true
    }

    /** A skipped reset, lock refusal or cancelled recovery is not exhaustion. */
    fun exhausted(reason: String) {
        if (attempt?.step == TorqueRecoveryPolicy.Step.RESTART_TORQUE && restartIssued)
            transition(State.RED, "attempt=${attempt?.id} step=RESTART_TORQUE reason=$reason")
    }

    fun interrupted() { healthyAt = -1L }

    /** Keep checking after the failure report; a late recovery can clear RED. */
    fun delivery(now: Long, healthy: Boolean): Boolean {
        val current = attempt ?: return false
        if (!healthy || current.baseline.isEmpty()) {
            interrupted()
            return false
        }
        if (healthyAt < 0L) healthyAt = now
        if (now - healthyAt < 10_000L) return false
        transition(State.GREEN, "verified_fresh_delivery attempt=${current.id} step=${current.step} healthyMs=${now-healthyAt}")
        attempt = null
        restartIssued = false
        interrupted()
        return true
    }

    fun acknowledge() {
        if (state == State.GREEN) transition(State.NONE, "live_diagnostics_open")
    }

    /** A detected stop or unpowered disconnected vehicle marks the end.
     * A transport-only reconnect never starts a new vehicle session. */
    fun session(ended: Boolean, running: Boolean): Boolean {
        val newlyEnded = ended && !sessionEnded
        if (ended) {
            sessionEnded = true
            observeStream(false)
            interrupted()
            // An incomplete attempt is not evidence of a failure in the next
            // vehicle session. Keep verified RED (including its baseline)
            // until actual delivery proves recovery, as before.
            if (state == State.AMBER) {
                attempt = null
                restartIssued = false
                transition(State.NONE, "vehicle_session_ended")
            }
        } else if (running && sessionEnded) {
            sessionEnded = false
            if (state == State.GREEN) transition(State.NONE, "new_vehicle_session")
        }
        return newlyEnded
    }

    fun visible(rawFault: Boolean, confirmedStopped: Boolean): State = when {
        confirmedStopped -> State.NONE
        TorqueTransportCircuit.guard.tripped -> State.RED
        state == State.RED -> State.RED
        rawFault -> State.AMBER
        state == State.AMBER && streamHealthy -> State.NONE
        else -> state
    }
}

internal object RecoveryLinkStatus {
    val indicator = RecoveryLinkState { old, new, reason ->
        DiagnosticLog.event("PID_RECOVERY_LINK_STATUS", "old=$old new=$new $reason")
    }
}
