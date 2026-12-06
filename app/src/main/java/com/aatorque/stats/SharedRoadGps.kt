package com.aatorque.stats

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

/** Road GPS lifetime follows projection or a locally visible dashboard. Main-thread owned. */
object SharedRoadGps : LocationListener {
    private var projected = false
    private var views = 0
    private var manager: LocationManager? = null
    fun projectionStarted(context: Context) { projected = true; start(context) }
    fun projectionEnded() { projected = false; stopIfIdle() }
    fun viewAttached(context: Context) { views++; start(context) }
    fun viewDetached() { views = (views - 1).coerceAtLeast(0); stopIfIdle() }
    private fun start(context: Context) {
        if (manager != null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        val service = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        try {
            service.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            manager = service
            DiagnosticLog.event("ROAD_GPS", "started")
        } catch (e: Exception) { DiagnosticLog.event("ROAD_GPS", "start_failed=" + e.javaClass.simpleName) }
    }
    private fun stopIfIdle() {
        if (projected || views > 0) return
        manager?.let { runCatching { it.removeUpdates(this) } }
        manager = null
        DiagnosticLog.event("ROAD_GPS", "stopped")
    }
    override fun onLocationChanged(location: Location) { SpeedLimitController.observe(location) }
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated by Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
