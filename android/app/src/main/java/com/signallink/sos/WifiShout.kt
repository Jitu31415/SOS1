package com.signallink.sos

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.time.DateTimeException
import java.util.Base64
import java.util.UUID
import java.util.zip.CRC32
import kotlin.random.Random

/**
 * One SOS as the name of a Wi-Fi network: "DIRECT-SL" and 17 bytes as 23 letters, which together is
 * the 32 characters a name may have. Any phone sees it in a plain Wi-Fi scan, without connecting.
 *
 *   the MAIN block of a [Relay](13) people(1) battery(1) accuracy(1) own(1 bit) check(7 bits)
 */
object Shout {
    /** Android insists on "DIRECT-" and two letters. Ours tell our names from a printer's or a TV's. */
    const val PREFIX = "DIRECT-SL"
    private const val SIZE = 17
    private const val OWN = 0x80

    /** [own] means the sender is the person in trouble, so nobody has passed it on yet. */
    fun encode(relay: Relay, own: Boolean): String {
        val bytes = relay.encodeMain() + relay.encodeDetails().copyOfRange(2, 5) + 0
        bytes[SIZE - 1] = (check(bytes) or if (own) OWN else 0).toByte()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun decode(name: String?): Relay? {
        if (name == null || !name.startsWith(PREFIX)) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(name.substring(PREFIX.length))
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (bytes.size != SIZE) return null
        val last = bytes[SIZE - 1].toInt()
        if (last and 0x7F != check(bytes)) return null
        val main = bytes.copyOf(Beacon.BLOCK_SIZE)
        val relay = Relay.decode(main, Relay.detailsFor(main, bytes.copyOfRange(Beacon.BLOCK_SIZE, SIZE - 1))) ?: return null
        return if (last and OWN != 0) relay.copy(hops = 0) else relay
    }

    private fun check(bytes: ByteArray) = CRC32().apply { update(bytes, 0, SIZE - 1) }.value.toInt() and 0x7F
}

/** Whether this phone can shout. Hearing one needs only a Wi-Fi scan, which nearly every phone can do. */
enum class WifiState { UNSUPPORTED, OFF, READY }

/**
 * A rare, loud extra beside Bluetooth. Every quarter of an hour all phones listen on Wi-Fi at the
 * same moment, and those that carry an SOS shout one of them for [ON_AIR_MS]. Keeping to the same
 * moment is what makes it work: Wi-Fi is far too hungry to leave on, and Android allows only a few
 * scans. Everyone starts from their own clock, and [Fireflies] pulls wrong clocks into step.
 * A shout is an empty Wi-Fi Direct group that is closed again; nobody can join it.
 */
@SuppressLint("MissingPermission") // checked in state() and scan()
class WifiShout(
    private val context: Context,
    /** The name to shout, or null to only listen. True for one slot in four, for phones low on battery. */
    private val message: (Boolean) -> String?,
    private val heard: (Relay, Long) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val direct = context.getSystemService(WifiP2pManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val channel by lazy { direct?.initialize(context, Looper.getMainLooper(), null) }
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SignalLink:wifi").apply { setReferenceCounted(false) }
    private var running = false
    private var shouting = false
    private var slots = 0
    private var fireflies = Fireflies(EVERY_MS, 0)

    /** For the flash that keeps nearby phones in step. */
    fun dueIn() = (fireflies.next - SystemClock.elapsedRealtime()).coerceIn(0, EVERY_MS)

    /** Another phone flashed: its next slot is this far away. */
    fun flashSeen(dueIn: Long) {
        if (!running || exactTime() != null) return
        val now = SystemClock.elapsedRealtime()
        if (fireflies.notice(now + dueIn - MeshStore.TURN_MS / 2, now)) schedule()
    }

    fun state(): WifiState = when {
        Build.VERSION.SDK_INT < 29 || !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) -> WifiState.UNSUPPORTED
        !hasWifiPermission(context) -> WifiState.UNSUPPORTED
        !wifi.isWifiEnabled -> WifiState.OFF
        else -> WifiState.READY
    }

    private val events = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) =
            if (intent.action == ACTION_SLOT) slot() else read()
    }

    fun start() {
        if (running) return
        running = true
        val now = SystemClock.elapsedRealtime()
        fireflies = Fireflies(EVERY_MS, now + untilSlot(exactTime() ?: System.currentTimeMillis()))
        slots = (System.currentTimeMillis() / EVERY_MS % 4).toInt()
        val filter = IntentFilter(ACTION_SLOT).apply { addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION) }
        ContextCompat.registerReceiver(context, events, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        schedule()
    }

    fun stop() {
        if (!running) return
        running = false
        context.unregisterReceiver(events)
        alarms.cancel(slotIntent())
        main.removeCallbacksAndMessages(null)
        endShout()
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun slotIntent() = PendingIntent.getBroadcast(
        context, 5, Intent(ACTION_SLOT).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun schedule() {
        val at = fireflies.next
        if (Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, slotIntent())
        } else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, slotIntent())
    }

    private fun slot() {
        if (!running) return
        wakeLock.acquire(ON_AIR_MS + 10_000L)
        val now = SystemClock.elapsedRealtime()
        fireflies.flashed(now)
        exactTime()?.let { fireflies.hold(now + untilSlot(it)) }
        schedule()
        slots++
        if (state() == WifiState.READY) message(slots % 4 == 0)?.let(::shout)
        // Phones are a few seconds apart and a scan can miss a name, so listen three times.
        for (delay in longArrayOf(6_000L, 17_000L, 28_000L)) main.postDelayed(::scan, delay)
        // And once at a random time, for groups that are out of step because they have never met.
        // A phone that goes back to sleep does it a little late, or skips it.
        main.postDelayed(::scan, Random.nextLong(3 * 60_000L, EVERY_MS - 2 * 60_000L))
        main.postDelayed({
            endShout()
            wakeLock.release()
        }, ON_AIR_MS)
    }

    private fun shout(name: String) {
        if (Build.VERSION.SDK_INT < 29) return
        val channel = channel ?: return
        val config = WifiP2pConfig.Builder()
            .setNetworkName(name)
            .setPassphrase(UUID.randomUUID().toString()) // told to nobody
            .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ) // reaches further than 5 GHz
            .build()
        shouting = true
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() = Unit
            override fun onFailure(reason: Int) { // for example the person is using Wi-Fi Direct themselves
                shouting = false
            }
        }
        try {
            // One of ours may be left over from a crash. Anybody else's group is left alone.
            direct?.requestGroupInfo(channel) { old ->
                if (!shouting) return@requestGroupInfo
                if (old?.networkName?.startsWith(Shout.PREFIX) == true) direct.removeGroup(channel, null)
                direct.createGroup(channel, config, listener)
            }
        } catch (_: RuntimeException) {
            shouting = false
        }
    }

    private fun endShout() {
        if (!shouting) return
        shouting = false
        try {
            channel?.let { direct?.removeGroup(it, null) }
        } catch (_: RuntimeException) {
            // Wi-Fi is off, which ended it for us.
        }
    }

    private fun scan() {
        if (!hasPreciseLocationPermission(context)) return
        try {
            @Suppress("DEPRECATION") // there is no replacement, and the limit of 4 in 2 minutes is enough
            wifi.startScan()
        } catch (_: RuntimeException) {
            // Another chance in a quarter of an hour.
        }
    }

    /** Also sees the scans that Android makes for itself. Results can be old, but each has its time. */
    private fun read() {
        if (!hasPreciseLocationPermission(context)) return
        val results = try {
            wifi.scanResults
        } catch (_: RuntimeException) {
            return
        }
        for (result in results.orEmpty()) {
            @Suppress("DEPRECATION") // the replacement needs Android 13 and adds quotes
            val relay = Shout.decode(result.SSID) ?: continue
            heard(relay, (result.timestamp / 1000).coerceAtMost(SystemClock.elapsedRealtime()))
        }
    }

    companion object {
        const val EVERY_MS = 15 * 60_000L
        const val ON_AIR_MS = 40_000L
        private const val ACTION_SLOT = "com.signallink.sos.WIFI_SLOT"

        internal fun untilSlot(clock: Long) = EVERY_MS - Math.floorMod(clock, EVERY_MS)

        /** From satellites or an internet time server. The phone's own clock may have been set by hand. */
        private fun exactTime(): Long? {
            for (clock in listOf({ if (Build.VERSION.SDK_INT >= 29) SystemClock.currentGnssTimeClock() else null },
                { if (Build.VERSION.SDK_INT >= 33) SystemClock.currentNetworkTimeClock() else null })) {
                try {
                    return clock()?.millis() ?: continue
                } catch (_: DateTimeException) {
                    // Not known since the phone started.
                }
            }
            return null
        }
    }
}

fun hasWifiPermission(context: Context) = if (Build.VERSION.SDK_INT >= 33) {
    ContextCompat.checkSelfPermission(context, Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
} else hasPreciseLocationPermission(context)
