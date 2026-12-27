package com.signallink.sos

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.random.Random

/** What the person fills in. Remembered between uses, so it can be prepared before a disaster. */
data class Profile(
    val name: String = "",
    val people: Int = 1,
    val trapped: Boolean = false,
    val injured: Boolean = false,
) {
    fun save(context: Context) = prefs(context).edit {
        putString("name", name)
        putInt("people", people)
        putBoolean("trapped", trapped)
        putBoolean("injured", injured)
    }

    companion object {
        fun load(context: Context) = prefs(context).run {
            Profile(getString("name", "")!!, getInt("people", 1), getBoolean("trapped", false), getBoolean("injured", false))
        }
    }
}

internal fun prefs(context: Context) = context.getSharedPreferences("sos", Context.MODE_PRIVATE)

data class SosState(
    val active: Boolean = false,
    /** True only once Android confirms the signal is on the air. */
    val broadcasting: Boolean = false,
    val problem: String? = null,
    val location: Location? = null,
    val siren: Boolean = false,
    /** A rescuer in range is making this phone sound. */
    val rung: Boolean = false,
)

/**
 * Keeps the SOS on the air with the screen off. Bluetooth advertising is one-to-many: any number
 * of phones in range receive it, with no pairing and no reply.
 */
@SuppressLint("MissingPermission") // checked in hasBluetoothPermission() and hasLocationPermission()
class SosService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private val siren by lazy { Siren(this) }
    private val mesh by lazy { Mesh.get(this) }
    private var beaconId = 0
    private var running = false
    private var advertising: AdvertisingSet? = null
    private var advertiseCallback: AdvertisingSetCallback? = null

    private val adapter: BluetoothAdapter?
        get() = getSystemService(BluetoothManager::class.java)?.adapter

    private val systemEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) mesh.bluetoothChanged()
            when (intent.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED ->
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                        BluetoothAdapter.STATE_ON -> startAdvertising()
                        BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                            stopAdvertising()
                            startAdvertising() // reports that Bluetooth is off
                        }
                    }
                LocationManager.PROVIDERS_CHANGED_ACTION -> searchForLocation()
            }
        }
    }

    // Android 9 and older crash on missing overrides, so all of them are written out.
    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = consider(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Needed on Android 9 and older")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent means Android killed and restarted us: carry on only if the SOS was active.
        val wanted = intent?.action == ACTION_START || prefs(this).getBoolean("active", false)
        if (!wanted || !enterForeground()) {
            if (!wanted) stopSelf()
            return START_NOT_STICKY
        }
        if (!running) begin()
        when (intent?.action) {
            ACTION_SIREN -> setSiren(!mutableState.value.siren)
            ACTION_REFRESH -> {
                searchForLocation()
                mesh.wake()
            }
        }
        updatePacket()
        scheduleRefresh()
        return START_STICKY
    }

    private fun begin() {
        running = true
        val saved = prefs(this)
        beaconId = if (saved.getBoolean("active", false)) saved.getInt("id", 0) else Random.nextInt()
        saved.edit { putBoolean("active", true); putInt("id", beaconId) }
        mutableState.value = SosState(active = true)
        ContextCompat.registerReceiver(
            this, systemEvents,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(LocationManager.PROVIDERS_CHANGED_ACTION) },
            ContextCompat.RECEIVER_EXPORTED,
        )
        searchForLocation()
        startAdvertising()
        // Listening comes second and may fail without harm: the SOS itself does not depend on it.
        mesh.onListeningChanged = ::updatePacket
        mesh.onRing = ::rung
        mesh.startSos(beaconId)
    }

    override fun onDestroy() {
        if (running) {
            running = false
            unregisterReceiver(systemEvents)
            stopAdvertising()
            stopLocationSearch()
            mesh.stopSos()
            siren.stop()
            getSystemService(AlarmManager::class.java).cancel(refreshIntent())
            main.removeCallbacksAndMessages(null)
        }
        mutableState.value = SosState()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Bluetooth

    private fun startAdvertising() {
        if (!running || advertiseCallback != null) return
        val bluetooth = adapter
        val advertiser = bluetooth?.takeIf { hasBluetoothPermission(this) && it.isEnabled }?.bluetoothLeAdvertiser
        if (advertiser == null) {
            fail(
                when {
                    bluetooth == null -> "This phone has no Bluetooth, so it cannot send an SOS."
                    !hasBluetoothPermission(this) -> "SignalLink needs the Nearby devices permission to send an SOS."
                    !bluetooth.isEnabled -> "Bluetooth is off. Turn it on to send your SOS."
                    else -> "This phone's Bluetooth cannot broadcast. Use the siren."
                }
            )
            return
        }
        val callback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                if (advertiseCallback !== this) return
                if (status == ADVERTISE_SUCCESS && set != null) {
                    advertising = set
                    mutableState.value = mutableState.value.copy(broadcasting = true, problem = null)
                    updatePacket()
                    notifyState()
                } else {
                    advertiseCallback = null
                    mesh.giveWay()
                    fail("Bluetooth could not start the SOS (error $status). Trying again. If this stays, turn Bluetooth off and on.")
                    main.postDelayed({ startAdvertising() }, RETRY_MS)
                }
            }
        }
        advertiseCallback = callback
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(true) // receivable by every phone with Bluetooth LE
            .setConnectable(false)
            .setScannable(true)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM) // 4 per second
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        val beacon = currentBeacon()
        try {
            advertiser.startAdvertisingSet(parameters, mainData(beacon), detailsData(beacon), null, null, callback)
        } catch (e: RuntimeException) { // some phones throw instead of reporting a status
            advertiseCallback = null
            fail("This phone refused to broadcast (${e.message}). Use the siren.")
        }
    }

    private fun stopAdvertising() {
        val callback = advertiseCallback ?: return
        advertiseCallback = null
        advertising = null
        mutableState.value = mutableState.value.copy(broadcasting = false)
        try {
            adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(callback)
        } catch (_: RuntimeException) {
            // Bluetooth is already off, which stopped it for us.
        }
    }

    private fun fail(message: String) {
        mutableState.value = mutableState.value.copy(broadcasting = false, problem = message)
        notifyState()
    }

    private fun updatePacket() {
        val set = advertising ?: return
        val beacon = currentBeacon()
        set.setAdvertisingData(mainData(beacon))
        set.setScanResponseData(detailsData(beacon))
    }

    private fun mainData(beacon: Beacon) = Mesh.service(Beacon.MAIN_UUID, beacon.encodeMain())
    private fun detailsData(beacon: Beacon) = Mesh.service(Beacon.DETAILS_UUID, Beacon.encodeDetails(beacon.details!!))

    private fun currentBeacon(): Beacon {
        val profile = Profile.load(this)
        val location = mutableState.value.location
        return Beacon(
            id = beaconId,
            trapped = profile.trapped,
            injured = profile.injured,
            latitude = location?.latitude,
            longitude = location?.longitude,
            details = Beacon.Details(
                people = profile.people,
                batteryPercent = getSystemService(BatteryManager::class.java)
                    .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 },
                accuracyMeters = location?.takeIf { it.hasAccuracy() }?.accuracy?.toInt(),
                fixAgeMinutes = location?.ageMinutes(),
                name = profile.name,
            ),
            listening = mesh.state.value.scanning,
        )
    }

    // ---------------------------------------------------------------- location

    /** GPS drains the battery, so it runs in short bursts: now, then once every REFRESH_MS. */
    private fun searchForLocation() {
        if (!running || !hasLocationPermission(this)) return
        stopLocationSearch()
        for (provider in locations.getProviders(true)) {
            if (provider == LocationManager.PASSIVE_PROVIDER) continue
            try {
                locations.getLastKnownLocation(provider)?.let(::consider)
                locations.requestLocationUpdates(provider, 2000L, 0f, locationListener, Looper.getMainLooper())
            } catch (_: SecurityException) {
                // GPS needs precise location; the other providers accept approximate.
            }
        }
        main.postDelayed(stopSearch, SEARCH_MS)
    }

    private val stopSearch = Runnable { stopLocationSearch() }

    private fun stopLocationSearch() {
        main.removeCallbacks(stopSearch)
        locations.removeUpdates(locationListener)
    }

    private fun consider(new: Location) {
        val old = mutableState.value.location
        val accuracy = if (new.hasAccuracy()) new.accuracy else 1000f
        if (!shouldReplaceFix(old?.accuracy, accuracy, old?.distanceTo(new) ?: 0f)) return
        mutableState.value = mutableState.value.copy(location = new)
        updatePacket()
    }

    // ---------------------------------------------------------------- upkeep

    /** Refreshes position, its age and the battery level. An alarm also fires while the phone sleeps. */
    private fun scheduleRefresh() = getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
        AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + REFRESH_MS, refreshIntent(),
    )

    private fun refreshIntent() = PendingIntent.getForegroundService(
        this, 1, Intent(this, SosService::class.java).setAction(ACTION_REFRESH), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun setSiren(on: Boolean) {
        main.removeCallbacks(endRing)
        if (on) siren.start() else siren.stop()
        mutableState.value = mutableState.value.copy(siren = on, rung = false)
    }

    /** Heard many times a second while a rescuer asks. The person here may be unable to press anything. */
    private fun rung() {
        val state = mutableState.value
        if (state.siren && !state.rung) return // already on, by their own choice
        main.removeCallbacks(endRing)
        main.postDelayed(endRing, RING_MS)
        if (state.rung) return
        ringLock.acquire(2 * RING_MS)
        siren.start()
        mutableState.value = state.copy(siren = true, rung = true)
        notifyState()
    }

    private val ringLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalLink:ring")
            .apply { setReferenceCounted(false) }
    }

    private val endRing = Runnable {
        setSiren(false)
        notifyState()
    }

    private fun enterForeground(): Boolean {
        val refused = goForeground(this, NOTIFICATION_ID, notification()) ?: return true
        mutableState.value = SosState(problem = "Android blocked the SOS from starting: $refused")
        stopSelf()
        return false
    }

    private fun notifyState() {
        if (running) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "SOS status", NotificationManager.IMPORTANCE_DEFAULT))
        val state = mutableState.value
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sos)
            .setContentTitle(if (state.broadcasting) "SOS is broadcasting" else "SOS is not being sent")
            .setContentText(if (state.rung) "A rescuer nearby is making this phone sound." else state.problem ?: if (state.broadcasting) "Phones nearby with SignalLink can find you." else "Starting…")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            .build()
    }

    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_SIREN = "siren"
        private const val ACTION_REFRESH = "refresh"
        private const val CHANNEL = "sos"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_MS = 10_000L
        private const val RING_MS = 30_000L
        private const val SEARCH_MS = 2 * 60_000L
        private const val REFRESH_MS = 15 * 60_000L

        private val mutableState = MutableStateFlow(SosState())
        val state: StateFlow<SosState> = mutableState.asStateFlow()

        /** Starts the SOS, or sends a changed profile if it is already running. */
        fun start(context: Context) = send(context, ACTION_START)
        fun toggleSiren(context: Context) = send(context, ACTION_SIREN)

        fun stop(context: Context) {
            prefs(context).edit { putBoolean("active", false) }
            context.stopService(Intent(context, SosService::class.java))
        }

        /** After a crash or a kill that Android did not undo, opening the app picks the SOS up again. */
        fun resumeIfInterrupted(context: Context) {
            if (prefs(context).getBoolean("active", false) && !state.value.active) start(context)
        }

        private fun send(context: Context, action: String) {
            // Android kills the app if a Bluetooth service starts without the Bluetooth permission.
            if (!hasBluetoothPermission(context)) {
                mutableState.value = mutableState.value.copy(problem = "Allow Nearby devices for SignalLink, then press SOS again.")
                return
            }
            ContextCompat.startForegroundService(context, Intent(context, SosService::class.java).setAction(action))
        }
    }
}

/** Null when it worked, otherwise why Android refused. */
fun goForeground(service: Service, id: Int, notification: Notification): String? {
    val bluetooth = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
    val location = if (Build.VERSION.SDK_INT >= 29 && hasLocationPermission(service)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
    var refused: String? = null
    // After a restart in the background Android may refuse the location type. The SOS matters more.
    for (type in listOf(bluetooth or location, bluetooth).distinct()) {
        try {
            ServiceCompat.startForeground(service, id, notification, type)
            return null
        } catch (e: RuntimeException) {
            refused = e.message ?: "unknown reason"
        }
    }
    return refused
}

fun Location.ageMinutes(): Int =
    ((SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos) / 60_000_000_000L).toInt().coerceAtLeast(0)

private fun granted(context: Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

fun hasBluetoothPermission(context: Context) = Build.VERSION.SDK_INT < 31 ||
    listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        .all { granted(context, it) }

fun hasLocationPermission(context: Context) =
    granted(context, Manifest.permission.ACCESS_FINE_LOCATION) || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

fun hasPreciseLocationPermission(context: Context) = granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
