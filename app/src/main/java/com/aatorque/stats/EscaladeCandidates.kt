package com.aatorque.stats

import com.aatorque.stats.obd.GmRoute
import com.aatorque.stats.obd.ReadOnlyGuard

/** Decoding alone does not qualify a candidate for a dashboard. */
internal class EscaladeCandidates private constructor(val entries: List<Candidate>) {
    data class Candidate(
        val origin: String, val signal: String, val route: GmRoute?, val request: String,
        val width: Int, val formula: PidFormula, val unit: String, val min: Double, val max: Double
    ) {
        // Auto inherits the functional header. Reject ambiguity instead of trusting the first ECU.
        private fun autoFrame(raw: String): String? {
            val prefix = "0"+(3+width)+"62"+request.drop(2)
            val frame = raw.lineSequence().map { it.replace(" ","").trim().uppercase() }
                .filter { it.length in (8+prefix.length+width*2)..24 && it.length%2 == 0 &&
                    it.all { ch -> ch in "0123456789ABCDEF" } &&
                    (it.startsWith("18DAF1") || it.startsWith("142AF1")) && it.startsWith(prefix,8) }
                .map { it.take(8+prefix.length+width*2) }.distinct().singleOrNull() ?: return null
            return frame
        }

        private fun bytes(frame: String) =
            frame.takeLast(width*2).chunked(2).map { it.toInt(16) }.toIntArray()

        fun autoReading(raw: String): Pair<String,Double>? {
            if (route != null) return null
            val frame = autoFrame(raw) ?: return null
            if (width == 1 && frame.endsWith("FF")) return null
            val value = formula.evaluate(bytes(frame))?.takeIf { it in min..max } ?: return null
            return frame.take(8) to value
        }

        private fun decoded(raw: String): Double? {
            val data = if (route == null) autoFrame(raw)?.let(::bytes) else route.data(request,raw,width)
            return data?.let { formula.evaluate(it) }
        }

        fun sample(raw: String): Double? = decoded(raw)?.takeIf { it in min..max }
        // Published vectors clamp to display bounds. Never clamp a live outlier into a reading.
        fun fixtureValue(raw: String): Double? = decoded(raw)?.coerceIn(min,max)
    }

    companion object {
        const val DATA = "pids/escalade-gm-v1.psv"
        const val CASES = "pids/escalade-gm-cases-v1.psv"
        fun load(data: String, cases: String): EscaladeCandidates {
            val rows = data.trimEnd().lines()
            require(rows.first() == "source|signal|route|request|bytes|formula|unit|min|max")
            val entries = rows.drop(1).map { row ->
                val f = row.split('|')
                require(f.size == 9 && f.all { it.isNotBlank() })
                val route = if (f[2]=="AUTO") null else GmRoute.valueOf(f[2])
                require(f[3].startsWith("22") && ReadOnlyGuard.allowed(f[3]))
                val width = f[4].toInt()
                val min = f[7].toDouble()
                val max = f[8].toDouble()
                require(width in 1..4 && min.isFinite() && max.isFinite() && min < max)
                Candidate(f[0],f[1],route,f[3],width,PidFormula.compile(f[5],width),f[6],min,max)
            }
            require(entries.distinctBy { it.request to it.route }.size == entries.size)
            val verified = mutableSetOf<String>()
            for (line in cases.trimEnd().lines()) {
                val f = line.split('|')
                require(f.size == 3)
                val candidate = entries.single { it.origin == f[0] }
                val actual = requireNotNull(candidate.fixtureValue(f[1]))
                require(kotlin.math.abs(actual-f[2].toDouble()) < 0.00001)
                verified += f[0]
            }
            require(verified.isNotEmpty() && entries.all { it.origin == "Torque" || it.origin in verified })
            return EscaladeCandidates(entries)
        }
    }
}
