package com.example.driverecorder.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import com.google.android.gms.location.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class LocationTracker(context: Context) {

    private val fused = LocationServices.getFusedLocationProviderClient(context)

    private val request = LocationRequest.Builder(
        Priority.PRIORITY_HIGH_ACCURACY,
        1000L
    ).setMinUpdateDistanceMeters(1f).build()

    private var last: Location? = null
    private var distanceMeters = 0f

    private val _speedKmh = MutableStateFlow(0f)
    val speedKmh: StateFlow<Float> = _speedKmh

    private val _distanceKm = MutableStateFlow(0f)
    val distanceKm: StateFlow<Float> = _distanceKm

    private val cb = object : LocationCallback() {
        override fun onLocationResult(res: LocationResult) {
            for (loc in res.locations) {
                val speed = (loc.speed * 3.6f).coerceAtLeast(0f)
                _speedKmh.value = smooth(speed)

                // Ignore jitter when almost stopped
                if (_speedKmh.value >= 3f) {
                    last?.let { distanceMeters += it.distanceTo(loc) }
                    _distanceKm.value = distanceMeters / 1000f
                }
                last = loc
            }
        }
    }

    private var lastSpeed = 0f
    private fun smooth(v: Float): Float {
        lastSpeed = lastSpeed * 0.7f + v * 0.3f
        return lastSpeed
    }

    @SuppressLint("MissingPermission")
    fun start() {
        fused.requestLocationUpdates(request, cb, null)
    }

    fun stop() {
        fused.removeLocationUpdates(cb)
    }

    fun reset() {
        last = null
        distanceMeters = 0f
        lastSpeed = 0f
        _speedKmh.value = 0f
        _distanceKm.value = 0f
    }
}
