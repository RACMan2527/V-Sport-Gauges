package com.aatorque.stats

import java.util.Locale
import kotlin.math.ceil

/** Bounded histogram; mutated only under the controller lock. No timers or per-fix log spam. */
internal class RoadLookupPerformance {
    private val histogram = LongArray(101)
    private val reasons = linkedMapOf<String, Long>()
    private var lastReport = 0L
    private var lookups = 0L
    private var official = 0L
    private var fallback = 0L
    private val comparisons = linkedMapOf<String, Long>()
    private val states = linkedSetOf<String>()
    private var retrieval = 0L
    private var decode = 0L
    private var matching = 0L
    private var maximum = 0L
    private var minimum = Long.MAX_VALUE
    private var slow = 0L
    private var intervalLookups = 0L
    private var intervalSlow = 0L
    private var intervalTotal = 0L
    private var intervalMin = Long.MAX_VALUE
    private var intervalMax = 0L
    private var intervalMatched = 0L
    private val intervalHistogram = LongArray(101)
    private var candidates = 0L
    private var osmLookups = 0L
    private var osmTotalNs = 0L
    private var osmMaxNs = 0L
    private val osmHistogram = LongArray(101)
    private var parallelCount = 0L
    private var parallelTotalNs = 0L
    private var parallelMaxNs = 0L
    private var serialEstimateNs = 0L
    private var stateWallNs = 0L
    private val parallelHistogram = LongArray(101)
    fun reset(now: Long) {
        histogram.fill(0); reasons.clear(); comparisons.clear(); states.clear(); lastReport = now
        lookups = 0; official = 0; fallback = 0; retrieval = 0
        decode = 0; matching = 0; maximum = 0; candidates = 0; minimum = Long.MAX_VALUE; slow = 0
        clearInterval()
        osmLookups = 0; osmTotalNs = 0; osmMaxNs = 0; osmHistogram.fill(0)
        parallelCount = 0; parallelTotalNs = 0; parallelMaxNs = 0; serialEstimateNs = 0
        stateWallNs = 0; parallelHistogram.fill(0)
    }
    fun record(result: OfficialRoadMatcher.Result?, osmMatched: Boolean, comparison: String, osmNs: Long, osmCovered: Boolean,
               stateNs: Long, parallelNs: Long) {
        if (osmCovered && result?.attempted == true) {
            parallelCount++
            parallelTotalNs += parallelNs
            parallelMaxNs = maxOf(parallelMaxNs, parallelNs)
            serialEstimateNs += stateNs + osmNs
            stateWallNs += stateNs
            parallelHistogram[ceil(parallelNs / 1_000_000.0).toInt().coerceIn(0,100)]++
        }
        if (osmCovered) {
            osmLookups++
            osmTotalNs += osmNs
            osmMaxNs = maxOf(osmMaxNs, osmNs)
            osmHistogram[ceil(osmNs / 1_000_000.0).toInt().coerceIn(0,100)]++
        }
        comparisons[comparison] = (comparisons[comparison] ?: 0L) + 1L
        if (osmMatched) fallback++
        if (result == null) return
        result.state?.let { states.add(it) }
        reasons[result.reason] = (reasons[result.reason] ?: 0L) + 1L
        if (result.match?.mph != null) official++
        if (!result.attempted) return
        lookups++
        retrieval += result.retrievalNs; decode += result.decodeNs; matching += result.matchNs
        maximum = maxOf(maximum, result.retrievalNs)
        candidates += result.candidates
        histogram[ceil(result.retrievalNs / 1_000_000.0).toInt().coerceIn(0,100)]++
        minimum = minOf(minimum, result.retrievalNs)
        intervalLookups++
        intervalTotal += result.retrievalNs
        intervalMin = minOf(intervalMin, result.retrievalNs)
        intervalMax = maxOf(intervalMax, result.retrievalNs)
        intervalHistogram[ceil(result.retrievalNs / 1_000_000.0).toInt().coerceIn(0,100)]++
        if (result.match?.mph != null) intervalMatched++
        if (result.retrievalNs > 50_000_000L) { slow++; intervalSlow++ }
        // Preserve individually significant stalls; ordinary slow reads are summarized.
        if (result.retrievalNs > 500_000_000L)
            DiagnosticLog.event("ROAD_DATABASE_SLOW_LOOKUP",
                "state=${result.state ?: "-"} retrievalMs=${ms(result.retrievalNs)} candidates=${result.candidates} reason=${result.reason}")
    }
    private fun clearInterval() {
        intervalLookups = 0; intervalSlow = 0; intervalTotal = 0
        intervalMin = Long.MAX_VALUE; intervalMax = 0; intervalMatched = 0
        intervalHistogram.fill(0)
    }
    fun agreementSnapshot(): Pair<String, Double?> {
        val agree = comparisons["agree"] ?: 0L
        val disagree = (comparisons["disagree_osm_lower"] ?: 0L) +
            (comparisons["disagree_state_lower"] ?: 0L)
        val total = agree + disagree
        if (total == 0L) return "—" to null
        val percent = 100.0 * agree / total
        return String.format(Locale.US, "%.0f%% (%d)", percent, total) to percent
    }
    fun agreementText(): String = agreementSnapshot().first

    private fun ms(ns: Long) = String.format(Locale.US, "%.3f", ns / 1_000_000.0)
    fun report(session: Long, now: Long, final: Boolean = false) {
        if (!final && now-lastReport < 60_000L) return
        lastReport = now
        if (reasons.isEmpty() && fallback == 0L) return
        if (intervalLookups > 0) {
            var accumulated = 0L
            val target = ceil(intervalLookups * .95).toLong()
            val p = intervalHistogram.indices.first { i ->
                accumulated += intervalHistogram[i]; accumulated >= target
            }
            DiagnosticLog.event("ROAD_DATABASE_INTERVAL_SUMMARY",
                "session=$session final=$final lookups=$intervalLookups slowLookups=$intervalSlow " +
                    "matched=$intervalMatched unmatched=${intervalLookups-intervalMatched} " +
                    "minMs=${ms(intervalMin)} avgMs=${ms(intervalTotal/intervalLookups)} " +
                    "maxMs=${ms(intervalMax)} p95UpperMs=${if (p == 100) ">=99" else p.toString()}")
            clearInterval()
        }
        val denominator = lookups.coerceAtLeast(1L)
        val threshold = ceil(lookups * .95).toLong()
        var cumulative = 0L
        val p95 = if (lookups == 0L) "-" else histogram.indices.first { i ->
            cumulative += histogram[i]; cumulative >= threshold
        }.let { if (it == 100) ">=99" else it.toString() }
        var osmCumulative = 0L
        val osmThreshold = ceil(osmLookups * .95).toLong()
        val osmP95 = if (osmLookups == 0L) "-" else osmHistogram.indices.first { i ->
            osmCumulative += osmHistogram[i]; osmCumulative >= osmThreshold
        }.let { if (it == 100) ">=99" else it.toString() }
        var parallelCumulative = 0L
        val parallelThreshold = ceil(parallelCount * .95).toLong()
        val parallelP95 = if (parallelCount == 0L) "-" else parallelHistogram.indices.first { i ->
            parallelCumulative += parallelHistogram[i]; parallelCumulative >= parallelThreshold
        }.let { if (it == 100) ">=99" else it.toString() }
        val parallelDenominator = parallelCount.coerceAtLeast(1L)
        DiagnosticLog.event("ROAD_DATABASE_LOOKUP_SUMMARY",
            "session=$session final=$final state=${states.joinToString(",").ifEmpty { "-" }} lookups=$lookups officialMatches=$official osmMatches=$fallback " +
                "slowLookups=$slow minRetrievalMs=${if (lookups == 0L) "-" else ms(minimum)} avgRetrievalMs=${ms(retrieval/denominator)} p95UpperMs=$p95 maxRetrievalMs=${ms(maximum)} " +
                "avgDecodeMs=${ms(decode/denominator)} avgMatchMs=${ms(matching/denominator)} " +
                "avgCandidates=${String.format(Locale.US, "%.2f", candidates.toDouble()/denominator)} " +
                "reasons=${reasons.entries.joinToString(",") { "${it.key}:${it.value}" }} " +
                "comparisons=${comparisons.entries.joinToString(",") { "${it.key}:${it.value}" }} " +
                "osmLookups=$osmLookups osmAvgMs=${ms(osmTotalNs/osmLookups.coerceAtLeast(1L))} " +
                "osmP95UpperMs=$osmP95 osmMaxMs=${ms(osmMaxNs)} " +
                "parallelCount=$parallelCount parallelAvgMs=${ms(parallelTotalNs/parallelDenominator)} " +
                "parallelP95UpperMs=$parallelP95 parallelMaxMs=${ms(parallelMaxNs)} " +
                "stateWallAvgMs=${ms(stateWallNs/parallelDenominator)} serialEstimateAvgMs=${ms(serialEstimateNs/parallelDenominator)}")
    }
}
