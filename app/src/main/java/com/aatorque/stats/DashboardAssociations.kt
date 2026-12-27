package com.aatorque.stats

/** One immutable plan for the union of current foreground and background slots.
 * The persisted IDs remain the authoritative Torque and history keys.
 */
internal class DashboardAssociations(
    catalog: UniversalPidCatalog,
    selections: Set<String>,
    learned: Map<String,String> = emptyMap()
) {
    enum class State { STANDARD, CALCULATED, LOCAL, TORQUE_ONLY, UNVERIFIED, UNKNOWN }
    data class Binding(
        val saved: String, val signal: UniversalPidCatalog.Signal?, val state: State,
        val request: NativeObd.Pid? = null
    ) {
        val available get() = state == State.STANDARD || state == State.CALCULATED
        fun read(frame: ObdFrame): Double? {
            if (!available || signal == null) return null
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

    private val commands = NativeObd.Pid.values().associateBy { it.command }
    val bindings = selections.associateWith { saved ->
        val normalized = saved.trim().lowercase().removePrefix("torque_")
        val s = catalog.resolve(saved) ?: learned[normalized]?.let { catalog.resolve(it) }
        val request = s?.let { commands[it.request] }
        val state = when (s?.kind) {
            UniversalPidCatalog.Kind.STANDARD -> if (request != null && request != NativeObd.Pid.SUPPORTED &&
                request.bytes == s.bytes) State.STANDARD else State.UNKNOWN
            UniversalPidCatalog.Kind.CALCULATED -> if (catalog.ordered(listOf(s.id)).all {
                it.calculation != null || commands[it.request]?.bytes == it.bytes && it.bytes != null
            }) State.CALCULATED else State.UNKNOWN
            UniversalPidCatalog.Kind.UNVERIFIED -> State.UNVERIFIED
            UniversalPidCatalog.Kind.TORQUE -> State.TORQUE_ONLY
            UniversalPidCatalog.Kind.LOCAL -> State.LOCAL
            null -> State.UNKNOWN
        }
        Binding(saved,s,state,request)
    }
    val calculations = CalculationPlan(catalog,bindings.values.filter { it.available }
        .mapNotNull { it.signal?.id })
    val additional = calculations.requests - setOf(NativeObd.Pid.RPM,NativeObd.Pid.SPEED,
            NativeObd.Pid.LOAD,NativeObd.Pid.RUNTIME,NativeObd.Pid.ACTUAL,
            NativeObd.Pid.FRICTION,NativeObd.Pid.REFERENCE)
    val summary = "${bindings.values.count { it.available }}/${bindings.size} mapped"
    val report = bindings.values.joinToString(" ") {
        "${it.saved}=${it.signal?.id ?: "-"}(${it.state})"
    }

    companion object {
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
