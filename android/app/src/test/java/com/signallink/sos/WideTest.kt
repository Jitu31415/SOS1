package com.signallink.sos

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Everybody is trapped and nobody walks. Can Wi-Fi shouts carry an SOS where Bluetooth cannot? Runs
 * the app's own timing ([Fireflies]) and relay code ([MeshStore]). Only the number of others in range
 * matters, so the answer holds for any range: phones per km2 = others / (pi * range2).
 */
class WideTest {
    private val phones = 400
    private val step = 1_000L
    private val hearChance = 0.7 // one Wi-Fi scan, of one phone in range that is shouting right now

    private class Run(val shares: List<Double>, val trace: String)

    /**
     * [neighbours] are the others in Wi-Fi range. [exact] is the share of phones that know the exact
     * time, and [right] the share of the others whose clock is right to 8 seconds. The rest are
     * completely wrong. [bluetooth] is how far Bluetooth reaches, as a share of the Wi-Fi range.
     */
    private fun run(neighbours: Double, exact: Double, seed: Int, hours: List<Int>, right: Double, bluetooth: Double = 0.0, trace: Boolean = false, chance: Double = hearChance): Run {
        val every = WifiShout.EVERY_MS
        val random = Random(seed)
        val side = sqrt(phones * PI / neighbours) // one Wi-Fi range is 1
        val x = DoubleArray(phones) { random.nextDouble() * side }
        val y = DoubleArray(phones) { random.nextDouble() * side }
        if (trace) { x[0] = side / 2; y[0] = side / 2 }
        // For the video the edges are real; otherwise the area wraps around, so that it has none.
        fun apart(a: Double, b: Double) = abs(a - b).let { if (trace) it else min(it, side - it) }
        val near = List(phones) { i -> (0 until phones).filter { j -> j != i && apart(x[i], x[j]).let { it * it } + apart(y[i], y[j]).let { it * it } <= 1 } }
        val close = List(phones) { i -> near[i].filter { j -> apart(x[i], x[j]).let { it * it } + apart(y[i], y[j]).let { it * it } <= bluetooth * bluetooth } }
        val holds = BooleanArray(phones) { random.nextDouble() < exact }
        val begin = 100 * every
        val flies = List(phones) { Fireflies(every, begin + every + if (holds[it]) random.nextLong(-500, 500) else if (random.nextDouble() < right) random.nextLong(-8_000, 8_000) else random.nextLong(every), random) }
        val stores = List(phones) { MeshStore(Random(seed * 1000 + it)) }
        val sos = Beacon(1, latitude = 23.8, longitude = 90.4)
        stores[0].setMine(sos.id)
        val shouting = arrayOfNulls<Relay>(phones)
        val since = LongArray(phones) { -every }
        val scans = Array(phones) { mutableListOf<Long>() }
        val flashes = List(phones) { mutableListOf<Long>() }
        val reached = LongArray(phones) { if (it == 0) 0 else -1 }
        val shares = mutableListOf<Double>()
        var now = begin
        while (now < begin + hours.last() * 3_600_000L) {
            now += step
            for (i in 0 until phones) {
                if (shouting[i] != null && now >= since[i] + WifiShout.ON_AIR_MS) shouting[i] = null
                if (flies[i].next > now) continue
                flies[i].flashed(now)
                flashes[i] += now - begin
                since[i] = now
                shouting[i] = if (i == 0) Relay(sos, 1, 41) else stores[i].shout(now, WifiShout.ON_AIR_MS)
                scans[i] += listOf(now + 6_000, now + 17_000, now + 28_000, now + random.nextLong(3 * 60_000L, every - 2 * 60_000L))
            }
            if (bluetooth > 0 && (now - begin) % 30_000L == 0L) for (i in 0 until phones) for (j in close[i]) {
                // One flash in three is heard, as in WifiTest, but an SOS is repeated all the time.
                if (!holds[j] && random.nextDouble() < 0.33) flies[j].notice(flies[i].next + random.nextLong(-750, 750), now)
                if (j == 0 || (i != 0 && stores[i].all.isEmpty())) continue
                stores[j].hearRelay(Relay(sos, 1, 3), "$i", now)
                if (reached[j] < 0) reached[j] = now - begin
            }
            for (i in 0 until phones) {
                if (scans[i].isEmpty() || !scans[i].removeAll { it <= now }) continue
                if (shouting[i] != null) continue // may not hear while it shouts itself
                for (j in near[i]) {
                    val relay = shouting[j] ?: continue
                    if (random.nextDouble() > chance) continue
                    if (i != 0) {
                        stores[i].hearRelay(relay, null, now, wifi = true)
                        if (reached[i] < 0) reached[i] = now - begin
                    }
                }
            }
            if ((now - begin) % 3_600_000L == 0L && ((now - begin) / 3_600_000L).toInt() in hours) {
                shares += stores.drop(1).count { it.all.isNotEmpty() } / (phones - 1.0)
            }
        }
        val text = if (!trace) "" else (0 until phones).joinToString(",", "{\"side\":$side,\"phones\":[", "]}") {
            "[%.3f,%.3f,%d,[%s]]".format(x[it], y[it], reached[it] / 1000, flashes[it].joinToString(",") { t -> (t / 1000).toString() })
        }
        return Run(shares, text)
    }

    @Test fun wifiCarriesAnSosAcrossATrappedCrowd() {
        val hours = listOf(3, 6, 12)
        /** [close] others in Bluetooth range, 0 for Wi-Fi alone. Then [times] is the Wi-Fi range over the Bluetooth range. */
        data class Case(val name: String, val exact: Double, val right: Double, val wifi: Double, val times: Double = 0.0)
        val alone = listOf(2.0, 3.0, 4.0, 4.5, 5.0, 6.0, 8.0, 12.0)
        val cases = alone.map { Case("in step", 1.0, 0.0, it) } + alone.map { Case("4 in 5 clocks right", 0.0, 0.8, it) } +
            listOf(1.0, 2.0, 3.0, 4.0).flatMap { k ->
                listOf(0.01, 2.0, 3.0).flatMap { t ->
                    val wifi = k * if (t < 1) 1.0 else t * t // 0.01: Bluetooth only
                    listOf(Case("bt $k x$t, 4 in 5 right", 0.0, 0.8, wifi, t), Case("bt $k x$t, all wrong but 1 in 10", 0.1, 0.0, wifi, t))
                }
            }
        val results = cases.flatMap { c -> (1..12).map { c to it } }.parallelStream()
            .map { (c, seed) ->
                val only = c.times in 0.001..0.5
                c to run(c.wifi, c.exact, seed, hours, c.right, if (c.times == 0.0) 0.0 else if (only) 1.0 else 1 / c.times, chance = if (only) 0.0 else hearChance).shares
            }.toList()
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, all) -> hours.indices.map { h -> all.map { it[h] }.average() } }
        for (c in cases) println("WIDE,${c.name},${c.wifi}," + results.getValue(c).joinToString(",") { "%.3f".format(it) })
        assertTrue(results.getValue(cases[0]).last() < 0.1)
        assertTrue(results.getValue(cases[6]).last() > 0.9)
    }

    /** The run shown in the video: 3 others in Bluetooth range, 12 in Wi-Fi range, nearly every clock wrong. */
    @Test fun theRunInTheVideo() {
        val run = run(12.0, 0.1, 9, listOf(4), 0.0, 0.5, trace = true)
        File("build/wide.json").writeText(run.trace)
        assertTrue(run.shares.last() > 0.9)
    }
}
