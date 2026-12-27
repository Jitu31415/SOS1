package com.signallink.sos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteBuffer
import java.util.UUID

/** Why the mesh is running. The most demanding reason decides how hard the phone listens. */
enum class Role { SEARCH, HELPER, SOS }

data class MeshState(
    val scanning: Boolean = false,
    /** Why nothing can be heard. */
    val problem: String? = null,
    /** How many SOS messages this phone is repeating right now. */
    val passingOn: Int = 0,
    /** Why nothing is being repeated, although this phone can hear. */
    val quietBecause: String? = null,
    /** When another phone was last heard repeating this phone's own SOS. */
    val echoAt: Long? = null,
    /** The SOS phone being asked to sound its siren. */
    val ringing: Int? = null,
)

/**
 * Hears SOS phones and other relays, and repeats what it knows. SOS phones, rescuers and helpers
 * all run this, so each of them extends the reach of all the others. Everything runs on the main
 * thread; [MeshStore] holds the rules.
 */
@SuppressLint("MissingPermission") // checked in problem()
class Mesh private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val power = context.getSystemService(PowerManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val locations = context.getSystemService(LocationManager::class.java)
    private val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalLink:relay")
        .apply { setReferenceCounted(false) }
    private val mutableState = MutableStateFlow(MeshState())
    val state: StateFlow<MeshState> = mutableState.asStateFlow()

    val store = MeshStore()
    private val roles = mutableSetOf<Role>()

    /** Set by the SOS service: a rescuer nearby wants this phone to make noise. */
    var onRing: (() -> Unit)? = null
    /** Set by the SOS service: whether this phone can hear a rescuer has changed. */
    var onListeningChanged: (() -> Unit)? = null
    private var mySos: Int? = null

    private val adapter: BluetoothAdapter?
        get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    fun start(role: Role) {
        if (roles.add(role)) restart()
    }

    fun stop(role: Role) {
        if (roles.remove(role)) restart()
    }

    fun startSos(id: Int) {
        mySos = id
        store.setMine(id)
        start(Role.SOS)
    }

    fun stopSos() {
        mySos = null // the store keeps the id, so copies still going round are not relayed by us
        onRing = null
        onListeningChanged = null
        stop(Role.SOS)
    }

    private fun restart() {
        main.removeCallbacks(tick)
        if (scanMode() != runningMode) stopScan()
        if (roles.isEmpty()) {
            stopScan()
            stopRelay()
            ringUntil = 0
            if (wakeLock.isHeld) wakeLock.release()
            mutableState.value = MeshState()
        } else tick.run()
    }

    /** Called by the services' alarms, because timers stand still while the phone sleeps. */
    fun wake() {
        if (roles.isEmpty()) return
        main.removeCallbacks(tick)
        tick.run()
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val problem = problem()
            if (problem != null) stopScan()
            // Android quietly downgrades a scan that runs for 30 minutes, so start afresh before that.
            else if (scanner != null && now - scanStarted > RESTART_MS) stopScan()
            if (problem == null && scanner == null && now >= scanRetryAt) startScan()

            val quiet = if (problem == null) reasonToStayQuiet() else null
            val ringing = ringTarget?.takeIf { now < ringUntil }
            val message = when {
                problem != null -> null
                ringing != null -> service(Beacon.RING_UUID, Ring.encode(ringing)) to null
                quiet != null -> null
                else -> store.next(now)?.let {
                    service(Beacon.RELAY_UUID, it.encodeMain()) to service(Beacon.RELAY_DETAILS_UUID, it.encodeDetails())
                }
            }
            transmit(message, now)

            val carrying = if (problem == null && quiet == null) store.carrying(now) else 0
            // A sleeping phone would keep sending a message whose age has stopped counting. The
            // lock releases itself if this loop ever stops.
            if (carrying > 0 || ringing != null) wakeLock.acquire(4 * MeshStore.TURN_MS)

            val wasListening = mutableState.value.scanning
            mutableState.value = MeshState(
                scanning = scanner != null,
                problem = problem ?: scanError,
                passingOn = if (relayError == null) carrying else 0,
                quietBecause = quiet ?: relayError,
                echoAt = store.echoAt,
                ringing = ringing,
            )
            if (wasListening != (scanner != null)) onListeningChanged?.invoke()
            main.postDelayed(this, MeshStore.TURN_MS)
        }
    }

    /** Anything that would make the list wrongly empty has to be said out loud. */
    private fun problem(): String? {
        val bluetooth = adapter
        return when {
            bluetooth == null -> "This phone has no Bluetooth, so it cannot search."
            !hasBluetoothPermission(context) -> "SignalLink needs the Nearby devices permission to search."
            !hasPreciseLocationPermission(context) -> "Android only allows this search with the precise Location permission."
            !bluetooth.isEnabled -> "Bluetooth is off. Turn it on to search."
            !LocationManagerCompat.isLocationEnabled(locations) -> "Location is off. Android hides nearby signals until you turn it on."
            else -> null
        }
    }

    /** Someone trapped needs their battery for their own SOS more than for other people's. */
    private fun reasonToStayQuiet(): String? {
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val least = if (Role.SOS in roles) 30 else 15
        return if (percent in 0 until least && !battery.isCharging) "Saving battery: not passing on messages below $least%." else null
    }

    // ---------------------------------------------------------------- listening

    private var scanner: BluetoothLeScanner? = null
    private var runningMode: Int? = null
    private var scanStarted = 0L
    private var scanRetryAt = 0L
    private var scanError: String? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = heard(result)
        override fun onScanFailed(errorCode: Int) = scanFailed("error $errorCode")
    }

    private fun scanFailed(why: String) {
        scanner = null
        runningMode = null
        scanRetryAt = SystemClock.elapsedRealtime() + RETRY_MS
        scanError = "Bluetooth scanning failed ($why). Trying again. If this stays, turn Bluetooth off and on."
    }

    private fun scanMode() = when {
        Role.SEARCH in roles -> ScanSettings.SCAN_MODE_LOW_LATENCY
        Role.HELPER in roles -> ScanSettings.SCAN_MODE_BALANCED
        Role.SOS in roles -> ScanSettings.SCAN_MODE_LOW_POWER
        else -> null
    }

    private fun startScan() {
        val leScanner = adapter?.bluetoothLeScanner ?: return
        val mode = scanMode() ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(mode)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .build()
        // Searching keeps the screen on and uses no filter, because some Bluetooth chips miss
        // 128-bit service data when asked to filter it. With the screen off Android stops every
        // scan that has no filter, so the background roles have to use one.
        val filters = if (Role.SEARCH in roles) null else backgroundFilters()
        scanError = null
        try {
            leScanner.startScan(filters, settings, scanCallback)
        } catch (e: RuntimeException) { // Bluetooth went off, or the permission went away, just now
            scanFailed(e.message ?: "unknown reason")
            return
        }
        scanner = leScanner
        runningMode = mode
        scanStarted = SystemClock.elapsedRealtime()
    }

    private fun backgroundFilters() = listOf(Beacon.MAIN_UUID, Beacon.RELAY_UUID, Beacon.RING_UUID).flatMap { uuid ->
        listOfNotNull(
            ScanFilter.Builder().setServiceData(ParcelUuid(uuid), byteArrayOf()).build(),
            // The same rule written as raw bytes, for chips that only filter 16-bit service data.
            if (Build.VERSION.SDK_INT >= 33) {
                val raw = littleEndian(uuid)
                ScanFilter.Builder().setAdvertisingDataTypeWithData(SERVICE_DATA_128, raw, ByteArray(raw.size) { -1 }).build()
            } else null,
        )
    }

    private fun littleEndian(uuid: UUID): ByteArray =
        ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array().reversedArray()

    private fun stopScan() {
        val running = scanner ?: return
        scanner = null
        runningMode = null
        try {
            running.stopScan(scanCallback)
        } catch (_: RuntimeException) {
            // Bluetooth is off or the permission was taken away, so nothing is running.
        }
    }

    private fun heard(result: ScanResult) {
        val record = result.scanRecord ?: return
        val now = SystemClock.elapsedRealtime()
        val carriedBefore = mutableState.value.passingOn
        val beacon = Beacon.decode(record.getServiceData(MAIN), record.getServiceData(DETAILS))
        if (beacon != null) {
            val here = if (beacon.hasLocation) null else here(now)
            store.hearDirect(beacon, result.rssi, now, here)
        } else {
            val relay = Relay.decode(record.getServiceData(RELAY), record.getServiceData(RELAY_DETAILS))
            if (relay != null) store.hearRelay(relay, result.device.address, now)
            else if (mySos != null && Ring.decode(record.getServiceData(RING)) == mySos) onRing?.invoke()
        }
        // The first SOS after a quiet spell: the phone may be about to go back to sleep.
        if (carriedBefore == 0 && store.carrying(now) > 0) wakeLock.acquire(4 * MeshStore.TURN_MS)
    }

    // ---------------------------------------------------------------- where this phone is

    private var place: Place? = null
    private var placeAt = 0L
    private var placeAskedAt: Long? = null

    /** Our own position, to stand in for someone who cannot get a GPS fix under rubble. */
    private fun here(now: Long): Place? {
        if (now - placeAt > 10_000L) {
            place = locations.getProviders(true).mapNotNull {
                try {
                    locations.getLastKnownLocation(it)
                } catch (_: SecurityException) {
                    null
                }
            }.filter { it.ageMinutes() < 2 && it.hasAccuracy() }.minByOrNull { it.accuracy }
                ?.let { Place(it.latitude, it.longitude, it.accuracy.toInt() + BLUETOOTH_REACH_M) }
            placeAt = now
        }
        val asked = placeAskedAt
        if (place == null && (asked == null || now - asked > 120_000L) && LocationManager.GPS_PROVIDER in locations.getProviders(true)) {
            placeAskedAt = now
            try {
                LocationManagerCompat.getCurrentLocation(
                    locations, LocationManager.GPS_PROVIDER, null as android.os.CancellationSignal?, ContextCompat.getMainExecutor(context),
                ) { placeAt = 0 } // read back above when the person is next heard
            } catch (_: SecurityException) {
                // Permission was taken away just now.
            }
        }
        return place
    }

    // ---------------------------------------------------------------- repeating

    private var relayCallback: AdvertisingSetCallback? = null
    private var relaySet: AdvertisingSet? = null
    private var onAir = false
    private var relayRetryAt = 0L
    private var relayError: String? = null
    private var ringTarget: Int? = null
    private var ringUntil = 0L

    /** Asks an SOS phone in range to sound its siren. Relaying waits, so this gets all the airtime. */
    fun ring(id: Int) {
        ringTarget = id
        ringUntil = SystemClock.elapsedRealtime() + RING_MS
        wake()
    }

    private fun transmit(message: Pair<AdvertiseData, AdvertiseData?>?, now: Long) {
        val set = relaySet
        when {
            message == null -> if (set != null && onAir) {
                set.enableAdvertising(false, 0, 0)
                onAir = false
            }
            set != null -> {
                set.setAdvertisingData(message.first)
                set.setScanResponseData(message.second ?: EMPTY)
                if (!onAir) set.enableAdvertising(true, 0, 0)
                onAir = true
            }
            relayCallback == null && now >= relayRetryAt -> startRelay(message)
        }
    }

    private fun startRelay(message: Pair<AdvertiseData, AdvertiseData?>) {
        val advertiser = adapter?.bluetoothLeAdvertiser
        if (advertiser == null) {
            relayFailed("This phone can listen, but its Bluetooth cannot pass messages on.")
            return
        }
        val callback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                if (relayCallback !== this) return
                if (status == ADVERTISE_SUCCESS && set != null) {
                    relaySet = set
                    onAir = true
                    relayError = null
                } else {
                    relayCallback = null
                    relayFailed("This phone's Bluetooth is too busy to pass messages on (error $status). Trying again.")
                }
            }
        }
        relayCallback = callback
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(false)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_LOW) // 10 per second, as each turn is short
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        try {
            advertiser.startAdvertisingSet(parameters, message.first, message.second ?: EMPTY, null, null, callback)
        } catch (e: RuntimeException) { // some phones throw instead of reporting a status
            relayCallback = null
            relayFailed("This phone refused to pass messages on (${e.message}).")
        }
    }

    private fun relayFailed(why: String) {
        relayError = why
        relayRetryAt = SystemClock.elapsedRealtime() + 6 * RETRY_MS
    }

    private fun stopRelay() {
        val callback = relayCallback ?: return
        relayCallback = null
        relaySet = null
        onAir = false
        try {
            adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(callback)
        } catch (_: RuntimeException) {
            // Bluetooth is already off, which stopped it for us.
        }
    }

    /** Phones can only send a few things at once, and this phone's own SOS always comes first. */
    fun giveWay() {
        stopRelay()
        relayRetryAt = SystemClock.elapsedRealtime() + 6 * RETRY_MS
    }

    /** Turning Bluetooth off silently ends everything that was on the air. */
    fun bluetoothChanged() {
        stopScan()
        stopRelay()
        scanRetryAt = 0
        relayRetryAt = 0
        wake()
    }

    companion object {
        private const val RETRY_MS = 10_000L
        private const val RESTART_MS = 14 * 60_000L
        private const val RING_MS = 20_000L
        private const val BLUETOOTH_REACH_M = 30
        private const val SERVICE_DATA_128 = 0x21
        private val EMPTY: AdvertiseData = AdvertiseData.Builder().build()
        private val MAIN = ParcelUuid(Beacon.MAIN_UUID)
        private val DETAILS = ParcelUuid(Beacon.DETAILS_UUID)
        private val RELAY = ParcelUuid(Beacon.RELAY_UUID)
        private val RELAY_DETAILS = ParcelUuid(Beacon.RELAY_DETAILS_UUID)
        private val RING = ParcelUuid(Beacon.RING_UUID)

        fun service(uuid: UUID, bytes: ByteArray): AdvertiseData =
            AdvertiseData.Builder().addServiceData(ParcelUuid(uuid), bytes).build()

        @SuppressLint("StaticFieldLeak") // holds the application context only
        private var instance: Mesh? = null
        fun get(context: Context) = instance ?: Mesh(context.applicationContext).also { instance = it }
    }
}
