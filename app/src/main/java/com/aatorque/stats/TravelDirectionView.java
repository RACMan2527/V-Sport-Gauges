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
    private String direction;
    private String elevation = "-- ft";

    public TravelDirectionView(Context context, AttributeSet attrs) {
        super(context, attrs);
        SharedPreferences prefs = context.getSharedPreferences("direction_settings", Context.MODE_PRIVATE);
        direction = prefs.getString("last_direction", "--");
        updateText();
    }

    private void updateText() {
        String prefix = " • " + direction;
        String text = prefix + "   " + elevation;
        android.text.SpannableString styled = new android.text.SpannableString(text);
        styled.setSpan(new android.text.style.RelativeSizeSpan(0.72f),
            prefix.length(), text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        setText(styled);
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
        } catch (SecurityException | IllegalArgumentException ignored) {
            listening = false;
        }
    }

    @Override protected void onDetachedFromWindow() {
        if (listening && locationManager != null) {
            locationManager.removeUpdates(this);
            listening = false;
            SpeedLimitController.viewDetached();
        }
        elevation = "-- ft";
        updateText();
        super.onDetachedFromWindow();
    }

    @Override public void onLocationChanged(Location location) {
        SpeedLimitController.observe(location);
        // GPS ellipsoid altitude is provisional on Android 12; show only qualified fixes.
        boolean fresh = android.os.SystemClock.elapsedRealtime() - location.getElapsedRealtimeNanos() / 1000000L <= 3500L;
        if (fresh && location.hasAltitude() && Double.isFinite(location.getAltitude())
            && location.hasVerticalAccuracy() && location.getVerticalAccuracyMeters() <= 20f) {
            elevation = Math.round(location.getAltitude() * 3.280839895) + " ft";
        } else {
            elevation = "-- ft";
        }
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
        elevation = "-- ft";
        updateText();
    }
}
