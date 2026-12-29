package com.aatorque.stats

/** One immutable plan for the union of current foreground and background slots.
 * The persisted IDs remain the authoritative Torque and history keys.
 */
internal class DashboardAssociations(
    catalog: UniversalPidCatalog,
    selections: Set<String>,
    learned: Map<String,String> = emptyMap(),
    trackTrip: Boolean = false
) {
    enum class State { STANDARD, CALCULATED, TRIP, LOCAL, TORQUE_ONLY, UNVERIFIED, UNKNOWN }
    data class Binding(
        val saved: String, val signal: UniversalPidCatalog.Signal?, val state: State,
        val request: NativeObd.Pid? = null
    ) {
        val available get() = state == State.STANDARD || state == State.CALCULATED
        fun sampledAt(frame: ObdFrame): Long? {
            val id = signal?.id ?: return null
            frame.sampledAt[id]?.let { return it }
            if (id == NativeTrip.rateId && frame.fuelRate != null) return frame.fuelRate.calculatedAt
            return if (id in frame.enhanced) frame.sampledAt[id]
                else request?.let { frame.sampledAt[it.command] }
        }

        fun read(frame: ObdFrame): Double? {
            if (signal == null) return null
            if (signal.id == NativeTrip.rateId) frame.fuelRate?.let { return it.litersPerHour }
            if (state == State.TRIP) return frame.trip[signal.id]?.takeIf { it.isFinite() }
            if (signal.id in gmIds) {
                frame.enhanced[signal.id]?.takeIf { it.isFinite() }?.let { return it }
            }
            if (!available) return null
            val value = when (request) {
                NativeObd.Pid.RPM -> frame.rpm
                NativeObd.Pid.SPEED -> frame.kph
                NativeObd.Pid.LOAD -> frame.load
                NativeObd.Pid.RUNTIME -> frame.seconds
                null -> frame.extra[signal.id] ?: when (signal.id) {
                    "engine.crank_horsepower" -> frame.hp
                    "engine.crank_torque" -> frame.torque
                    else -> null
                }
                else -> frame.extra[request.command]
            } ?: return null
            return value.takeIf { it.isFinite() && it >= (signal.min ?: -Double.MAX_VALUE) &&
                it <= (signal.max ?: Double.MAX_VALUE) }
        }
    }

    val bindings = selections.associateWith { saved ->
        val normalized = saved.trim().lowercase().removePrefix("torque_")
        val s = catalog.resolve(saved) ?: installedGmAliases[normalized]?.let { catalog.resolve(it) }
            ?: learned[normalized]?.let { catalog.resolve(it) }
        val request = s?.let { NativeObd.Pid.from(it) }
        val state = when (s?.kind) {
            UniversalPidCatalog.Kind.STANDARD -> if (request != null && request != NativeObd.Pid.SUPPORTED &&
                request.bytes == s.bytes) State.STANDARD else State.UNKNOWN
            UniversalPidCatalog.Kind.CALCULATED -> if (catalog.ordered(listOf(s.id)).all {
                it.calculation != null || NativeObd.Pid.from(it) != null
            }) State.CALCULATED else State.UNKNOWN
            UniversalPidCatalog.Kind.UNVERIFIED -> State.UNVERIFIED
            UniversalPidCatalog.Kind.TORQUE -> if (s.id in NativeTrip.outputs) State.TRIP else State.TORQUE_ONLY
            UniversalPidCatalog.Kind.LOCAL -> State.LOCAL
            null -> State.UNKNOWN
        }
        Binding(saved,s,state,request)
    }
    private val locals = bindings.values.mapNotNull { it.signal?.alias }.toSet()
    val needsAfr = VirtualPid.PREFIX + VirtualPid.AFR in locals
    val needsBoost = VirtualPid.PREFIX + VirtualPid.BOOST in locals
    private val localInputs = buildList {
        if (needsAfr) add("engine.maf")
        if (needsBoost) { add("engine.map"); add("vehicle.baro") }
    }
    val gmDemand = bindings.values.mapNotNull { it.signal?.id }.toSet().intersect(gmIds)
    private val needsRate = trackTrip || bindings.values.any { it.state == State.TRIP }
    val rate = catalog.resolve(NativeTrip.rateId)?.takeIf {
        needsRate && it.unit == "L/h" && NativeObd.Pid.from(it) != null
    }
    val calculations = CalculationPlan(catalog,bindings.values.filter { it.available }
        .mapNotNull { it.signal?.id } + listOfNotNull(rate?.id) + localInputs)
    val additional = calculations.requests - listOfNotNull(rate?.let { NativeObd.Pid.from(it) }).toSet() - setOf(NativeObd.Pid.RPM,NativeObd.Pid.SPEED,
            NativeObd.Pid.LOAD,NativeObd.Pid.RUNTIME,NativeObd.Pid.ACTUAL,
            NativeObd.Pid.FRICTION,NativeObd.Pid.REFERENCE)
    val summary = "${bindings.values.count { it.available || it.state == State.TRIP || it.state == State.LOCAL }}/${bindings.size} mapped"
    val report = bindings.values.joinToString(" ") {
        "${it.saved}=${it.signal?.id ?: "-"}(${it.state})"
    }

    companion object {
        // Exact saved IDs verified on the Escalade, independent of Torque metadata.
        internal val installedGmAliases = mapOf(
            "221154,1981320" to "engine.oil_temp",
            "221940,1981320" to "transmission.temperature"
        )
        private val gmIds = setOf("engine.oil_pressure","engine.oil_temp","transmission.temperature","transmission.gear")
        // Both the full Torque metadata name and request must agree. Never use a user's
        // editable dashboard label or silently strip an unknown custom equation suffix.
        fun confirmedAliases(names: Map<String,String>, rules: String): Map<String,String> {
            val aliases = mutableMapOf<String,String>()
            for (line in rules.lineSequence().filter { it.isNotBlank() }) {
                val (command, name, target) = line.split('|')
                val match = names.entries.singleOrNull { (id,label) ->
                    id.substringBefore(',').equals(command,true) &&
                        id.substringAfter(',',"").toIntOrNull() != null &&
                        label.trim().equals(name,true)
                } ?: continue
                aliases[match.key.lowercase()] = target
            }
            return aliases
        }
    }
}
