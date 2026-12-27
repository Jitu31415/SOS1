package com.signallink.sos

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.os.SystemClock

/**
 * Repeats a message on Bluetooth 5's long range ("LE Coded PHY"), which sends every bit eight times
 * over. Only phones that support it can hear it, so this is always an extra beside the normal signal
 * and never replaces it: it starts after the normal one, and when it fails nothing else changes.
 */
@SuppressLint("MissingPermission") // only used once the normal signal is on the air
class LongRangeSender(private val adapter: () -> BluetoothAdapter?, private val changed: () -> Unit = {}) {
    private var callback: AdvertisingSetCallback? = null
    private var set: AdvertisingSet? = null
    private var enabled = false
    private var retryAt = 0L

    val onAir get() = set != null && enabled

    /** Null keeps quiet until the next message. */
    fun send(data: AdvertiseData?) {
        val running = set
        when {
            running != null -> {
                if (data != null) running.setAdvertisingData(data)
                if (enabled != (data != null)) {
                    enabled = data != null
                    running.enableAdvertising(enabled, 0, 0)
                }
            }
            data != null && callback == null && SystemClock.elapsedRealtime() >= retryAt -> start(data)
        }
    }

    private fun start(data: AdvertiseData) {
        val bluetooth = adapter()?.takeIf { it.hasLongRange() } ?: return
        val new = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(started: AdvertisingSet?, txPower: Int, status: Int) {
                if (callback !== this) return
                if (status == ADVERTISE_SUCCESS && started != null) {
                    set = started
                    enabled = true
                } else failed()
                changed()
            }
        }
        callback = new
        val parameters = AdvertisingSetParameters.Builder()
            .setLegacyMode(false)
            .setPrimaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setSecondaryPhy(BluetoothDevice.PHY_LE_CODED)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM) // 4 per second
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        try {
            bluetooth.bluetoothLeAdvertiser?.startAdvertisingSet(parameters, data, null, null, null, new) ?: failed()
        } catch (_: RuntimeException) { // some phones throw instead of reporting a status
            failed()
        }
    }

    private fun failed() {
        callback = null
        retryAt = SystemClock.elapsedRealtime() + RETRY_MS
    }

    fun stop() {
        val running = callback ?: return
        callback = null
        set = null
        enabled = false
        try {
            adapter()?.bluetoothLeAdvertiser?.stopAdvertisingSet(running)
        } catch (_: RuntimeException) {
            // Bluetooth is already off, which stopped it for us.
        }
    }

    /** The normal signal needs the room. */
    fun giveWay() {
        stop()
        retryAt = SystemClock.elapsedRealtime() + RETRY_MS
    }

    private companion object {
        const val RETRY_MS = 60_000L
    }
}

/** Both blocks of a message travel in one packet here: two of 13 bytes, each with an 18-byte header. */
private const val PACKET_BYTES = 62

/** Phones only answer this while Bluetooth is on. */
fun BluetoothAdapter.hasLongRange() =
    isLeCodedPhySupported && isLeExtendedAdvertisingSupported && leMaximumAdvertisingDataLength >= PACKET_BYTES
