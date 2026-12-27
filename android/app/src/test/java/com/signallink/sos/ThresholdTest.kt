package com.signallink.sos

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * How many phones does it take before an SOS really spreads? Runs the app's own relay code on
 * phones scattered at random. Theory (2D continuum percolation) says 4.5 others in range of each.
 * See simulation/threshold.py for the same question without the relay code.
 */
class ThresholdTest {
    private val phones = 400
    private val range = 30.0 // metres
    private val hearChance = 0.3 // see MeshTest

    /** Share of phones that know about the SOS after each of [minutes]. */
    private fun spread(neighbours: Double, walking: Double, seed: Int, minutes: List<Int>): List<Double> {
        val random = Random(seed)
        val side = sqrt(phones * PI * range * range / neighbours)
        val x = DoubleArray(phones) { random.nextDouble() * side }
        val y = DoubleArray(phones) { random.nextDouble() * side }
        val heading = DoubleArray(phones) { random.nextDouble() * 2 * PI }
        val walks = BooleanArray(phones) { it > 0 && random.nextDouble() < walking }
        val stores = List(phones) { MeshStore(Random(seed * 1000 + it)) }
        val sos = Beacon(1, latitude = 23.8, longitude = 90.4)
        stores[0].setMine(sos.id) // phone 0 is the person in trouble
        fun inRange(a: Int, b: Int): Boolean {
            val dx = abs(x[a] - x[b]).let { min(it, side - it) }
            val dy = abs(y[a] - y[b]).let { min(it, side - it) }
            return dx * dx + dy * dy <= range * range
        }
        var now = 1_000_000L
        val result = mutableListOf<Double>()
        for (turn in 1..(minutes.last() * 60_000 / MeshStore.TURN_MS).toInt()) {
            val sent = stores.map { it.next(now) }
            now += MeshStore.TURN_MS
            for (i in 0 until phones) if (walks[i]) {
                val step = 1.2 * MeshStore.TURN_MS / 1000
                x[i] = (x[i] + step * cos(heading[i])).mod(side)
                y[i] = (y[i] + step * sin(heading[i])).mod(side)
            }
            for (to in 1 until phones) {
                if (inRange(0, to) && random.nextDouble() < hearChance) stores[to].hearDirect(sos, -80, now)
                for (from in 1 until phones) {
                    val relay = sent[from] ?: continue
                    if (from != to && inRange(from, to) && random.nextDouble() < hearChance) stores[to].hearRelay(relay, "$from", now)
                }
            }
            if (turn * MeshStore.TURN_MS % 60_000 == 0L && (turn * MeshStore.TURN_MS / 60_000).toInt() in minutes) {
                result += stores.count { it.all.isNotEmpty() } / (phones - 1.0)
            }
        }
        return result
    }

    @Test fun theMeshTakesOffAtAboutFourAndAHalfNeighbours() {
        val minutes = listOf(5, 15, 30)
        val cases = listOf(0.0, 0.2).flatMap { walking -> listOf(1.0, 2.0, 3.0, 4.0, 4.5, 5.0, 6.0, 7.0, 8.0).map { it to walking } }
        val runs = 12
        val results = cases.flatMap { case -> (1..runs).map { case to it } }.parallelStream()
            .map { (case, seed) -> case to spread(case.first, case.second, seed, minutes) }.toList()
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, all) -> minutes.indices.map { m -> all.map { it[m] }.average() } }
        println("neighbours,walking,after5min,after15min,after30min")
        for ((k, w) in cases) println("$k,$w," + results.getValue(k to w).joinToString(",") { "%.3f".format(it) })
        assertTrue(results.getValue(2.0 to 0.0).last() < 0.1)
        assertTrue(results.getValue(7.0 to 0.0).last() > 0.9)
    }
}
