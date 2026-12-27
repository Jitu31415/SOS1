package com.signallink.sos

import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.roundToInt

/** What someone in a flood or cyclone can tick. */
enum class Flood(internal val english: String) {
    ROOF("On a roof"), RISING("Water is rising"), WATER("In the water");

    val label get() = tr(english)

    companion object {
        fun bits(flood: Set<Flood>) = flood.sumOf { 1 shl it.ordinal }
        fun of(bits: Int) = entries.filterTo(mutableSetOf()) { bits shr it.ordinal and 1 == 1 }.toSet()
    }
}

/**
 * What one SOS phone tells everyone in range.
 *
 * It is sent as two Bluetooth LE service-data blocks of 13 bytes each. That is all that fits: a
 * legacy advertisement holds 31 bytes and the 128-bit UUID plus its header use 18 of them.
 *
 *   MAIN     flags(1) id(4) latitude(4) longitude(4)            in the advertisement itself
 *   DETAILS  people(1) battery(1) accuracy(1) fixAge(1) name(9) in the scan response
 *
 * The battery byte also carries what someone ticked about a flood, see [packBattery]. A name in Bangla
 * takes one byte a letter instead of three, see [encodeName].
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
    /** The phone started this SOS by itself after strong shaking, and nobody has confirmed it. */
    val automatic: Boolean = false,
) {
    data class Details(
        val people: Int? = null,
        val batteryPercent: Int? = null,
        val accuracyMeters: Int? = null,
        /** Age of the position when the packet was made, not of the packet. */
        val fixAgeMinutes: Int? = null,
        val name: String = "",
        val flood: Set<Flood> = emptySet(),
    )

    val hasLocation get() = latitude != null && longitude != null

    fun encodeMain(): ByteArray {
        var flags = VERSION shl 5
        if (trapped) flags = flags or TRAPPED
        if (injured) flags = flags or INJURED
        if (hasLocation) flags = flags or LOCATED
        if (listening) flags = flags or LISTENING
        if (automatic) flags = flags or AUTOMATIC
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
        val FLASH_UUID: UUID = UUID.fromString("7d3a5e15-9c41-4f0b-8a76-51e0c5b2f901")

        const val BLOCK_SIZE = 13
        const val NAME_BYTES = 9
        private const val VERSION = 1
        private const val TRAPPED = 1
        private const val INJURED = 2
        private const val LOCATED = 4
        private const val LISTENING = 8 // version 2.0 ignores this bit
        private const val AUTOMATIC = 16 // version 3.0 and older ignore it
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
                automatic = flags and AUTOMATIC != 0,
            )
        }

        fun encodeDetails(details: Details): ByteArray = ByteArray(BLOCK_SIZE).also { out ->
            out[0] = pack(details.people)
            out[1] = packBattery(details.batteryPercent, details.flood)
            out[2] = pack(details.accuracyMeters)
            out[3] = pack(details.fixAgeMinutes)
            encodeName(details.name).copyInto(out, 4)
        }

        /** Also reads the shorter copy inside a [Relay], which has less room for the name. */
        internal fun decodeDetails(bytes: ByteArray?): Details? {
            if (bytes == null || bytes.size !in 5..BLOCK_SIZE) return null
            return Details(
                people = unpack(bytes[0]),
                batteryPercent = unpackBattery(bytes[1]),
                accuracyMeters = unpack(bytes[2]),
                fixAgeMinutes = unpack(bytes[3]),
                name = decodeName(bytes.copyOfRange(4, bytes.size)),
                flood = Flood.of((((bytes[1].toInt() and 0xFF) - FLOOD_BASE) / FLOOD_STEPS + 1).takeIf { (bytes[1].toInt() and 0xFF) in FLOOD_BASE until UNKNOWN } ?: 0),
            )
        }

        /** The longest start of [name] that fits, without cutting a character in half. */
        fun fitName(name: String, maxBytes: Int = NAME_BYTES): String {
            val bangla = isBangla(name.trim())
            val clean = if (bangla) name.trim().filterNot { it in JOINERS } else name.trim()
            var end = 0
            var used = 0
            while (end < clean.length) {
                val point = clean.codePointAt(end)
                used += if (bangla) 1 else String(Character.toChars(point)).toByteArray().size
                if (used > maxBytes) break
                end += Character.charCount(point)
            }
            return clean.substring(0, end)
        }

        // Every Bangla letter lies between U+0980 and U+09FF, so its last 7 bits are enough. The first
        // byte is then one that no UTF-8 text can start with, which tells the two apart.
        private fun isBangla(name: String) =
            name.firstOrNull() in '\u0980'..'\u09BF' && name.all { it.code < 0x80 || it in '\u0980'..'\u09FF' || it in JOINERS }

        internal fun encodeName(name: String, maxBytes: Int = NAME_BYTES): ByteArray {
            val fitted = fitName(name, maxBytes)
            if (!isBangla(fitted)) return fitted.toByteArray()
            return ByteArray(fitted.length) { (if (fitted[it].code < 0x80) fitted[it].code else fitted[it].code - 0x0900).toByte() }
        }

        private fun decodeName(bytes: ByteArray): String {
            val bangla = bytes.isNotEmpty() && bytes[0].toInt() and 0xC0 == 0x80
            val text = if (bangla) String(CharArray(bytes.size) { i -> bytes[i].toInt().let { if (it < 0) (0x0900 + (it and 0xFF)).toChar() else it.toChar() } }) else String(bytes, Charsets.UTF_8)
            return text.filterNot { it.isISOControl() || it == '\uFFFD' }.trim()
        }

        private val JOINERS = '\u200C'..'\u200D'
        private const val FLOOD_BASE = 101
        private const val FLOOD_STEPS = 22 // 0 to 100% in steps of 5, and unknown

        /** Version 3.0 and older take a battery above 100% as unknown, so they just miss the flood. */
        private fun packBattery(percent: Int?, flood: Set<Flood>): Byte =
            if (flood.isEmpty()) pack(percent)
            else (FLOOD_BASE + (Flood.bits(flood) - 1) * FLOOD_STEPS + (percent?.let { (it.coerceIn(0, 100) + 2) / 5 } ?: 21)).toByte()

        private fun unpackBattery(byte: Byte): Int? {
            val value = unpack(byte) ?: return null
            return if (value <= 100) value else ((value - FLOOD_BASE) % FLOOD_STEPS).takeIf { it <= 20 }?.times(5)
        }

        // Values above 254 are sent as 254, meaning "at least this much".
        private fun pack(value: Int?): Byte = (value?.coerceIn(0, UNKNOWN - 1) ?: UNKNOWN).toByte()
        private fun unpack(byte: Byte): Int? = (byte.toInt() and 0xFF).takeIf { it != UNKNOWN }
    }
}
