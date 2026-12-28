package com.signallink.sos

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tells strong earthquake shaking from everyday movement with the phone's own motion sensor.
 *
 * It only judges a phone that was lying still. In a pocket or a hand, walking looks much the same,
 * so a phone that is being carried is never judged. What counts as strong shaking is then:
 *
 *  - it lasts: [STRONG_BLOCKS] of the last [WINDOW] half-seconds reach [STRONG] m/s² (about 0.12 g).
 *    Separate knocks on a table don't add up
 *  - it peaks above [PEAK] m/s² (about 0.2 g), where weak buildings start to fail
 *  - it goes back and forth, and mostly sideways. Walking and driving are mostly up and down
 *  - the phone keeps lying the way it lay. When someone picks it up, it stays tilted
 *
 * There is no Android in this class, so it can be tested with made-up movements.
 */
class QuakeDetector {
    private val gravity = DoubleArray(3)
    private val smooth = DoubleArray(3)
    private val sum = DoubleArray(3)
    private val block = ArrayList<DoubleArray>()
    private var last = 0L
    private var blockStart = 0L
    private var stillBlocks = 0
    private var quietBlocks = 0

    // since the shaking started
    private val strongBlocks = ArrayDeque<Boolean>()
    private val poses = ArrayDeque<DoubleArray>()
    private var shakingBlocks = 0
    private var peak = 0.0
    private var sideways = 0.0
    private var upright = 0.0
    private var turns = 0
    private var side = 0

    /** The phone has been lying still for long enough to be judged. */
    val armed get() = stillBlocks >= STILL_BLOCKS

    /** One reading in m/s² at a time in nanoseconds. True once, when the shaking is strong enough. */
    fun add(nanos: Long, x: Float, y: Float, z: Float): Boolean {
        val now = doubleArrayOf(x.toDouble(), y.toDouble(), z.toDouble())
        val gap = (nanos - last) / 1e9
        last = nanos
        if (gap <= 0 || gap > 1) { // the first reading, or the sensor paused
            now.copyInto(smooth)
            startBlock(nanos)
            forget()
            return false
        }
        // Takes out the buzz of a ringing phone, which is far faster than any earthquake.
        val share = 1 - exp(-2 * PI * CUTOFF_HZ * gap)
        for (i in 0..2) {
            smooth[i] += share * (now[i] - smooth[i])
            sum[i] += smooth[i]
        }
        block += smooth.copyOf()
        return nanos - blockStart >= BLOCK_NANOS && endBlock(nanos)
    }

    private fun startBlock(nanos: Long) {
        blockStart = nanos
        block.clear()
        sum.fill(0.0)
    }

    private fun endBlock(nanos: Long): Boolean {
        val readings = block.toList()
        val mean = DoubleArray(3) { sum[it] / readings.size }
        startBlock(nanos)
        if (stillBlocks == 0) mean.copyInto(gravity)

        val size = length(gravity).coerceAtLeast(1.0)
        val down = DoubleArray(3) { gravity[it] / size }
        if (shakingBlocks == 0 && readings.all { r -> length(DoubleArray(3) { r[it] - gravity[it] }) < STILL }) {
            stillBlocks++
            for (i in 0..2) gravity[i] += 0.1 * (mean[i] - gravity[i])
            return false
        }
        if (!armed) {
            forget()
            return false
        }

        // Shaking averages out to nothing within a few seconds. A phone in a hand stays tilted, and
        // that tilt must not count as shaking, so movement is measured from the average.
        shakingBlocks++
        if (poses.isEmpty()) repeat(POSE_BLOCKS) { poses += gravity.copyOf() }
        poses.removeFirst()
        poses += mean
        val pose = DoubleArray(3) { i -> poses.sumOf { it[i] } / poses.size }
        if (angle(mean, gravity) > TURNED_DEGREES || angle(pose, gravity) > TILTED_DEGREES) {
            forget()
            return false
        }
        val moves = readings.map { r -> DoubleArray(3) { r[it] - pose[it] } }
        val strongest = moves.maxOf(::length)
        strongBlocks += strongest >= STRONG
        if (strongBlocks.size > WINDOW) strongBlocks.removeFirst()
        if (strongest < STILL) {
            if (++quietBlocks >= QUIET_BLOCKS) {
                pose.copyInto(gravity)
                endShaking()
            }
            return false
        }
        quietBlocks = 0
        peak = maxOf(peak, strongest)
        // Any direction square to gravity will do to count the turns.
        val across = if (abs(down[0]) < 0.8) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(0.0, 1.0, 0.0)
        val along = dot(across, down).let { d -> DoubleArray(3) { across[it] - d * down[it] } }.let { v -> val l = length(v); DoubleArray(3) { v[it] / l } }
        val other = doubleArrayOf(
            down[1] * along[2] - down[2] * along[1], down[2] * along[0] - down[0] * along[2], down[0] * along[1] - down[1] * along[0],
        )
        for (m in moves) {
            val vertical = dot(m, down)
            val a = dot(m, along)
            val b = dot(m, other)
            upright += vertical * vertical
            sideways += a * a + b * b
            val strongerSide = if (abs(a) > abs(b)) a else b
            val now = if (strongerSide > STILL) 1 else if (strongerSide < -STILL) -1 else side
            if (now != side && side != 0) turns++
            side = now
        }
        if (strongBlocks.count { it } < STRONG_BLOCKS || peak < PEAK || turns < TURNS || sideways < upright) return false
        forget()
        return true
    }

    /** It was only a small tremor or a passing lorry. The phone still lies where it was. */
    private fun endShaking() {
        strongBlocks.clear(); poses.clear(); shakingBlocks = 0; quietBlocks = 0; turns = 0; side = 0
        peak = 0.0; sideways = 0.0; upright = 0.0
    }

    private fun forget() {
        endShaking()
        stillBlocks = 0
    }

    private fun length(v: DoubleArray) = sqrt(dot(v, v))
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun angle(a: DoubleArray, b: DoubleArray) =
        Math.toDegrees(acos((dot(a, b) / (length(a) * length(b)).coerceAtLeast(1e-9)).coerceIn(-1.0, 1.0)))

    companion object {
        private const val CUTOFF_HZ = 8.0
        private const val BLOCK_NANOS = 500_000_000L
        private const val STILL = 0.3
        private const val STRONG = 1.2
        private const val PEAK = 2.0
        private const val STILL_BLOCKS = 240 // 2 minutes
        private const val STRONG_BLOCKS = 12 // 6 seconds
        private const val WINDOW = 16
        private const val QUIET_BLOCKS = 10
        private const val TURNS = 10
        private const val TURNED_DEGREES = 30.0
        private const val POSE_BLOCKS = 12 // 6 seconds
        private const val TILTED_DEGREES = 4.0
    }
}

/** An earthquake from the public list of the US Geological Survey (USGS). */
data class ReportedQuake(val id: String, val magnitude: Double, val latitude: Double, val longitude: Double, val depthKm: Double, val at: Long) {
    /**
     * Expected strength of the shaking at a place, on the 1 to 12 scale (MMI), from the formula of
     * Allen, Wald and Worden (2012). It knows nothing about the ground or the building.
     */
    fun shakingAt(lat: Double, lon: Double): Double {
        val distance = hypot(kilometres(lat, lon), depthKm.coerceAtLeast(0.0)).coerceAtLeast(1.0)
        val near = -0.209 + 2.042 * exp(magnitude - 5)
        val far = if (distance > 50) 0.078 * ln(distance / 50) else 0.0
        return 2.085 + 1.428 * magnitude - 1.402 * ln(hypot(distance, near)) + far
    }

    fun kilometres(lat: Double, lon: Double): Double {
        val a = sin(Math.toRadians(lat - latitude) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(latitude)) * sin(Math.toRadians(lon - longitude) / 2).pow(2)
        return 2 * 6371 * asin(sqrt(a.coerceAtMost(1.0)))
    }

    companion object {
        /** From here on people run outside, and weak buildings are damaged. */
        const val STRONG_SHAKING = 6.0
    }
}
