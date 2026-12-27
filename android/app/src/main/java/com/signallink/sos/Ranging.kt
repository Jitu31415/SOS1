package com.signallink.sos

/**
 * Signal strength cannot be turned into metres: rubble, bodies and walls change it far more than
 * distance does. So the app shows broad bands and whether the signal is getting stronger.
 */
enum class Band(internal val english: String, private val minRssi: Double) {
    VERY_CLOSE("Very strong: search right here", -60.0),
    CLOSE("Strong: you are close", -75.0),
    NEAR("Weak: move around to make it stronger", -88.0),
    EDGE("Very weak: edge of range", Double.NEGATIVE_INFINITY);

    val label get() = tr(english)

    companion object {
        fun of(rssi: Double): Band = entries.first { rssi >= it.minRssi }
    }
}

enum class Trend(internal val english: String) {
    WARMER("Getting stronger"), STEADY("Steady"), COLDER("Getting weaker");

    val label get() = tr(english)
}

/** Two running averages of the same signal: the quick one passing the slow one gives the trend. */
data class Signal(val quick: Double, val slow: Double) {
    constructor(rssi: Int) : this(rssi.toDouble(), rssi.toDouble())

    fun plus(rssi: Int) = Signal(quick + 0.25 * (rssi - quick), slow + 0.05 * (rssi - slow))

    val band get() = Band.of(quick)
    val trend
        get() = when {
            quick - slow > 3 -> Trend.WARMER
            quick - slow < -3 -> Trend.COLDER
            else -> Trend.STEADY
        }

    /** 0 to 1, for the strength bar. */
    val level get() = ((quick + 100) / 60).coerceIn(0.0, 1.0).toFloat()
}

/**
 * Whether a new position should replace the one being broadcast. Someone under rubble stays put
 * while GPS gets worse, so a good earlier fix is kept unless the new one is at least as accurate
 * or shows that they really moved.
 */
fun shouldReplaceFix(oldAccuracy: Float?, newAccuracy: Float, metersApart: Float): Boolean =
    oldAccuracy == null || newAccuracy <= oldAccuracy || metersApart > oldAccuracy + newAccuracy

internal val COMPASS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

fun compass(bearing: Float): String =
    tr(COMPASS[Math.floorMod(Math.round(bearing / 45f), 8)])
