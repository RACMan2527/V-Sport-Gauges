package com.aatorque.stats

/** Operational eligibility only; no presentation, accounting or PID validation logic. */
internal class BackgroundOperatingStateController {
    enum class State { DISCONNECTED, RESTRICTED, FULL }

    var state = State.DISCONNECTED
        private set

    fun update(connected: Boolean, engine: EngineState.State): State {
        state = when {
            !connected -> State.DISCONNECTED
            engine == EngineState.State.RUNNING -> State.FULL
            engine == EngineState.State.OFF || engine == EngineState.State.DISCONNECTED -> State.RESTRICTED
            // Missing/stale RPM is not evidence of shutdown in an established ECU session.
            state == State.FULL -> State.FULL
            else -> State.RESTRICTED
        }
        return state
    }
}
