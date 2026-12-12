package com.aatorque.stats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.*
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/** One location listener, one NMEA listener, shared across dashboard and projection. */
object SharedRoadGps : LocationListener {
    private val handler = Handler(Looper.getMainLooper())
    private val observers = LinkedHashSet<Runnable>()
    private var projected = false
    private var ecuConnected = false
    private var nextBackgroundRetry = 0L
    private var views = 0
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
    private val expire = Runnable { average.clear(); elevation = "--′"; notifyViews() }
    private val nmeaListener = OnNmeaMessageListener { message, timestamp ->
        if (manager != null && timestamp > 0 && NmeaElevation.isGga(message)) {
            nmea = NmeaElevation.parse(message)
            nmeaTime = timestamp
            nmeaReceived = SystemClock.elapsedRealtime()
            updateElevation()
        }
    }
    private val satelliteCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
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
    fun projectionStarted(context: Context) { projected = true; start(context) }
    fun projectionEnded() { projected = false; stopIfIdle() }
    fun viewAttached(context: Context) { views++; start(context) }
    fun viewDetached() { views = (views - 1).coerceAtLeast(0); stopIfIdle() }
    // Called by the service's main-thread ECU monitor, not by Android Auto.
    fun ecuConnection(context: Context, connected: Boolean) {
        if (ecuConnected != connected) {
            ecuConnected = connected
            nextBackgroundRetry = 0L
            SpeedLimitController.ecuConnection(connected)
            if (!connected) {
                stopIfIdle()
                return
            }
        }
        if (connected && manager == null && SystemClock.elapsedRealtime() >= nextBackgroundRetry) {
            nextBackgroundRetry = SystemClock.elapsedRealtime() + 30_000L
            start(context)
        }
    }

    private fun start(ctx: Context) {
        if (manager != null) return
        context = ctx.applicationContext
        SpeedLimitController.initialize(ctx.applicationContext)
        direction = ctx.getSharedPreferences("direction_settings", Context.MODE_PRIVATE).getString("last_direction", "--") ?: "--"
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val service = ctx.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        try {
            service.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            manager = service
            DiagnosticLog.event("ROAD_GPS", "started")
        } catch (e: Exception) { DiagnosticLog.event("ROAD_GPS", "start_failed=" + e.javaClass.simpleName); return }
        nmeaRegistered = runCatching { service.addNmeaListener(nmeaListener, handler) }.getOrDefault(false)
        satelliteRegistered = runCatching { service.registerGnssStatusCallback(satelliteCallback, handler) }.getOrDefault(false)
        DiagnosticLog.event("ELEVATION_NMEA", "registered=$nmeaRegistered satelliteStatus=$satelliteRegistered")
    }
    private fun resetFix() {
        location = null; nmea = null; average.clear(); handler.removeCallbacks(expire)
        elevation = "--′"; notifyViews()
    }
    private fun stopIfIdle() {
        if (ecuConnected || projected || views > 0) return
        if (manager == null) return
        manager?.let {
            runCatching { it.removeUpdates(this) }
            if (nmeaRegistered) runCatching { it.removeNmeaListener(nmeaListener) }
            if (satelliteRegistered) runCatching { it.unregisterGnssStatusCallback(satelliteCallback) }
        }
        manager = null; nmeaRegistered = false; satelliteRegistered = false
        satellites = 0; used = 0; cn0 = null; lastLog = 0L; lastElevationLog = 0L
        resetFix()
        DiagnosticLog.event("ROAD_GPS", "stopped ecuConnected=$ecuConnected projected=$projected views=$views")
        DiagnosticLog.event("BACKGROUND_OP_STOP", "op=shared_gps reason=no_active_owner")
    }
    private fun updateElevation() {
        val now = SystemClock.elapsedRealtime()
        val fix = location
        val age = fix?.let { now - it.elapsedRealtimeNanos / 1000000L } ?: Long.MAX_VALUE
        val gga = nmea
        handler.removeCallbacks(expire)
        if (fix != null && age in 0L..3500L && fix.hasVerticalAccuracy() &&
            fix.verticalAccuracyMeters in 0f..10f && gga != null &&
            now - nmeaReceived in 0L..3500L && abs(fix.time - nmeaTime) <= 1500L) {
            val mean = average.add(fix.elapsedRealtimeNanos / 1000000L, nmeaTime, gga.mslMetres, now)
            elevation = mean?.let { "${Math.round(it * 3.280839895)}′" } ?: "--′"
            handler.postDelayed(expire, maxOf(1L, minOf(3500L-age, 3500L-(now-nmeaReceived))))
            if (lastElevationLog == 0L || now-lastElevationLog >= 30000L) {
                lastElevationLog = now
                DiagnosticLog.event("ELEVATION_MSL", "mslM=${gga.mslMetres} geoidM=${gga.geoidMetres} ellipsoidM=${if (fix.hasAltitude()) fix.altitude else Double.NaN} verticalAccuracyM=${fix.verticalAccuracyMeters} averageM=$mean averageSamples=${average.size()}")
            }
        } else {
            if (age !in 0L..3500L || now-nmeaReceived > 3500L) average.clear()
            elevation = "--′"
        }
        notifyViews()
    }
    override fun onLocationChanged(fix: Location) {
        if (manager == null) return
        val now = SystemClock.elapsedRealtime()
        if (now - fix.elapsedRealtimeNanos/1000000L !in 0L..3500L) return
        val firstFix = location == null
        location = fix
        val poor = !fix.hasAccuracy() || fix.accuracy > 20f || !fix.accuracy.isFinite()
        if (firstFix) DiagnosticLog.event("BACKGROUND_OP_START", "op=shared_gps stage=first_current_fix degraded=$poor")
        if (lastLog == 0L || now-lastLog >= 30000L || poor != degraded) {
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
    override fun onProviderDisabled(provider: String) { resetFix() }
    @Deprecated("Deprecated by Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
