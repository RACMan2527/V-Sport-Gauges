package com.aatorque.stats

import android.os.SystemClock
import com.aatorque.stats.TelemetrySource

/** Counts actual value IPCs only. Health derives exclusively from manager evidence. */
internal object AcquisitionDiagnostics {
    val monitor = AcquisitionThroughput()
    fun read(ts: TelemetrySource, ids: Array<String>, owner: String): DoubleArray {
        val session = monitor.session()
        val data = PidDataManager.process.data
        val dataSession = data.activeSession()
        val start = System.nanoTime()
        var responses = 0
        try {
            val values = PidSource.readValues(ts, ids)
            if (values.size == ids.size) responses = ids.size
            return values
        } finally {
            val elapsed = (System.nanoTime()-start)/1_000_000.0
            monitor.read(SystemClock.elapsedRealtime(), session, owner, responses, elapsed)
            data.recordTransport(dataSession, ids, responses == ids.size, elapsed)
        }
    }
    fun reportHealth(now: Long) {
        val s = PidDataManager.process.health.latest()
        val history = SessionDeliveryHistory.process.snapshot()
        DiagnosticLog.event("PID_SESSION_SUMMARY", "faults=${history.faults} recovered=${history.recovered} recoveryAttempts=${history.recoveryAttempts} open=${history.open} invalidReplies=${history.invalid} missingReplies=${history.missing} invalidIncidents=${history.invalidIncidents} missingIncidents=${history.missingIncidents}")
        DiagnosticLog.event("PID_HEALTH_SUMMARY", "active=${s.active} responding=${s.responding} faults=${s.faults} waiting=${s.count(PidHealthEvidence.Status.WAITING)} running=${s.running} mode=${s.mode}")
        for (p in s.rows) DiagnosticLog.event("PID_HEALTH_DETAIL", "pid=${p.id} status=${p.status} sourceToken=${p.sourceToken} responseAgeMs=${p.responseAgeMs} sourceAgeMs=${p.sourceAgeMs} heldMs=${p.heldMs} reason=${p.reason} owners=${p.owners.joinToString(";")} alertTracked=${p.alertTracked} faultForMs=${p.faultForMs}")
    }
}
