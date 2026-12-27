package com.signallink.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Made-up movements, not recordings. Real earthquakes and real pockets may differ. */
class QuakeTest {
    private val g = 9.81

    /** A phone with a noisy sensor at 50 readings a second. [move] gives east, north and up in m/s². */
    private class Phone(seed: Long, val tilt: Double = 0.0) {
        val detector = QuakeDetector()
        val random = Random(seed)
        var t = 0.0
        var fired: Double? = null

        fun run(seconds: Double, turn: (Double) -> Double = { 0.0 }, move: (Double) -> DoubleArray = { DoubleArray(3) }) {
            val start = t
            while (t < start + seconds) {
                val (e, n, u) = move(t - start)
                val a = tilt + turn(t - start)
                val up = u + 9.81
                val x = e * cos(a) + up * sin(a)
                val z = up * cos(a) - e * sin(a)
                fun noise() = random.nextGaussian() * 0.03
                if (detector.add((t * 1e9).toLong() + 1, (x + noise()).toFloat(), (n + noise()).toFloat(), (z + noise()).toFloat())) fired = fired ?: (t - start)
                t += 0.02
            }
        }
    }

    /** Random waves between 0.5 and 6 Hz that swell and die away. [peak] is the strongest sideways reading. */
    private fun quake(seed: Long, peak: Double, seconds: Double): (Double) -> DoubleArray {
        val r = Random(seed)
        val waves = List(3) { List(40) { Triple(0.5 * 12.0.pow(r.nextDouble()), r.nextDouble() * 2 * PI, r.nextGaussian()) } }
        fun raw(axis: Int, t: Double): Double {
            val swell = if (t < 3) 0.12 + 0.88 * (t / 3).pow(3) else if (t < seconds * 0.5) 1.0 else exp(-(t - seconds * 0.5) / (seconds * 0.2))
            return swell * waves[axis].sumOf { (f, p, a) -> a * sin(2 * PI * f * t + p) } * if (axis == 2) 0.6 else 1.0
        }
        val top = (0 until (seconds * 50).toInt()).maxOf { maxOf(abs(raw(0, it / 50.0)), abs(raw(1, it / 50.0))) }
        return { t -> DoubleArray(3) { raw(it, t) * peak / top } }
    }

    @Test
    fun strongShakingIsNoticed() {
        val times = ArrayList<Double>()
        var missed = 0
        for (seed in 1L..100L) {
            val phone = Phone(seed, tilt = seed % 5 * 0.3)
            phone.run(150.0)
            phone.run(40.0, move = quake(seed, 0.35 * g, 30.0))
            phone.fired?.let { times += it } ?: missed++
        }
        println("strong quake, 0.35 g: missed $missed of 100, noticed after ${"%.1f".format(times.sorted()[times.size / 2])} s, slowest ${"%.1f".format(times.max())} s")
        assertTrue(missed <= 2)
        for (peak in listOf(0.05, 0.1, 0.15, 0.2, 0.25, 0.5, 0.8)) {
            val noticed = (1L..60L).count { seed -> Phone(seed).run { run(150.0); run(40.0, move = quake(seed, peak * g, 30.0)); fired != null } }
            println("  peak $peak g: noticed $noticed of 60")
            if (peak <= 0.1) assertEquals(0, noticed)
        }
    }

    @Test
    fun everydayMovementIsNot() {
        val flat = { _: Double -> 0.0 }
        fun step(r: Random): (Double) -> DoubleArray {
            val f = 1.7 + r.nextDouble() * 0.5
            val up = 2.0 + r.nextDouble() * 1.5
            val side = 0.6 + r.nextDouble() * 0.6
            return { t -> doubleArrayOf(side * sin(PI * f * t), side * sin(2 * PI * f * t + 1), up * sin(2 * PI * f * t) + up * 0.3 * sin(4 * PI * f * t)) }
        }
        val everyday = mapOf<String, (Phone) -> Unit>(
            "lying still for an hour" to { it.run(3600.0) },
            "ringing on a table" to { p -> p.run(30.0) { t -> if (t % 2 < 1) doubleArrayOf(3 * sin(2 * PI * 170 * t), 3 * cos(2 * PI * 170 * t), 2 * sin(2 * PI * 170 * t)) else DoubleArray(3) } },
            "picked up and carried away" to { p -> val s = step(p.random); p.run(60.0, turn = { t -> minOf(t, 1.0) * 1.0 }, move = { t -> if (t < 1) doubleArrayOf(2 * sin(6 * t), 1.0, 2 * cos(6 * t)) else s(t) }) },
            "carried off in a bag" to { p -> p.run(120.0, flat, step(p.random)) },
            "standing up with it in a pocket" to { p -> val s = step(p.random); p.run(60.0, turn = { t -> minOf(t / 1.5, 1.0) * 1.4 }, move = { t -> if (t < 1.5) doubleArrayOf(1.5, 0.5, 2 * sin(4 * t)) else s(t) }) },
            "driven over a rough road" to { p -> val q = quake(p.random.nextLong(), 1.0, 120.0); p.run(60.0) { t -> q(t).let { doubleArrayOf(it[0] * 1.2, it[1] * 1.2, it[2] * 5) } } },
            "table knocked now and then" to { p -> p.run(120.0) { t -> val k = t % 4; val a = 5 * exp(-6 * k) * sin(2 * PI * 7 * k); doubleArrayOf(a, a / 2, a / 2) } },
            "dropped on the floor" to { p -> p.run(5.0, turn = { t -> if (t > 0.6) 1.0 else t }) { t -> if (t < 0.5) doubleArrayOf(0.0, 0.0, -9.81) else if (t < 0.6) doubleArrayOf(20.0, 10.0, 60.0) else DoubleArray(3) } },
        )
        for ((name, movement) in everyday) {
            val runs = if (name.startsWith("lying")) 3 else 60
            val wrong = (1L..runs).count { seed -> Phone(seed).run { run(150.0); movement(this); run(20.0); fired != null } }
            println("$name: $wrong false alarms in $runs")
            assertEquals(name, 0, wrong)
        }
    }

    @Test
    fun aCarriedPhoneIsNeverJudged() {
        val phone = Phone(1)
        phone.run(60.0) // not still for long enough
        phone.run(40.0, move = quake(1, 0.5 * g, 30.0))
        assertEquals(null, phone.fired)
    }

    @Test
    fun shakingIsReportedOnceAndAftershocksAgain() {
        val phone = Phone(3)
        phone.run(150.0)
        phone.run(40.0, move = quake(3, 0.5 * g, 30.0))
        assertTrue(phone.fired != null)
        assertFalse(phone.detector.armed)
        phone.fired = null
        phone.run(150.0)
        assertEquals(null, phone.fired)
        phone.run(40.0, move = quake(4, 0.5 * g, 30.0))
        assertTrue(phone.fired != null)
    }

    @Test
    fun reportedQuakesCountOnlyNearby() {
        val quake = ReportedQuake("a", 7.0, 24.0, 90.0, 10.0, 0)
        assertEquals(111.2, quake.kilometres(25.0, 90.0), 0.5)
        assertTrue(quake.shakingAt(24.1, 90.0) > 7)
        assertTrue(quake.shakingAt(24.1, 90.0) > quake.shakingAt(25.0, 90.0))
        assertTrue(quake.shakingAt(29.0, 90.0) < ReportedQuake.STRONG_SHAKING)
        assertTrue(quake.copy(magnitude = 4.6).shakingAt(24.2, 90.0) < ReportedQuake.STRONG_SHAKING)
    }
}

class SaverTest {
    @Test
    fun onlyTheNormalBatterySaverIsPressed() {
        for (good in listOf("Battery saver", "Use Battery Saver", "Power saving mode")) assertTrue(good, SaverService.isNormalSaver(good))
        for (bad in listOf("Ultra battery saver", "Extreme Battery Saver", "Maximum power saving", "Schedule battery saver", "Wi-Fi", "")) assertFalse(bad, SaverService.isNormalSaver(bad))
    }
}
