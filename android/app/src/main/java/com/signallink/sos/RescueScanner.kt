package com.signallink.sos

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RescueState(
    val mesh: MeshState = MeshState(),
    /** Everyone heard since the app opened. Nobody is dropped when their signal is lost. */
    val found: List<Found> = emptyList(),
    val myLocation: Location? = null,
    val now: Long = 0,
)

/** What the search screen shows while it is open. The listening itself is done by [Mesh]. */
@SuppressLint("MissingPermission") // checked before asking for updates
class RescueScanner private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val mesh = Mesh.get(context)
    private val mutableState = MutableStateFlow(RescueState())
    val state: StateFlow<RescueState> = mutableState.asStateFlow()
    private var wanted = false

    private val locations = context.getSystemService(LocationManager::class.java)
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            mutableState.value = mutableState.value.copy(myLocation = location)
        }
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Needed on Android 9 and older")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!wanted) return
            val now = SystemClock.elapsedRealtime()
            mutableState.value = mutableState.value.copy(
                mesh = mesh.state.value,
                // In range first, strongest first; then whoever was heard most recently by anyone.
                found = mesh.store.all.sortedWith(
                    compareByDescending<Found> { it.inRange(now) }
                        .thenByDescending { if (it.inRange(now)) it.signal!!.quick else 0.0 }
                        .thenByDescending { it.heardAt }
                ),
                now = now,
            )
            main.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (wanted) return
        wanted = true
        mesh.start(Role.SEARCH)
        tick.run()
        if (hasLocationPermission(context)) {
            // Includes providers that are off now, so switching location on mid-search works.
            for (provider in locations.allProviders) {
                if (provider == LocationManager.PASSIVE_PROVIDER) continue
                try {
                    locations.requestLocationUpdates(provider, 3000L, 0f, locationListener, Looper.getMainLooper())
                } catch (_: SecurityException) {
                    // GPS needs precise location; the other providers accept approximate.
                }
            }
        }
    }

    fun stop() {
        wanted = false
        main.removeCallbacks(tick)
        mesh.stop(Role.SEARCH)
        locations.removeUpdates(locationListener)
    }

    companion object {
        @SuppressLint("StaticFieldLeak") // holds the application context only
        private var instance: RescueScanner? = null
        fun get(context: Context) =
            instance ?: RescueScanner(context.applicationContext).also { instance = it }
    }
}
