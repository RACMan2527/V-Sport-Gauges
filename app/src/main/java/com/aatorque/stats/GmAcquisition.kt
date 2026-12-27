package com.aatorque.stats

/** A new instance per connection. All live GM reads share the automatic route. */
internal class GmAcquisition(catalog: EscaladeCandidates) {
    private val sensors = catalog.entries.filter {
        it.origin == "Torque" && it.route == null && it.signal != "transmission.gear"
    }
    private val confirmed = mutableMapOf<String,String>()
    // Owner's actual Torque PID: 22199A, automatic header, A, 0..10.
    // The alternate published 221B30 remains research-only.
    private val gear = catalog.entries.singleOrNull {
        it.origin == "Torque" && it.signal == "transmission.gear" &&
            it.route == null && it.request == "22199A"
    }
    private var gearRetryAt = 0L
    private var gearResponder: String? = null
    fun gearEligible(demand: Set<String>, now: Long) =
        gear != null && "transmission.gear" in demand && now >= gearRetryAt

    /** Read only on demand, including while moving. Never change the adapter header. */
    fun pollGear(now: Long, exchange: (String) -> String,
                 log: (String,String) -> Unit): Double? {
        val candidate = gear ?: return null
        val raw = exchange(candidate.request)
        val reading = candidate.autoReading(raw)?.takeIf {
            it.first.takeLast(2) in setOf("10","11","18") &&
                (gearResponder == null || gearResponder == it.first)
        }
        if (reading == null) {
            gearRetryAt = now + 10000L
            gearResponder = null
        } else {
            gearRetryAt = 0L
            gearResponder = reading.first
        }
        log(candidate.request,"gear route=Auto value=${reading?.second ?: "Unavailable"} raw=${raw.take(128).replace('\r',' ').replace('\n',' ')}")
        return reading?.second
    }

    private val pending = mutableMapOf<String,String>()
    private val retry = mutableMapOf<String,Long>()

    fun eligible(demand: Set<String>, stationary: Boolean, now: Long): List<String> {
        if (!stationary) pending.clear()
        pending.keys.retainAll(demand)
        return sensors.map { it.signal }.filter {
            it in demand && now >= (retry[it] ?: 0L) && (stationary || it in confirmed)
        }
    }

    fun poll(demand: Set<String>, stationary: Boolean, now: Long,
             exchange: (String) -> String, log: (String,String) -> Unit,
             only: String? = null,
             report: (String,Double?) -> Unit = { _,_ -> }): Map<String,Double> {
        val values = mutableMapOf<String,Double>()
        if (!stationary) pending.clear()
        pending.keys.retainAll(demand)
        var tried = false
        for (sensor in sensors) {
            val id = sensor.signal
            if (only != null && only != id) continue
            if (id !in demand || now < (retry[id] ?: 0L)) continue
            val known = confirmed[id]
            if (known == null) {
                if (!stationary || tried) continue
                tried = true
            }
            val raw = exchange(sensor.request)
            val sample = sensor.autoReading(raw)
            val ecu = sample?.first
            val expected = if (id == "transmission.temperature") "18" else "11"
            if (sample == null || !sample.first.endsWith(expected) ||
                (known != null && known != ecu)) {
                report(sensor.request,null)
                pending.remove(id)
                if (known == null || (sample != null && ecu != known)) {
                    confirmed.remove(id)
                    retry[id] = now + 10000L
                } else retry[id] = now + 100L
                log(sensor.request,"Rejected $id ECU=$ecu raw=${raw.take(128).replace('\r',' ').replace('\n',' ')}")
                continue
            }
            report(sensor.request,sample.second)
            if (known == null) {
                if (pending.put(id,sample.first) != sample.first) {
                    log(sensor.request,"Checking $id ECU=$ecu")
                    continue
                }
                confirmed[id] = sample.first
                pending.remove(id)
                log(sensor.request,"Confirmed $id ECU=$ecu value=${sample.second} ${sensor.unit}")
            }
            values[id] = sample.second
        }
        return values
    }
}
