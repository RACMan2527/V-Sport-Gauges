package com.aatorque.stats

/** A new instance per connection. Dedicated routes are qualified independently of the existing automatic sensors. */
internal class GmAcquisition(catalog: EscaladeCandidates, private val allowTcm: Boolean = false,
    private val allowFuelRoute: Boolean = true) {
    private val sourceCatalog = catalog
    fun benchmarkPackets() = GmPacketProbe.available(sourceCatalog, allowFuelRoute)
    fun isolatedReader() = GmAcquisition(sourceCatalog,allowTcm,allowFuelRoute)
    private val tcm = catalog.entries.singleOrNull { it.origin == "ESC_TFT" &&
        it.route == com.aatorque.stats.obd.GmRoute.TRANSMISSION && it.request == "221940" }
    private val frameSeparator = Regex(" (?=(?:18DAF1|142AF1)[0-9A-F]{2}04)", RegexOption.IGNORE_CASE)
    private var misses = 0
    private var routed = false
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
    fun commandFor(id: String): String? = when (id) {
        NativeTrip.rateId -> fuel?.request
        "fuel.mass_rate" -> mass?.request
        "transmission.gear" -> gear?.request
        else -> sensors.firstOrNull { it.signal == id }?.request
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

    // The published 2022 Escalade fuel-rate vectors use the dedicated ECM
    // route. Try automatic addressing first to avoid unnecessary header churn.
    private val fuel = catalog.entries.singleOrNull { it.origin == "ESC_FUEL_RATE_DA11" &&
        it.route == com.aatorque.stats.obd.GmRoute.ENGINE && it.request == NativeFuelRate.GM_REQUEST }
    private val mass = catalog.entries.singleOrNull { it.signal == "fuel.mass_rate" &&
        it.route == com.aatorque.stats.obd.GmRoute.ENGINE && it.request == "22009D" &&
        it.width == 4 && it.unit == "g/s" }
    private var useMassRoute = false
    private var lastMassTrace: String? = null
    private var useFuelRoute = false
    private var lastFuelTrace: String? = null
    class FuelRouteRestoreException(cause: Throwable) :
        java.io.IOException("GM fuel route restore failed", cause)

    val fuelPeriodMs get() = if (useFuelRoute && allowFuelRoute) 750L else 0L

    fun pollFuel(clock: () -> Long, exchange: (String) -> String,
                 log: (String,String) -> Unit): NativeFuelRate.Sample? {
        val candidate = fuel ?: return null
        val routed = useFuelRoute && allowFuelRoute
        val reading = readEcm(candidate,routed,clock,exchange,log)
        val result = NativeFuelRate.direct(reading.value,reading.at,NativeFuelRate.Source.DIRECT_22005E)
        if (result == null) useFuelRoute = !routed && allowFuelRoute
        val state = "${if (routed) "GM ECM" else "Auto"}:${result != null}"
        if (lastFuelTrace != state) {
            log(candidate.request,"fuel route=$state value=${result?.litersPerHour ?: "Unavailable"} raw=${reading.raw}")
            lastFuelTrace = state
        }
        return result
    }

    // Separate routing state and units. Mass flow must never enter trip accounting.
    fun pollMass(clock: () -> Long, exchange: (String) -> String,
                 log: (String,String) -> Unit): NativeSchedule.Sample? {
        val candidate = mass ?: return null
        val routed = useMassRoute && allowFuelRoute
        val reading = readEcm(candidate,routed,clock,exchange,log)
        val value = reading.value?.takeIf { it < candidate.max }
        if (value == null) useMassRoute = !routed && allowFuelRoute
        val state = "${if (routed) "GM ECM" else "Auto"}:${value != null}"
        if (lastMassTrace != state) {
            log(candidate.request,"fuel.mass_rate route=$state g/s=${value ?: "Unavailable"} raw=${reading.raw}")
            lastMassTrace = state
        }
        return if (value != null && reading.at != null) NativeSchedule.Sample(value,reading.at) else null
    }

    private data class EcmReading(val value: Double?, val at: Long?, val raw: String)
    private fun readEcm(candidate: EscaladeCandidates.Candidate, routed: Boolean,
                        clock: () -> Long, exchange: (String) -> String,
                        log: (String,String) -> Unit): EcmReading {
        var sampledAt: Long? = null
        var raw = ""
        fun request(cmd: String): String = exchange(cmd).also {
            if (cmd == candidate.request) { sampledAt = clock(); raw = it }
        }
        val decoded = try {
            if (routed) {
                candidate.sample(requireNotNull(candidate.route).read(7,candidate.request,::request))
            } else {
                candidate.copy(route=null).autoReading(request(candidate.request))
                    ?.takeIf { it.first in setOf("18DAF111","142AF111") }?.second
            }
        } catch (e: com.aatorque.stats.obd.GmRoute.RestoreException) {
            throw FuelRouteRestoreException(e)
        } catch (e: java.io.IOException) {
            if (!routed) throw e
            log(candidate.request,"fuel route setup/read failed: ${e.message}")
            null
        }
        return EcmReading(decoded,sampledAt,raw.take(128).replace('\r',' ').replace('\n',' '))
    }

    private val pending = mutableMapOf<String,String>()
    private val retry = mutableMapOf<String,Long>()

    /** A calibrated pressure slot already has its own retry cadence. Keep
     * normal responder qualification and validation on every attempt. */
    fun calibratedPressure(demand:Set<String>,now:Long,exchange:(String)->String,
                           log:(String,String)->Unit):Double? {
        val id="engine.oil_pressure"
        retry.remove(id)
        return poll(demand+id,now,exchange,log,only=id)[id]
    }

    fun eligible(demand: Set<String>, now: Long): List<String> {
        pending.keys.retainAll(demand)
        return sensors.map { it.signal }.filter {
            it in demand && now >= (retry[it] ?: 0L)
        }
    }

    fun poll(demand: Set<String>, now: Long,
             exchange: (String) -> String, log: (String,String) -> Unit,
             only: String? = null,
             report: (String,Double?) -> Unit = { _,_ -> }): Map<String,Double> {
        val values = mutableMapOf<String,Double>()
        pending.keys.retainAll(demand)
        var tried = false
        for (sensor in sensors) {
            val id = sensor.signal
            if (only != null && only != id) continue
            if (id !in demand || now < (retry[id] ?: 0L)) continue
            val known = confirmed[id]
            if (known == null) {
                if (tried) continue
                tried = true
            }
            val trans = id == "transmission.temperature"
            val route = tcm?.route?.takeIf { trans && allowTcm &&
                (routed || (known == null && misses >= 2)) }
            val raw = if (route == null) exchange(sensor.request) else try {
                route.read(7,sensor.request,exchange)
            } catch (e: com.aatorque.stats.obd.GmRoute.RestoreException) { throw e }
            catch (_: java.io.IOException) { "TIMEOUT" }
            // The ECM can also reply to 221940. Only the TCM's Auto reply
            // belongs to this gauge. Keep the decoder's duplicate/conflict checks.
            val addressed = if (trans && route == null && sensor.request == "221940") {
                raw.replace(frameSeparator, "\n")
                    .lineSequence().filter {
                        val id = it.replace(" ","").trim().uppercase().take(8)
                        id == "18DAF118" || id == "142AF118"
                    }.joinToString("\n")
            } else raw
            val sample = if (route == null) sensor.autoReading(addressed) else {
                route.data(sensor.request,raw,1)?.singleOrNull()?.takeIf { it != 255 }
                    ?.let { tcm?.sample(raw) }?.let { route.reply to it }
            }
            val ecu = sample?.first
            val expected = if (id == "transmission.temperature") "18" else "11"
            if (sample == null || !sample.first.endsWith(expected) ||
                (known != null && known != ecu)) {
                if (trans) misses++
                report(sensor.request,null)
                pending.remove(id)
                if (known == null || (sample != null && ecu != known)) {
                    confirmed.remove(id)
                    retry[id] = now + if (trans && allowTcm && route == null) 1000L else 10000L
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
                if (trans) { routed = route != null; misses = 0 }
                confirmed[id] = sample.first
                pending.remove(id)
                log(sensor.request,"Confirmed $id ECU=$ecu value=${sample.second} ${sensor.unit}")
            }
            values[id] = sample.second
        }
        return values
    }
}
