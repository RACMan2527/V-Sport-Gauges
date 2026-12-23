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
            val values = TorquePidSource.readValues(ts, ids)
            val elapsed = (System.nanoTime()-start)/1_000_000.0
            health.response(session,ids,values.size == ids.size,SystemClock.elapsedRealtime())
            monitor.read(SystemClock.elapsedRealtime(),session,owner,if (values.size == ids.size) ids.size else 0,elapsed)
            for (i in ids.indices) {
                val v = values.getOrNull(i)
                if (values.size != ids.size || v == null || !v.isFinite() ||
                    kotlin.math.abs(v) >= Float.MAX_VALUE.toDouble()) validated(ids[i],0L,false,owner)
            }
            return values
        } catch (e: Exception) {
            health.response(session,ids,false,SystemClock.elapsedRealtime())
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
    /** A source update between the before/value/after transactions is neither
     * an accepted observation nor a PID fault. The IPC response is still recorded. */
    fun discardValidation(pid: String, owner: String) {
        val map = pending.get()!!
        if (map[pid]?.owner == owner) map.remove(pid)
    }

    fun fresh(pid: String, token: Long, qualified: Boolean, owner: String) {
        validated(pid,token,qualified,owner)
        monitor.observe(SystemClock.elapsedRealtime(),System.currentTimeMillis(),pid,token,qualified,owner)
    }
    private var lastDelivery = PollingPerformanceMonitor.Mode.HIDDEN
    private var lastPolling = PollingPerformanceMonitor.Mode.HIDDEN
    @Synchronized fun updateHealth(now: Long, gauges: Set<String>): NormalizedPidMonitor.Snapshot {
        val s = health.snapshot(now,gauges)
        if (s.mode != lastDelivery) {
            val responsible = s.rows.filter { it.alertTracked && !it.validCacheHeld && (it.faultForMs >= 2000L || (it.efficiency ?: 100.0) < NormalizedPidMonitor.DELIVERY_NORMAL_PERCENT + NormalizedPidMonitor.DELIVERY_RECOVERY_HYSTERESIS) }
                .sortedBy { it.efficiency ?: 100.0 }.joinToString(";") {
                    "${it.id}:eff=${it.efficiency},ref=${it.referenceMs},freshMs=${it.freshMs},badForMs=${it.badForMs},expiredForMs=${it.expiredForMs},responseAgeMs=${it.responseAgeMs},faultForMs=${it.faultForMs}"
                }
            DiagnosticLog.event("PID_ALERT_TRANSITION","indicator=delivery old=$lastDelivery new=${s.mode} reason=${s.deliveryReason} durationMs=${s.deliveryDurationMs} efficiency=${s.efficiency} alertEfficiency=${s.deliveryAlertEfficiency} heldCaches=${s.heldCaches} responsible=$responsible")
            lastDelivery = s.mode
        }
        if (s.pollingMode != lastPolling) {
            val responsible = s.rows.filter { it.gauge && it.delayMs != null && it.actualMs != null && PollingPerformanceMonitor.efficiency(it.delayMs,it.actualMs) < 98.0 }
                .joinToString(";") { "${it.id}:configured=${it.delayMs},budget=${it.delayMs?.let { delay -> PollingPerformanceMonitor.targetMs(delay) }},actual=${it.actualMs}" }
            DiagnosticLog.event("PID_ALERT_TRANSITION","indicator=polling old=$lastPolling new=${s.pollingMode} reason=${s.pollingReason} durationMs=${s.pollingDurationMs} efficiency=${s.pollingEfficiency} responsible=$responsible")
            lastPolling = s.pollingMode
        }
        return s
    }
    fun reportHealth(now: Long) {
        val s = updateHealth(now,TorqueRefresher.activePhysicalPids())
        DiagnosticLog.event("PID_NORMALIZED_HEALTH","active=${s.active} readsPerSec=${s.readsPerSec} intervalScored=${s.intervalScored}/${s.periodic-s.heldCaches} heldCaches=${s.heldCaches} qualityScored=${s.qualityScored}/${s.rows.size} efficiency=${s.efficiency} alertEfficiency=${s.deliveryAlertEfficiency} fresh=${s.fresh} cached=${s.cached} bad=${s.bad} fastest=${s.fastest?.id} mode=${s.mode} pollingEfficiency=${s.pollingEfficiency} pollingMode=${s.pollingMode} deliveryReason=${s.deliveryReason} pollingReason=${s.pollingReason}")
        for (p in s.rows) DiagnosticLog.event("PID_NORMALIZED_DETAIL","pid=${p.id} attempts=${p.attempts} referenceMs=${p.referenceMs} freshMs=${p.freshMs} actualMs=${p.actualMs} delayMs=${p.delayMs} efficiency=${p.efficiency} fresh=${p.fresh} cached=${p.cached} bad=${p.bad} gauge=${p.gauge} periodic=${p.periodic} badForMs=${p.badForMs} expiredForMs=${p.expiredForMs} responding=${p.responding} responseAgeMs=${p.responseAgeMs} validCacheHeld=${p.validCacheHeld} alertTracked=${p.alertTracked} faultForMs=${p.faultForMs}")
    }
}
