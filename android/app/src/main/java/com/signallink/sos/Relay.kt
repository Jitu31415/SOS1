package com.signallink.sos

import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Where a phone was when it heard someone who could not send a position of their own. */
data class Place(val latitude: Double, val longitude: Double, val accuracyMeters: Int)

/**
 * An SOS passed on by a phone that is not the one in trouble. Same two 13-byte blocks as [Beacon]:
 *
 *   MAIN     flags(1) id(4) latitude(3) longitude(3) hops+age(2)
 *   DETAILS  tag(2) people(1) battery(1) accuracy(1) fixAge(1) name(7)
 *
 * It has its own UUIDs on purpose. A phone that took a relayed SOS for a real one would show the
 * relay's signal strength and send rescuers to the wrong place, so older versions must ignore it.
 */
data class Relay(
    val beacon: Beacon,
    /** How many phones have passed it on. */
    val hops: Int,
    /** Seconds since some phone heard the person's own phone. Never less than the truth. */
    val ageSeconds: Int,
    /** Set when the person sent no position: where the phone that heard them was. */
    val near: Place? = null,
) {
    fun encodeMain(): ByteArray {
        val latitude = beacon.latitude ?: near?.latitude
        val longitude = beacon.longitude ?: near?.longitude
        var flags = VERSION shl 5
        if (beacon.trapped) flags = flags or TRAPPED
        if (beacon.injured) flags = flags or INJURED
        if (beacon.automatic) flags = flags or AUTOMATIC
        if (beacon.hasLocation) flags = flags or LOCATED else if (near != null) flags = flags or NEAR
        return ByteBuffer.allocate(Beacon.BLOCK_SIZE)
            .put(flags.toByte())
            .putInt(beacon.id)
            .put24(squeeze(latitude ?: 0.0, 90.0))
            .put24(squeeze(longitude ?: 0.0, 180.0))
            .putShort(((hops.coerceIn(1, MAX_HOPS) shl 10) or packAge(ageSeconds)).toShort())
            .array()
    }

    fun encodeDetails(): ByteArray {
        val details = beacon.details ?: Beacon.Details()
        val plain = Beacon.encodeDetails(
            if (near == null || beacon.hasLocation) details
            else details.copy(accuracyMeters = near.accuracyMeters, fixAgeMinutes = null)
        )
        return ByteBuffer.allocate(Beacon.BLOCK_SIZE)
            .putShort(tag(beacon.id))
            .put(plain, 0, 4)
            .put(Beacon.encodeName(details.name, NAME_BYTES))
            .array()
    }

    companion object {
        const val NAME_BYTES = 7
        /** More phones than this are still possible; the count just stops rising. */
        const val MAX_HOPS = 63
        const val MAX_AGE_SECONDS = 10 * 3600

        private const val VERSION = 1
        private const val TRAPPED = 1
        private const val INJURED = 2
        private const val LOCATED = 4
        private const val NEAR = 8
        private const val AUTOMATIC = 16
        private const val FINE = 600 // steps of 2 s, then steps of 90 s
        private const val MASK24 = 0xFFFFFF

        fun decode(main: ByteArray?, details: ByteArray?): Relay? {
            if (main == null || main.size != Beacon.BLOCK_SIZE) return null
            val buffer = ByteBuffer.wrap(main)
            val flags = buffer.get().toInt() and 0xFF
            if (flags shr 5 != VERSION) return null
            val id = buffer.getInt()
            val latitude = stretch(buffer.get24(), 90.0)
            val longitude = stretch(buffer.get24(), 180.0)
            val hopsAndAge = buffer.getShort().toInt() and 0xFFFF
            val hops = hopsAndAge shr 10
            if (hops == 0) return null
            // While a phone switches between two messages, one can arrive with the other's details.
            val more = details
                ?.takeIf { it.size == Beacon.BLOCK_SIZE && ByteBuffer.wrap(it).getShort() == tag(id) }
                ?.let { Beacon.decodeDetails(it.copyOfRange(2, it.size)) }
            val located = flags and LOCATED != 0
            val isNear = !located && flags and NEAR != 0
            return Relay(
                beacon = Beacon(
                    id = id,
                    trapped = flags and TRAPPED != 0,
                    injured = flags and INJURED != 0,
                    latitude = latitude.takeIf { located },
                    longitude = longitude.takeIf { located },
                    details = if (isNear) more?.copy(accuracyMeters = null) else more,
                    automatic = flags and AUTOMATIC != 0,
                ),
                hops = hops,
                ageSeconds = unpackAge(hopsAndAge and 0x3FF),
                near = if (isNear) Place(latitude, longitude, more?.accuracyMeters ?: 100) else null,
            )
        }

        /** Details for a [Shout], which has no room for the name or the age of the position. */
        internal fun detailsFor(main: ByteArray, three: ByteArray): ByteArray = ByteBuffer.allocate(Beacon.BLOCK_SIZE)
            .putShort(tag(ByteBuffer.wrap(main, 1, 4).getInt())).put(three).put(-1).array()

        // Always rounds up. If an age could shrink on its way around a circle of phones, they would
        // keep a lost SOS looking fresh for ever.
        internal fun packAge(seconds: Int): Int {
            val s = seconds.coerceAtLeast(0)
            return if (s <= FINE * 2) (s + 1) / 2 else (FINE + (s - FINE * 2 + 89) / 90).coerceAtMost(1023)
        }
        internal fun unpackAge(packed: Int): Int = if (packed <= FINE) packed * 2 else FINE * 2 + (packed - FINE) * 90

        private fun tag(id: Int): Short = (id xor (id ushr 16)).toShort()

        // 24 bits put a position within about 2 m, which is better than the GPS it came from.
        private fun squeeze(degrees: Double, limit: Double) =
            ((degrees + limit) / (2 * limit) * MASK24).roundToInt().coerceIn(0, MASK24)
        private fun stretch(value: Int, limit: Double) = value.toDouble() / MASK24 * 2 * limit - limit

        private fun ByteBuffer.put24(value: Int) =
            put((value shr 16).toByte()).put((value shr 8).toByte()).put(value.toByte())
        private fun ByteBuffer.get24() =
            ((get().toInt() and 0xFF) shl 16) or ((get().toInt() and 0xFF) shl 8) or (get().toInt() and 0xFF)
    }
}

/** A rescuer asking one SOS phone in range to sound its siren: version(1) id(4). */
object Ring {
    private const val VERSION: Byte = 1
    fun encode(id: Int): ByteArray = ByteBuffer.allocate(5).put(VERSION).putInt(id).array()
    fun decode(bytes: ByteArray?): Int? {
        if (bytes == null || bytes.size != 5 || bytes[0] != VERSION) return null
        return ByteBuffer.wrap(bytes, 1, 4).getInt()
    }
}
