package com.aatorque.stats

import android.content.Context
import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Temporary read-only ignition power mode investigation. Torque continues to
 * own the adapter; no exclusive lock, adapter reconfiguration or PID registration.
 * A service tick offers work, but never waits on this synchronous Binder call.
 * Nothing here publishes to PID health, recovery, EngineState or fuel accounting.
 */
internal object IgnitionPowerProbe {
    private const val PREFS = "ignition_obd_experiment"
    private const val KEY = "enabled"
    private val policy = IgnitionPowerProbePolicy()
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "V-Sport-Ignition-OBD").apply { isDaemon = true }
    }
    @Volatile private var enabled = true
    @Volatile private var revision = 0L
    private data class Sample(
        val epoch: Long, val finished: Long, val elapsedMs: Long, val raw: String,
        val value: Int?, val status: String, val attempts: Int, val recognized: Int,
        val totalMs: Long, val maxMs: Long
    )
    @Volatile private var latest: Sample? = null

    @Synchronized fun initialize(context: Context) {
        val restored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
        if (enabled != restored) {
            enabled = restored
            revision++
            latest = null
        }
    }

    fun isEnabled(): Boolean = enabled

    @Synchronized fun setEnabled(context: Context, value: Boolean) {
        if (enabled == value) return
        enabled = value
        revision++
        latest = null
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
        DiagnosticLog.event("IGNITION_OBD_TEST", "enabled=$value header=7E0 command=22207E")
    }

    @Synchronized fun offer(api: ITorqueService, epoch: Long, eligible: () -> Boolean) {
        if (!enabled || !eligible() || !policy.begin(epoch, SystemClock.elapsedRealtime())) return
        val ticket = revision
        worker.execute {
            var elapsed = 0L
            var recognized = false
            var entered = false
            try {
                if (!enabled || revision != ticket || !eligible()) return@execute
                if (!TorqueRecoveryGate.enter()) return@execute
                entered = true
                if (!enabled || revision != ticket || !eligible()) return@execute
                val engine = EngineState.state()
                val acc = EngineState.accConfirmed()
                DiagnosticLog.event("IGNITION_OBD_REQUEST",
                    "epoch=$epoch header=7E0 command=22207E engine=$engine acc=$acc")
                val start = SystemClock.elapsedRealtime()
                val response = runCatching { api.sendCommandGetResponse(
                    IgnitionPowerProbePolicy.HEADER, IgnitionPowerProbePolicy.COMMAND) }
                val finished = SystemClock.elapsedRealtime()
                elapsed = (finished - start).coerceAtLeast(0L)
                val lines = response.getOrNull()
                val value = IgnitionPowerProbePolicy.decode(lines)
                recognized = value != null
                val raw = lines?.take(12)?.joinToString(" | ") {
                    it.orEmpty().take(256).replace('\r', ' ').replace('\n', ' ')
                }?.takeIf { it.isNotBlank() } ?: "—"
                val status = when {
                    response.isFailure -> "ERROR_" + response.exceptionOrNull()?.javaClass?.simpleName
                    value != null -> "VALUE"
                    lines.isNullOrEmpty() || lines.all { it.isNullOrBlank() } -> "NO_RESPONSE"
                    else -> "UNDECODED"
                }
                val current = synchronized(this@IgnitionPowerProbe) {
                    if (!enabled || revision != ticket || !eligible()) false
                    else {
                        val old = latest?.takeIf { it.epoch == epoch }
                        latest = Sample(epoch, finished, elapsed, raw, value, status,
                            (old?.attempts ?: 0) + 1, (old?.recognized ?: 0) + (if (recognized) 1 else 0),
                            (old?.totalMs ?: 0L) + elapsed, maxOf(old?.maxMs ?: 0L, elapsed))
                        true
                    }
                }
                DiagnosticLog.event("IGNITION_OBD_RESPONSE",
                    "epoch=$epoch header=7E0 command=22207E expectedReply=7E8 " +
                        "engine=$engine acc=$acc endEngine=${EngineState.state()} endAcc=${EngineState.accConfirmed()} " +
                        "elapsedMs=$elapsed raw=$raw valueHex=${hex(value)} valueDecimal=$value " +
                        "status=$status current=$current slow=${elapsed >= IgnitionPowerProbePolicy.SLOW_MS} accounting=diagnostic_only")
            } finally {
                if (entered) TorqueRecoveryGate.leave()
                policy.finish(SystemClock.elapsedRealtime(), elapsed, recognized)
            }
        }
    }

    private fun hex(value: Int?): String = value?.let { String.format(Locale.US, "%02X", it) } ?: "—"

    fun display(epoch: Long, now: Long): String {
        val result = latest?.takeIf { epoch > 0L && it.epoch == epoch }
        val state = when {
            !enabled -> "Disabled"
            epoch <= 0L -> "Waiting for ECU"
            policy.pending(epoch) -> "Request in progress"
            result == null -> "Waiting for first request"
            else -> result.status
        }
        if (!enabled || result == null) return "ECU 7E0   •   Request 22207E\n$state"
        val value = result.value?.let { "0x${hex(it)} ($it)" } ?: "—"
        return "ECU 7E0   •   Request 22207E\n$state   •   age ${((now - result.finished).coerceAtLeast(0L)) / 1000L} s\n" +
            "Raw: ${result.raw}\nValue: $value   (unclassified)\n" +
            "Response: ${result.elapsedMs} ms  •  avg ${result.totalMs / result.attempts} ms  •  max ${result.maxMs} ms\n" +
            "Recognized: ${result.recognized}/${result.attempts}"
    }
}
