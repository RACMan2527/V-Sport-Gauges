package com.aatorque.stats

import org.prowl.torque.remote.ITorqueService

/** Only the two explicitly imported Torque definitions. Never send a raw command. */
internal class IgnitionDiagnostics {
    data class Reading(val epoch: Long = 0, val mode: String = "—", val input: String = "—",
                       val at: Long = 0)
    private var epoch = 0L
    private var ids = emptyList<String>()
    private var last = Reading()
    private var scanned = false

    // Called in the existing diagnostics IO job inside TorqueRecoveryGate.
    @Synchronized fun sample(api: ITorqueService): Reading {
        val session = EngineState.connectionStartedAt()
        if (session <= 0 || !api.isConnectedToECU) return Reading()
        if (epoch != session) {
            epoch = session
            scanned = false
            ids = emptyList()
            last = Reading()
        }
        if (!scanned) {
            scanned = true
            val candidates = TorquePidSource.availablePidIds(api).orEmpty().filter {
                it.substringBefore(',').lowercase() in names
            }.distinct()
            if (candidates.isNotEmpty()) {
                val metadata = TorquePidSource.readMetadata(api, candidates.toTypedArray())
                ids = candidates.filterIndexed { i, id ->
                    metadata.getOrNull(i)?.substringBefore(',')?.trim()?.trim('"') ==
                        names[id.substringBefore(',').lowercase()]
                }
            }
            DiagnosticLog.event("GM_IGNITION_CATALOG", "epoch=$epoch matched=$ids")
        }
        if (ids.isEmpty()) return Reading()
        val r = PidDataManager.process.readAssociated(api, ids.toTypedArray(), "ignitionDiagnostics")
        if (epoch != EngineState.connectionStartedAt() || TorqueRecoveryGate.paused) return Reading()
        val wall = System.currentTimeMillis()
        fun field(code: String): String {
            val id = ids.singleOrNull { it.substringBefore(',').equals(code, true) } ?: return "—"
            val i = ids.indexOf(id)
            return decode(r.values.getOrNull(i), r.before.getOrNull(i), r.after.getOrNull(i), epoch, wall)
        }
        val result = Reading(epoch, field("22207e"), field("2220d0"), android.os.SystemClock.elapsedRealtime())
        if (last.epoch != epoch || result.mode != last.mode || result.input != last.input ||
            result.at - last.at >= 15000L) {
            DiagnosticLog.event("GM_IGNITION_SAMPLE", "epoch=$epoch mode=${result.mode} input=${result.input} ids=$ids timestamps=${r.after.contentToString()} engine=${EngineState.state()}")
            last = result
        }
        return result
    }

    companion object {
        private val names = mapOf("22207e" to "VS Ignition Power Mode", "2220d0" to "VS Ignition Input")
        @Volatile var appliedEpoch = 0L
        fun decode(value: Double?, before: Long?, after: Long?, epoch: Long, wall: Long): String {
            if (value == null || !value.isFinite() || value !in 0.0..255.0 || value % 1.0 != 0.0 ||
                before == null || before != after || before <= 0 || before < epoch ||
                wall - before !in 0L..3000L) return "—"
            return value.toInt().toString()
        }
    }
}
