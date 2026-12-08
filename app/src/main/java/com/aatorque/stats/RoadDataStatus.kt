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
        val skipped: Int = 0,
        val missingGeometry: Int = 0,
        val bytes: Long = 0,
        val availableBytes: Long = -1,
        val checked: Long = 0,
        val downloaded: Long = 0,
        val changed: Long = 0,
        val elapsedMs: Long = 0,
        val error: String? = null,
        val reference: RoadDatabaseProbe.Verification? = null
    )
    private val mutable = MutableStateFlow(mapOf("DE" to State(state = "DE"), "PA" to State(state = "PA"), "MD" to State(state = "MD")))
    val states: StateFlow<Map<String, State>> = mutable
    fun current(code: String = "DE"): State = mutable.value[code] ?: State(state = code)
    fun publish(state: State) { mutable.value = mutable.value + (state.state to state) }
    fun indicator(now: Long = SystemClock.elapsedRealtime()): Indicator {
        val all = mutable.value.values
        if (all.any { it.indicator == Indicator.ACTIVE }) return Indicator.ACTIVE
        return all.filter { now < it.indicatorUntil }.maxByOrNull { it.indicatorUntil }?.indicator
            ?: Indicator.NONE
    }
}
