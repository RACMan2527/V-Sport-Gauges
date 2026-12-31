package com.aatorque.stats

/** Static signal definitions, separate from PidDataCatalog's observed session history.
 * Standard equations are compiled at load time. Import never evaluates expressions or contacts an adapter.
 */
internal class UniversalPidCatalog private constructor(private val records: List<Signal>) {
    enum class Kind { STANDARD, CALCULATED, UNVERIFIED, TORQUE, LOCAL }
    enum class Priority { FAST, HIGH, NORMAL, SLOW, SESSION, LOCAL }
    data class Signal(
        val id: String, val label: String, val unit: String, val kind: Kind,
        val alias: String, val request: String, val bytes: Int?, val formula: String,
        val min: Double?, val max: Double?, val priority: Priority,
        val dependencies: Map<String,String>
    ) {
        val calculation = if (kind == Kind.CALCULATED)
            PidFormula.compileNamed(formula,dependencies.keys.toList()) else null
        private val decoder = if (kind == Kind.STANDARD)
            PidFormula.compile(formula,requireNotNull(bytes)) else null

        fun decode(data: IntArray): Double? = decoder?.evaluate(data)?.takeIf {
            it >= requireNotNull(min) && it <= requireNotNull(max)
        }
    }

    private val locals = VirtualPid.definitions.map {
        Signal("local."+it.id.removePrefix("VS_").lowercase(),it.name,it.unit,Kind.LOCAL,
            VirtualPid.PREFIX+it.id,"",null,"",null,null,Priority.LOCAL,emptyMap())
    }
    val signals = records + locals
    private val byId = signals.associateBy { it.id }
    private val aliases = mutableMapOf<String,Signal>()
    private fun key(raw: String): String {
        val id = raw.trim().lowercase().removePrefix("torque_")
        return if (id.matches(modeOne)) id.drop(2) else id
    }
    fun resolve(selection: String): Signal? = byId[selection] ?: aliases[key(selection)]

    init {
        require(byId.size == signals.size && records.isNotEmpty()) { "Duplicate or empty catalog" }
        val requests = mutableSetOf<String>()
        for (s in signals) {
            if (s.alias.isNotEmpty()) {
                require(!SourceIgnition.retired(s.alias))
                require(aliases.put(key(s.alias),s) == null) { "Duplicate alias for ${s.id}" }
            }
            if (s.kind == Kind.STANDARD) require(requests.add(s.request))
        }
        ordered(signals.map { it.id })
    }

    /** Dependency order for inspection. Unverified entries have no native request. */
    fun ordered(selections: Collection<String>): List<Signal> {
        val done = linkedMapOf<String,Signal>()
        val visiting = mutableSetOf<String>()
        fun add(signal: Signal) {
            if (signal.id in done) return
            require(visiting.add(signal.id)) { "Cycle at ${signal.id}" }
            signal.dependencies.values.forEach { id ->
                val dependency = requireNotNull(byId[id]) { "Unknown dependency $id" }
                require(dependency.kind == Kind.STANDARD || dependency.kind == Kind.CALCULATED)
                add(dependency)
            }
            visiting.remove(signal.id)
            done[signal.id] = signal
        }
        selections.forEach { add(requireNotNull(resolve(it)) { "Unknown PID $it" }) }
        return done.values.toList()
    }

    // Local definitions always come from the installed app.
    fun export(): String = buildString {
        appendLine(VERSION)
        appendLine(HEADER)
        records.forEach { s ->
            appendLine(listOf(s.id,s.label,s.unit,s.kind,s.alias,s.request,s.bytes,s.formula,
                s.min,s.max,s.priority,s.dependencies.entries.joinToString(",") { it.key+"="+it.value })
                .joinToString("|") { it?.toString().orEmpty() })
        }
    }

    companion object {
        const val ASSET = "pids/escalade-v1.psv"
        private const val VERSION = "vs-pid-catalog|1"
        private const val HEADER = "id|label|unit|kind|alias|request|bytes|formula|min|max|priority|dependencies"
        private val modeOne = Regex("01[0-9a-f]{2},0")
        private val canonical = Regex("[a-z][a-z0-9_]*([.][a-z][a-z0-9_]*)+")
        private val torqueId = Regex("[a-fA-F0-9]{2,8},-?[0-9]+")
        fun parse(source: String): UniversalPidCatalog {
            val rows = source.trimEnd('\r','\n').lines()
            require(rows.size in 3..1026 && rows[0] == VERSION && rows[1] == HEADER)
            return UniversalPidCatalog(rows.drop(2).mapIndexed { i, row ->
                val f = row.split('|')
                require(f.size == 12 && f[0].matches(canonical) && !f[0].startsWith("local.") &&
                    f[1].isNotBlank() && f[2].isNotBlank()) { "Invalid row ${i+3}" }
                val kind = Kind.valueOf(f[3])
                val priority = Priority.valueOf(f[10])
                require(priority != Priority.LOCAL && kind != Kind.LOCAL)
                require(f[4].isEmpty() || f[4].matches(torqueId))
                val deps = linkedMapOf<String,String>()
                if (f[11].isNotEmpty()) for (binding in f[11].split(',')) {
                    val variable = binding.substringBefore('=')
                    val id = binding.substringAfter('=',"")
                    require(variable.matches(Regex("[a-z][a-z0-9_]*")) && id.matches(canonical))
                    require(deps.put(variable,id) == null)
                }
                val min = f[8].takeIf { it.isNotEmpty() }?.toDouble()
                val max = f[9].takeIf { it.isNotEmpty() }?.toDouble()
                require((min == null && max == null) ||
                    (min != null && max != null && min.isFinite() && max.isFinite() && min <= max))
                if (kind == Kind.STANDARD) {
                    require(f[5].matches(Regex("01[0-9A-F]{2}")) && f[5] != "0100")
                    require(f[4].lowercase() == f[5].takeLast(2).lowercase()+",0")
                    require(f[6].toInt() in 1..4 && min != null && f[7].isNotBlank())
                } else require(f[5].isEmpty() && f[6].isEmpty())
                if (kind == Kind.CALCULATED) {
                    require(deps.isNotEmpty() && f[7].isNotBlank())
                    require(Regex("[a-zA-Z_][a-zA-Z_0-9]*").findAll(f[7]).all { it.value in deps })
                } else require(deps.isEmpty())
                if (kind == Kind.TORQUE || kind == Kind.UNVERIFIED) require(f[7].isEmpty())
                if (kind == Kind.TORQUE) require(f[4].isNotEmpty())
                Signal(f[0],f[1],f[2],kind,f[4],f[5],f[6].toIntOrNull(),f[7],min,max,priority,deps)
            })
        }
    }
}
