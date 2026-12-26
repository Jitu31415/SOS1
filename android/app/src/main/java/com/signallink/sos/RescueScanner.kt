package com.signallink.sos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class Found(val beacon: Beacon, val signal: Signal, val lastHeard: Long) {
    fun secondsSince(now: Long) = (now - lastHeard) / 1000
}

data class RescueState(
    val scanning: Boolean = false,
    val problem: String? = null,
    /** Everyone heard since the app opened. Nobody is dropped when their signal is lost. */
    val found: List<Found> = emptyList(),
    val myLocation: Location? = null,
    val now: Long = 0,
)

/** Listens for SOS phones while the search screen is open. Everything runs on the main thread. */
@SuppressLint("MissingPermission") // checked in problem()
class RescueScanner private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val people = LinkedHashMap<Int, Found>()
    private val mutableState = MutableStateFlow(RescueState())
    val state: StateFlow<RescueState> = mutableState.asStateFlow()

    private var wanted = false
    private var scanner: BluetoothLeScanner? = null
    private var scanStarted = 0L
    private var scanError: String? = null
    private var retryAt = 0L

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

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = heard(result)
        override fun onScanFailed(errorCode: Int) {
            scanner = null
            retryAt = SystemClock.elapsedRealtime() + RETRY_MS
            scanError = "Bluetooth scanning failed (error $errorCode). Trying again. If this stays, turn Bluetooth off and on."
        }
    }

    /** Once a second: fixes whatever stopped the scan, and refreshes what the screen shows. */
    private val tick = object : Runnable {
        override fun run() {
            if (!wanted) return
            val now = SystemClock.elapsedRealtime()
            val problem = problem()
            if (problem != null) stopScan()
            // Android quietly downgrades a scan that runs for 30 minutes, so start afresh before that.
            else if (scanner != null && now - scanStarted > RESTART_MS) stopScan()
            if (problem == null && scanner == null && now >= retryAt) startScan()
            mutableState.value = mutableState.value.copy(
                scanning = scanner != null,
                problem = problem ?: scanError,
                found = people.values.sortedWith(
                    compareBy<Found> { it.secondsSince(now) > LOST_SECONDS }.thenByDescending { it.signal.quick }
                ),
                now = now,
            )
            main.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (wanted) return
        wanted = true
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
        stopScan()
        locations.removeUpdates(locationListener)
        mutableState.value = mutableState.value.copy(scanning = false)
    }

    /** Anything that would make the list wrongly empty has to be said out loud. */
    private fun problem(): String? {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
        return when {
            adapter == null -> "This phone has no Bluetooth, so it cannot search."
            !hasBluetoothPermission(context) -> "SignalLink needs the Nearby devices permission to search."
            !hasPreciseLocationPermission(context) -> "Android only allows this search with the precise Location permission."
            !adapter.isEnabled -> "Bluetooth is off. Turn it on to search."
            !LocationManagerCompat.isLocationEnabled(locations) -> "Location is off. Android hides nearby signals until you turn it on."
            else -> null
        }
    }

    private fun startScan() {
        val leScanner = context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .build()
        scanError = null
        // No filter on purpose: some Bluetooth chips miss 128-bit service data when asked to filter it.
        try {
            leScanner.startScan(null, settings, callback)
        } catch (e: RuntimeException) { // Bluetooth went off, or the permission went away, just now
            retryAt = SystemClock.elapsedRealtime() + RETRY_MS
            scanError = "Bluetooth scanning could not start (${e.message}). Trying again."
            return
        }
        scanner = leScanner
        scanStarted = SystemClock.elapsedRealtime()
    }

    private fun stopScan() {
        val running = scanner ?: return
        scanner = null
        try {
            running.stopScan(callback)
        } catch (_: RuntimeException) {
            // Bluetooth is off or the permission was taken away, so nothing is running.
        }
    }

    private fun heard(result: ScanResult) {
        val record = result.scanRecord ?: return
        val beacon = Beacon.decode(record.getServiceData(MAIN), record.getServiceData(DETAILS)) ?: return
        val before = people[beacon.id]
        if (before == null && people.size >= MAX_PEOPLE) return
        people[beacon.id] = Found(
            beacon = if (beacon.details == null) beacon.copy(details = before?.beacon?.details) else beacon,
            signal = before?.signal?.plus(result.rssi) ?: Signal(result.rssi),
            lastHeard = SystemClock.elapsedRealtime(),
        )
    }

    companion object {
        const val LOST_SECONDS = 15L
        private const val RETRY_MS = 10_000L
        private const val RESTART_MS = 20 * 60_000L
        private const val MAX_PEOPLE = 2000 // so a prankster inventing ids cannot exhaust the memory
        private val MAIN = ParcelUuid(Beacon.MAIN_UUID)
        private val DETAILS = ParcelUuid(Beacon.DETAILS_UUID)

        @SuppressLint("StaticFieldLeak") // holds the application context only
        private var instance: RescueScanner? = null
        fun get(context: Context) =
            instance ?: RescueScanner(context.applicationContext).also { instance = it }
    }
}
