package com.signallink.sos

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit

/**
 * Brings the app back after the phone has killed it. Xiaomi, Redmi and POCO phones do that often,
 * and there no app can start by itself unless its Autostart switch is on, so the home page asks.
 */
object KeepAlive {
    private const val BEAT_MS = 30_000L
    private const val MIUI_AUTOSTART = "miui.intent.action.OP_AUTO_START"
    private const val MIUI_BATTERY = "miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY"
    private const val MIUI_AUTOSTART_OP = 10008
    private val main = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- coming back

    /**
     * While the app lives it keeps pushing this alarm back, so it only rings after a kill. It does
     * not wake a sleeping phone; the services have their own alarms every 15 minutes for that.
     */
    fun beat(context: Context) {
        val app = context.applicationContext
        main.removeCallbacksAndMessages(null)
        main.post(object : Runnable {
            override fun run() {
                if (!wanted(app)) return app.getSystemService(AlarmManager::class.java).cancel(revival(app))
                alarm(app, 2 * BEAT_MS, revival(app), wake = false)
                main.postDelayed(this, BEAT_MS)
            }
        })
    }

    /** Someone swiped the app away, which makes some phones kill it a moment later. */
    fun swipedAway(context: Context) = alarm(context, 1500, revival(context), wake = true)

    private fun wanted(context: Context) = prefs(context).run { getBoolean("active", false) || getBoolean("helper", false) || getBoolean("quake", false) }

    private fun revival(context: Context) =
        PendingIntent.getBroadcast(context, 8, Intent(context, RevivalReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

    /** Android lets an app start its services from an exact alarm, but not from an ordinary one. */
    @SuppressLint("MissingPermission") // asked for just before
    fun alarm(context: Context, delayMs: Long, what: PendingIntent, wake: Boolean = true) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val type = if (wake) AlarmManager.ELAPSED_REALTIME_WAKEUP else AlarmManager.ELAPSED_REALTIME
        val at = SystemClock.elapsedRealtime() + delayMs
        when {
            Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms() -> alarms.setAndAllowWhileIdle(type, at, what)
            wake -> alarms.setExactAndAllowWhileIdle(type, at, what)
            else -> alarms.setExact(type, at, what)
        }
    }

    // ---------------------------------------------------------------- what the owner has to allow

    fun runsFreely(context: Context) = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    @SuppressLint("BatteryLife") // an SOS that Android puts to sleep is worth nothing
    fun freelyIntent(context: Context) = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))

    /** True, false, or null when the phone has the switch but does not say how it stands. */
    fun autostart(context: Context): Boolean? {
        if (context.packageManager.resolveActivity(Intent(MIUI_AUTOSTART), 0) == null) return true
        if (prefs(context).getBoolean("autostart_confirmed", false)) return true
        return try { // Xiaomi keeps the switch as an app operation without a public name
            val mode = AppOpsManager::class.java
                .getMethod("checkOpNoThrow", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
                .invoke(context.getSystemService(AppOpsManager::class.java), MIUI_AUTOSTART_OP, Process.myUid(), context.packageName)
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            null
        }
    }
    fun confirmAutostart(context: Context) = prefs(context).edit { putBoolean("autostart_confirmed", true) }
    fun autostartIntent() = Intent(MIUI_AUTOSTART)

    /** Xiaomi's own battery page for this app, where "No restrictions" is. Null on other phones. */
    fun xiaomiBatteryIntent(context: Context) = Intent(MIUI_BATTERY)
        .putExtra("package_name", context.packageName).putExtra("package_label", context.getString(R.string.app_name))
        .takeIf { context.packageManager.resolveActivity(it, 0) != null }
}

class RevivalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Updater.resume(context)
        KeepAlive.beat(context)
    }
}
