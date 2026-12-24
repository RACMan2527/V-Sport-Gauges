package com.aatorque.stats

import android.location.Location
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import kotlin.math.roundToInt

/** Shared GPS consumer. Network and matching never run on the gauge/UI thread. */
object SpeedLimitController {
    private val provider = OverpassRoadProvider()
    private val network = Executors.newSingleThreadExecutor()
    // One coordinator also performs the state lookup; one reusable OSM worker.
    // Only the coordinator publishes results. Neither worker takes the controller lock while joining.
    private val matcher = Executors.newSingleThreadExecutor()
    private val osmMatcher = Executors.newSingleThreadExecutor()
    private data class TimedOsm(val match: SpeedLimitRoads.Match?, val elapsedNs: Long)
    private val areas = ArrayList<OverpassRoadProvider.Area>()
    private var store: RoadCacheStore? = null
    private var appContext: android.content.Context? = null
    private val overspeed = OverspeedPolicy()
    private var official: OfficialRoadMatcher? = null
    private val roadPerformance = RoadLookupPerformance()
    private val roadSourceUsage = RoadSourceUsage()
    private val disagreementBuffer = RoadDisagreementBuffer()
    private var loading = false
    private var connectivity: android.net.ConnectivityManager? = null
    private fun online(): Boolean {
        val manager = connectivity ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
    @Synchronized fun initialize(context: android.content.Context) {
        if (store != null) return
        appContext = context.applicationContext
        connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        val cache = RoadCacheStore(context.applicationContext)
        store = cache
        official = OfficialRoadMatcher(context.applicationContext)
        loading = true
        network.execute {
            val restored = cache.load()
            if (restored.isNotEmpty() && PublicDocuments.hasFolderAccess(context)) cache.save(restored)
            synchronized(this) {
                areas.addAll(restored.takeLast(24))
                loading = false
                DiagnosticLog.event("SPEED_LIMIT_CACHE_RESTORE", "areas=${areas.size}")
            }
        }
    }
    private var generation = 0L
    private var active = false
    private var gpsEligible = false
    private var fetching = false
    private var matching = false
    private var retryAt = 0L
    private var failures = 0
    private var lastFetchFailed = false
    private data class SourcedMatch(val road: SpeedLimitRoads.Match, val source: Source,
        val disagreement: Boolean = false, val officialId: Long? = null, val osmId: Long? = null,
        val officialState: String? = null) {
        val id get() = road.id
        val mph get() = road.mph
    }
    enum class Source { OFFICIAL, OSM }
    private var candidate: SourcedMatch? = null
    private var confirmed: SourcedMatch? = null
    private var lastFixMs = -1L
    private var missingLimitFixMs = -1L
    private var latestFixSpeedValid = false
    private var latestFixMph: Double? = null
    private var lastConfirmedMs = -1L
    private var unknownCandidateId: Long? = null
    private var lastSource: Source? = null
    private var lastComparison: String? = null
    private var queryCount = 0L
    private var coveredFixes = 0L
    private var uncoveredFixes = 0L
    private var matchedFixes = 0L
    private var evictions = 0L
    private var distanceMetres = 0.0
    private var previousPoint: SpeedLimitRoads.Point? = null
    private var previousPointMs = -1L
    private var sessionStarted = 0L
    private var lastReason: String? = null
    private var lastLimit: Int? = null
    private var lastCacheAgeLogMs = -1L

    private fun reportState(reason: String, limit: Int? = null, source: Source? = null) {
        if (lastReason == reason && lastLimit == limit && lastSource == source) return
        lastReason = reason
        lastLimit = limit
        lastSource = source
        DiagnosticLog.event("SPEED_LIMIT_STATE", "reason=$reason postedMph=${limit ?: "-"} source=${source ?: "-"}")
    }

    data class Reading(val postedMph: Int, val deltaMph: Double?, val fixMs: Long, val retained: Boolean = false, val pulseStartedMs: Long = -1L, val source: Source = Source.OSM, val disagreement: Boolean = false,
        val disagreementPending: Boolean = false, val assumed: Boolean = false, val sourcesAgree: Boolean = false)
    @Volatile private var reading: Reading? = null
    private var lastPublishedLimit: Int? = null
    private var pulseStartedMs = -1L

    @JvmStatic fun current(): Reading? = reading?.takeIf {
        SystemClock.elapsedRealtime() - it.fixMs in 0L..5000L
    }

    @Synchronized fun sourceAgreement(): String = roadPerformance.agreementText()
    @Synchronized fun sourceAgreementSnapshot(): Pair<String, Double?> = roadPerformance.agreementSnapshot()
    @Synchronized internal fun roadSourceSnapshot(): RoadSourceUsage.Snapshot = roadSourceUsage.snapshot()

    data class SignState(val reading: Reading?, val dataUnavailable: Boolean, val currentMph: Double? = null,
        val assumedLimitMph: Int? = null, val assumedFixMs: Long = -1L, val session: Long = 0L) {
        val effectiveLimitMph: Int? get() = reading?.postedMph ?: assumedLimitMph
        /** Assumed data is never written into the confirmed road cache. */
        fun deltaReading(): Reading? = reading ?: assumedLimitMph?.let { limit ->
            Reading(limit, currentMph?.minus(limit), assumedFixMs, assumed = true)
        }
    }

    /** Preserve the existing confirmed-reading path; only consult the fallback on a miss. */
    internal fun currentForDelta(context: android.content.Context): Reading? = current() ?:
        signState(runCatching { OverspeedSettings.prefs(context).getBoolean("assumedLimitEnabled", true) }
            .getOrDefault(true)).deltaReading()

    /** Only a fresh, non-retained reading from the latest qualified GPS fix may notify. */
    private fun qualifiedSpeed(value: Reading?, now: Long): Double? =
        value?.takeIf { latestFixSpeedValid && !it.retained && now - it.fixMs in 0L..3500L }
            ?.let { it.deltaMph?.plus(it.postedMph) }
            ?.takeIf { it.isFinite() && it >= 0 }

    private fun evaluateOverspeed() {
        val context = appContext ?: return
        val settings = OverspeedSettings.read(context)
        val sign = signState(settings.assumedLimitEnabled)
        // Only a completed lookup for this fix may generate a sound.
        if ((sign.reading?.fixMs ?: sign.assumedFixMs) != lastFixMs) return
        val limit = sign.effectiveLimitMph
        val value = sign.reading
        if (limit != null && value?.retained != true) {
            roadSourceUsage.record(lastFixMs, RoadSourceUsage.classify(
                sign.assumedLimitMph != null, value?.sourcesAgree == true, value?.source == Source.OSM))
        }
        val mph = sign.currentMph
        if (overspeed.observe(limit, mph, settings.amount, settings.notification)) {
            DiagnosticLog.event("OVERSPEED_ALERT", "limit=$limit mph=$mph amount=${settings.amount} assumed=${sign.assumedLimitMph != null}")
            OverspeedAudio.play(context, settings)
        }
    }

    @Synchronized fun signState(assumedLimitEnabled: Boolean = true): SignState {
        val now = SystemClock.elapsedRealtime()
        val point = previousPoint
        val qualifiedPosition = active && gpsEligible && point != null &&
            now - previousPointMs in 0L..3500L
        // No GPS means "--" even if a previously confirmed reading is still retained
        // for the existing PID path. Assumed readings remain separate from confirmed roads.
        if (!qualifiedPosition || point == null) return SignState(null, false, session = generation)
        val value = current()
        val uncovered = areas.none { it.contains(point) }
        val assumed = PostedSpeedSignState.assumedLimit(assumedLimitEnabled, value != null,
            qualifiedPosition, !uncovered, now, missingLimitFixMs)
        val mph = if (assumed != null) latestFixMph else qualifiedSpeed(value, now)
        return SignState(value, PostedSpeedSignState.showWarning(
            value != null, uncovered, loading, lastFetchFailed), mph, assumed,
            if (assumed != null) missingLimitFixMs else -1L, session = generation)
    }

    @Synchronized fun setEligible(allowed: Boolean) {
        if (gpsEligible == allowed) return
        gpsEligible = allowed
        if (allowed) {
            RoadDataManager.projectionStarted()
            startSession()
        } else {
            RoadDataManager.projectionEnded()
            if (active) endSession()
        }
    }

    @JvmStatic @Synchronized fun startSession() {
        if (active || !gpsEligible) return
        active = true
        generation++
        sessionStarted = SystemClock.elapsedRealtime()
        roadPerformance.reset(sessionStarted)
        roadSourceUsage.reset()
        disagreementBuffer.reset()
        DiagnosticLog.event("SPEED_LIMIT_SESSION_START", "session=$generation")
    }

    @JvmStatic @Synchronized fun endSession() {
        if (active) DiagnosticLog.event("SPEED_LIMIT_SESSION_SUMMARY",
            "session=$generation elapsedMs=${SystemClock.elapsedRealtime()-sessionStarted} queries=$queryCount cacheHitFixes=$coveredFixes cacheMissFixes=$uncoveredFixes validMatches=$matchedFixes evictions=$evictions observedMiles=${distanceMetres/1609.344} areas=${areas.size}")
        if (active) roadPerformance.report(generation, SystemClock.elapsedRealtime(), final = true)
        active = false
        generation++
        queryCount = 0
        coveredFixes = 0
        uncoveredFixes = 0
        matchedFixes = 0
        evictions = 0
        distanceMetres = 0.0
        previousPoint = null
        previousPointMs = -1L
        lastReason = null
        lastLimit = null
        lastSource = null
        lastComparison = null
        disagreementBuffer.reset()
        lastCacheAgeLogMs = -1L
        // Keep the bounded in-memory road cache across sessions.
        fetching = false
        matching = false
        // Preserve network cooldown across dashboard close/reopen.
        candidate = null
        confirmed = null
        lastFixMs = -1
        missingLimitFixMs = -1L
        latestFixSpeedValid = false
        latestFixMph = null
        lastConfirmedMs = -1L
        unknownCandidateId = null
        lastPublishedLimit = null
        pulseStartedMs = -1L
        reading = null
        overspeed.reset()
    }

    private fun retainOrClear(now: Long) {
        val previous = reading
        if (previous != null && now - lastConfirmedMs in 0L..5000L) {
            reading = previous.copy(retained = true)
        } else {
            confirmed = null
            reading = null
        }
    }

    @JvmStatic @Synchronized fun observe(location: Location) {
        if (!active || !gpsEligible) return
        val fix = location.elapsedRealtimeNanos / 1_000_000L
        val now = SystemClock.elapsedRealtime()
        if (fix <= lastFixMs || now - fix !in 0L..3500L) return
        if (lastFixMs >= 0 && fix - lastFixMs > 3500L) {
            missingLimitFixMs = -1L
            disagreementBuffer.reset()
            reading = reading?.copy(disagreement = false, disagreementPending = false)
            candidate = null
            retainOrClear(now)
        }
        lastFixMs = fix
        latestFixSpeedValid = location.hasAccuracy() && location.accuracy in 0f..20f &&
            location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f
        latestFixMph = if (latestFixSpeedValid) location.speed.toDouble() * 2.2369362920544 else null
        RoadDataManager.observeDrive(location)
        if (!location.hasAccuracy() || location.accuracy !in 0f..20f ||
            !location.latitude.isFinite() || !location.longitude.isFinite()) {
            missingLimitFixMs = -1L
            disagreementBuffer.reset()
            reading = reading?.copy(disagreement = false, disagreementPending = false)
            candidate = null
            retainOrClear(now)
            previousPoint = null
            previousPointMs = -1L
            reportState("gps_accuracy")
            return
        }
        val p = SpeedLimitRoads.Point(location.latitude, location.longitude)
        previousPoint?.let {
            val dt = fix - previousPointMs
            val distance = SpeedLimitRoads.distance(it,p)
            if (dt in 1L..3500L && distance <= 70.0 * dt / 1000.0 &&
                location.hasSpeed() && location.speed >= 2f) distanceMetres += distance
        }
        previousPoint = p
        previousPointMs = fix
        val epoch = generation
        val travelledAtFix = distanceMetres
        val wall = System.currentTimeMillis()
        val covered = areas.filter { it.contains(p) }.sortedByDescending { it.downloadedAt }
        if (matching) return
        matching = true
        val speed = location.speed.toDouble().takeIf { location.hasSpeed() && it.isFinite() && it >= 0 }
        val bearing = location.bearing.toDouble().takeIf { location.hasBearing() && it.isFinite() && speed != null && speed >= 2 && (!location.hasBearingAccuracy() || location.bearingAccuracyDegrees <= 30f) }
        val accuracy = location.accuracy.toDouble()
        val previous = confirmed?.takeIf { fix-lastConfirmedMs in 0L..5000L }
        val officialMatcher = official
        matcher.execute {
            val parallelStarted = SystemClock.elapsedRealtimeNanos()
            // Both workers capture the same immutable fix, previous IDs and cache snapshot.
            // The coordinator joins the OSM result before publishing a single decision.
            val osmFuture = if (covered.isNotEmpty()) osmMatcher.submit(Callable {
                val started = SystemClock.elapsedRealtimeNanos()
                val match = runCatching {
                    SpeedLimitRoads.match(p, accuracy, bearing,
                        covered.flatMap { it.roads }.distinctBy { it.id }, previous?.osmId)
                }.getOrNull()
                TimedOsm(match, SystemClock.elapsedRealtimeNanos() - started)
            }) else null
            val stateStarted = SystemClock.elapsedRealtimeNanos()
            val result = runCatching {
                officialMatcher?.lookup(p, accuracy, bearing, previous?.officialId, previous?.officialState)
            }.getOrNull()
            val stateNs = SystemClock.elapsedRealtimeNanos() - stateStarted
            val officialMatch = result?.match
            val osm = runCatching { osmFuture?.get() }.getOrNull()
            val osmMatch = osm?.match
            val osmNs = osm?.elapsedNs ?: 0L
            val decision = RoadLimitSelection.select(officialMatch, osmMatch)
            val parallelNs = SystemClock.elapsedRealtimeNanos() - parallelStarted
            val match = decision.match?.let { road ->
                SourcedMatch(road, if (decision.osmSelected) Source.OSM else Source.OFFICIAL,
                    decision.disagreement, officialMatch?.id, osmMatch?.id, result?.state)
            }
            synchronized(this) {
                if (active && generation == epoch) {
                    matching = false
                    if (gpsEligible && fix == lastFixMs) {
                        val key = if (decision.disagreement) RoadDisagreementBuffer.Key(
                            result?.state, requireNotNull(officialMatch?.mph).roundToInt(),
                            requireNotNull(osmMatch?.mph).roundToInt()) else null
                        val buffer = disagreementBuffer.observe(key, fix, travelledAtFix)
                        val pending = decision.disagreement && !buffer.confirmed
                        val comparisonReason = if (pending) "transition_pending" else decision.reason
                        // A new comparison can clear the amber indicator even while the
                        // numerical reading still awaits its existing match confirmation.
                        if (!buffer.confirmed) reading = reading?.copy(
                            disagreement = false, disagreementPending = pending)
                        roadPerformance.record(result, osmMatch?.mph != null, comparisonReason, osmNs,
                            osm != null, stateNs, parallelNs)
                        roadPerformance.report(epoch, SystemClock.elapsedRealtime())
                        requestOsm(p, epoch, now, wall)
                        if (covered.isEmpty()) uncoveredFixes++ else coveredFixes++
                        val comparison = "state=${result?.state ?: "-"} stateMph=${officialMatch?.mph ?: "-"} osmMph=${osmMatch?.mph ?: "-"} " +
                            "selectedMph=${match?.mph ?: "-"} source=${match?.source ?: "-"} reason=$comparisonReason"
                        if (comparison != lastComparison) {
                            lastComparison = comparison
                            DiagnosticLog.event("SPEED_LIMIT_SOURCE_COMPARISON",
                                "$comparison stateId=${officialMatch?.id ?: "-"} osmId=${osmMatch?.id ?: "-"} recordUpdated=${result?.recordUpdated ?: "-"} rawReason=${decision.reason} " +
                                    "bufferDistanceM=${buffer.distanceMetres.roundToInt()} bufferElapsedMs=${buffer.elapsedMs}")
                        }
                        if (covered.isEmpty() && officialMatch?.mph == null) {
                            missingLimitFixMs = -1L
                            reportState("no_cached_coverage")
                            candidate = null
                            retainOrClear(SystemClock.elapsedRealtime())
                            return@synchronized
                        }
                        if (match == null || match.mph == null) {
                            missingLimitFixMs = fix
                            candidate = null
                            if (match != null && unknownCandidateId == match.id) {
                                confirmed = null
                                reading = null
                                lastConfirmedMs = -1L
                            } else retainOrClear(SystemClock.elapsedRealtime())
                            unknownCandidateId = match?.id
                            reportState(if (match == null) "no_unique_road_match" else "no_usable_limit")
                            evaluateOverspeed()
                        } else {
                            missingLimitFixMs = -1L
                            unknownCandidateId = null
                            // Adjacent ways carrying the same explicit limit do not need to blink.
                            val sameLimit = confirmed?.mph == match.mph && fix - lastConfirmedMs in 0L..5000L
                            if (sameLimit || (candidate?.id == match.id && candidate?.mph == match.mph &&
                                candidate?.source == match.source && candidate?.disagreement == match.disagreement &&
                                candidate?.officialState == match.officialState)) {
                                confirmed = match
                                lastConfirmedMs = fix
                                val limit = requireNotNull(match.mph).roundToInt()
                                if (lastPublishedLimit != null && lastPublishedLimit != limit) {
                                    pulseStartedMs = SystemClock.elapsedRealtime()
                                    DiagnosticLog.event("SPEED_LIMIT_CHANGE", "from=$lastPublishedLimit to=$limit pulseMs=15000")
                                }
                                lastPublishedLimit = limit
                                reading = Reading(limit, speed?.let { v -> v * 2.2369362920544 - limit }, fix, pulseStartedMs = pulseStartedMs, source = match.source, disagreement = buffer.confirmed,
                                    disagreementPending = pending, sourcesAgree = decision.reason == "agree")
                                evaluateOverspeed()
                                matchedFixes++
                                if (lastCacheAgeLogMs < 0L || now - lastCacheAgeLogMs >= 60_000L) {
                                    lastCacheAgeLogMs = now
                                    val source = osmMatch?.takeIf { it.mph != null }?.let { osm ->
                                        covered.firstOrNull { area -> area.roads.any { it.id == osm.id } }
                                    }
                                    if (source != null && !RoadCachePolicy.isFresh(source.downloadedAt, wall)) {
                                        DiagnosticLog.event("SPEED_LIMIT_CACHE_STALE_USED",
                                            "ageHours=${(wall-source.downloadedAt)/3600000L} postedMph=$limit")
                                    }
                                }
                                reportState("valid", limit, match.source)
                            } else {
                                retainOrClear(SystemClock.elapsedRealtime())
                                reportState("confirming", source = match.source)
                            }
                            candidate = match
                        }
                    }
                }
            }
        }
    }

    /** Called under the controller lock; comparison also needs fresh OSM coverage. */
    private fun requestOsm(p: SpeedLimitRoads.Point, epoch: Long, now: Long, wall: Long) {
        // Never expire usable geometry solely because a refresh is due.
        val refresh = areas.any { it.contains(p, 0.20) && !RoadCachePolicy.isFresh(it.downloadedAt, wall) }
        if (online() && !loading && !fetching && now >= retryAt && areas.none { it.contains(p, 0.20) && RoadCachePolicy.isFresh(it.downloadedAt, wall) }) {
            fetching = true
            retryAt = now + 60_000L
            queryCount++
            val id = "$epoch-$queryCount"
            val reason = if (failures > 0) "retry" else if (refresh) "refresh" else if (areas.isEmpty()) "initial" else "coverage_boundary"
            DiagnosticLog.event("SPEED_LIMIT_QUERY", "id=$id reason=$reason areas=${areas.size} observedMiles=${distanceMetres/1609.344}")
            network.execute {
                val result = runCatching { provider.fetch(p,id) {
                    synchronized(this) { active && generation == epoch && online() && gpsEligible }
                } }
                synchronized(this) {
                    if (active && generation == epoch) {
                        fetching = false
                        result.onSuccess {
                            // Only a successful complete response replaces stale coverage.
                            val next = RoadCachePolicy.replace(areas, it)
                            val removed = areas.filter { old -> old !in next &&
                                !(old.south >= it.south && old.north <= it.north &&
                                    old.west >= it.west && old.east <= it.east) }
                            areas.clear()
                            areas.addAll(next)
                            for (old in removed) {
                                evictions++
                                DiagnosticLog.event("SPEED_LIMIT_CACHE_EVICT", "id=$id roads=${old.roads.size} areas=${areas.size}")
                            }
                            val snapshot = areas.toList()
                            network.execute { store?.save(snapshot) }
                            failures = 0
                            lastFetchFailed = false
                            retryAt = maxOf(retryAt, SystemClock.elapsedRealtime() + 30_000L)
                            DiagnosticLog.event("SPEED_LIMIT_CACHE_ADD", "id=$id areas=${areas.size} storedRoadEntries=${areas.sumOf { area -> area.roads.size }} storedPoints=${areas.sumOf { area -> area.roads.sumOf { road -> road.points.size } }}")
                        }.onFailure {
                            if (it !is InterruptedException) {
                                failures = (failures + 1).coerceAtMost(6)
                                lastFetchFailed = true
                            }
                            val delay = if (it is OverpassRoadProvider.ThrottledException) 15 * 60_000L else (60_000L shl (failures - 1).coerceIn(0, 1))
                            retryAt = maxOf(retryAt, SystemClock.elapsedRealtime() + delay)
                            DiagnosticLog.event("SPEED_LIMIT_FETCH_ERROR", "id=$id retryMs=$delay error=${it.javaClass.simpleName}")
                        }
                    }
                }
            }
        }
    }

}
