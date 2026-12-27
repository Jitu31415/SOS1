package com.signallink.sos

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.random.Random

/**
 * Keeps phones in step without a leader, the way some fireflies come to flash together: each one
 * moves its next flash towards the flashes it notices. The flash here is a short Bluetooth message
 * saying when the sender's next Wi-Fi slot is, see [WifiShout]. Times are elapsedRealtime milliseconds.
 */
class Fireflies(private val period: Long, first: Long, private val random: Random = Random) {
    var next = first
        private set

    /**
     * Another phone's slot is at [theirs]. True if ours moved. The size of the step is random because
     * equal steps can cancel out for ever when phones stand in a ring.
     */
    fun notice(theirs: Long, now: Long): Boolean {
        val gap = Math.floorMod(theirs - next + period / 2, period) - period / 2
        // The message is up to one turn old, so a small gap means nothing.
        if (abs(gap) <= CLOSE_MS) return false
        next += (gap * random.nextDouble()).toLong()
        if (next < now - LATE_MS) next += period
        return true
    }

    /** For a phone that knows the exact time. It keeps to the clock, and the others gather around it. */
    fun hold(at: Long) {
        next = at
    }

    fun flashed(now: Long) {
        while (next <= now + LATE_MS) next += period
    }

    companion object {
        const val CLOSE_MS = 3_000L
        const val LATE_MS = 10_000L
        private const val VERSION: Byte = 1

        /** version(1) milliseconds until the sender's next slot(4) */
        fun encode(dueIn: Long): ByteArray = ByteBuffer.allocate(5).put(VERSION).putInt(dueIn.toInt()).array()
        fun decode(bytes: ByteArray?): Long? {
            if (bytes == null || bytes.size != 5 || bytes[0] != VERSION) return null
            return ByteBuffer.wrap(bytes, 1, 4).getInt().toLong().takeIf { it in 0..WifiShout.EVERY_MS }
        }
    }
}
