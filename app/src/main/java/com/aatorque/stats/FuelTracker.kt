package com.aatorque.stats

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import org.prowl.torque.remote.ITorqueService
import java.io.File
import java.io.FileNotFoundException
import kotlin.math.abs
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId

/**
 * Trip accounting from Torque trip distance (ff1204), time (ff1266)
 * and cumulative fuel (ff1271, liters), after verifying Torque metadata.
 * Until the cumulative PID is identified, retain the legacy MPG-derived fallback.
 * 012F fuel level is used solely for refill detection; no 010D or 015E.
 * Cached Torque trip values are read without requesting extra ECU polls.
 */
class FuelTracker(context: Context, service: TorqueService?) {
    data class Summary(val id: Long, val miles: Double, val gallons: Double?,
                       val seconds: Long, val mpg: Double?)
    private val app = context.applicationContext
    private val file = AtomicFile(File(app.filesDir, "Fuel-Tracker.json"))
    private val historyFile = AtomicFile(File(app.filesDir, "Fuel-Up-History.csv"))
    private val pidManager = PidDataManager.process
    private val pidCycle = pidManager.fuelCycle()
    private var rpmCursor = GaugePidCursor()
    private var fuelCursor = GaugePidCursor()
    private var state = load().also { migrateLegacyFuelAccounting(it); writeHistory(it) }
    private var lastSampleMs = 0L
    private val rollingMpg = RollingMpg()

    @Synchronized fun rollingValue(id: String): Double? {
        val recent = rollingMpg.value(SystemClock.elapsedRealtime()) ?: return null
        if (id == VirtualPid.ROLLING_MPG) return recent
        return rollingDifference(recent)
    }

    @Synchronized internal fun rollingDifference(recent: Double): Double? {
        val trip = trip3()
        val gallons = trip.optDouble("gallons", 0.0)
        val miles = trip.optDouble("mpgMiles", trip.optDouble("miles", 0.0))
        if (!gallons.isFinite() || gallons <= 0.0 || !miles.isFinite() || miles < 0.0) return null
        return (recent - miles / gallons).takeIf { it.isFinite() }
    }
    // Daily totals are independent of the tank and use the phone's local date.
    private fun daily(): JSONObject {
        val today = LocalDate.now().toString()
        val current = state.optJSONObject("daily")
        if (current != null && current.optString("date") == today) return current
        // Keep the Torque trip baselines when the local date changes. Torque
        // does not reset its session counters at midnight, and discarding these
        // baselines would silently lose the first post-midnight increment.
        val next = JSONObject().put("date", today).put("miles", 0.0)
            .put("seconds", 0.0).put("gallons", 0.0)
            .put("mpgMiles", 0.0)
        if (current != null) {
            listOf("tripBaselineMiles", "tripBaselineSeconds",
                "tripBaselineGallons", "tripFuelBaselineMiles").forEach { key ->
                if (current.has(key)) next.put(key, current.get(key))
            }
        }
        if (current != null) {
            next.put("rolloverFromDate", current.optString("date"))
            next.put("rolloverPreviousEpoch", current.optLong("tripSampleEpochMs", 0L))
        }
        return next.also {
            state.put("daily", it)
            DiagnosticLog.event("DAILY_TRIP_RESET", "date=$today")
            save()
        }
    }

    private fun trip3(): JSONObject = state.optJSONObject("trip3") ?: JSONObject()
        .put("miles", 0.0).put("seconds", 0.0).put("gallons", 0.0)
        .put("mpgMiles", 0.0).also { state.put("trip3", it) }

    @Synchronized fun resetTrip3() {
        state.put("trip3", JSONObject().put("miles", 0.0).put("seconds", 0.0)
            .put("gallons", 0.0).put("mpgMiles", 0.0)
            .put("startedAt", OffsetDateTime.now().toString())
            .put("fuelCutoffEpochMs", System.currentTimeMillis()))
        save()
        DiagnosticLog.event("TRIP3_RESET", "confirmed")
    }

    private fun averageSpeed(totals: JSONObject): Double {
        val miles = totals.optDouble("miles", 0.0)
        val seconds = totals.optDouble("seconds", 0.0)
        return if (miles.isFinite() && miles >= 0.0 && seconds.isFinite() && seconds > 0.0)
            miles * 3600.0 / seconds else 0.0
    }
    @Synchronized fun tankValue(id: String): Double =
        if (id == "VS_TANK_AVG_SPEED") averageSpeed(state) else 0.0

    @Synchronized fun trip3Value(id: String): Double {
        val trip = trip3()
        return when (id) {
            "VS_TRIP3_AVG_SPEED" -> averageSpeed(trip)
            "VS_TRIP3_DISTANCE" -> trip.optDouble("miles") / 0.621371192
            "VS_TRIP3_TIME" -> trip.optDouble("seconds")
            "VS_TRIP3_GALLONS" -> trip.optDouble("gallons")
            "VS_TRIP3_MPG" -> trip.optDouble("gallons").takeIf { it > 0.0 }
                ?.let { trip.optDouble("mpgMiles", trip.optDouble("miles")) / it } ?: 0.0
            else -> 0.0
        }
    }

    @Synchronized fun dailyValue(id: String): Double {
        val today = daily()
        return when (id) {
            "VS_DAILY_AVG_SPEED" -> averageSpeed(today)
            "VS_DAILY_DISTANCE" -> today.optDouble("miles") / 0.621371192
            "VS_DAILY_TIME" -> today.optDouble("seconds")
            "VS_DAILY_GALLONS" -> today.optDouble("gallons")
            "VS_DAILY_MPG" -> {
                val gallons = today.optDouble("gallons")
                if (gallons > 0.0) today.optDouble("mpgMiles", today.optDouble("miles")) / gallons else 0.0
            }
            else -> 0.0
        }
    }

    // One persisted Torque-session baseline is shared by Daily, Trip 3 and Tank.
    // The existing daily keys are mirrored for compatibility with older exports.
    private data class TripReading(val value: Double, val token: Long)
    private data class ObservedCounter(val reading: TripReading, val changedAt: Long)
    private val observedCounters = mutableMapOf<String, ObservedCounter>()
    private val fuelReadRecovery = FuelReadRecovery()
    private val stationaryDistanceHold = StationaryDistanceHold()
    private var resetCandidate: Pair<Long, Long>? = null
    private var partialSessionEstablished = false
    private var lastTripCheckpointMs = 0L
    private var flowPrevious: Pair<Long, Double>? = null
    private var flowSessionGallons = 0.0
    private var flowCoveredMs = 0L
    private var flowUnitFactor: Double? = null
    private var flowMetadataChecked = false
    private var lastComparison: String? = null
    private val maxFuelGallonsPerHour = 80.0
    private val tripCounterFreshnessMs = 15_000L
    private val maxSplitMs = 120_000L

    private fun accounting(): JSONObject {
        state.optJSONObject("tripAccounting")?.let { return it }
        val legacy = state.optJSONObject("daily")
        val result = JSONObject()
        if (legacy != null) {
            for (key in listOf("tripBaselineMiles", "tripBaselineSeconds",
                "tripBaselineGallons", "tripFuelBaselineMiles", "tripSampleEpochMs")) {
                if (legacy.has(key)) result.put(key, legacy.get(key))
            }
            if (legacy.has("tripBaselineGallons")) {
                result.put("fuelBaselineSeconds", legacy.optDouble("tripBaselineSeconds", 0.0))
                result.put("fuelBaselineEpochMs", legacy.optLong("tripSampleEpochMs", 0L))
            }
        }
        // Existing totals and completed tanks remain intact.
        if (!state.has("mpgMiles")) state.put("mpgMiles", state.optDouble("miles", 0.0))
        state.put("tripAccounting", result)
        return result
    }

    private fun readTripCounter(pid: String, value: Double?, token: Long, maximum: Double,
                                now: Long, wall: Long): TripReading? {
        val previous = observedCounters[pid]
        val result = try {
        if (value == null || !value.isFinite() || value < 0.0 || value > maximum || token <= 0L ||
            (token >= 1_000_000_000_000L && (wall - token > tripCounterFreshnessMs || token - wall > 5_000L))) {
            null
        } else if (previous != null && previous.reading.token == token) {
            // Unchanged cache may supply a stationary distance, but cannot
            // authenticate a changed value or indefinitely extend freshness.
            previous.reading.takeIf {
                it.value == value && now - previous.changedAt <= tripCounterFreshnessMs
            }
        } else {
            TripReading(value, token).also { observedCounters[pid] = ObservedCounter(it, now) }
        }
        } catch (_: Exception) { null }
        return result
    }

    private fun allowedFuel(seconds: Double): Double =
        maxFuelGallonsPerHour * (seconds.coerceAtLeast(0.0) + 5.0) / 3600.0 + 0.005

    private fun clearFuelAnchor(base: JSONObject) {
        for (key in listOf("tripBaselineGallons", "tripFuelBaselineMiles",
            "fuelBaselineSeconds", "fuelBaselineEpochMs", "fuelToken")) base.remove(key)
    }

    private fun clearPendingFuel(scope: JSONObject) {
        val pending = scope.optDouble("pendingFuelMiles", 0.0)
        if (pending > 0.0) {
            scope.put("unmatchedFuelMiles", scope.optDouble("unmatchedFuelMiles", 0.0) + pending)
        }
        scope.remove("pendingFuelMiles")
    }

    private fun clearPendingFuelAll(today: JSONObject) {
        clearPendingFuel(today)
        clearPendingFuel(trip3())
        clearPendingFuel(state)
    }

    private fun setFuelAnchor(base: JSONObject, gallons: Double, miles: Double,
                              seconds: Double, epoch: Long, token: Long) {
        base.put("tripBaselineGallons", gallons)
        base.put("tripFuelBaselineMiles", miles)
        base.put("fuelBaselineSeconds", seconds)
        base.put("fuelBaselineEpochMs", epoch)
        base.put("fuelToken", token)
    }

    // Only short, continuous intervals may be apportioned across a reset or
    // midnight. For an ambiguous longer crossing, omit that scope's increment.
    private fun fractionAfter(cutoff: Long, from: Long, to: Long, continuous: Boolean): Double {
        if (cutoff <= from || cutoff <= 0L) return 1.0
        if (cutoff >= to || from <= 0L || !continuous || to - from > maxSplitMs) return 0.0
        return (to - cutoff).toDouble() / (to - from).toDouble()
    }

    private fun distribute(scope: JSONObject, miles: Double, seconds: Double,
                           gallons: Double?, fuelFraction: Double, seedOnly: Boolean) {
        val priorMiles = scope.optDouble("miles", 0.0)
        if (!scope.has("mpgMiles")) scope.put("mpgMiles", priorMiles)
        val pending = scope.optDouble("pendingFuelMiles", 0.0) + miles
        scope.put("miles", priorMiles + miles)
        scope.put("seconds", scope.optDouble("seconds", 0.0) + seconds)
        scope.put("pendingFuelMiles", pending)
        if (seedOnly || (gallons != null && fuelFraction <= 0.0)) {
            // No defensible fuel allocation for the pending distance.
            clearPendingFuel(scope)
        } else if (gallons != null) {
            scope.put("gallons", scope.optDouble("gallons", 0.0) + gallons * fuelFraction)
            scope.put("mpgMiles", scope.optDouble("mpgMiles", 0.0) + pending)
            scope.remove("pendingFuelMiles")
            if (scope === state) scope.put("fuelRateSeen", true)
        }
    }

    private fun recordTrip(distance: TripReading, time: TripReading, fuel: TripReading?, derived: TripReading?,
                           wall: Long, now: Long) {
        val miles = distance.value
        val seconds = time.value
        val today = daily()
        val roadTrip = trip3()
        val base = accounting()
        val oldMiles = base.optDouble("tripBaselineMiles", Double.NaN)
        val oldSeconds = base.optDouble("tripBaselineSeconds", Double.NaN)
        val previousEpoch = base.optLong("tripSampleEpochMs", 0L)
        val known = oldMiles.isFinite() && oldSeconds.isFinite() && previousEpoch > 0L
        val distanceEpoch = base.optLong("distanceSampleEpochMs", previousEpoch)
        val timeEpoch = base.optLong("timeSampleEpochMs", previousEpoch)
        val distanceElapsed = (wall - distanceEpoch).coerceAtLeast(0L) / 1000.0
        val timeElapsed = (wall - timeEpoch).coerceAtLeast(0L) / 1000.0
        val elapsed = (wall - maxOf(distanceEpoch, timeEpoch)).coerceAtLeast(0L) / 1000.0
        val reset = known && (miles + 0.01 < oldMiles || seconds + 0.5 < oldSeconds)
        if (reset) {
            partialSessionEstablished = false
            val sampleKey = distance.token to time.token
            val candidate = resetCandidate
            if (candidate == null) {
                resetCandidate = sampleKey
                DiagnosticLog.event("DAILY_TRIP_SAMPLE_REJECTED", "reason=possible_reset")
                return
            }
            if (candidate == sampleKey) return
        } else resetCandidate = null

        // A long gap with counters that could belong to a completely new trip
        // is ambiguous. Rebase rather than count an unknown trip twice.
        val ambiguous = known && !reset && elapsed > 120.0 && seconds <= elapsed + 30.0
        val first = !known || ambiguous || wall < previousEpoch
        val includeFirst = reset && seconds <= 120.0 && miles <= 2.0 &&
            seconds <= elapsed + 30.0
        val milesDelta = if (includeFirst) miles else if (first || reset) 0.0 else (miles - oldMiles).coerceAtLeast(0.0)
        val secondsDelta = if (includeFirst) seconds else if (first || reset) 0.0 else (seconds - oldSeconds).coerceAtLeast(0.0)
        if (!first && !reset && (milesDelta > (distanceElapsed + 30.0) * 180.0 / 3600.0 ||
            secondsDelta > timeElapsed + 30.0)) {
            DiagnosticLog.event("DAILY_TRIP_SAMPLE_REJECTED",
                "reason=implausible_delta miles=$milesDelta seconds=$secondsDelta elapsed=$elapsed")
            return
        }

        val driving = base.optJSONObject("driving") ?: JSONObject().also { base.put("driving", it) }
        var from = previousEpoch
        if (reset || first) {
            clearPendingFuelAll(today)
            clearFuelAnchor(base)
            clearFuelAnchor(driving)
            if (includeFirst) {
                from = (wall - (seconds * 1000.0).toLong()).coerceAtMost(wall)
                // Fresh short sessions may include fuel before their first
                // accepted reading, including zero-distance remote starts.
                setFuelAnchor(base, 0.0, 0.0, 0.0, from, 0L)
                setFuelAnchor(driving, 0.0, 0.0, 0.0, from, 0L)
            }
            if (reset) {
                finishComparison()
                DiagnosticLog.event("DAILY_TRIP_RESET_DETECTED", "confirmed trip counters restarted includeFirst=$includeFirst")
            }
            else if (ambiguous) DiagnosticLog.event("FUEL_TRIP_BASELINE_REBASE", "reason=ambiguous_gap elapsedSeconds=$elapsed")
        }

        val continuous = known && !first && !reset || includeFirst
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dayCutoff = if (today.has("rolloverFromDate") || from < midnight) midnight else 0L
        val dayFraction = fractionAfter(dayCutoff, from, wall, continuous)
        if (today.has("rolloverFromDate")) {
            if (dayFraction in 0.0..1.0 && dayFraction > 0.0 && dayFraction < 1.0)
                DiagnosticLog.event("DAILY_MIDNIGHT_SPLIT", "fractionBefore=${1.0 - dayFraction}")
            else if (dayFraction == 0.0)
                DiagnosticLog.event("DAILY_MIDNIGHT_REBASE", "unverified interval")
            today.remove("rolloverFromDate")
            today.remove("rolloverPreviousEpoch")
        }

        val oldGallons = base.optDouble("tripBaselineGallons", Double.NaN)
        val oldFuelEpoch = base.optLong("fuelBaselineEpochMs", 0L)
        val oldFuelSeconds = base.optDouble("fuelBaselineSeconds", 0.0)
        val oldToken = base.optLong("fuelToken", 0L)
        var acceptedFuel: Double? = null
        var seedOnly = false
        if (fuel != null && fuel.token != oldToken) {
            val gallons = fuel.value
            val delta = if (oldGallons.isFinite()) gallons - oldGallons else 0.0
            // Fuel is consumed while stationary too. Wall time protects the
            // rate check if Torque trip time temporarily stops advancing.
            val budgetSeconds = if (oldGallons.isFinite()) maxOf(
                (seconds - oldFuelSeconds).coerceAtLeast(0.0),
                if (oldFuelEpoch > 0L) (wall - oldFuelEpoch).coerceAtLeast(0L) / 1000.0 else 0.0)
                else seconds
            val fromCurrentSession = !reset || fuel.token < 1_000_000_000_000L ||
                fuel.token >= from - 5_000L
            when {
                !fromCurrentSession ||
                    ((!oldGallons.isFinite() || reset) && gallons > allowedFuel(seconds)) ||
                    delta > allowedFuel(budgetSeconds) -> {
                    noteFuelReject("implausible_fuel", now,
                        "gallons=$gallons delta=$delta seconds=$seconds budgetSeconds=$budgetSeconds")
                }
                !oldGallons.isFinite() -> {
                    // No previous value: establish the new-source baseline
                    // without retroactively assigning unknown fuel.
                    setFuelAnchor(base, gallons, miles, seconds, wall, fuel.token)
                    seedOnly = true
                }
                delta < 0.0 -> {
                    noteFuelHold(delta, gallons, oldGallons, now)
                }
                else -> {
                    acceptedFuel = delta
                    setFuelAnchor(base, gallons, miles, seconds, wall, fuel.token)
                }
            }
        }

        val drivingFrom = driving.optLong("fuelBaselineEpochMs", from)
        var drivingDelta: Double? = null
        var drivingSeed = false
        if (derived != null) {
            val anchor = driving.optDouble("tripBaselineGallons", Double.NaN)
            val delta = derived.value - anchor
            val budget = maxOf((seconds - driving.optDouble("fuelBaselineSeconds", seconds)).coerceAtLeast(0.0),
                (wall - drivingFrom).coerceAtLeast(0L) / 1000.0)
            if (!anchor.isFinite()) {
                setFuelAnchor(driving, derived.value, miles, seconds, wall, derived.token)
                drivingSeed = true
            } else if (delta >= 0.0 && delta <= allowedFuel(budget)) {
                // A derived counter may change when either distance or MPG changes.
                // Retain the high-water anchor on negative revisions.
                drivingDelta = delta
                setFuelAnchor(driving, derived.value, miles, seconds, wall, derived.token)
            }
        }
        val fuelFrom = if (oldFuelEpoch > 0L) oldFuelEpoch else from
        val tripCutoff = roadTrip.optLong("fuelCutoffEpochMs", 0L)
        val tankCutoff = state.optLong("fuelCutoffEpochMs", 0L)
        // Daily's fuel interval may begin earlier than the last distance sample
        // when fuel data was temporarily absent. Split only verified short gaps.
        val distanceFrom = if (first || reset) from else distanceEpoch
        val timeFrom = if (first || reset) from else timeEpoch
        distribute(today, milesDelta * fractionAfter(dayCutoff, distanceFrom, wall, continuous),
            secondsDelta * fractionAfter(dayCutoff, timeFrom, wall, continuous), drivingDelta,
            fractionAfter(midnight, drivingFrom, wall, continuous), drivingSeed)
        if (!roadTrip.has("startedAt") && (milesDelta > 0.0 || secondsDelta > 0.0 || (acceptedFuel ?: 0.0) > 0.0))
            roadTrip.put("startedAt", OffsetDateTime.now().toString())
        distribute(roadTrip, milesDelta * fractionAfter(tripCutoff, distanceFrom, wall, continuous),
            secondsDelta * fractionAfter(tripCutoff, timeFrom, wall, continuous), drivingDelta,
            fractionAfter(tripCutoff, drivingFrom, wall, continuous), drivingSeed)
        distribute(state, milesDelta * fractionAfter(tankCutoff, distanceFrom, wall, continuous),
            secondsDelta * fractionAfter(tankCutoff, timeFrom, wall, continuous), acceptedFuel,
            fractionAfter(tankCutoff, fuelFrom, wall, continuous), seedOnly)

        // Tiny backwards jitter is neither a new session nor new distance.
        base.put("tripBaselineMiles", if (first || reset) miles else maxOf(miles, oldMiles))
        base.put("tripBaselineSeconds", if (first || reset) seconds else maxOf(seconds, oldSeconds))
        base.put("tripSampleEpochMs", wall)
        base.put("distanceSampleEpochMs", wall)
        base.put("timeSampleEpochMs", wall)
        partialSessionEstablished = true
        if (!first && !reset || includeFirst) {
            logBackgroundCounterStart("trip_distance", distance.token, milesDelta)
            logBackgroundCounterStart("trip_time", time.token, secondsDelta)
        }
        if (acceptedFuel != null && fuel != null)
            logBackgroundCounterStart("tank_fuel", fuel.token, acceptedFuel)
        if (drivingDelta != null && derived != null)
            logBackgroundCounterStart("daily_trip3_fuel", derived.token, drivingDelta)
        for (key in listOf("tripBaselineMiles", "tripBaselineSeconds", "tripBaselineGallons",
            "tripFuelBaselineMiles", "tripSampleEpochMs")) {
            if (base.has(key)) today.put(key, base.get(key)) else today.remove(key)
        }
        resetCandidate = null
        if (reset || first || lastTripCheckpointMs == 0L || now - lastTripCheckpointMs >= 60_000L) {
            save()
            lastTripCheckpointMs = now
        }
    }

    /**
     * Advance independently qualified counters without waiting for a stationary
     * distance token. Never seed or confirm a trip reset from partial evidence.
     * Each advancing axis retains its own persisted anchor and interval.
     */
    private fun recordPartialTrip(distance: TripReading?, time: TripReading?,
                                  fuel: TripReading?, derived: TripReading?, wall: Long, now: Long) {
        if (!partialSessionEstablished || resetCandidate != null ||
            lastSampleMs == 0L || now - lastSampleMs !in 0L..120_000L) return
        val base = accounting()
        val previousEpoch = base.optLong("tripSampleEpochMs", 0L)
        val oldMiles = base.optDouble("tripBaselineMiles", Double.NaN)
        val oldSeconds = base.optDouble("tripBaselineSeconds", Double.NaN)
        if (!oldMiles.isFinite() || !oldSeconds.isFinite() || previousEpoch <= 0L) return
        // A reset is a session-level decision, not an independent counter delta.
        if ((distance != null && distance.value + 0.01 < oldMiles) ||
            (time != null && time.value + 0.5 < oldSeconds) ||
            (fuel != null && base.optDouble("tripBaselineGallons", Double.NaN).let {
                it.isFinite() && fuel.value < it
            })) {
            partialSessionEstablished = false
            DiagnosticLog.event("FUEL_PARTIAL_HOLD", "reason=possible_counter_reset")
            return
        }
        val distanceFrom = base.optLong("distanceSampleEpochMs", previousEpoch)
        val timeFrom = base.optLong("timeSampleEpochMs", previousEpoch)
        val dm = distance?.let { FuelIndependentDelta.advance(oldMiles, it.value,
            distanceFrom, wall, 180.0 / 3600.0, 30.0) }
        val dt = time?.let { FuelIndependentDelta.advance(oldSeconds, it.value,
            timeFrom, wall, 1.0, 30.0) }
        val fuelFrom = base.optLong("fuelBaselineEpochMs", previousEpoch)
        val oldFuel = base.optDouble("tripBaselineGallons", Double.NaN)
        val acceptedFuel = fuel?.takeIf { it.token != base.optLong("fuelToken", 0L) }
            ?.let {
                val delta = it.value - oldFuel
                if (oldFuel.isFinite() && wall >= fuelFrom && delta >= 0.0 &&
                    delta <= allowedFuel((wall - fuelFrom) / 1000.0)) delta else null
            }
        val driving = base.optJSONObject("driving")
        val drivingFrom = driving?.optLong("fuelBaselineEpochMs", previousEpoch) ?: previousEpoch
        val drivingAnchor = driving?.optDouble("tripBaselineGallons", Double.NaN) ?: Double.NaN
        val drivingDelta = derived?.let {
            val delta = it.value - drivingAnchor
            if (drivingAnchor.isFinite() && wall >= drivingFrom && delta >= 0.0 &&
                delta <= allowedFuel((wall - drivingFrom) / 1000.0)) delta else null
        }
        if (dm == null && dt == null && acceptedFuel == null && drivingDelta == null) return
        val today = daily()
        val roadTrip = trip3()
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tripCutoff = roadTrip.optLong("fuelCutoffEpochMs", 0L)
        val tankCutoff = state.optLong("fuelCutoffEpochMs", 0L)
        fun apply(scope: JSONObject, cutoff: Long, gallons: Double?, fuelEpoch: Long) {
            distribute(scope, (dm ?: 0.0) * fractionAfter(cutoff, distanceFrom, wall, true),
                (dt ?: 0.0) * fractionAfter(cutoff, timeFrom, wall, true),
                gallons, fractionAfter(cutoff, fuelEpoch, wall, true), false)
        }
        apply(today, midnight, drivingDelta, drivingFrom)
        apply(roadTrip, tripCutoff, drivingDelta, drivingFrom)
        apply(state, tankCutoff, acceptedFuel, fuelFrom)
        if (dm != null) {
            logBackgroundCounterStart("trip_distance", distance!!.token, dm)
            base.put("tripBaselineMiles", maxOf(oldMiles, distance!!.value))
            base.put("distanceSampleEpochMs", wall)
        }
        if (dt != null) {
            logBackgroundCounterStart("trip_time", time!!.token, dt)
            base.put("tripBaselineSeconds", maxOf(oldSeconds, time!!.value))
            base.put("timeSampleEpochMs", wall)
        }
        val miles = base.optDouble("tripBaselineMiles")
        val seconds = base.optDouble("tripBaselineSeconds")
        if (acceptedFuel != null && fuel != null) {
            setFuelAnchor(base, fuel.value, miles, seconds, wall, fuel.token)
            logBackgroundCounterStart("tank_fuel", fuel.token, acceptedFuel)
        }
        if (drivingDelta != null && driving != null && derived != null) {
            setFuelAnchor(driving, derived.value, miles, seconds, wall, derived.token)
            logBackgroundCounterStart("daily_trip3_fuel", derived.token, drivingDelta)
        }
        for (key in listOf("tripBaselineMiles", "tripBaselineSeconds", "tripBaselineGallons",
            "tripFuelBaselineMiles", "tripSampleEpochMs")) {
            if (base.has(key)) today.put(key, base.get(key)) else today.remove(key)
        }
        if (lastTripCheckpointMs == 0L || now - lastTripCheckpointMs >= 60_000L) {
            DiagnosticLog.event("FUEL_PARTIAL_ACCOUNTING",
                "distanceDelta=$dm timeDelta=$dt directGallons=$acceptedFuel derivedGallons=$drivingDelta")
            save()
            lastTripCheckpointMs = now
        }
    }

    private var lastFuelRejectMs: Long? = null
    private fun noteFuelReject(reason: String, now: Long, details: String) {
        val previous = lastFuelRejectMs
        if (previous == null || now - previous >= 60_000L) {
            lastFuelRejectMs = now
            DiagnosticLog.event("FUEL_CUMULATIVE_REJECTED", "reason=$reason $details")
        }
    }

    private var fuelMetadataVerified = false
    private var lastFuelMetadataCheckMs: Long? = null
    private var lastFuelSourceReportMs: Long? = null
    private var holdCount = 0
    private var holdStartedMs = 0L
    private var holdWorst = 0.0

    private fun noteFuelHold(delta: Double, current: Double, baseline: Double, now: Long) {
        if (holdCount == 0) holdStartedMs = now
        holdCount++
        holdWorst = minOf(holdWorst, delta)
        if (holdCount == 1 || now - holdStartedMs >= 60_000L) {
            DiagnosticLog.event("DAILY_TRIP_FUEL_HOLD",
                "count=$holdCount durationMs=${now - holdStartedMs} worstDelta=$holdWorst current=$current baseline=$baseline source=${state.optString("tripFuelSource")}")
            if (holdCount > 1) {
                holdCount = 0
                holdWorst = 0.0
            }
        }
    }

    // The PID ID differs in older Torque inventories. Verify the actual API's
    // long name and raw unit before interpreting any reading as liters.
    private fun useCumulativeFuel(ts: ITorqueService, now: Long): Boolean {
        if (fuelMetadataVerified) return true
        val last = lastFuelMetadataCheckMs
        if (last != null && now - last < 30_000L) return false
        lastFuelMetadataCheckMs = now
        val fields = try {
            pidManager.fuel.metadata(ts, "ff1271,0")?.split(",")
        } catch (_: Exception) { null }
        val name = fields?.getOrNull(0)?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        val unit = fields?.getOrNull(2)?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        fuelMetadataVerified = name.contains("fuel") &&
            (name.contains("used") || name.contains("consum")) &&
            (name.contains("trip") || name.contains("session")) &&
            unit in setOf("l", "liter", "liters", "litre", "litres")
        DiagnosticLog.event("FUEL_CUMULATIVE_PID_CHECK",
            "pid=ff1271,0 verified=$fuelMetadataVerified name=$name unit=$unit")
        return fuelMetadataVerified
    }

    private fun selectFuelSource(direct: Boolean) {
        val source = if (direct) "ff1271_liters" else "ff1205_derived"
        // Old files without a source marker contain the legacy derived baseline.
        val previous = state.optString("tripFuelSource", "ff1205_derived")
        if (source == previous) return
        val today = daily()
        clearFuelAnchor(accounting())
        clearPendingFuel(state)
        today.remove("tripBaselineGallons")
        today.remove("tripFuelBaselineMiles")
        state.put("tripFuelSource", source)
        DiagnosticLog.event("FUEL_SOURCE_CHANGE", "old=$previous new=$source")
        save()
    }

    private var candidate: Double? = null
    private var candidateCount = 0
    private var candidateBaseline: Double? = null
    private var candidateStableSinceMs = 0L
    private var candidateLastFreshMs = 0L
    private var observedEngineOff = false
    private var engineStartedMs = 0L
    private var lastRpmToken = 0L
    private val refillStabilityMs = 60_000L
    private val justStartedWindowMs = 30_000L
    private val refillRiseTolerance = 0.5
    private var warnedNoFuelTimestamp = false
    @Volatile private var latest: Summary? = null

    private fun emptyState(): JSONObject = JSONObject().put("schema", 3)
        .put("miles", 0.0).put("gallons", 0.0).put("seconds", 0L)
        .put("fuelRateValid", true).put("fuelRateSeen", false)
        .put("completed", JSONArray())

    private fun load(): JSONObject = try {
        val bytes = try {
            file.openRead().use { it.readBytes() }.also {
                DiagnosticLog.event("FUEL_TRACKER_SOURCE", "private")
            }
        } catch (_: FileNotFoundException) {
            DiagnosticLog.event("FUEL_TRACKER_PRIVATE_MISSING")
            if (!PublicDocuments.linkedFuelDocument(app, "Fuel-Tracker.json")) {
                DiagnosticLog.event("FUEL_TRACKER_LINK_MISSING")
                throw IllegalStateException("Select existing Fuel-Tracker.json in phone Settings")
            }
            PublicDocuments.readFuelDocument(app, "Fuel-Tracker.json")
                ?.also { DiagnosticLog.event("FUEL_TRACKER_SOURCE", "linked_documents") }
                ?: throw IllegalStateException("Linked Fuel-Tracker.json cannot be read")
        }
        JSONObject(String(bytes, Charsets.UTF_8)).also {
            require(it.has("miles") && it.has("seconds") && it.optJSONArray("completed") != null) {
                "Incomplete fuel tracker state"
            }
        }
    } catch (e: Exception) {
        // Never replace a damaged or unreadable tank with an empty one.
        DiagnosticLog.event("FUEL_TRACKER_LOAD_ERROR", e.javaClass.simpleName + " " + e.message)
        throw IllegalStateException("Cannot recover Fuel-Tracker.json; existing data preserved", e)
    }


    /** Keep prior unverified raw-PID totals for audit, but never mix them with
     * Torque trip totals; doing so would produce a misleading tank MPG. */
    private fun migrateLegacyFuelAccounting(source: JSONObject) {
        if (source.optInt("schema", 2) >= 3) return
        source.put("legacyRawPidMiles", source.optDouble("miles"))
        source.put("legacyRawPidSeconds", source.optLong("seconds"))
        source.put("legacyRawPidGallons", source.optDouble("gallons"))
        source.put("miles", 0.0)
        source.put("seconds", 0L)
        source.put("gallons", 0.0)
        source.put("fuelRateValid", true)
        source.put("fuelRateSeen", false)
        source.put("schema", 3)
        DiagnosticLog.event("FUEL_TRACKER_MIGRATED", "Legacy raw-PID totals preserved separately")
        val bytes = source.toString(2).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
            try { PublicDocuments.write(app, PublicDocuments.ROOT, "Fuel-Tracker.json", "application/json", bytes) }
            catch (e: Exception) { DiagnosticLog.event("FUEL_PUBLIC_TRACKER_ERROR", e.javaClass.simpleName) }
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    /**
     * Completed tank JSON remains the atomic recovery journal. CSV is a separate,
     * rebuildable user-readable history. Rebuild at startup and after each refill:
     * an interrupted CSV write cannot lose or duplicate completed tank records.
     */
    private fun writeHistory(source: JSONObject) {
        val completed = source.getJSONArray("completed")
        val csv = StringBuilder("Fuel-Up ID,Date (UTC),Miles,Gallons,MPG,Driving Seconds,Fuel Before (%),Fuel After (%)\r\n")
        val seen = HashSet<Long>()
        for (i in 0 until completed.length()) {
            val tank = completed.getJSONObject(i)
            val id = tank.getLong("id")
            if (!seen.add(id)) continue
            val gallons = if (tank.isNull("gallons") || !tank.has("gallons")) null else tank.getDouble("gallons")
            val miles = tank.getDouble("miles")
            val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }.format(java.util.Date(id))
            val cells = listOf(
                id.toString(), date, miles.toString(), gallons?.toString() ?: "",
                gallons?.takeIf { it > 0.0 }?.let { (tank.optDouble("mpgMiles", miles) / it).toString() } ?: "",
                tank.getLong("seconds").toString(),
                if (tank.has("beforeLevel")) tank.getDouble("beforeLevel").toString() else "",
                if (tank.has("afterLevel")) tank.getDouble("afterLevel").toString() else ""
            )
            csv.append(cells.joinToString(",")).append("\r\n")
        }
        val stream = historyFile.startWrite()
        try {
            stream.write(csv.toString().toByteArray(Charsets.UTF_8))
            historyFile.finishWrite(stream)
            // Public copy for Files/Excel; private CSV and JSON remain recovery sources.
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                try {
                    PublicDocuments.write(app, PublicDocuments.ROOT, "Fuel-Up-History.csv",
                        "text/csv", csv.toString().toByteArray(Charsets.UTF_8))
                } catch (e: Exception) {
                    DiagnosticLog.event("FUEL_PUBLIC_HISTORY_ERROR", e.javaClass.simpleName)
                }
            }
        } catch (e: Exception) {
            historyFile.failWrite(stream)
            throw e
        }
    }

    private fun save() {
        val bytes = state.toString(2).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
            try {
                PublicDocuments.write(app, PublicDocuments.ROOT, "Fuel-Tracker.json",
                    "application/json", bytes)
                val actual = PublicDocuments.readFuelDocument(app, "Fuel-Tracker.json")
                if (actual == null || !actual.contentEquals(bytes)) {
                    DiagnosticLog.event("FUEL_PUBLIC_VERIFY_ERROR",
                        "readback_mismatch expected=${bytes.size} actual=${actual?.size ?: -1}")
                }
            } catch (e: Exception) {
                DiagnosticLog.event("FUEL_PUBLIC_SAVE_ERROR",
                    e.javaClass.simpleName + " " + (e.message ?: ""))
            }
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private var backgroundTorque: TorqueService? = null
    private var dashboardTorque: TorqueService? = service
    private var loggedFuelOwner: FuelSourcePolicy.Owner? = null
    private val loggedBackgroundCounters = mutableSetOf<String>()

    private fun logBackgroundCounterStart(op: String, token: Long, delta: Double) {
        if (loggedFuelOwner == FuelSourcePolicy.Owner.BACKGROUND && loggedBackgroundCounters.add(op))
            DiagnosticLog.event("BACKGROUND_OP_START", "op=$op stage=first_accepted_delta token=$token delta=$delta")
    }
    private val remoteStartEstimate = RemoteStartFuelEstimate()
    private var remoteEpoch = 0L
    private var remotePrior = EngineSessionHistory.Checkpoint()
    private var remoteRuntimeStart = 0L
    private var remoteSawOff = false
    private var remoteRuntimeRejected = false
    private var remoteCandidate: RemoteStartFuelEstimate.Result? = null
    private var remoteTankBase = 0.0
    private var remoteDailyBase = 0.0
    private var remoteTripBase = 0.0
    private var remoteDay = ""
    private var remoteTankCutoff = 0L
    private var remoteTripCutoff = 0L
    private var remoteStationary = true
    private var remoteStationarySeen = false
    private val runtimeStartupMotion = RemoteStartStartupMotion()
    private var runtimeFuelToken = 0L
    private var runtimeFuelReportedToken = 0L
    private var runtimeUnknownSeen = false
    private var runtimeFirstRunningWall = 0L

    data class RemoteSummary(val count: Int, val durationMs: Long, val gallons: Double, val id: Long = 0L)

    @Synchronized fun remoteSummary(): RemoteSummary = RemoteSummary(
        state.optInt("remoteStartCount"), state.optLong("remoteStartDurationMs"),
        state.optDouble("remoteStartGallons", 0.0))

    @Synchronized fun pendingRemoteSummary(): RemoteSummary? {
        val pending = state.optJSONObject("remoteStartPending") ?: return null
        return RemoteSummary(pending.optInt("count"), pending.optLong("durationMs"),
            pending.optDouble("gallons", 0.0), pending.optLong("id"))
    }

    @Synchronized fun acknowledgeRemote(id: Long) {
        if (state.optJSONObject("remoteStartPending")?.optLong("id") != id) return
        state.remove("remoteStartPending")
        save()
    }

    private fun beginRemote(epoch: Long) {
        remoteEpoch = epoch
        originalEpoch = epoch
        evidenceChecked = false
        savedEvidence = false
        runtimeMotionQualified = false
        remotePrior = EngineSessionHistory.beforeConnection(epoch)
        remoteRuntimeStart = 0L
        remoteSawOff = false
        remoteRuntimeRejected = false
        remoteCandidate = null
        DiagnosticLog.event("REMOTE_START_SESSION", "epoch=$epoch priorRunningAt=${remotePrior.runningAt} priorStoppedAt=${remotePrior.stoppedAt} priorRuntimeStart=${remotePrior.runtimeStartAt} fallbackEligible=${remotePrior.fallbackEligible(epoch)}")
        remoteStationary = true
        remoteStationarySeen = false
        runtimeStartupMotion.reset()
        runtimeFuelToken = 0L
        runtimeFuelReportedToken = 0L
        runtimeUnknownSeen = false
        runtimeFirstRunningWall = 0L
        remoteTankBase = state.optDouble("gallons", 0.0)
        remoteDailyBase = daily().optDouble("gallons", 0.0)
        remoteTripBase = trip3().optDouble("gallons", 0.0)
        remoteDay = LocalDate.now().toString()
        remoteTankCutoff = state.optLong("fuelCutoffEpochMs")
        remoteTripCutoff = trip3().optLong("fuelCutoffEpochMs")
    }

    // Keep the original first-fuel boundary across a short process replacement.
    // Revalidate physical session identity and accounting cutoffs before use.
    private val startupPrefs by lazy { app.getSharedPreferences("remote_start_evidence", 0) }
    private var evidenceChecked = false
    private var runtimeMotionQualified = false
    private fun resumeEvidence(start: Long, wall: Long) {
        if (evidenceChecked || remoteSawOff) return
        evidenceChecked = true
        val saved = startupPrefs.getString("pending", null) ?: return
        val p = runCatching { JSONObject(saved) }.getOrNull() ?: return
        val fuel = p.optLong("fuel")
        if (!RemoteStartStartupMotion.resume(p.optLong("start"), start, fuel, wall,
                state.optLong("remoteStartLastAppliedStartWall")) ||
            fuel > remoteEpoch || p.optLong("epoch") >= remoteEpoch ||
            p.optString("day") != remoteDay || p.optLong("tankCut") != remoteTankCutoff ||
            p.optLong("tripCut") != remoteTripCutoff || remotePrior.stoppedAt >= p.optLong("epoch")) return
        remotePrior = EngineSessionHistory.Checkpoint(p.optLong("running"),p.optLong("stop"),p.optLong("prior"))
        runtimeFuelToken = fuel
        runtimeFirstRunningWall = p.optLong("rpm")
        runtimeUnknownSeen = p.optBoolean("unknown")
        remoteTankBase = p.optDouble("tank",remoteTankBase)
        remoteDailyBase = p.optDouble("daily",remoteDailyBase)
        remoteTripBase = p.optDouble("trip",remoteTripBase)
        runtimeStartupMotion.reset()
        runtimeStartupMotion.observe(p.optBoolean("stationary"),false,true)
        originalEpoch = p.optLong("epoch")
        DiagnosticLog.event("REMOTE_START_RESUMED","epoch=$remoteEpoch original=$originalEpoch fuel=$fuel")
    }
    private var originalEpoch = 0L
    private var savedEvidence = false
    private fun preserveEvidence(start: Long) {
        if (savedEvidence || remoteSawOff || remoteRuntimeRejected ||
            runtimeStartupMotion.motion == RemoteStartStartupMotion.Motion.MOVING) return
        val p = JSONObject().put("start",start).put("epoch",originalEpoch).put("fuel",runtimeFuelToken)
            .put("running",remotePrior.runningAt).put("stop",remotePrior.stoppedAt).put("prior",remotePrior.runtimeStartAt)
            .put("rpm",runtimeFirstRunningWall).put("unknown",runtimeUnknownSeen)
            .put("stationary",runtimeStartupMotion.stationaryAtFuel).put("day",remoteDay)
            .put("tankCut",remoteTankCutoff).put("tripCut",remoteTripCutoff)
            .put("tank",remoteTankBase).put("daily",remoteDailyBase).put("trip",remoteTripBase)
        startupPrefs.edit().putString("pending",p.toString()).apply()
        savedEvidence = true
    }

    private fun settleRemote(runtimeConfirmed: Boolean = false) {
        val result = remoteCandidate
        val epoch = remoteEpoch
        if (!runtimeConfirmed) remoteEpoch = 0L
        remoteCandidate = null
        if (result == null) return
        val priorStop = remotePrior.qualifiedStop
        if (remoteSawOff || remoteRuntimeRejected || (!runtimeConfirmed && !remoteStationarySeen) ||
            (!runtimeConfirmed && (priorStop == null || remoteRuntimeStart != 0L || runtimeFuelReportedToken != 0L)) ||
            !remotePrior.canCompensate(epoch, state.optLong("remoteStartLastAppliedStopWall"),
                remoteRuntimeStart, state.optLong("remoteStartLastAppliedStartWall"))) {
            DiagnosticLog.event("REMOTE_START_REJECTED", "epoch=$epoch reason=unqualified_or_already_accounted priorRunningAt=${remotePrior.runningAt} priorStoppedAt=${remotePrior.stoppedAt} sawOff=$remoteSawOff runtimeRejected=$remoteRuntimeRejected stationarySeen=$remoteStationarySeen")
            return
        }
        if (!result.runningConfirmed ||
            !(if (runtimeConfirmed) runtimeMotionQualified else remoteStationary) ||
            result.durationMs < EngineRuntimeEvidence.SIGNIFICANT_MS || epoch <= state.optLong("remoteStartLastAppliedEpoch") ||
            remoteTankCutoff != state.optLong("fuelCutoffEpochMs") ||
            remoteDay != LocalDate.now().toString() ||
            remoteTripCutoff != trip3().optLong("fuelCutoffEpochMs")) return
        // The entire session's accepted fuel is a conservative upper bound on
        // recovered startup fuel. Do not credit a gap already covered by it.
        val estimate = result.gallons
        fun net(scope: JSONObject, baseline: Double): Double =
            (estimate - (scope.optDouble("gallons", 0.0) - baseline).coerceAtLeast(0.0))
                .coerceAtLeast(0.0)
        val tank = net(state, remoteTankBase)
        val day = net(daily(), remoteDailyBase)
        val trip = net(trip3(), remoteTripBase)
        if (!runtimeConfirmed && tank <= 0.0 && day <= 0.0 && trip <= 0.0) return
        val next = JSONObject(state.toString())
        fun add(scope: JSONObject, gallons: Double) {
            scope.put("gallons", scope.optDouble("gallons", 0.0) + gallons)
        }
        add(next, tank)
        add(next.getJSONObject("daily"), day)
        add(next.getJSONObject("trip3"), trip)
        if (tank > 0.0) next.put("fuelRateSeen", true)
        next.put("remoteStartLastAppliedEpoch", epoch)
        // A runtime-established session may have no confirmed prior stop.
        // Never invent a stop or erase an already-consumed stop checkpoint.
        if (priorStop != null) next.put("remoteStartLastAppliedStopWall", priorStop)
        if (remoteRuntimeStart > 0L) next.put("remoteStartLastAppliedStartWall", remoteRuntimeStart)
        next.put("remoteStartCount", next.optInt("remoteStartCount") + 1)
        next.put("remoteStartDurationMs", next.optLong("remoteStartDurationMs") + result.durationMs)
        next.put("remoteStartGallons", next.optDouble("remoteStartGallons", 0.0) + tank)
        val pending = next.optJSONObject("remoteStartPending") ?: JSONObject()
        pending.put("id", epoch)
            .put("count", pending.optInt("count") + 1)
            .put("durationMs", pending.optLong("durationMs") + result.durationMs)
            .put("gallons", pending.optDouble("gallons", 0.0) + tank)
        next.put("remoteStartPending", pending)
        val previous = state
        state = next
        try { save() } catch (e: Exception) { state = previous; throw e }
        startupPrefs.edit().remove("pending").apply()
        IgnitionDiagnostics.appliedEpoch = epoch
        DiagnosticLog.event("REMOTE_START_FUEL_APPLIED",
            "epoch=$epoch reason=${result.reason} durationMs=${result.durationMs} estimate=$estimate tank=$tank daily=$day trip3=$trip")
    }

    private fun logRemoteStart(result: RemoteStartFuelEstimate.Result?) {
        if (result == null) return
        if (result.runningConfirmed && result.durationMs > 0L && result.connectionEpoch == remoteEpoch)
            remoteCandidate = result
        DiagnosticLog.event("REMOTE_START_FUEL_ESTIMATE",
            "reason=${result.reason} durationMs=${result.durationMs} provisionalGallons=${result.gallons} " +
                "runningConfirmed=${result.runningConfirmed} recoveredCumulativeGallons=${result.recoveredGallons} accounting=diagnostic_only")
    }

    @Synchronized fun setTorqueSources(background: TorqueService?, dashboard: TorqueService?) {
        backgroundTorque = background
        dashboardTorque = dashboard
    }

    // Retained for callers using a standalone tracker.
    @Synchronized fun useTorqueService(source: TorqueService) {
        setTorqueSources(null, source)
    }

    private fun connectedApi(source: TorqueService?): ITorqueService? {
        val api = source?.torqueService ?: return null
        return api.takeIf { runCatching { it.isConnectedToECU }.getOrDefault(false) }
    }

    @Synchronized fun workerRunning(): Boolean = pidCycle.running()

    @Synchronized fun start() {
        if (workerRunning() || !FuelMonitor.workerPermitted()) return
        pidCycle.start(::sample)
    }

    private fun finishComparison() {
        lastComparison?.let { DiagnosticLog.event("FUEL_METHOD_COMPARE_END", it) }
        lastComparison = null
        flowPrevious = null
        flowSessionGallons = 0.0
        flowCoveredMs = 0L
        flowMetadataChecked = false
    }

    @Synchronized fun stop() {
        logRemoteStart(remoteStartEstimate.finish("tracker_stop"))
        remoteStartEstimate.reset()
        rollingMpg.clear()
        finishComparison()
        pidCycle.stop()
        // Persist the latest confirmed baseline and tank counters on normal stop.
        save()
        lastSampleMs = 0L
        observedCounters.clear()
        stationaryDistanceHold.clear()
        fuelReadRecovery.reset()
        resetCandidate = null
        partialSessionEstablished = false
        candidate = null
        candidateCount = 0
        candidateBaseline = null
        candidateStableSinceMs = 0L
        candidateLastFreshMs = 0L
        observedEngineOff = false
        engineStartedMs = 0L
        lastRpmToken = 0L
        rpmCursor = GaugePidCursor()
        fuelCursor = GaugePidCursor()
        warnedNoFuelTimestamp = false
    }

    @Synchronized fun close() {
        stop()
        pidCycle.close()
    }

    @Synchronized fun pendingSummary(): Summary? = latest ?: run {
        val obj = state.optJSONObject("pending") ?: return@run null
        summaryFromJson(obj).also { latest = it }
    }

    // Manual preview uses current accumulated data; never alters tank history or pending state.
    @Synchronized fun previewSummary(): Summary {
        val gallons = if (state.optBoolean("fuelRateValid", true) &&
            state.optBoolean("fuelRateSeen", false)) state.optDouble("gallons") else null
        val miles = state.optDouble("miles")
        return Summary(-1L, miles, gallons, state.optLong("seconds"),
            gallons?.takeIf { it > 0.0 }?.let { state.optDouble("mpgMiles", miles) / it })
    }

    @Synchronized fun acknowledge(id: Long) {
        if (state.optJSONObject("pending")?.optLong("id") == id) {
            val queue = state.optJSONArray("pendingQueue")
            if (queue != null && queue.length() > 0) {
                val remaining = JSONArray()
                for (i in 0 until queue.length()) if (queue.getJSONObject(i).optLong("id") != id) remaining.put(queue.getJSONObject(i))
                state.put("pendingQueue", remaining)
                if (remaining.length() > 0) state.put("pending", remaining.getJSONObject(0)) else state.remove("pending")
            } else state.remove("pending")
            save()
            latest = null
            DiagnosticLog.event("FUEL_TANK_ACKNOWLEDGED", "id=$id")
        }
    }

    private fun summaryFromJson(o: JSONObject): Summary {
        val gallons = if (o.isNull("gallons") || !o.has("gallons")) null else o.getDouble("gallons")
        return Summary(o.getLong("id"), o.getDouble("miles"), gallons,
            o.getLong("seconds"), gallons?.takeIf { it > 0.0 }?.let { o.optDouble("mpgMiles", o.getDouble("miles")) / it })
    }

    @Synchronized fun armRemoteStartAfterDisconnect() {
        remoteStartEstimate.disconnected(SystemClock.elapsedRealtime())
        DiagnosticLog.event("REMOTE_START_ARMED", "reason=disconnect_before_tracker_attachment")
    }

    @Synchronized fun suspendDisconnected() {
        pidCycle.stop()
        logRemoteStart(remoteStartEstimate.disconnected(SystemClock.elapsedRealtime()))
        settleRemote()
        partialSessionEstablished = false
        stationaryDistanceHold.clear()
        fuelReadRecovery.reset()
        rollingMpg.clear()
        finishComparison()
        lastSampleMs = 0L
        save()
    }

    private var nativeStarted = false
    private var nativeLast = -1L

    private fun derivedFuel(distance: TripReading?, mpg: TripReading?): TripReading? =
        if (distance != null && mpg != null && mpg.value > 0.0)
            TripReading(distance.value / mpg.value,mpg.token) else null

    private fun miles(km: Double, token: Long) = TripReading(km * 0.621371192,token)
    private fun gallons(liters: Double, token: Long) = TripReading(liters / 3.785411784,token)

    private fun resetProvider() {
        clearPendingFuelAll(daily())
        partialSessionEstablished = false
        resetCandidate = null
        stationaryDistanceHold.clear()
        observedCounters.clear()
        fuelReadRecovery.reset()
        rollingMpg.clear()
        pidManager.fuel.clearProjection()
        lastTripCheckpointMs = 0L
    }

    @Synchronized internal fun nativeBatch(parts: List<NativeAccounting.Counters>, offset: Long,
                                           finish: Boolean) {
        try {
            for (p in parts) {
                if (p.elapsed <= nativeLast) continue
                if (!nativeStarted) {
                    resetProvider()
                    NativeTotals.resetAnchors(state,daily())
                    state.put("nativeTripActive",true)
                    nativeStarted = true
                    DiagnosticLog.event("NATIVE_FUEL_START","Shared trip counter accounting")
                }
                nativeLast = p.elapsed
                if (p.seed) {
                    // Uncovered distance cannot be charged to the next valid fuel interval.
                    clearPendingFuelAll(daily())
                    clearFuelAnchor(accounting())
                    accounting().remove("driving")
                }
                val wall = offset+p.elapsed
                val token = p.rateAt?.let { offset+it } ?: wall
                val direct = p.liters?.let { gallons(it,token) }
                // Native MPG covers only the distance with measured flow.
                val derived = derivedFuel(miles(p.coveredKm,token),p.mpg?.let { TripReading(it,token) })
                recordTrip(miles(p.km,wall),TripReading(p.seconds,wall),direct,derived,wall,p.elapsed)
            }
        } finally {
            if (finish && nativeStarted) {
                nativeStarted = false
                nativeLast = -1L
                resetProvider()
                NativeTotals.resumeTorque(state,daily())
                save()
                DiagnosticLog.event("NATIVE_FUEL_SAVE","Shared totals saved and session anchors cleared")
            }
        }
    }

    @Synchronized private fun sample(token: Long) {
        if (NativeFeed.active || nativeStarted) return
        if (!pidCycle.current(token)) return
        if (state.optBoolean("nativeTripActive",false)) {
            resetProvider()
            NativeTotals.resumeTorque(state,daily())
            save()
        }
        val now = SystemClock.elapsedRealtime()
        if (lastSampleMs != 0L && now - lastSampleMs !in 0L..120_000L) partialSessionEstablished = false
        // Choose once per sample, on the sampler thread. Dashboard visibility alone
        // never transfers ownership; only loss of the background ECU connection does.
        val selection = FuelSourcePolicy.select(
            { connectedApi(backgroundTorque) },
            { connectedApi(dashboardTorque) }
        )
        if (loggedFuelOwner != selection.owner) {
            DiagnosticLog.event("FUEL_ACQUISITION_OWNER",
                "old=${loggedFuelOwner ?: "START"} new=${selection.owner}")
            loggedFuelOwner = selection.owner
            loggedBackgroundCounters.clear()
        }
        val ts = selection.source ?: run {
            logRemoteStart(remoteStartEstimate.disconnected(now))
            settleRemote()
            partialSessionEstablished = false
            stationaryDistanceHold.clear()
            fuelReadRecovery.reset()
            rollingMpg.clear()
            finishComparison()
            pidManager.fuel.clearProjection()
            lastSampleMs = 0L
            return
        }
        val wall = System.currentTimeMillis()
        val today = daily()
        for (scope in listOf(today, trip3())) {
            if (scope.optString("fuelMethod") != "ff1205_derived") {
                scope.put("previousFuelAccounting", JSONObject()
                    .put("gallons", scope.optDouble("gallons", 0.0))
                    .put("mpgMiles", scope.optDouble("mpgMiles", 0.0))
                    .put("source", state.optString("tripFuelSource", "unknown")))
                // Keep previously accepted totals; only future increments use the derived anchor.
                // Old pending miles cannot be attributed across an unverified source transition.
                clearPendingFuel(scope)
                scope.put("fuelMethod", "ff1205_derived")
                DiagnosticLog.event("DRIVING_FUEL_SOURCE_TRANSITION", "prior fuel provenance recorded; accepted totals retained")
                save()
            }
        }
        val epoch = EngineState.connectionStartedAt()
        if (epoch > 0L && epoch != remoteEpoch) beginRemote(epoch)
        val ids = TripSnapshot.ids
        val batch = pidManager.fuel.readBatch(ts, tripCounterFreshnessMs) { pid ->
            observedCounters[pid]?.reading?.let { TripSnapshot.Reading(it.value, it.token) }
        } ?: return
        val values = batch.values
        val tokens = batch.tokens
        val batchWall = batch.wall
        for (i in ids.indices) {
            val pid = ids[i]
            if (!fuelReadRecovery.due(pid, values[i], tokens[i], now, batchWall, tripCounterFreshnessMs)) continue
            try {
                val result = pidManager.fuel.recoverCounter(ts, batch.epoch, pid, tripCounterFreshnessMs) ?: return
                if (result.recovered && result.value != null) {
                    values[i] = result.value
                    tokens[i] = result.after
                }
                DiagnosticLog.event("FUEL_PID_SINGLE_RECOVERY", "pid=$pid recovered=${result.recovered} before=${result.before} after=${result.after}")
            } catch (e: Exception) {
                DiagnosticLog.event("FUEL_PID_SINGLE_RECOVERY", "pid=$pid error=${e.javaClass.simpleName}")
            }
        }
        if (!pidManager.fuel.current(ts, batch.epoch)) return
        val sampleWall = System.currentTimeMillis()
        val readings = ids.mapIndexed { i, pid ->
            pid to readTripCounter(pid, values[i], tokens[i],
                TripSnapshot.maximum(pid), now, sampleWall)
        }.toMap()
        val obdStationary = PidValidator.rollingStationary(ts)
        val gpsStationary = if (obdStationary == null) SharedRoadGps.rollingStationary() else null
        val stationary = (obdStationary ?: gpsStationary) == true
        val strictDistance = readings["ff1204,0"]
        val held = stationaryDistanceHold.observe(epoch, now, sampleWall, stationary,
            values[0], tokens[0], strictDistance?.let { TripSnapshot.Reading(it.value, it.token) })
        val heldDistance = held?.takeIf {
            StationaryDistanceHold.matchesAccountedMiles(it, partialSessionEstablished,
                resetCandidate != null, accounting().optDouble("tripBaselineMiles", Double.NaN))
        }?.let { TripReading(it.value * 0.621371192, it.token) }
        val distance = strictDistance?.let { miles(it.value,it.token) }
        val accountingDistance = distance ?: heldDistance
        val snapshot = readings.mapNotNull { (pid, reading) ->
            reading?.let { pid to TripSnapshot.Reading(it.value, it.token) }
        }.toMap().toMutableMap()
        if (heldDistance != null && held != null) snapshot["ff1204,0"] = held
        if (!pidManager.fuel.publishProjection(ts, batch.epoch, now, snapshot)) return
        val time = readings["ff1266,0"]
        val metadataVerified = useCumulativeFuel(ts, now)
        val directReading = if (metadataVerified)
            readings["ff1271,0"]
                ?.let { gallons(it.value,it.token) }
            else null
        val establishedDirect = state.optString("tripFuelSource") == "ff1271_liters"
        // Never discard the old usable baseline solely because metadata matched.
        // Require a fresh, plausible first direct reading before switching.
        if (!establishedDirect && distance != null && time != null &&
            directReading != null && directReading.value <= allowedFuel(time.value)) {
            selectFuelSource(true)
        }
        val direct = state.optString("tripFuelSource") == "ff1271_liters"
        val lastReport = lastFuelSourceReportMs
        val compare = lastReport == null || now - lastReport >= 60_000L
        // FF1205 remains Torque-owned. When direct fuel is established, read
        // session MPG only for the periodic comparison, not each two-second poll.
        val mpg = readings["ff1205,0"]?.takeIf { it.value > 0.0 }
        val derived = derivedFuel(accountingDistance,mpg)
        val fuel = if (direct) directReading else null
        // Rolling MPG uses the same batch but not the persisted trip-time gate.
        // A stationary distance token can be unchanged while fuel remains live.
        val rawDistance = values.getOrNull(0)?.takeIf {
            it.isFinite() && it in 0.0..TripSnapshot.maximum("ff1204,0") &&
                (tokens.getOrNull(0) ?: 0L) > 0L
        }?.times(0.621371192)
        if (stationary) remoteStationarySeen = true
        if ((obdStationary ?: gpsStationary) == false) remoteStationary = false
        if (distance != null && RemoteStartStartupMotion.meaningfulDistance(distance.value) && remoteEpoch > 0L &&
            time != null && time.value * 1000.0 <= wall - remoteEpoch + 30_000L)
            remoteStationary = false
        rollingMpg.observe(now, rawDistance, distance != null, directReading?.value,
            stationary, time?.value)
        if (compare) DiagnosticLog.event("ROLLING_MPG_SAMPLE",
            "mpg=${rollingMpg.value(now)} distanceFresh=${distance != null} distanceHeld=${heldDistance != null} rawMiles=$rawDistance " +
                "gallons=${directReading?.value} stationary=$stationary " +
                "motionSource=${if (obdStationary != null) "obd" else if (gpsStationary != null) "gps" else "none"}")
        if (distance != null && time != null) {
            if (fuel == null) noteFuelReject("missing_or_stale_fuel", now, "source=${state.optString("tripFuelSource", "ff1205_derived")}")
            recordTrip(distance, time, fuel, derived, wall, now)
        } else {
            if (heldDistance != null && time != null) {
                if (fuel == null) noteFuelReject("missing_or_stale_fuel", now, "source=${state.optString("tripFuelSource", "ff1205_derived")}")
                if (compare) DiagnosticLog.event("FUEL_STATIONARY_DISTANCE_HELD",
                    "miles=${heldDistance.value} token=${heldDistance.token} motionSource=${if (obdStationary != null) "obd" else "gps"}")
            } else noteFuelReject("missing_or_stale_trip_counter", now, "distance=${accountingDistance?.value} time=${time?.value}")
            // A held counter can advance neither distance nor trip-reset evidence.
            // Use the existing independent-axis path to account for verified time/fuel.
            recordPartialTrip(accountingDistance, time, fuel, derived, wall, now)
        }
        if (!flowMetadataChecked) {
            flowMetadataChecked = true
            val info = try { pidManager.fuel.metadata(ts, "ff125d,0")?.split(",") } catch (_: Exception) { null }
            val name = info?.getOrNull(0)?.lowercase().orEmpty()
            val unit = info?.getOrNull(2)?.trim()?.lowercase().orEmpty()
            flowUnitFactor = if (name.contains("fuel") && (name.contains("flow") || name.contains("rate")))
                when (unit) { "l/h", "l/hr", "l/hour" -> 1.0 / 3.785411784; "gal/h", "gal/hr", "gph" -> 1.0; else -> null }
                else null
            DiagnosticLog.event("FUEL_FLOW_PID_CHECK", "name=$name unit=$unit factor=$flowUnitFactor")
        }
        val flow = readings["ff125d,0"]?.value?.let { value -> flowUnitFactor?.let { value * it } }?.takeIf { it in 0.0..80.0 }
        val previousFlow = flowPrevious
        if (flow != null && previousFlow != null && now - previousFlow.first in 1L..5000L) {
            val dt = now - previousFlow.first
            flowSessionGallons += (previousFlow.second + flow) / 2.0 * dt / 3_600_000.0
            flowCoveredMs += dt
            logBackgroundCounterStart("fuel_flow_diagnostic", readings["ff125d,0"]?.token ?: 0L,
                (previousFlow.second + flow) / 2.0 * dt / 3_600_000.0)
        }
        flowPrevious = flow?.let { now to it }
        // Use fresh session RPM evidence, not USB charging or dashboard state.
        // Estimates are reconciled at session disconnect, never at first PID recovery.
        val connectionEpoch = EngineState.connectionStartedAt()
        val engine = EngineState.state(now)
        val freshZero = engine == EngineState.State.OFF && EngineState.freshConfirmedZeroRpm(now)
        val currentFuel = directReading?.takeIf { connectionEpoch > 0L &&
            it.token >= connectionEpoch && it.token <= wall }?.value
        val currentFlow = flow != null && connectionEpoch > 0L &&
            (readings["ff125d,0"]?.token ?: 0L) in connectionEpoch..wall
        logRemoteStart(remoteStartEstimate.observe(now, connectionEpoch,
            freshZero, engine == EngineState.State.RUNNING,
            engine == EngineState.State.OFF, currentFuel, currentFlow))
        // Preserve the startup evidence before normal driving changes stationarity or fuel totals.
        if (engine == EngineState.State.UNKNOWN) runtimeUnknownSeen = true
        if (engine == EngineState.State.RUNNING && runtimeFirstRunningWall == 0L)
            runtimeFirstRunningWall = sampleWall
        if (freshZero) {
            runtimeUnknownSeen = false
            if (!remoteSawOff) startupPrefs.edit().remove("pending").apply()
            remoteSawOff = true
        }
        val acquiringFirstFuel = runtimeFuelToken == 0L
        if (acquiringFirstFuel) {
            val fuelToken = if (currentFuel != null) directReading?.token else null
            val flowToken = if (currentFlow) readings["ff125d,0"]?.token else null
            runtimeFuelToken = listOfNotNull(fuelToken, flowToken).minOrNull() ?: 0L
        }
        runtimeStartupMotion.observe(stationary, !remoteStationary,
            acquiringFirstFuel && runtimeFuelToken > 0L)
        val runtime = EngineRuntimeEvidence.current(connectionEpoch)
        if (runtime != null && runtime.seconds > 0L && !runtime.saturated &&
            SystemClock.elapsedRealtime() - runtime.observedElapsed + runtime.sourceAgeMs in
                0L..(EngineRuntimeEvidence.MAX_SOURCE_AGE_MS + 2_000L) &&
            (engine == EngineState.State.RUNNING ||
                (engine == EngineState.State.UNKNOWN && runtime.increasing)) &&
            runtimeFuelToken > 0L && runtime.token != runtimeFuelReportedToken) {
            resumeEvidence(runtime.startWall, sampleWall)
            runtimeFuelReportedToken = runtime.token
            val gap = (runtimeFuelToken - runtime.startWall).coerceAtLeast(0L)
            val beforeConnection = originalEpoch - runtime.startWall
            val eligibleWindow = runtimeFuelToken >= runtime.startWall &&
                gap <= RemoteStartFuelEstimate.MAX_DURATION_MS &&
                beforeConnection <= RemoteStartFuelEstimate.MAX_DURATION_MS
            val proposed = if (eligibleWindow) gap / 60_000.0 * RemoteStartFuelEstimate.GALLONS_PER_MINUTE else null
            val qualification = remotePrior.runtimeReason(runtime.startWall)
            if (eligibleWindow && qualification == "new_engine_session" &&
                connectionEpoch > state.optLong("remoteStartLastAppliedEpoch")) preserveEvidence(runtime.startWall)
            runtimeMotionQualified = runtimeStartupMotion.permits(beforeConnection, engine == EngineState.State.RUNNING)
            // The first fresh sample is diagnostic only. A second advancing
            // sample corroborates the start wall; never permanently reject on a
            // single provisional runtime observation.
            if (runtime.increasing &&
                (qualification != "new_engine_session" || runtime.startWall > connectionEpoch + 2_000L))
                remoteRuntimeRejected = true
            val confirmed = if (runtime.increasing && qualification == "new_engine_session" &&
                !remoteSawOff && !remoteRuntimeRejected &&
                remotePrior.canCompensate(connectionEpoch, state.optLong("remoteStartLastAppliedStopWall"),
                    runtime.startWall, state.optLong("remoteStartLastAppliedStartWall"))) RemoteStartFuelEstimate.fromRuntime(runtime.startWall, originalEpoch,
                runtimeFuelToken, runtimeFirstRunningWall, runtimeUnknownSeen,
                engine == EngineState.State.RUNNING, runtime.increasing, runtimeMotionQualified,
                currentFuel) else null
            DiagnosticLog.event("REMOTE_START_RUNTIME_COMPARISON",
                "epoch=$connectionEpoch runtimeSeconds=${runtime.seconds} startWall=${runtime.startWall} " +
                    "firstFuelToken=$runtimeFuelToken beforeConnectionMs=$beforeConnection gapMs=$gap " +
                    "motion=${runtimeStartupMotion.motion} motionQualified=$runtimeMotionQualified stationary=$stationary stationaryAtFuel=${runtimeStartupMotion.stationaryAtFuel} corroborated=${runtime.increasing} eligibleWindow=$eligibleWindow provisionalGallons=$proposed qualification=$qualification priorRunningAt=${remotePrior.runningAt} priorStoppedAt=${remotePrior.stoppedAt} sawOff=$remoteSawOff confirmed=${confirmed != null}")
            if (confirmed != null && connectionEpoch == remoteEpoch &&
                connectionEpoch > state.optLong("remoteStartLastAppliedEpoch")) {
                remoteCandidate = confirmed
                remoteRuntimeStart = runtime.startWall
                DiagnosticLog.event("REMOTE_START_RUNTIME_CONFIRMED",
                    "epoch=$connectionEpoch durationMs=${confirmed.durationMs} gallons=${confirmed.gallons}")
                settleRemote(runtimeConfirmed = true)
            }
        }
        lastComparison = "sessionMiles=${accountingDistance?.value} distanceHeld=${heldDistance != null} sessionMpg=${mpg?.value} directGallons=${directReading?.value} derivedGallons=${derived?.value} flowGallons=$flowSessionGallons flowCoveredMs=$flowCoveredMs tokens=${tokens.joinToString(",")}"
        lastSampleMs = now
        if (compare) {
            lastFuelSourceReportMs = now
            val directGallons = directReading?.value
            val derivedGallons = derived?.value
            val difference = if (directGallons != null && derivedGallons != null)
                directGallons - derivedGallons else null
            val differencePct = if (difference != null && derivedGallons != null && derivedGallons > 0.0)
                difference / derivedGallons * 100.0 else null
            val directMpg = if (accountingDistance != null && directGallons != null && directGallons > 0.0)
                accountingDistance.value / directGallons else null
            DiagnosticLog.event("FUEL_CUMULATIVE_SAMPLE",
                "source=${state.optString("tripFuelSource", "ff1205_derived")} sessionMiles=${accountingDistance?.value} distanceHeld=${heldDistance != null} sessionSeconds=${time?.value} sessionGallons=${fuel?.value} dailyGallons=${daily().optDouble("gallons")} trip3Gallons=${trip3().optDouble("gallons")} tankGallons=${state.optDouble("gallons")}")
            if (metadataVerified) DiagnosticLog.event("FUEL_METHOD_COMPARE",
                "sessionMiles=${accountingDistance?.value} distanceHeld=${heldDistance != null} sessionMpg=${mpg?.value} directGallons=$directGallons derivedGallons=$derivedGallons deltaGallons=$difference deltaPct=$differencePct directMpg=$directMpg flowGallons=$flowSessionGallons flowCoveredMs=$flowCoveredMs tokens=${tokens.joinToString(",")}")
        }

        // Only an observed engine-off -> running transition grants the immediate
        // post-start refill path. App/AA reconnects never count as engine starts.
        val rpmObservation = pidManager.readFuelScalar(ts, CorePidInventory.RPM, TorqueRefresher.SAMPLE_INTERVAL)
        val rpm = rpmObservation?.value?.takeIf { it.isFinite() && it in 0.0..7000.0 }
        if (rpm != null && rpmObservation != null) {
            val rpmQuality = rpmCursor.consume(rpmObservation.quality, rpmObservation.generation)
            if (rpmQuality.quality == PidValidator.Quality.VALID &&
                rpmQuality.updateTime != lastRpmToken) {
                lastRpmToken = rpmQuality.updateTime
                if (rpm < 300.0) {
                    rollingMpg.clear()
                    observedEngineOff = true
                    engineStartedMs = 0L
                } else if (observedEngineOff) {
                    engineStartedMs = now
                    observedEngineOff = false
                    DiagnosticLog.event("FUEL_ENGINE_START_OBSERVED")
                }
            }
        }
        // Level availability gates only refill detection, not any trip totals.
        val levelObservation = pidManager.readFuelScalar(ts, FuelPidAcquisition.LEVEL, TorqueRefresher.SAMPLE_INTERVAL)
        val level = levelObservation?.value?.takeIf { it.isFinite() && it in 0.0..100.0 }
            ?: run {
                if (now - lastPersistMs > 30_000L) {
                    save()
                    lastPersistMs = now
                }
                return
            }

        // Fuel readings must represent distinct ECU updates, not cached API returns.
        val sample = requireNotNull(levelObservation)
        val fuelQuality = fuelCursor.consume(sample.quality, sample.generation)
        if (fuelQuality.updateTime <= 0L && !warnedNoFuelTimestamp) {
            warnedNoFuelTimestamp = true
            DiagnosticLog.event("FUEL_TIMESTAMP_UNAVAILABLE",
                "Cannot confirm distinct ECU fuel-level updates")
        }
        if (fuelQuality.quality == PidValidator.Quality.VALID) {
            val persisted = state.optDouble("fuelBaseline", Double.NaN)
            val baseline = if (persisted.isFinite() && persisted in 0.0..100.0)
                persisted else null
            if (baseline == null) {
                // Do not use an isolated zero as a new baseline.
                if (level > 0.0) {
                    state.put("fuelBaseline", level)
                    save()
                }
            } else if (level >= baseline + 25.0) {
                if (candidate == null || candidateBaseline != baseline) {
                    candidate = level
                    candidateBaseline = baseline
                    candidateCount = 1
                    candidateStableSinceMs = now
                    candidateLastFreshMs = now
                    DiagnosticLog.event("FUEL_REFILL_CANDIDATE",
                        "before=$baseline level=$level")
                } else {
                    candidateCount++
                    // A continued rise means the pump may still be filling.
                    // Only a genuinely higher ECU reading restarts stability.
                    if (level > candidate!! + refillRiseTolerance) {
                        candidate = level
                        candidateStableSinceMs = now
                    } else if (level > candidate!!) {
                        candidate = level
                    }
                    candidateLastFreshMs = now
                }
                val justStarted = engineStartedMs > 0L &&
                    now - engineStartedMs in 0L..justStartedWindowMs
                val stable = candidateStableSinceMs > 0L &&
                    now - candidateStableSinceMs >= refillStabilityMs
                if (candidateCount >= 5 && (justStarted || stable)) {
                    val finalLevel = candidate!!
                    DiagnosticLog.event("FUEL_REFILL_ACCEPTED",
                        "before=$baseline after=$finalLevel samples=$candidateCount " +
                            "mode=${if (justStarted) "engine_start" else "stable_60s"}")
                    onRefill(finalLevel, baseline)
                    candidate = null
                    candidateBaseline = null
                    candidateCount = 0
                    candidateStableSinceMs = 0L
                    candidateLastFreshMs = 0L
                }
            } else {
                candidate = null
                candidateBaseline = null
                candidateCount = 0
                candidateStableSinceMs = 0L
                candidateLastFreshMs = 0L
                // Baseline tracks consumption, never ratchets upward during filling.
                if (level < baseline && level > 0.0) state.put("fuelBaseline", level)
            }
        }
        // Avoid a write on every 2s poll; save approximately every 30 seconds.
        if (now - lastPersistMs > 30_000L) {
            save()
            lastPersistMs = now
        }
    }

    private var lastPersistMs = 0L

    private fun onRefill(after: Double, before: Double) {
        // Commit the completed tank and new baseline in one atomic replacement.
        // If the write fails, leave the in-memory authoritative state unchanged.
        val next = JSONObject(state.toString())
        next.put("lowLevel", after)
        next.put("fuelBaseline", after)
        if (state.optDouble("miles") < 1.0) {
            commit(next)
            return
        }
        val id = System.currentTimeMillis()
        val gallons = if (state.optBoolean("fuelRateValid", true) &&
            state.optBoolean("fuelRateSeen", false)) state.optDouble("gallons") else null
        val finished = JSONObject().put("id", id)
            .put("miles", state.optDouble("miles"))
            .put("gallons", gallons ?: JSONObject.NULL)
            .put("mpgMiles", state.optDouble("mpgMiles", state.optDouble("miles")))
            .put("seconds", state.optLong("seconds"))
            .put("beforeLevel", before).put("afterLevel", after)
        next.getJSONArray("completed").put(finished)
        val pendingQueue = next.optJSONArray("pendingQueue") ?: JSONArray().also { queue ->
            next.optJSONObject("pending")?.let { queue.put(it) }
        }
        pendingQueue.put(finished)
        next.put("pendingQueue", pendingQueue)
        next.put("pending", pendingQueue.getJSONObject(0))
        next.put("miles", 0.0)
        next.put("gallons", 0.0)
        next.put("seconds", 0L)
        next.put("mpgMiles", 0.0)
        next.remove("pendingFuelMiles")
        next.remove("unmatchedFuelMiles")
        next.remove("nativeFuelMs")
        next.remove("remoteStartCount")
        next.remove("remoteStartDurationMs")
        next.remove("remoteStartGallons")
        next.put("fuelCutoffEpochMs", id)
        next.put("fuelRateValid", true)
        next.put("fuelRateSeen", false)
        commit(next)
        latest = summaryFromJson(next.getJSONObject("pending"))
        DiagnosticLog.event("FUEL_TANK_COMPLETED",
            "id=$id miles=${latest!!.miles} gallons=${latest!!.gallons} seconds=${latest!!.seconds}")
    }

    private fun commit(next: JSONObject) {
        val bytes = next.toString(2).toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        state = next
        // Mirror the committed private tank immediately; the CSV is rebuildable.
        try {
            PublicDocuments.write(app, PublicDocuments.ROOT, "Fuel-Tracker.json", "application/json", bytes)
            val actual = PublicDocuments.readFuelDocument(app, "Fuel-Tracker.json")
            if (actual == null || !actual.contentEquals(bytes))
                DiagnosticLog.event("FUEL_PUBLIC_VERIFY_ERROR", "readback_mismatch expected=${bytes.size} actual=${actual?.size ?: -1}")
        } catch (e: Exception) {
            DiagnosticLog.event("FUEL_PUBLIC_SAVE_ERROR", e.javaClass.simpleName + " " + (e.message ?: ""))
        }
        try { writeHistory(state) }
        catch (e: Exception) {
            DiagnosticLog.event("FUEL_HISTORY_WRITE_ERROR", e.javaClass.simpleName)
            // The completed tank is safe in Fuel-Tracker.json and will be
            // recovered into the CSV at next startup.
        }
    }
}
