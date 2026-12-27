package com.aatorque.stats

/** A new instance per connection. Existing GM sensors share the automatic route;
 * gear may use its specifically identified transmission route on the same worker. */
internal class GmAcquisition(catalog: EscaladeCandidates) {
    private val sensors = catalog.entries.filter { it.origin == "Torque" && it.route == null }
    private val confirmed = mutableMapOf<String,String>()
    // The published 10-speed Escalade vector decodes 0x0D as tenth gear.
    // Use the existing saved gauge/APL identity; never interpret unknown bytes
    // as forward gears or clamp an out-of-range value into a valid gear.
    private val gear = catalog.entries.singleOrNull {
        it.signal == "transmission.gear" && it.route == com.aatorque.stats.obd.GmRoute.TRANSMISSION &&
            it.request == "221B30"
    }?.copy(min=0.0,max=10.0)
    private var gearDirect = false
    private var gearRetryAt = 0L
    fun gearEligible(demand: Set<String>, now: Long) =
        gear != null && "transmission.gear" in demand && now >= gearRetryAt

    val gearPeriodMs get() = if (gearDirect) 1000L else 500L

    /** Try the existing functional route first. If absent, try the documented
     * TCM route in the next slow slot, not both requests in the same frame. */
    fun pollGear(now: Long, directAllowed: Boolean,
                 exchange: (String) -> String,
                 routed: (com.aatorque.stats.obd.GmRoute,String) -> String,
                 log: (String,String) -> Unit): Double? {
        val candidate = gear ?: return null
        val direct = gearDirect && directAllowed
        val raw = if (direct) routed(requireNotNull(candidate.route),candidate.request)
            else exchange(candidate.request)
        val sample = if (direct) candidate.sample(raw)
            else candidate.copy(route=null).autoReading(raw)?.takeIf { it.first.endsWith("18") }?.second
        if (sample == null) {
            if (!direct && directAllowed) gearDirect = true
            else gearRetryAt = now + 10000L
        } else gearRetryAt = 0L
        log(candidate.request,"gear route=${if (direct) "TCM" else "Auto"} value=${sample ?: "Unavailable"} raw=${raw.take(128).replace('\r',' ').replace('\n',' ')}")
        return sample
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
            val sample = sensor.autoReading(exchange(sensor.request))
            val ecu = sample?.first
            val expected = if (id == "transmission.temperature") "18" else "11"
            if (sample == null || !sample.first.endsWith(expected) ||
                (known != null && known != ecu)) {
                report(sensor.request,null)
                pending.remove(id)
                confirmed.remove(id)
                retry[id] = now + 10000L
                log(sensor.request,"Rejected $id ECU=$ecu")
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
