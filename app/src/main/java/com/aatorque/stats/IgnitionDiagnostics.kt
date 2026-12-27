package com.aatorque.stats

import org.prowl.torque.remote.ITorqueService
import android.os.SystemClock

/** Observe only named Torque imports. No direct OBD or adapter commands. */
internal class IgnitionDiagnostics {
    data class Reading(val epoch: Long = 0, val mode: String = "—", val input: String = "—",
                       val at: Long = 0, val rows: List<String> = emptyList())
    private var epoch = 0L
    private var scanAt = 0L
    private var matched = emptyMap<Int,String>()
    private var reasons = emptyList<String>()
    private var lastLog = 0L
    private var lastValues = emptyList<String>()

    private fun sample(api: ITorqueService, session: Long): Reading {
        val now = SystemClock.elapsedRealtime()
        if (session != epoch || now >= scanAt || rescan.getAndSet(false)) {
            val candidates = TorquePidSource.availablePidIds(api).orEmpty().filter {
                it.substringBefore(',').lowercase().removePrefix("0x") in codes
            }.distinct()
            val metadata = if (candidates.isEmpty()) emptyArray<String>()
                else TorquePidSource.readMetadata(api, candidates.toTypedArray())
            val matches = mutableMapOf<Int,String>()
            reasons = names.indices.map { slot ->
                val possible = candidates.indices.filter { i ->
                    candidates[i].substringBefore(',').lowercase().removePrefix("0x") == codes[slot % 2]
                }
                val ids = possible.filter { i -> matchesName(slot, metadata.getOrNull(i)) }
                when {
                    possible.isEmpty() -> "PID absent"
                    ids.isEmpty() -> "Name missing"
                    ids.size > 1 -> "Duplicate"
                    else -> { matches[slot] = candidates[ids.single()]; "No fresh data" }
                }
            }
            if (epoch != session) lastValues = emptyList()
            epoch = session
            matched = matches
            scanAt = now + if (matches.isEmpty()) 60000L else 300000L
            DiagnosticLog.event("GM_IGNITION_CATALOG", "epoch=$epoch candidates=$candidates names=${metadata.map { it?.substringBefore(',') }} matched=$matches status=$reasons")
        }
        val slots = matched.keys.toList()
        val r = if (slots.isEmpty()) null else PidDataManager.process.readAssociated(
            api, matched.values.toTypedArray(), "ignitionDiagnostics")
        val wall = System.currentTimeMillis()
        val values = names.indices.map { slot ->
            val i = slots.indexOf(slot)
            if (i < 0 || r == null) "—" else decode(r.values.getOrNull(i),
                r.before.getOrNull(i), r.after.getOrNull(i), epoch, wall)
        }
        val rows = names.indices.map { slot ->
            val t = r?.after?.getOrNull(slots.indexOf(slot)) ?: 0L
            val stamp = if (t >= epoch && t <= wall) android.text.format.DateFormat.format("HH:mm:ss", t).toString() else "—"
            "${values[slot].takeUnless { it == "—" } ?: reasons[slot]}   ·   $stamp"
        }
        if (values != lastValues || (r != null && now - lastLog >= 15000L)) {
            DiagnosticLog.event("GM_IGNITION_SAMPLE", "epoch=$epoch slots=$slots values=$values tokens=${r?.after?.contentToString()} engine=${EngineState.state()}")
            lastValues = values
            lastLog = now
        }
        fun preferred(i: Int) = values[i].takeUnless { it == "—" } ?: values[i+2]
        return Reading(epoch, preferred(0), preferred(1), now, rows)
    }

    companion object {
        private val names = listOf("VS Ignition Power Mode", "VS Ignition Input",
            "VS Auto Power Mode", "VS Auto Ignition Input")
        private val codes = listOf("22207e", "2220d0")
        fun matchesName(slot: Int, csv: String?) = csv?.substringBefore(',')?.trim()?.trim('"')
            ?.equals(names[slot], ignoreCase = true) == true
        private val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val busy = java.util.concurrent.atomic.AtomicBoolean()
        private val reader = IgnitionDiagnostics()
        val rescan = java.util.concurrent.atomic.AtomicBoolean()
        @Volatile var latest = Reading()
            private set
        @Volatile var appliedEpoch = 0L
        fun tick(api: ITorqueService?) {
            val session = EngineState.connectionStartedAt()
            if (api == null || session <= 0L) { latest = Reading(); return }
            if (!busy.compareAndSet(false,true)) return
            worker.execute {
                try {
                    if (!TorqueRecoveryGate.enter()) return@execute
                    try {
                        if (session != EngineState.connectionStartedAt() || TorqueRecoveryGate.paused) return@execute
                        val result = reader.sample(api, session)
                        if (session == EngineState.connectionStartedAt() && !TorqueRecoveryGate.paused) latest = result
                    } finally { TorqueRecoveryGate.leave() }
                } catch (e: Exception) {
                    DiagnosticLog.event("GM_IGNITION_ERROR", e.javaClass.simpleName)
                } finally { busy.set(false) }
            }
        }
        fun decode(value: Double?, before: Long?, after: Long?, epoch: Long, wall: Long): String {
            if (value == null || !value.isFinite() || value !in 0.0..255.0 || value % 1.0 != 0.0 ||
                before == null || before != after || before <= 0 || before < epoch ||
                wall - before !in 0L..3000L) return "—"
            return value.toInt().toString()
        }
    }
}
