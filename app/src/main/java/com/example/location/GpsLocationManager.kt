package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.model.UserGpsState
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Reactive GPS positioning manager combining FusedLocationProviderClient and Android LocationManager fallback.
 */
class GpsLocationManager(private val context: Context) {

    private val fusedClient: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(context)
    }
    private val locationManager: LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private val _gpsState = MutableStateFlow<UserGpsState?>(null)
    val gpsState: StateFlow<UserGpsState?> = _gpsState.asStateFlow()

    private var isTracking = false
    private var fusedCallback: LocationCallback? = null
    private var platformListener: LocationListener? = null

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    @SuppressLint("MissingPermission")
    fun startLocationUpdates(intervalSeconds: Int = 5) {
        if (!hasLocationPermission()) return
        if (isTracking) stopLocationUpdates()
        isTracking = true

        val intervalMs = (intervalSeconds.coerceIn(2, 60)) * 1000L

        // 1. Seed immediately with recent last known location only (ignore fixes older than 2 minutes)
        try {
            val nowMs = System.currentTimeMillis()
            val lastGps = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (lastGps != null && isFreshLocation(lastGps, nowMs)) {
                emitLocation(lastGps)
            }
            fusedClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && isFreshLocation(loc, System.currentTimeMillis())) {
                    emitLocation(loc)
                }
            }
        } catch (_: Throwable) {
        }

        // 2. Request FusedLocationProvider updates with async failure fallback
        try {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(intervalMs / 2)
                .setMinUpdateDistanceMeters(3f)
                .build()

            val callback = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val loc = result.lastLocation ?: return
                    emitLocation(loc)
                }
            }
            fusedCallback = callback
            fusedClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener {
                    if (isTracking && platformListener == null) {
                        startPlatformLocationFallback(intervalMs)
                    }
                }
        } catch (_: Throwable) {
            // Fallback to platform LocationManager if Play Services is unavailable
            startPlatformLocationFallback(intervalMs)
        }
    }

    private fun isFreshLocation(location: Location, nowMs: Long): Boolean {
        val locTime = location.time
        if (locTime <= 0L) return false
        return (nowMs - locTime) in 0L..MAX_LAST_KNOWN_AGE_MS
    }

    companion object {
        private const val MAX_LAST_KNOWN_AGE_MS = 120_000L
    }

    @SuppressLint("MissingPermission")
    private fun startPlatformLocationFallback(intervalMs: Long) {
        val lm = locationManager ?: return
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                emitLocation(location)
            }

            @Deprecated("Deprecated in API 29")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        platformListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, intervalMs, 3f, listener, Looper.getMainLooper())
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, intervalMs, 5f, listener, Looper.getMainLooper())
            }
        } catch (_: Throwable) {
        }
    }

    fun stopLocationUpdates() {
        isTracking = false
        fusedCallback?.let {
            try {
                fusedClient.removeLocationUpdates(it)
            } catch (_: Throwable) {
            }
        }
        fusedCallback = null

        platformListener?.let {
            try {
                locationManager?.removeUpdates(it)
            } catch (_: Throwable) {
            }
        }
        platformListener = null
    }

    private fun emitLocation(location: Location) {
        val isMock = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            location.isMock
        } else {
            @Suppress("DEPRECATION")
            location.isFromMockProvider
        }
        _gpsState.value = UserGpsState(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else 25f,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            speedMetersPerSec = if (location.hasSpeed()) location.speed else null,
            timestampMillis = location.time.takeIf { it > 0 } ?: System.currentTimeMillis(),
            isMockOrFallback = isMock
        )
    }
}
