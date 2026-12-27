package com.signallink.sos

import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt

/**
 * What one SOS phone tells everyone in range.
 *
 * It is sent as two Bluetooth LE service-data blocks of 13 bytes each. That is all that fits: a
 * legacy advertisement holds 31 bytes and the 128-bit UUID plus its header use 18 of them.
 *
 *   MAIN     flags(1) id(4) latitude(4) longitude(4)            in the advertisement itself
 *   DETAILS  people(1) battery(1) accuracy(1) fixAge(1) name(9) in the scan response
 *
 * MAIN alone is enough to find someone, so a receiver must accept a beacon without DETAILS.
 * Any change to this layout needs a new VERSION, or older phones will misread it.
 */
data class Beacon(
    val id: Int,
    val trapped: Boolean = false,
    val injured: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val details: Details? = null,
    /** Their phone is listening, so a rescuer in range can make it sound its siren. */
    val listening: Boolean = false,
) {
    data class Details(
        val people: Int? = null,
        val batteryPercent: Int? = null,
        val accuracyMeters: Int? = null,
        /** Age of the position when the packet was made, not of the packet. */
        val fixAgeMinutes: Int? = null,
        val name: String = "",
    )

    val hasLocation get() = latitude != null && longitude != null

    fun encodeMain(): ByteArray {
        var flags = VERSION shl 5
        if (trapped) flags = flags or TRAPPED
        if (injured) flags = flags or INJURED
        if (hasLocation) flags = flags or LOCATED
        if (listening) flags = flags or LISTENING
        return ByteBuffer.allocate(BLOCK_SIZE)
            .put(flags.toByte())
            .putInt(id)
            .putInt(((latitude ?: 0.0) * DEGREE_SCALE).roundToInt())
            .putInt(((longitude ?: 0.0) * DEGREE_SCALE).roundToInt())
            .array()
    }

    companion object {
        val MAIN_UUID: UUID = UUID.fromString("7d3a5e10-9c41-4f0b-8a76-51e0c5b2f901")
        val DETAILS_UUID: UUID = UUID.fromString("7d3a5e11-9c41-4f0b-8a76-51e0c5b2f901")
        val RELAY_UUID: UUID = UUID.fromString("7d3a5e12-9c41-4f0b-8a76-51e0c5b2f901")
        val RELAY_DETAILS_UUID: UUID = UUID.fromString("7d3a5e13-9c41-4f0b-8a76-51e0c5b2f901")
        val RING_UUID: UUID = UUID.fromString("7d3a5e14-9c41-4f0b-8a76-51e0c5b2f901")

        const val BLOCK_SIZE = 13
        const val NAME_BYTES = 9
        private const val VERSION = 1
        private const val TRAPPED = 1
        private const val INJURED = 2
        private const val LOCATED = 4
        private const val LISTENING = 8 // version 2.0 ignores this bit
        private const val DEGREE_SCALE = 1e7
        private const val UNKNOWN = 255

        /** Null for anything that is not a valid beacon: any app may send bytes under our UUID. */
        fun decode(main: ByteArray?, details: ByteArray?): Beacon? {
            if (main == null || main.size != BLOCK_SIZE) return null
            val buffer = ByteBuffer.wrap(main)
            val flags = buffer.get().toInt() and 0xFF
            if (flags shr 5 != VERSION) return null
            val id = buffer.getInt()
            val latitude = buffer.getInt() / DEGREE_SCALE
            val longitude = buffer.getInt() / DEGREE_SCALE
            val located = flags and LOCATED != 0
            if (located && (latitude !in -90.0..90.0 || longitude !in -180.0..180.0)) return null
            return Beacon(
                id = id,
                trapped = flags and TRAPPED != 0,
                injured = flags and INJURED != 0,
                latitude = latitude.takeIf { located },
                longitude = longitude.takeIf { located },
                details = decodeDetails(details),
                listening = flags and LISTENING != 0,
            )
        }

        fun encodeDetails(details: Details): ByteArray = ByteArray(BLOCK_SIZE).also { out ->
            out[0] = pack(details.people)
            out[1] = pack(details.batteryPercent)
            out[2] = pack(details.accuracyMeters)
            out[3] = pack(details.fixAgeMinutes)
            fitName(details.name).toByteArray().copyInto(out, 4)
        }

        /** Also reads the shorter copy inside a [Relay], which has less room for the name. */
        internal fun decodeDetails(bytes: ByteArray?): Details? {
            if (bytes == null || bytes.size !in 5..BLOCK_SIZE) return null
            return Details(
                people = unpack(bytes[0]),
                batteryPercent = unpack(bytes[1])?.takeIf { it <= 100 },
                accuracyMeters = unpack(bytes[2]),
                fixAgeMinutes = unpack(bytes[3]),
                name = String(bytes, 4, bytes.size - 4, Charsets.UTF_8)
                    .filterNot { it.isISOControl() || it == '\uFFFD' }.trim(),
            )
        }

        /** The longest start of [name] that fits, without cutting a character in half. */
        fun fitName(name: String, maxBytes: Int = NAME_BYTES): String {
            val clean = name.trim()
            var end = 0
            var used = 0
            while (end < clean.length) {
                val point = clean.codePointAt(end)
                used += String(Character.toChars(point)).toByteArray().size
                if (used > maxBytes) break
                end += Character.charCount(point)
            }
            return clean.substring(0, end)
        }

        // Values above 254 are sent as 254, meaning "at least this much".
        private fun pack(value: Int?): Byte = (value?.coerceIn(0, UNKNOWN - 1) ?: UNKNOWN).toByte()
        private fun unpack(byte: Byte): Int? = (byte.toInt() and 0xFF).takeIf { it != UNKNOWN }
    }
}
