package com.signallink.sos

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Lets a phone that is neither lost nor searching carry other people's SOS messages further. */
class HelperService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main + Job())
    private var running = false

    private val bluetoothEvents = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = Mesh.get(context).bluetoothChanged()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android demands the notification even if we are about to stop.
        val allowed = goForeground(this, NOTIFICATION_ID, notification(Mesh.get(this).state.value)) == null
        if (!allowed || !prefs(this).getBoolean("helper", false)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            mutableActive.value = true
            ContextCompat.registerReceiver(
                this, bluetoothEvents, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED,
            )
            val mesh = Mesh.get(this)
            mesh.start(Role.HELPER)
            scope.launch {
                mesh.state.map { notification(it) to text(it) }.distinctUntilChanged { a, b -> a.second == b.second }
                    .collect { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, it.first) }
            }
        }
        Mesh.get(this).wake()
        getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + WAKE_MS, wakeIntent(),
        )
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (running) {
            unregisterReceiver(bluetoothEvents)
            getSystemService(AlarmManager::class.java).cancel(wakeIntent())
            Mesh.get(this).stop(Role.HELPER)
        }
        mutableActive.value = false
        super.onDestroy()
    }

    private fun wakeIntent() = PendingIntent.getForegroundService(
        this, 2, Intent(this, HelperService::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun text(state: MeshState) = state.problem ?: state.quietBecause ?: when (state.passingOn) {
        0 -> "Listening. No SOS nearby."
        1 -> "Passing on 1 SOS. Open the app to see it."
        else -> "Passing on ${state.passingOn} SOS messages. Open the app to see them."
    }

    private fun notification(state: MeshState): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Helping others", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_sos)
            .setContentTitle("Helping SOS messages travel further")
            .setContentText(text(state))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            .build()
    }

    companion object {
        private const val CHANNEL = "helper"
        private const val NOTIFICATION_ID = 2
        private const val WAKE_MS = 15 * 60_000L
        private val mutableActive = MutableStateFlow(false)
        val active: StateFlow<Boolean> = mutableActive.asStateFlow()

        fun set(context: Context, on: Boolean) {
            prefs(context).edit { putBoolean("helper", on) }
            val intent = Intent(context, HelperService::class.java)
            if (!on) context.stopService(intent)
            // Android kills the app if a Bluetooth service starts without the Bluetooth permission.
            else if (hasBluetoothPermission(context)) ContextCompat.startForegroundService(context, intent)
        }

        fun resumeIfWanted(context: Context) {
            if (prefs(context).getBoolean("helper", false) && !active.value) set(context, true)
        }
    }
}
