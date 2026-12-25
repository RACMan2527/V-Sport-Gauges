package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService
import java.util.Locale
import java.util.concurrent.Executors

/** Explicit Quick Controls actions only. No service tick, timer, PID publishing,
 * ignition-state interpretation, adapter configuration, or automatic retries. */
internal object ManualObdProbe {
    private val admission = ManualObdProbePolicy.Admission()
    private val worker by lazy {
        Executors.newSingleThreadExecutor { task ->
            Thread(task, "V-Sport-Manual-OBD").apply { isDaemon = true }
        }
    }

    private data class Result(
        val target: ManualObdProbePolicy.Target, val epoch: Long, val elapsed: Long,
        val finished: Long, val raw: String, val decoded: ManualObdProbePolicy.Decoded,
        val startState: String, val endState: String
    )
    @Volatile private var active: ManualObdProbePolicy.Target? = null
    @Volatile private var latest: Result? = null
    @Volatile private var notice: String? = null

    private fun blocked(epoch: Long): String? {
        if (epoch <= 0L || EngineState.connectionStartedAt() != epoch ||
            EngineState.state() == EngineState.State.DISCONNECTED) return "ECU not connected"
        if (QueenUpdateShutdown.isPreparing() || TorqueRecoveryGate.paused) return "Torque recovery/update in progress"
        if (AplStatus.state() == AplRecorder.State.RECORDING) return "APL recording in progress"
        val now = SystemClock.elapsedRealtime()
        val speed = PidSampleCache.generation()?.let {
            PidSampleCache.coreSnapshot(it).latest[CorePidInventory.OBD_SPEED]
        }
        val freshSpeed = speed?.takeIf {
            it.quality != PidValidator.Quality.SUSPECT && it.sourceToken >= epoch && it.sourceToken <= System.currentTimeMillis() &&
                (it.ageMs(now) ?: Long.MAX_VALUE) in 0L..it.freshnessLimitMs.coerceAtMost(1500L)
        }?.value
        if (!ManualObdProbePolicy.stationary(freshSpeed, SharedRoadGps.rollingStationary()))
            return "Park vehicle; fresh zero-speed evidence required"
        return null
    }

    private fun block(target: ManualObdProbePolicy.Target, reason: String) {
        notice = reason
        DiagnosticLog.event("MANUAL_OBD_BLOCKED", "header=${target.header} command=${target.command} reason=$reason")
    }

    /** Call only from an affirmative user action, never from menu rendering. */
    @Synchronized fun request(api: ITorqueService?, epoch: Long, target: ManualObdProbePolicy.Target) {
        if (active != null) { block(target, "Request already in progress"); return }
        if (api == null) { block(target, "Torque not connected"); return }
        blocked(epoch)?.let { block(target, it); return }
        val now = SystemClock.elapsedRealtime()
        if (!admission.begin(now)) {
            block(target, "Wait for cooldown")
            return
        }
        active = target
        notice = null
        try {
            worker.execute {
                var entered = false
                var sent = false
                var elapsed = 0L
                try {
                    blocked(epoch)?.let { block(target, it); return@execute }
                    if (!TorqueRecoveryGate.enter()) { block(target, "Torque recovery in progress"); return@execute }
                    entered = true
                    if (!runCatching { api.isConnectedToECU }.getOrDefault(false)) {
                        block(target, "ECU not connected")
                        return@execute
                    }
                    blocked(epoch)?.let { block(target, it); return@execute }
                    val startState = "engine=${EngineState.state()} acc=${EngineState.accConfirmed()}"
                    DiagnosticLog.event("MANUAL_OBD_REQUEST",
                        "epoch=$epoch target=${target.name} header=${target.header} command=${target.command} $startState")
                    val start = SystemClock.elapsedRealtime()
                    sent = true
                    val response = runCatching { api.sendCommandGetResponse(target.header, target.command) }
                    val finished = SystemClock.elapsedRealtime()
                    elapsed = (finished - start).coerceAtLeast(0L)
                    val lines = response.getOrNull()
                    val decoded = if (response.isFailure)
                        ManualObdProbePolicy.Decoded("ERROR_" + response.exceptionOrNull()?.javaClass?.simpleName)
                    else ManualObdProbePolicy.decode(target, lines)
                    val raw = lines?.take(16)?.joinToString(" | ") {
                        it.orEmpty().take(256).replace('\r', ' ').replace('\n', ' ')
                    }?.takeIf { it.isNotBlank() } ?: "—"
                    val endState = "engine=${EngineState.state()} acc=${EngineState.accConfirmed()}"
                    val result = Result(target, epoch, elapsed, finished, raw, decoded, startState, endState)
                    latest = result
                    notice = null
                    DiagnosticLog.event("MANUAL_OBD_RESPONSE",
                        "epoch=$epoch target=${target.name} header=${target.header} command=${target.command} " +
                            "expectedReply=${target.replyHeader} elapsedMs=$elapsed raw=$raw " +
                            "status=${decoded.status} valueDecimal=${decoded.value} headerVerified=${decoded.headerVerified} " +
                            "start[$startState] end[$endState] current=${EngineState.connectionStartedAt() == epoch} diagnostic_only=true")
                } catch (e: Exception) {
                    notice = "Test failed: ${e.javaClass.simpleName}"
                    DiagnosticLog.event("MANUAL_OBD_ERROR", "target=${target.name} error=${e.javaClass.simpleName}")
                } finally {
                    if (entered) TorqueRecoveryGate.leave()
                    synchronized(this@ManualObdProbe) {
                        admission.finish(SystemClock.elapsedRealtime(), sent, elapsed)
                        active = null
                    }
                }
            }
        } catch (e: Exception) {
            admission.finish(SystemClock.elapsedRealtime(), false, 0L)
            active = null
            block(target, "Couldn't start test: ${e.javaClass.simpleName}")
        }
    }

    /** Render existing status only. This method does not communicate with Torque. */
    fun display(epoch: Long): String {
        val result = latest
        val current = active
        val wait = admission.waitMs(SystemClock.elapsedRealtime())
        val status = when {
            current != null -> "Reading ${current.label} (${current.header}/${current.command})…"
            wait > 0L -> "Cooldown: ${(wait + 999L) / 1000L}s"
            else -> "Parked only · select a test to read once"
        }
        return buildString {
            append(status)
            notice?.let { append("\n"); append(it) }
            if (result != null) {
                append("\nLast: "); append(result.target.label)
                append(" "); append(result.target.header); append("/"); append(result.target.command)
                append(" · "); append(result.decoded.status)
                append(" · "); append(result.elapsed); append(" ms")
                if (result.epoch != epoch) append(" (previous connection)")
                else { append(" · "); append(((SystemClock.elapsedRealtime() - result.finished).coerceAtLeast(0L)) / 1000L); append("s ago") }
                append("\nRaw: "); append(result.raw.take(240))
                val value = result.decoded.value
                if (value != null) {
                    append("\nValue: "); append(String.format(Locale.US, "0x%02X (%d)", value, value))
                    if (!result.decoded.headerVerified) append(" · header not shown")
                    if (result.target == ManualObdProbePolicy.Target.OIL_CONTROL)
                        append(String.format(Locale.US, " · %.1f psi", value * 0.580151))
                }
                append("\n"); append(result.startState); append(" → "); append(result.endState)
            }
        }
    }
}
