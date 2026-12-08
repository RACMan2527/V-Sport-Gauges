package com.aatorque.stats

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** UI-only snapshot. The acquisition worker owns disk and network operations. */
internal object RoadDataStatus {
    enum class Indicator { NONE, ACTIVE, SUCCESS, FAILURE }
    data class State(
        val indicator: Indicator = Indicator.NONE,
        val indicatorUntil: Long = 0L,
        val phase: String = "Not downloaded",
        val state: String = "DE",
        val fetched: Int = 0,
        val total: Int = 0,
        val parts: Long = 0,
        val bytes: Long = 0,
        val availableBytes: Long = -1,
        val checked: Long = 0,
        val downloaded: Long = 0,
        val changed: Long = 0,
        val elapsedMs: Long = 0,
        val error: String? = null
    )
    private val mutable = MutableStateFlow(State())
    val states: StateFlow<State> = mutable
    fun current(): State = mutable.value
    fun publish(state: State) { mutable.value = state }
    fun indicator(now: Long = SystemClock.elapsedRealtime()): Indicator {
        val state = current()
        return if (state.indicator == Indicator.ACTIVE || now < state.indicatorUntil)
            state.indicator else Indicator.NONE
    }
}
