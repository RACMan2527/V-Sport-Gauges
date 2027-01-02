package com.aatorque.stats

/** Candidate TireLinc 16-byte GATT format, independently implemented from
 * k3vmcd/tirelinc (MIT) and tblank1024/rv (Apache-2.0) protocol descriptions.
 * Real repeater capture and physical position verification remain required. */
internal class TireLincData {
    data class Reading(val psi: Int, val temperatureF: Int, val receivedAt: Long)
    private val indices = linkedMapOf<Int, Int>()
    private val readings = mutableMapOf<Int, Reading>()
    private var ambiguous = false
    private fun u(b: Byte) = b.toInt() and 255
    private fun be(b: ByteArray, n: Int) = (u(b[n]) shl 8) or u(b[n+1])
    @Synchronized fun clear() { indices.clear(); readings.clear(); ambiguous = false }
    @Synchronized fun accept(b: ByteArray, at: Long) {
        if (b.size != 16 || u(b[1]) != 14) return
        // The two published implementations disagree about ID width.
        // Retain all four bytes, never silently combine different sensor IDs.
        val id = (1..4).fold(0) { v, n -> (v shl 8) or u(b[n]) }
        when (u(b[0])) {
            2 -> {
                val index = be(b,14)
                if (index !in 0..4 || indices.any { (key, value) -> key != id && value == index } ||
                    indices[id]?.let { it != index } == true || (id !in indices && indices.size >= 4)) {
                    ambiguous = true
                } else indices[id] = index
            }
            0 -> {
                val psi = be(b,8)
                val temp = u(b[7])
                if (psi in 0..188 && temp in 0..185) {
                    // Never replace a newer sample with an out-of-order notification.
                    if ((readings[id]?.receivedAt ?: Long.MIN_VALUE) <= at) readings[id] = Reading(psi,temp,at)
                }
            }
        }
    }
    /** Require a complete nonconflicting configuration. Lippert learns FL, RL,
     * FR, RR in that order. Accommodate zero- and one-based index sequences. */
    @Synchronized fun snapshot(now: Long): Map<String,Reading> {
        if (ambiguous || indices.size != 4) return emptyMap()
        val base = when (indices.values.toSet()) {
            setOf(0,1,2,3) -> 0
            setOf(1,2,3,4) -> 1
            else -> return emptyMap()
        }
        val order = listOf("FL","RL","FR","RR")
        return indices.mapNotNull { (id,index) ->
            readings[id]?.takeIf { now >= it.receivedAt && now-it.receivedAt <= FRESH_MS }
                ?.let { order[index-base] to it }
        }.toMap()
    }
    companion object { const val FRESH_MS = 300_000L }
}

internal object TireLincPids {
    const val PREFIX = "VS_TRL_"
    val positions = listOf("FL","FR","RL","RR")
    val definitions = positions.flatMap { pos ->
        listOf(VirtualPid.Definition(PREFIX + pos + "_PAIR", "TRL $pos", "", 100),
            VirtualPid.Definition(PREFIX + pos + "_PSI", "TRL $pos PSI", "PSI", 188),
            VirtualPid.Definition(PREFIX + pos + "_TEMP", "TRL $pos TEMP", "°F", 185))
    } + listOf(VirtualPid.Definition(PREFIX+"MIN_PSI","TRL MIN PSI","PSI",188),
        VirtualPid.Definition(PREFIX+"MAX_TEMP","TRL MAX TEMP","°F",185))
    fun isTrailer(selection: String) = selection.removePrefix(VirtualPid.PREFIX).startsWith(PREFIX)
    fun isPair(selection: String) = isTrailer(selection) && selection.endsWith("_PAIR")
    data class Value(val number: Double?, val text: String, val sourceTimes: List<Long> = emptyList())
    fun value(selection: String, samples: Map<String,TireLincData.Reading>): Value? {
        val id = selection.removePrefix(VirtualPid.PREFIX).removePrefix(PREFIX)
        if (id == "MIN_PSI" || id == "MAX_TEMP") {
            // Aggregate is not valid unless every configured wheel is fresh.
            if (samples.size != 4 || !samples.keys.containsAll(positions)) return null
            val n = if (id == "MIN_PSI") samples.values.minOf { it.psi } else samples.values.maxOf { it.temperatureF }
            return Value(n.toDouble(),n.toString(),positions.map { samples.getValue(it).receivedAt })
        }
        val reading = samples[id.substringBefore('_')] ?: return null
        return when (id.substringAfter('_')) {
            "PAIR" -> Value(null,"${reading.psi} / ${reading.temperatureF}",listOf(reading.receivedAt))
            "PSI" -> Value(reading.psi.toDouble(),reading.psi.toString(),listOf(reading.receivedAt))
            "TEMP" -> Value(reading.temperatureF.toDouble(),reading.temperatureF.toString(),listOf(reading.receivedAt))
            else -> null
        }
    }
}
