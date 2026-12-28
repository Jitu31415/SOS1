package com.signallink.sos

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sends the SOS by itself after an earthquake, for someone who cannot reach their phone.
 *
 * [QuakeDetector] decides from the motion sensor alone, without any network. Then the phone sounds
 * for [COUNTDOWN_MS] and sends the SOS unless someone stops it. A phone that was being carried
 * cannot be judged that way, and one that is unlocked is being used. For those the public USGS
 * earthquake list is a backup while there is internet: it only asks "Are you OK?" and never starts an SOS.
 */
class QuakeService : Service(), SensorEventListener {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val detector = QuakeDetector()
    private val siren by lazy { Siren(this) }
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalLink:quake")
            .apply { setReferenceCounted(false) }
    }
    private var running = false
    private var holdsAwake = false
    private var listCheckedAt = 0L

    /** The screen is on and unlocked: someone is using the phone, and can press SOS themselves. */
    private var inUse = false
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            inUse = getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android demands the notification even if we are about to stop.
        if (!enterForeground() || !prefs(this).getBoolean(WANTED, false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) begin()
        KeepAlive.beat(this)
        when (intent?.action) {
            ACTION_OK -> endAlarm()
            ACTION_SEND -> if (mutableAlarm.value != null) send(automatic = false)
        }
        return START_STICKY
    }

    private fun begin() {
        running = true
        val sensors = getSystemService(SensorManager::class.java)
        // The kind that wakes the phone lets it sleep in between. Without it, it has to stay awake.
        val waking = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
        val sensor = waking ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sensor == null) {
            stopSelf()
            return
        }
        mutableActive.value = true
        screen.onReceive(this, null)
        val changes = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) }
        ContextCompat.registerReceiver(this, screen, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        // During an SOS there is nothing left to watch for, and the battery is needed.
        scope.launch(Dispatchers.Main) {
            SosService.state.map { it.active }.distinctUntilChanged().collect { sos ->
                holdsAwake = !sos && waking == null
                if (sos) {
                    endAlarm()
                    sensors.unregisterListener(this@QuakeService)
                    if (awake.isHeld) awake.release()
                } else {
                    if (holdsAwake) awake.acquire()
                    sensors.registerListener(this@QuakeService, sensor, READING_US, if (holdsAwake) 0 else BATCH_US, main)
                }
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) = KeepAlive.swipedAway(this)

    override fun onDestroy() {
        if (running) {
            if (active.value) unregisterReceiver(screen)
            getSystemService(SensorManager::class.java).unregisterListener(this)
            endAlarm()
            if (awake.isHeld) awake.release()
        }
        scope.cancel()
        mutableActive.value = false
        super.onDestroy()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        // Readings left out are a pause to the detector, so it waits for the phone to lie still again.
        val shaking = !inUse && detector.add(event.timestamp, event.values[0], event.values[1], event.values[2])
        if (shaking && mutableAlarm.value == null && !Updater.sosActive(this)) startAlarm()
        val now = SystemClock.elapsedRealtime()
        if (listCheckedAt == 0L || now - listCheckedAt > LIST_MS) {
            listCheckedAt = now
            scope.launch { checkList() }
        }
    }

    // ---------------------------------------------------------------- the alarm

    private val sendNow = Runnable { send(automatic = true) }

    private fun startAlarm() {
        awake.acquire(COUNTDOWN_MS + 10_000L)
        mutableAlarm.value = SystemClock.elapsedRealtime() + COUNTDOWN_MS
        siren.start()
        main.postDelayed(sendNow, COUNTDOWN_MS)
        channel(ALARM_CHANNEL, tr("Earthquake alarm"), NotificationManager.IMPORTANCE_HIGH)
        getSystemService(NotificationManager::class.java).notify(
            ALARM_ID,
            NotificationCompat.Builder(this, ALARM_CHANNEL)
                .setSmallIcon(R.drawable.ic_sos)
                .setContentTitle(tr("Strong shaking. Are you OK?"))
                .setContentText(tr("This phone sends an SOS in 1 minute unless you stop it."))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setContentIntent(openApp())
                .setFullScreenIntent(openApp(), true)
                .addAction(0, tr("I'm OK"), mine(5, ACTION_OK))
                .addAction(0, tr("Send SOS now"), mine(6, ACTION_SEND))
                .build(),
        )
    }

    private fun endAlarm() {
        if (mutableAlarm.value == null) return
        mutableAlarm.value = null
        main.removeCallbacks(sendNow)
        siren.stop()
        getSystemService(NotificationManager::class.java).cancel(ALARM_ID)
        if (holdsAwake) awake.acquire() else if (awake.isHeld) awake.release()
    }

    private fun send(automatic: Boolean) {
        endAlarm()
        try {
            if (automatic) SosService.startByItself(this) else SosService.start(this)
        } catch (e: RuntimeException) { // Android may forbid it from the background
            ask(tr("Your SOS could not start"), tr("Tap Send SOS. Android said: %s", e.message))
        }
    }

    // ---------------------------------------------------------------- the public list

    /** Downloads the whole short list and compares it here, so nobody learns where this phone is. */
    private fun checkList() {
        val place = lastPlace() ?: return
        val network = getSystemService(ConnectivityManager::class.java)
        if (network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) return
        val quakes = try {
            val connection = URL(LIST).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("User-Agent", "SignalLink")
            try {
                read(connection.inputStream.bufferedReader().use { it.readText() })
            } finally {
                connection.disconnect()
            }
        } catch (_: IOException) {
            return // no connection after all; the motion sensor does not need it
        } catch (_: JSONException) {
            return
        }
        val worst = quakes.filter { it.shakingAt(place.first, place.second) >= ReportedQuake.STRONG_SHAKING }.maxByOrNull { it.magnitude } ?: return
        if (Updater.sosActive(this) || mutableAlarm.value != null || prefs(this).getString(ASKED, null) == worst.id) return
        prefs(this).edit { putString(ASKED, worst.id) }
        ask(
            tr("Earthquake near you. Are you OK?"),
            tr("Magnitude %s, about %s km away, says the USGS. If you need help, tap Send SOS.", worst.magnitude, worst.kilometres(place.first, place.second).toInt()),
        )
    }

    private fun read(json: String): List<ReportedQuake> {
        val features = JSONObject(json).getJSONArray("features")
        return (0 until features.length()).mapNotNull { index ->
            val feature = features.getJSONObject(index)
            val facts = feature.getJSONObject("properties")
            val point = feature.getJSONObject("geometry").getJSONArray("coordinates")
            if (facts.isNull("mag")) null
            else ReportedQuake(feature.getString("id"), facts.getDouble("mag"), point.getDouble(1), point.getDouble(0), point.optDouble(2, 10.0), facts.getLong("time"))
        }
    }

    private fun lastPlace(): Pair<Double, Double>? {
        val locations = getSystemService(LocationManager::class.java)
        val here = locations.allProviders.mapNotNull {
            try {
                locations.getLastKnownLocation(it)
            } catch (_: SecurityException) {
                null
            }
        }.maxByOrNull { it.elapsedRealtimeNanos } ?: return null
        return here.latitude to here.longitude
    }

    private fun ask(title: String, text: String) {
        channel(ALARM_CHANNEL, tr("Earthquake alarm"), NotificationManager.IMPORTANCE_HIGH)
        getSystemService(NotificationManager::class.java).notify(
            ASK_ID,
            NotificationCompat.Builder(this, ALARM_CHANNEL).setSmallIcon(R.drawable.ic_sos).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setContentIntent(openApp()).setAutoCancel(true)
                .addAction(0, tr("Send SOS"), PendingIntent.getForegroundService(this, 7, SosService.startIntent(this), PendingIntent.FLAG_IMMUTABLE))
                .build(),
        )
    }

    // ---------------------------------------------------------------- Android's paperwork

    private fun openApp() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
    private fun mine(code: Int, action: String) =
        PendingIntent.getForegroundService(this, code, Intent(this, QuakeService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun channel(id: String, name: String, importance: Int) = getSystemService(NotificationManager::class.java)
        .createNotificationChannel(NotificationChannel(id, name, importance).apply { if (id == ALARM_CHANNEL) setSound(null, null) }) // the siren is louder

    private fun enterForeground(): Boolean {
        channel(CHANNEL, tr("Watching for earthquakes"), NotificationManager.IMPORTANCE_LOW)
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sos)
            .setContentTitle(tr("Ready for an earthquake"))
            .setContentText(tr("Sends an SOS by itself after strong shaking."))
            .setOngoing(true)
            .setContentIntent(openApp())
            .build()
        val special = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // Lets the SOS find its position although nobody has the app open.
        val location = if (Build.VERSION.SDK_INT >= 29 && hasLocationPermission(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        for (type in listOf(special or location, special).distinct()) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
                return true
            } catch (_: RuntimeException) {
                // After a restart in the background Android refuses the location type.
            }
        }
        return false
    }

    companion object {
        const val COUNTDOWN_MS = 60_000L
        private const val WANTED = "quake"
        private const val ASKED = "quake_asked"
        private const val ACTION_OK = "ok"
        private const val ACTION_SEND = "send"
        private const val CHANNEL = "quake"
        private const val ALARM_CHANNEL = "quake_alarm"
        private const val NOTIFICATION_ID = 4
        private const val ALARM_ID = 5
        private const val ASK_ID = 6
        private const val READING_US = 20_000 // 50 a second
        private const val BATCH_US = 10_000_000
        private const val LIST_MS = 15 * 60_000L
        private const val LIST = "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/4.5_hour.geojson"

        private val mutableActive = MutableStateFlow(false)
        val active: StateFlow<Boolean> = mutableActive.asStateFlow()
        private val mutableAlarm = MutableStateFlow<Long?>(null)
        /** While the phone asks "Are you OK?": when the SOS will start, as elapsedRealtime. */
        val alarm: StateFlow<Long?> = mutableAlarm.asStateFlow()

        fun set(context: Context, on: Boolean) {
            prefs(context).edit { putBoolean(WANTED, on) }
            val intent = Intent(context, QuakeService::class.java)
            if (on) ContextCompat.startForegroundService(context, intent) else context.stopService(intent)
        }

        fun resumeIfWanted(context: Context) {
            if (prefs(context).getBoolean(WANTED, false) && !active.value) set(context, true)
        }

        fun imOk(context: Context) = act(context, ACTION_OK)
        fun sendNow(context: Context) = act(context, ACTION_SEND)
        private fun act(context: Context, action: String) =
            ContextCompat.startForegroundService(context, Intent(context, QuakeService::class.java).setAction(action))
    }
}
