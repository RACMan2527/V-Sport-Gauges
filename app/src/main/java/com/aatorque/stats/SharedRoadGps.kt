package com.aatorque.stats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.*
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** Single service-owned location feed, eligible with ECU connection or a foreground dashboard. */
object SharedRoadGps : LocationListener {
    private val handler = Handler(Looper.getMainLooper())
    private val observers = LinkedHashSet<Runnable>()
    private var eligible = false
    private var nextBackgroundRetry = 0L
    private var registeredAt = 0L
    private var lastLocationCallback = 0L
    private var lastNmeaCallback = 0L
    private var lastGap: String? = null
    private var manager: LocationManager? = null
    private var context: Context? = null
    private var nmeaRegistered = false
    private var satelliteRegistered = false
    @Volatile private var location: Location? = null
    // Fallback when no existing OBD speed observation is available. Require a
    // fresh, precise zero-speed fix; never request a second GPS listener.
    fun rollingStationary(): Boolean? {
        val fix = location ?: return null
        if (SystemClock.elapsedRealtime() - fix.elapsedRealtimeNanos / 1_000_000L !in 0L..2500L ||
            !fix.hasAccuracy() || fix.accuracy !in 0f..20f ||
            !fix.hasSpeed() || !fix.speed.isFinite() || fix.speed < 0f ||
            !fix.hasSpeedAccuracy() || fix.speedAccuracyMetersPerSecond !in 0f..0.5f) return null
        return fix.speed == 0f
    }
    /** Read the existing GPS fix only. A stationary/noisy/stale fix cannot arm
     * startup recovery, and fixes acquired before this ECU connection are excluded. */
    internal fun recoveryMotionFix(now: Long, connectionStartedElapsed: Long): Long? {
        val fix = location ?: return null
        val timestamp = fix.elapsedRealtimeNanos / 1_000_000L
        if (timestamp < connectionStartedElapsed || now - timestamp !in 0L..2500L ||
            !fix.hasAccuracy() || fix.accuracy !in 0f..20f ||
            !fix.hasSpeed() || !fix.speed.isFinite() ||
            !fix.hasSpeedAccuracy() || fix.speedAccuracyMetersPerSecond !in 0f..0.5f ||
            fix.speed - fix.speedAccuracyMetersPerSecond < 3f) return null
        return timestamp
    }

    private var nmea: NmeaElevation.Fix? = null
    private var nmeaTime = 0L
    private var nmeaReceived = 0L
    private val average = ElevationAverage()
    private var direction = "--"
    private var elevation = "--′"
    private var lastLog = 0L
    private var lastElevationLog = 0L
    private var degraded = false
    private var satellites = 0
    private var used = 0
    private var cn0: Double? = null
    private var elevationState = ElevationAverage.State.UNAVAILABLE
    private var lastElevationReason = "awaiting_samples"
    private val expire = Runnable {
        val reason = if (lastElevationReason == "qualified_average") "no_new_qualified_average" else lastElevationReason
        refreshElevation(SystemClock.elapsedRealtime(), reason)
    }
    private val nmeaListener = OnNmeaMessageListener { message, timestamp ->
        if (eligible && manager != null && timestamp > 0 && NmeaElevation.isGga(message)) {
            lastNmeaCallback = SystemClock.elapsedRealtime()
            nmea = NmeaElevation.parse(message)
            nmeaTime = timestamp
            nmeaReceived = SystemClock.elapsedRealtime()
            updateElevation()
        }
    }
    private val satelliteCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            if (!eligible || manager == null) return
            satellites = status.satelliteCount
            used = (0 until satellites).count { status.usedInFix(it) }
            cn0 = (0 until satellites).filter { status.usedInFix(it) }
                .map { status.getCn0DbHz(it).toDouble() }.takeIf { it.isNotEmpty() }?.average()
        }
        override fun onStopped() { satellites = 0; used = 0; cn0 = null }
    }
    fun headerText() = " • $direction • $elevation"
    fun addObserver(observer: Runnable) { observers.add(observer); observer.run() }
    fun removeObserver(observer: Runnable) { observers.remove(observer) }
    private fun notifyViews() { observers.toList().forEach { it.run() } }
    fun hasPreciseLocationPermission(ctx: Context): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackgroundLocationPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(ctx,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    // Only BackgroundFuelService calls this after evaluating actual ECU, foreground and permission state.
    fun setEligible(context: Context, allowed: Boolean) {
        if (eligible != allowed) {
            eligible = allowed
            nextBackgroundRetry = 0L
            lastGap = null
            SpeedLimitController.setEligible(allowed)
        }
        if (!allowed) {
            stop("no_eligible_gps_owner_or_permission")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (manager != null) {
            val gpsAge = now - maxOf(registeredAt, lastLocationCallback)
            val nmeaAge = now - maxOf(registeredAt, lastNmeaCallback)
            val gap = when {
                gpsAge >= 15_000L && nmeaAge >= 15_000L -> "gps_and_nmea"
                gpsAge >= 15_000L -> "gps"
                nmeaAge >= 15_000L -> "nmea"
                else -> null
            }
            if (gap != lastGap) {
                DiagnosticLog.event("ROAD_GPS_CALLBACK_HEALTH",
                    "state=${gap ?: "recovered"} gpsAgeMs=$gpsAge nmeaAgeMs=$nmeaAge")
                lastGap = gap
            }
            // Allow cold acquisition and bound retries. An NMEA-only gap must
            // not interrupt the healthy position feed used for road matching.
            if (gpsAge >= 60_000L && now >= nextBackgroundRetry) {
                stop("gps_callback_timeout")
            } else if (nmeaAge >= 60_000L && now >= nextBackgroundRetry) {
                nextBackgroundRetry = now + 60_000L
                manager?.let { service ->
                    if (nmeaRegistered) runCatching { service.removeNmeaListener(nmeaListener) }
                    nmeaRegistered = runCatching { service.addNmeaListener(nmeaListener, handler) }.getOrDefault(false)
                    DiagnosticLog.event("ELEVATION_NMEA", "retry_registered=$nmeaRegistered")
                }
            }
        }
        if (manager == null && now >= nextBackgroundRetry) {
            nextBackgroundRetry = now + 30_000L
            start(context)
        }
    }

    private fun start(ctx: Context) {
        if (!eligible || manager != null || !hasPreciseLocationPermission(ctx)) return
        context = ctx.applicationContext
        SpeedLimitController.initialize(ctx.applicationContext)
        direction = ctx.getSharedPreferences("direction_settings", Context.MODE_PRIVATE).getString("last_direction", "--") ?: "--"
        val service = ctx.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        try {
            service.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            manager = service
            registeredAt = SystemClock.elapsedRealtime()
            lastLocationCallback = 0L; lastNmeaCallback = 0L
            DiagnosticLog.event("ROAD_GPS", "started eligible=true")
        } catch (e: Exception) { DiagnosticLog.event("ROAD_GPS", "start_failed=" + e.javaClass.simpleName); return }
        nmeaRegistered = runCatching { service.addNmeaListener(nmeaListener, handler) }.getOrDefault(false)
        satelliteRegistered = runCatching { service.registerGnssStatusCallback(satelliteCallback, handler) }.getOrDefault(false)
        DiagnosticLog.event("ELEVATION_NMEA", "registered=$nmeaRegistered satelliteStatus=$satelliteRegistered")
    }
    private fun resetFix(reason: String) {
        location = null; nmea = null; nmeaTime = 0L; nmeaReceived = 0L; average.clear(); handler.removeCallbacks(expire)
        lastElevationReason = reason; refreshElevation(SystemClock.elapsedRealtime(), reason)
    }
    private fun stop(reason: String) {
        if (manager == null) return
        manager?.let {
            runCatching { it.removeUpdates(this) }
            if (nmeaRegistered) runCatching { it.removeNmeaListener(nmeaListener) }
            if (satelliteRegistered) runCatching { it.unregisterGnssStatusCallback(satelliteCallback) }
        }
        manager = null; nmeaRegistered = false; satelliteRegistered = false
        satellites = 0; used = 0; cn0 = null; lastLog = 0L; lastElevationLog = 0L
        resetFix(reason)
        DiagnosticLog.event("ROAD_GPS", "stopped eligible=$eligible reason=$reason")
        DiagnosticLog.event("BACKGROUND_OP_STOP", "op=shared_gps reason=$reason")
    }
    private fun refreshElevation(now: Long, reason: String) {
        handler.removeCallbacks(expire)
        val state = average.state(now)
        val next = average.value(now)?.let { "${Math.round(it * 3.280839895)}′" } ?: "--′"
        if (state != elevationState) {
            DiagnosticLog.event("ELEVATION_STATE",
                "from=$elevationState state=$state reason=$reason ageMs=${average.meanAge(now)} samples=${average.size()} elevation=$next")
            elevationState = state
        }
        elevation = next
        val delay = average.nextTransitionDelay(now)
        if (delay > 0L) handler.postDelayed(expire, delay)
        notifyViews()
    }

    private fun updateElevation() {
        val now = SystemClock.elapsedRealtime()
        val fix = location
        val age = fix?.let { now - it.elapsedRealtimeNanos / 1000000L } ?: Long.MAX_VALUE
        val gga = nmea
        val rejection = when {
            fix == null -> "no_position"
            age !in 0L..3500L -> "position_age"
            !fix.hasVerticalAccuracy() || fix.verticalAccuracyMeters !in 0f..10f -> "vertical_accuracy"
            gga == null -> "invalid_nmea"
            now - nmeaReceived !in 0L..3500L -> "nmea_age"
            abs(fix.time - nmeaTime) > 1500L -> "timestamp_mismatch"
            else -> null
        }
        if (rejection == null && fix != null && gga != null) {
            val accepted = average.add(fix.elapsedRealtimeNanos / 1000000L, nmeaTime, gga.mslMetres, now)
            if (accepted) {
                lastElevationReason = if (average.size() >= 3) "qualified_average" else "awaiting_samples"
                if (lastElevationLog == 0L || now-lastElevationLog >= 60000L) {
                    lastElevationLog = now
                    DiagnosticLog.event("ELEVATION_MSL", "mslM=${gga.mslMetres} geoidM=${gga.geoidMetres} ellipsoidM=${if (fix.hasAltitude()) fix.altitude else Double.NaN} verticalAccuracyM=${fix.verticalAccuracyMeters} averageM=${average.value(now).takeIf { average.size() >= 3 }} averageSamples=${average.size()} displayState=${average.state(now)} meanAgeMs=${average.meanAge(now)}")
                }
            }
        } else {
            lastElevationReason = rejection ?: "unqualified"
        }
        // A rejected or duplicate callback never clears the last qualified mean
        // or refreshes its expiry. The timer handles silence even without callbacks.
        refreshElevation(now, lastElevationReason)
    }
    override fun onLocationChanged(fix: Location) {
        if (!eligible || manager == null) return
        val now = SystemClock.elapsedRealtime()
        lastLocationCallback = now
        if (now - fix.elapsedRealtimeNanos/1000000L !in 0L..3500L) return
        val firstFix = location == null
        location = fix
        val poor = !fix.hasAccuracy() || fix.accuracy > 20f || !fix.accuracy.isFinite()
        if (firstFix) DiagnosticLog.event("BACKGROUND_OP_START", "op=shared_gps stage=first_current_fix degraded=$poor")
        if (lastLog == 0L || now-lastLog >= 60000L || poor != degraded) {
            lastLog = now; degraded = poor
            DiagnosticLog.event("GPS_QUALITY", "horizontalM=${fix.accuracy.takeIf { fix.hasAccuracy() }} verticalM=${fix.verticalAccuracyMeters.takeIf { fix.hasVerticalAccuracy() }} speedAccuracyMps=${fix.speedAccuracyMetersPerSecond.takeIf { fix.hasSpeedAccuracy() }} bearingAccuracyDeg=${fix.bearingAccuracyDegrees.takeIf { fix.hasBearingAccuracy() }} gpsMph=${fix.speed.takeIf { fix.hasSpeed() }?.times(2.2369362920544)} satellites=$satellites used=$used meanUsedCn0=$cn0 degraded=$poor")
        }
        SpeedLimitController.observe(fix)
        if (fix.hasBearing() && fix.hasSpeed() && fix.speed >= 2f && fix.bearing.isFinite()) {
            val next = arrayOf("N","NE","E","SE","S","SW","W","NW")[((fix.bearing%360f)/45f).roundToInt() % 8]
            if (next != direction) {
                direction = next
                context?.getSharedPreferences("direction_settings", Context.MODE_PRIVATE)?.edit()?.putString("last_direction", next)?.apply()
            }
        }
        updateElevation()
    }
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) { if (eligible && manager != null) resetFix("provider_disabled") }
    @Deprecated("Deprecated by Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
