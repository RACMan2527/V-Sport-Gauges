package com.aatorque.stats

/** Operational eligibility only; no presentation, accounting or PID validation logic. */
internal class BackgroundOperatingStateController {
    enum class State { DISCONNECTED, RESTRICTED, FULL }

    var state = State.DISCONNECTED
        private set

    fun update(connected: Boolean, engine: EngineState.State, coreReady: Boolean): State {
        state = when {
            !connected -> State.DISCONNECTED
            engine == EngineState.State.OFF || engine == EngineState.State.DISCONNECTED -> State.RESTRICTED
            // A transient loss of any core PID is not a shutdown.
            state == State.FULL -> State.FULL
            engine == EngineState.State.RUNNING && coreReady -> State.FULL
            else -> State.RESTRICTED
        }
        return state
    }
}
