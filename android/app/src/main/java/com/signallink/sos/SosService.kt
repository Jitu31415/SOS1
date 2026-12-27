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
    /** Blood group, allergies, whom to call. Never sent; shown on the lock screen during an SOS. */
    val medical: String = "",
    val flood: Set<Flood> = emptySet(),
) {
    fun save(context: Context) = prefs(context).edit {
        putString("name", name)
        putInt("people", people)
        putBoolean("trapped", trapped)
        putBoolean("injured", injured)
        putString("medical", medical)
        putInt("flood", Flood.bits(flood))
    }

    companion object {
        fun load(context: Context) = prefs(context).run {
            Profile(getString("name", "")!!, getInt("people", 1), getBoolean("trapped", false), getBoolean("injured", false), getString("medical", "")!!, Flood.of(getInt("flood", 0)))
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
    /** Also on the air on long range, which not every phone can do. */
    val longRange: Boolean = false,
    /** The phone started it by itself after strong shaking, and nobody has confirmed it. */
    val automatic: Boolean = false,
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
    private val longRange = LongRangeSender({ adapter }, ::longRangeChanged)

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
        val action = intent?.action
        val wanted = action == ACTION_START || action == ACTION_AUTOMATIC || prefs(this).getBoolean("active", false)
        if (!wanted || !enterForeground()) {
            if (!wanted) stopSelf()
            return START_NOT_STICKY
        }
        // Whoever presses SOS, or changes what it says, is there and needs it.
        if (action == ACTION_START || (action == ACTION_AUTOMATIC && !running)) prefs(this).edit { putBoolean("automatic", action == ACTION_AUTOMATIC) }
        // What someone ticked for an earlier SOS may be wrong now, and nobody was there to check.
        if (action == ACTION_AUTOMATIC && !running) Profile.load(this).copy(trapped = false, injured = false, flood = emptySet()).save(this)
        if (!running) {
            val fresh = !prefs(this).getBoolean("active", false)
            begin()
            // Give the SOS a moment to get on the air first.
            if (fresh) main.postDelayed({ SaverService.saveBattery(lock = action == ACTION_AUTOMATIC) }, SAVER_MS)
        }
        mutableState.value = mutableState.value.copy(automatic = prefs(this).getBoolean("automatic", false))
        when (action) {
            ACTION_SIREN -> setSiren(!mutableState.value.siren)
            ACTION_REFRESH -> {
                // Someone trapped does not move, so a good position is only checked once an hour.
                val known = mutableState.value.location
                if (known == null || known.accuracy > GOOD_FIX_M || known.ageMinutes() >= 55) searchForLocation()
                if (advertiseCallback != null && sparing != lowBattery()) {
                    stopAdvertising()
                    startAdvertising()
                }
                mesh.wake()
            }
        }
        updatePacket()
        notifyState()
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
        mesh.myBeacon = ::currentBeacon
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
                    bluetooth == null -> tr("This phone has no Bluetooth, so it cannot send an SOS.")
                    !hasBluetoothPermission(this) -> tr("SignalLink needs the Nearby devices permission to send an SOS.")
                    !bluetooth.isEnabled -> tr("Bluetooth is off. Turn it on to send your SOS.")
                    else -> tr("This phone's Bluetooth cannot broadcast. Use the siren.")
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
                    longRange.giveWay()
                    fail(tr("Bluetooth could not start the SOS (error %s). Trying again. If this stays, turn Bluetooth off and on.", status))
                    main.postDelayed({ startAdvertising() }, RETRY_MS)
                }
            }
        }
        advertiseCallback = callback
        sparing = lowBattery()
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(true) // receivable by every phone with Bluetooth LE
            .setConnectable(false)
            .setScannable(true)
            // 4 per second, or 1 when the battery is low. A phone nearby still hears that within seconds.
            .setInterval(if (sparing) AdvertisingSetParameters.INTERVAL_HIGH else AdvertisingSetParameters.INTERVAL_MEDIUM)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        val beacon = currentBeacon()
        try {
            advertiser.startAdvertisingSet(parameters, mainData(beacon), detailsData(beacon), null, null, callback)
        } catch (e: RuntimeException) { // some phones throw instead of reporting a status
            advertiseCallback = null
            fail(tr("This phone refused to broadcast (%s). Use the siren.", e.message))
        }
    }

    /** It has no say in whether the SOS is on the air. If it failed, it is tried again later. */
    private fun longRangeChanged() {
        mutableState.value = mutableState.value.copy(longRange = longRange.onAir)
        if (!longRange.onAir) main.postDelayed(::updatePacket, LONG_RETRY_MS)
    }

    private var sparing = false
    private fun lowBattery() = getSystemService(BatteryManager::class.java).run {
        !isCharging && getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 0 until 30
    }

    private fun stopAdvertising() {
        longRange.stop()
        val callback = advertiseCallback ?: return
        advertiseCallback = null
        advertising = null
        mutableState.value = mutableState.value.copy(broadcasting = false, longRange = false)
        try {
            adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(callback)
        } catch (_: RuntimeException) {
            // Bluetooth is already off, which stopped it for us.
        }
    }

    private fun fail(message: String) {
        mutableState.value = mutableState.value.copy(broadcasting = false, longRange = false, problem = message)
        notifyState()
    }

    private fun updatePacket() {
        val set = advertising ?: return
        val beacon = currentBeacon()
        set.setAdvertisingData(mainData(beacon))
        set.setScanResponseData(detailsData(beacon))
        longRange.send(Mesh.service(mainBlock(beacon), detailsBlock(beacon)))
    }

    private fun mainBlock(beacon: Beacon) = Beacon.MAIN_UUID to beacon.encodeMain()
    private fun detailsBlock(beacon: Beacon) = Beacon.DETAILS_UUID to Beacon.encodeDetails(beacon.details!!)
    private fun mainData(beacon: Beacon) = Mesh.service(mainBlock(beacon))
    private fun detailsData(beacon: Beacon) = Mesh.service(detailsBlock(beacon))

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
                flood = profile.flood,
            ),
            listening = mesh.state.value.scanning,
            automatic = mutableState.value.automatic,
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
    private fun scheduleRefresh() {
        KeepAlive.alarm(this, REFRESH_MS, refreshIntent())
        KeepAlive.beat(this)
    }

    override fun onTaskRemoved(rootIntent: Intent?) = KeepAlive.swipedAway(this)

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
        mutableState.value = SosState(problem = tr("Android blocked the SOS from starting: %s", refused))
        stopSelf()
        return false
    }

    private fun notifyState() {
        if (running) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr("SOS status"), NotificationManager.IMPORTANCE_DEFAULT))
        val state = mutableState.value
        val status = if (state.rung) tr("A rescuer nearby is making this phone sound.") else state.problem ?: if (state.automatic) tr("Started by itself after strong shaking. Open the app to stop it.") else if (state.broadcasting) tr("Phones nearby with SignalLink can find you.") else tr("Starting…")
        // In one notice, because Android bundles several and cuts their text short.
        val medical = Profile.load(this).medical.trim()
        val text = if (medical.isEmpty() || state.rung || state.problem != null) status else tr("Medical card: %s", medical) + "\n" + status
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sos)
            .setContentTitle(if (state.broadcasting) tr("SOS is broadcasting") else tr("SOS is not being sent"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            .build()
    }

    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_AUTOMATIC = "automatic"
        private const val ACTION_SIREN = "siren"
        private const val ACTION_REFRESH = "refresh"
        private const val CHANNEL = "sos"
        private const val NOTIFICATION_ID = 1
        private const val RETRY_MS = 10_000L
        private const val LONG_RETRY_MS = 65_000L
        private const val RING_MS = 30_000L
        private const val SEARCH_MS = 2 * 60_000L
        private const val REFRESH_MS = 15 * 60_000L
        private const val SAVER_MS = 2_500L
        private const val GOOD_FIX_M = 30f

        private val mutableState = MutableStateFlow(SosState())
        val state: StateFlow<SosState> = mutableState.asStateFlow()

        /** Starts the SOS, or sends a changed profile if it is already running. */
        fun start(context: Context) = send(context, ACTION_START)
        fun startByItself(context: Context) = send(context, ACTION_AUTOMATIC)
        fun startIntent(context: Context): Intent = Intent(context, SosService::class.java).setAction(ACTION_START)
        fun toggleSiren(context: Context) = send(context, ACTION_SIREN)

        fun stop(context: Context) {
            prefs(context).edit { putBoolean("active", false) }
            context.stopService(Intent(context, SosService::class.java))
        }

        /** After a crash or a kill that Android did not undo, opening the app picks the SOS up again. */
        fun resumeIfInterrupted(context: Context) {
            if (prefs(context).getBoolean("active", false) && !state.value.active) send(context, ACTION_REFRESH)
        }

        /** Shows the notification again, for example in the other language. */
        fun refresh(context: Context) = send(context, ACTION_REFRESH)

        private fun send(context: Context, action: String) {
            // Android kills the app if a Bluetooth service starts without the Bluetooth permission.
            if (!hasBluetoothPermission(context)) {
                mutableState.value = mutableState.value.copy(problem = tr("Allow Nearby devices for SignalLink, then press SOS again."))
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
            refused = e.message ?: tr("unknown reason")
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
