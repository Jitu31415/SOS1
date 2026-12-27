package com.signallink.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.random.Random

class WifiTest {
    private val details = Beacon.Details(people = 3, batteryPercent = 42, accuracyMeters = 12, fixAgeMinutes = 7, name = "Rina")
    private val sos = Beacon(-123456789, trapped = true, injured = true, latitude = 23.8103123, longitude = 90.4125456, details = details)

    // ------------------------------------------------------------ the message

    @Test fun anSosFitsInTheNameOfANetwork() {
        val random = Random(3)
        repeat(2000) {
            val b = sos.copy(id = random.nextInt(), latitude = random.nextDouble(-90.0, 90.0), longitude = random.nextDouble(-180.0, 180.0))
            val name = Shout.encode(Relay(b, 4, 90), own = false)
            assertEquals(32, name.toByteArray().size)
            assertTrue(name.matches(Regex("^DIRECT-[a-zA-Z0-9]{2}.*"))) // what Android demands
            val got = Shout.decode(name)!!
            assertEquals(b.id, got.beacon.id)
            assertEquals(4, got.hops)
            assertEquals(90, got.ageSeconds)
            assertEquals(b.latitude!!, got.beacon.latitude!!, 2e-5)
            assertEquals(Beacon.Details(3, 42, 12, null, ""), got.beacon.details)
        }
    }

    @Test fun theirOwnShoutAndAPlaceNearbySurvive() {
        assertEquals(0, Shout.decode(Shout.encode(Relay(sos, 1, 41), own = true))!!.hops)
        val near = Shout.decode(Shout.encode(Relay(Beacon(7, details = details), 1, 41, Place(23.5, 90.5, 120)), own = false))!!
        assertFalse(near.beacon.hasLocation)
        assertEquals(120, near.near!!.accuracyMeters)
    }

    @Test fun otherNetworksAreNotMistakenForAnSos() {
        for (name in listOf(null, "", "Home", "DIRECT-SL", "DIRECT-SL-HP Printer", "DIRECT-SLaaaaaaaaaaaaaaaaaaaaaaa", "DIRECT-SL!!!")) assertNull(name, Shout.decode(name))
        val good = Shout.encode(Relay(sos, 1, 41), own = true)
        var passed = 0
        for (i in 9 until 32) for (c in "ABCabc012") if (good[i] != c) Shout.decode(good.replaceRange(i, i + 1, "$c"))?.let { passed++ }
        assertTrue("$passed damaged names accepted", passed <= 3)
    }

    @Test fun aShoutKeepsTheNameWeKnowAndIsNotASignalReading() {
        val store = MeshStore(Random(1))
        store.hearRelay(Relay(sos, 2, 10), "a", 100_000)
        store.hearRelay(Shout.decode(Shout.encode(Relay(sos, 1, 41), own = true))!!, null, 200_000, wifi = true)
        val found = store.all.single()
        assertEquals("Rina", found.beacon.details!!.name)
        assertTrue(found.wifi)
        assertEquals(0, found.hops)
        assertFalse(found.inRange(200_000))
        assertEquals(158_000L, found.heardAt) // 41 s, rounded up to an even number
        assertEquals(1, (0 until 9).firstNotNullOf { store.next(200_000) }.hops)
    }

    @Test fun carriersShoutEverySosInTurnAndAlsoListen() {
        val store = MeshStore(Random(1))
        repeat(5) { store.hearDirect(sos.copy(id = it), -70, 0) }
        val slots = List(100) { store.shout(1000, WifiShout.ON_AIR_MS) }
        assertEquals((0 until 5).toSet(), slots.mapNotNull { it?.beacon?.id }.toSet())
        assertTrue(slots.count { it == null } in 30..70)
        assertTrue(slots.filterNotNull().all { it.ageSeconds >= 41 }) // never claims to be fresher than it is
    }

    // ------------------------------------------------------------ keeping in step

    private val every = WifiShout.EVERY_MS

    @Test fun aFlashSurvivesTheTripAndRubbishDoesNot() {
        assertEquals(123_456L, Fireflies.decode(Fireflies.encode(123_456)))
        for (bytes in listOf(null, ByteArray(5), ByteArray(4), Fireflies.encode(-1), Fireflies.encode(every + 1))) assertNull(Fireflies.decode(bytes))
    }

    @Test fun aNudgeTakesTheShortWayRound() {
        repeat(200) {
            val f = Fireflies(every, 1_000, Random(it)) // about to flash
            f.notice(every - 60_000, 0) // theirs was a minute before the last one
            assertTrue("${f.next}", f.next in -10_000..1_000 || f.next in every - 60_000..every + 1_000)
        }
        val f = Fireflies(every, 500_000)
        assertFalse(f.notice(502_000, 0)) // close enough
        assertEquals(500_000, f.next)
        f.flashed(500_000)
        assertEquals(500_000 + every, f.next)
    }

    /** A crowd with 8 others in Bluetooth range on average, each hearing one flash in three. */
    private fun minutesToSync(seed: Int, goodClocks: Double, exact: Double = 0.0): Int? {
        val random = Random(seed)
        val n = 150
        val side = sqrt(n * Math.PI / 8)
        val at = List(n) { random.nextDouble(side) to random.nextDouble(side) }
        val near = List(n) { i -> (0 until n).filter { it != i && hypot(at[i].first - at[it].first, at[i].second - at[it].second) < 1 } }
        val holds = List(n) { random.nextDouble() < exact }
        val phones = List(n) {
            val wrong = if (holds[it]) 0 else if (random.nextDouble() < goodClocks) random.nextLong(-8_000, 8_000) else random.nextLong(every)
            Fireflies(every, every + wrong, random)
        }
        for (step in 1..720) { // 6 hours of flashes, 30 s apart
            val now = step * 30_000L
            for (p in phones) if (p.next <= now) p.flashed(now)
            for (i in phones.indices.shuffled(random)) for (j in near[i]) {
                if (!holds[j] && random.nextDouble() < 0.33) phones[j].notice(phones[i].next + random.nextLong(-750, 750), now)
            }
            var pairs = 0
            var together = 0
            for (i in phones.indices) for (j in near[i]) {
                pairs++
                val gap = Math.floorMod(phones[i].next - phones[j].next, every)
                if (minOf(gap, every - gap) < 10_000) together++
            }
            if (together > pairs * 0.95) return step / 2
        }
        return null
    }

    @Test fun aCrowdFallsIntoStepLikeFireflies() {
        fun report(label: String, clocks: Double, exact: Double): List<Int?> {
            val runs = (1..12).toList().parallelStream().map { java.util.Optional.ofNullable(minutesToSync(it, clocks, exact)) }.toList().map { it.orElse(null) }
            println("$label: ${runs.count { it != null }} of 12 in step, median ${runs.filterNotNull().sorted().let { it[it.size / 2] }} min, slowest ${runs.filterNotNull().max()} min")
            return runs
        }
        val usual = report("4 in 5 clocks right", 0.8, 0.0)
        assertTrue(usual.all { it != null && it < 60 })
        report("4 in 5 clocks right, 1 in 10 exact", 0.8, 0.1)
        assertTrue(report("random clocks, 1 in 10 exact", 0.0, 0.1).count { it != null } >= 11)
        assertTrue(report("random clocks", 0.0, 0.0).count { it != null } >= 8)
    }
}
