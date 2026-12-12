package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService

/** Passive instrumentation of existing value IPCs and independently validated
 * source tokens. No additional Torque calls, no acquisition scheduling changes. */
internal object AcquisitionDiagnostics {
    val monitor = AcquisitionThroughput()
    fun read(ts: ITorqueService, ids: Array<String>, owner: String): DoubleArray {
        val session = monitor.session()
        val start = System.nanoTime()
        val values = ts.getPIDValuesAsDouble(ids)
        val elapsed = (System.nanoTime() - start) / 1_000_000.0
        monitor.read(SystemClock.elapsedRealtime(), session, owner,
            if (values.size == ids.size) ids.size else 0, elapsed)
        return values
    }
    fun fresh(pid: String, token: Long, qualified: Boolean, owner: String) {
        monitor.observe(SystemClock.elapsedRealtime(), System.currentTimeMillis(), pid, token, qualified, owner)
    }
}
