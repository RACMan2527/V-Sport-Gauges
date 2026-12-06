package com.aatorque.stats;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.util.AttributeSet;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.core.content.ContextCompat;

/** Displays GPS course over ground, not the handset's compass orientation. */
public class TravelDirectionView extends AppCompatTextView implements LocationListener {
    private LocationManager locationManager;
    private boolean listening;
    private boolean nmeaListening;
    private Location lastLocation;
    private NmeaElevation.Fix nmeaFix;
    private long nmeaTime;
    private long nmeaReceived;
    private long lastElevationLog;
    private final ElevationAverage elevationAverage = new ElevationAverage();
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable expireElevation = () -> {
        elevationAverage.clear();
        elevation = "--′";
        updateText();
    };
    private final android.location.OnNmeaMessageListener nmeaListener = (message, timestamp) -> {
        if (!listening || timestamp <= 0) return;
        if (!NmeaElevation.isGga(message)) return;
        nmeaFix = NmeaElevation.parse(message);
        nmeaTime = timestamp;
        nmeaReceived = android.os.SystemClock.elapsedRealtime();
        updateElevation();
    };
    private String direction;
    private String elevation = "--′";

    public TravelDirectionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        SharedPreferences prefs = context.getSharedPreferences("direction_settings", Context.MODE_PRIVATE);
        direction = prefs.getString("last_direction", "--");
        updateText();
    }

    private void updateText() {
        setText(" • " + direction + " • " + elevation);
    }

    private void updateElevation() {
        long now = android.os.SystemClock.elapsedRealtime();
        Location fix = lastLocation;
        long age = fix == null ? Long.MAX_VALUE : now - fix.getElapsedRealtimeNanos() / 1000000L;
        boolean valid = fix != null && age >= 0 && age <= 3500L
            && fix.hasVerticalAccuracy() && fix.getVerticalAccuracyMeters() >= 0f && fix.getVerticalAccuracyMeters() <= 10f
            && nmeaFix != null && now - nmeaReceived <= 3500L
            && Math.abs(fix.getTime() - nmeaTime) <= 1500L;
        handler.removeCallbacks(expireElevation);
        if (valid) {
            long fixMs = fix.getElapsedRealtimeNanos() / 1000000L;
            Double average = elevationAverage.add(fixMs, nmeaTime, nmeaFix.getMslMetres(), now);
            elevation = average == null ? "--′" : Math.round(average * 3.280839895) + "′";
            handler.postDelayed(expireElevation, Math.max(1L, Math.min(3500L - age, 3500L - (now - nmeaReceived))));
            if (lastElevationLog == 0 || now - lastElevationLog >= 30000L) {
                lastElevationLog = now;
                DiagnosticLog.INSTANCE.event("ELEVATION_MSL", "mslM=" + nmeaFix.getMslMetres()
                    + " geoidM=" + nmeaFix.getGeoidMetres() + " ellipsoidM=" + (fix.hasAltitude() ? fix.getAltitude() : Double.NaN)
                    + " verticalAccuracyM=" + fix.getVerticalAccuracyMeters()
                    + " averageM=" + average + " averageSamples=" + elevationAverage.size());
            }
        } else {
            if (age < 0 || age > 3500L || now - nmeaReceived > 3500L) elevationAverage.clear();
            elevation = "--′";
        }
        updateText();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        locationManager = (LocationManager) getContext().getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null ||
            ContextCompat.checkSelfPermission(getContext(), Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) return;
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this);
            listening = true;
            SpeedLimitController.viewAttached();
            SharedRoadGps.INSTANCE.viewAttached(getContext());
        } catch (SecurityException | IllegalArgumentException ignored) {
            listening = false;
        }
        if (listening) {
            try {
                nmeaListening = locationManager.addNmeaListener(nmeaListener, handler);
                DiagnosticLog.INSTANCE.event("ELEVATION_NMEA", "registered=" + nmeaListening);
            } catch (SecurityException | IllegalArgumentException ignored) {
                DiagnosticLog.INSTANCE.event("ELEVATION_NMEA", "registration_failed");
            }
        }
    }

    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(expireElevation);
        if (nmeaListening && locationManager != null) {
            locationManager.removeNmeaListener(nmeaListener);
            nmeaListening = false;
        }
        lastLocation = null;
        nmeaFix = null;
        elevationAverage.clear();
        if (listening && locationManager != null) {
            locationManager.removeUpdates(this);
            listening = false;
            SpeedLimitController.viewDetached();
            SharedRoadGps.INSTANCE.viewDetached();
        }
        elevation = "--′";
        updateText();
        super.onDetachedFromWindow();
    }

    @Override public void onLocationChanged(Location location) {
        lastLocation = location;
        long age = android.os.SystemClock.elapsedRealtime() - location.getElapsedRealtimeNanos() / 1000000L;
        boolean fresh = age >= 0 && age <= 3500L;
        updateElevation();
        // Course is meaningful only while moving; retain last valid direction at stops.
        if (fresh && location.hasBearing() && location.hasSpeed() && location.getSpeed() >= 2.0f) {
            String[] directions = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
            int sector = Math.round((location.getBearing() % 360f) / 45f) % 8;
            String next = directions[sector];
            if (!next.equals(direction)) {
                direction = next;
                getContext().getSharedPreferences("direction_settings", Context.MODE_PRIVATE)
                    .edit().putString("last_direction", direction).apply();
            }
        }
        updateText();
    }

    @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
    @Override public void onProviderEnabled(String provider) {}
    @Override public void onProviderDisabled(String provider) {
        lastLocation = null;
        nmeaFix = null;
        elevationAverage.clear();
        handler.removeCallbacks(expireElevation);
        elevation = "--′";
        updateText();
    }
}
