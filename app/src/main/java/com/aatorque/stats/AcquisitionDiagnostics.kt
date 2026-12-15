package com.aatorque.stats

import android.os.SystemClock
import org.prowl.torque.remote.ITorqueService

/** Passive instrumentation. Existing acquisition and validation retain ownership
 * of the data; diagnostics never requests a PID or changes a schedule. */
internal object AcquisitionDiagnostics {
    val monitor = AcquisitionThroughput()
    val health = NormalizedPidMonitor()
    private data class Pending(val session: Long, val owner: String)
    private val pending = ThreadLocal.withInitial { HashMap<String,Pending>() }
    fun read(ts: ITorqueService, ids: Array<String>, owner: String): DoubleArray {
        val session = monitor.session()
        val requests = pending.get()!!
        // An uncompleted validation may have been cancelled by lifecycle change.
        // Do not invent an invalid sample for that case.
        requests.clear()
        health.request(session,ids,owner,SystemClock.elapsedRealtime())
        ids.forEach { requests[it] = Pending(session,owner) }
        val start = System.nanoTime()
        try {
            val values = ts.getPIDValuesAsDouble(ids)
            val elapsed = (System.nanoTime()-start)/1_000_000.0
            monitor.read(SystemClock.elapsedRealtime(),session,owner,if (values.size == ids.size) ids.size else 0,elapsed)
            for (i in ids.indices) {
                val v = values.getOrNull(i)
                if (values.size != ids.size || v == null || !v.isFinite() ||
                    kotlin.math.abs(v) >= Float.MAX_VALUE.toDouble()) validated(ids[i],0L,false,owner)
            }
            return values
        } catch (e: Exception) {
            ids.forEach { validated(it,0L,false,owner) }
            throw e
        }
    }
    fun validated(pid: String, token: Long, qualified: Boolean, owner: String,
                  maxAge: Long = PidValidator.freshnessLimitMs(pid)) {
        val map = pending.get()!!
        val p = map[pid] ?: return
        if (p.owner != owner) return
        map.remove(pid)
        health.observe(p.session,pid,token,qualified,SystemClock.elapsedRealtime(),System.currentTimeMillis(),maxAge)
    }
    fun fresh(pid: String, token: Long, qualified: Boolean, owner: String) {
        validated(pid,token,qualified,owner)
        monitor.observe(SystemClock.elapsedRealtime(),System.currentTimeMillis(),pid,token,qualified,owner)
    }
    fun reportHealth(now: Long) {
        val s = health.snapshot(now,TorqueRefresher.activePhysicalPids())
        DiagnosticLog.event("PID_NORMALIZED_HEALTH","active=${s.active} readsPerSec=${s.readsPerSec} intervalScored=${s.intervalScored}/${s.periodic} qualityScored=${s.qualityScored}/${s.rows.size} efficiency=${s.efficiency} fresh=${s.fresh} cached=${s.cached} bad=${s.bad} fastest=${s.fastest?.id} mode=${s.mode}")
        for (p in s.rows) DiagnosticLog.event("PID_NORMALIZED_DETAIL","pid=${p.id} attempts=${p.attempts} referenceMs=${p.referenceMs} freshMs=${p.freshMs} actualMs=${p.actualMs} delayMs=${p.delayMs} efficiency=${p.efficiency} fresh=${p.fresh} cached=${p.cached} bad=${p.bad} gauge=${p.gauge} periodic=${p.periodic} badForMs=${p.badForMs}")
    }
}
