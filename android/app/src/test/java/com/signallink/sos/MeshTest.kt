package com.signallink.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MeshTest {
    private val details = Beacon.Details(people = 3, batteryPercent = 42, accuracyMeters = 12, fixAgeMinutes = 7, name = "Jitu")
    private val sos = Beacon(-123456789, trapped = true, injured = true, latitude = 23.8103123, longitude = 90.4125456, details = details)

    private fun trip(r: Relay) = Relay.decode(r.encodeMain(), r.encodeDetails())!!

    // ------------------------------------------------------------ message format

    @Test fun aRelayedSosKeepsWhatMatters() {
        val got = trip(Relay(sos, hops = 5, ageSeconds = 40))
        assertEquals(5, got.hops)
        assertEquals(40, got.ageSeconds)
        assertEquals(sos.latitude!!, got.beacon.latitude!!, 2e-5) // about 2 m
        assertEquals(sos.longitude!!, got.beacon.longitude!!, 2e-5)
        assertEquals(sos.copy(latitude = null, longitude = null), got.beacon.copy(latitude = null, longitude = null))
        assertNull(got.near)
    }

    @Test fun relayBlocksFitALegacyAdvertisement() {
        val r = Relay(sos.copy(details = details.copy(name = "A very long name")), 1, 0)
        assertEquals(13, r.encodeMain().size)
        assertEquals(13, r.encodeDetails().size)
        assertEquals("A very", trip(r).beacon.details!!.name)
    }

    @Test fun aNearbyPlaceIsNeverShownAsTheirOwnPosition() {
        val got = trip(Relay(Beacon(7, details = details), 1, 0, Place(23.5, 90.5, 45)))
        assertFalse(got.beacon.hasLocation)
        assertNull(got.beacon.details!!.accuracyMeters)
        assertEquals(45, got.near!!.accuracyMeters)
        assertEquals(23.5, got.near.latitude, 2e-5)
    }

    @Test fun extremesSurvive() {
        for ((lat, lon) in listOf(90.0 to 180.0, -90.0 to -180.0)) {
            val got = trip(Relay(Beacon(1, latitude = lat, longitude = lon), 999, Int.MAX_VALUE)).also { assertEquals(63, it.hops) }
            assertEquals(lat, got.beacon.latitude!!, 1e-9)
            assertEquals(lon, got.beacon.longitude!!, 1e-9)
        }
    }

    @Test fun agesOnlyEverRoundUp() {
        for (s in 0..Relay.MAX_AGE_SECONDS) assertTrue("$s", Relay.unpackAge(Relay.packAge(s)) >= s)
    }

    @Test fun anotherPersonsDetailsAreNotMixedIn() {
        assertNull(Relay.decode(Relay(sos, 1, 0).encodeMain(), Relay(sos.copy(id = 5), 1, 0).encodeDetails())!!.beacon.details)
    }

    @Test fun rubbishIsRejected() {
        assertNull(Relay.decode(null, null))
        assertNull(Relay.decode(ByteArray(13), null))
        assertNull(Relay.decode(ByteArray(12) { 0x20 }, null))
        assertNull(Ring.decode(ByteArray(5)))
        assertNull(Ring.decode(null))
        assertEquals(-42, Ring.decode(Ring.encode(-42)))
    }

    @Test fun theListeningFlagIsSentAndOldBeaconsDoNotHaveIt() {
        assertTrue(Beacon.decode(sos.copy(listening = true).encodeMain(), null)!!.listening)
        assertFalse(Beacon.decode(sos.encodeMain(), null)!!.listening)
    }

    // ------------------------------------------------------------ rules

    @Test fun theFreshestCopyWinsAndKeepsOurOwnSignalReading() {
        val store = MeshStore(Random(1))
        store.hearDirect(sos, -70, 100_000)
        store.hearRelay(Relay(sos.copy(trapped = false), 3, 60), "a", 110_000)
        assertEquals(0, store.all.single().hops) // older news
        store.hearRelay(Relay(sos.copy(trapped = false), 3, 4), "a", 200_000)
        val now = store.all.single()
        assertEquals(3, now.hops)
        assertFalse(now.beacon.trapped)
        assertNotNull(now.signal)
        assertFalse(now.inRange(200_000))
    }

    @Test fun myOwnSosComingBackIsAReceiptNotAStranger() {
        val store = MeshStore(Random(1))
        store.setMine(sos.id)
        assertNull(store.echoAt)
        store.hearRelay(Relay(sos, 1, 2), "a", 5_000)
        assertEquals(5_000L, store.echoAt)
        assertTrue(store.all.isEmpty())
        assertNull(store.next(5_000))
    }

    @Test fun theBestGuessIsWhereTheSignalWasStrongest() {
        val store = MeshStore(Random(1))
        val lost = Beacon(1)
        store.hearDirect(lost, -90, 0, Place(1.0, 1.0, 30))
        store.hearDirect(lost, -60, 1, Place(2.0, 2.0, 30))
        store.hearDirect(lost, -85, 2, Place(3.0, 3.0, 30))
        assertEquals(2.0, store.all.single().near!!.latitude, 0.0)
        val relay = store.next(3)!!
        assertEquals(2.0, relay.near!!.latitude, 0.0)
    }

    @Test fun everySosGetsATurn() {
        val store = MeshStore(Random(1))
        repeat(20) { store.hearDirect(sos.copy(id = it), -70, 0) }
        assertEquals((0 until 20).toSet(), (0 until 40).map { store.next(1000)!!.beacon.id }.toSet())
    }

    // ------------------------------------------------------------ long range

    @Test fun longRangeDoesNotDisturbTheNormalSignalReading() {
        val store = MeshStore(Random(1))
        store.hearDirect(sos, -60, 10_000)
        store.hearDirect(sos, -99, 11_000, longRange = true)
        assertEquals(-60.0, store.all.single().signal!!.quick, 0.0)
        assertFalse(store.all.single().longRange)
        store.hearDirect(sos, -99, 14_000, longRange = true) // the normal signal is gone
        assertTrue(store.all.single().longRange)
        assertTrue(store.all.single().inRange(20_000))
        store.hearDirect(sos, -90, 14_500)
        assertFalse(store.all.single().longRange)
    }

    @Test fun longRangeCopiesNeverSilenceTheNormalSignal() {
        fun sentInFourPasses(from: (Int) -> String?): Int {
            val store = MeshStore(Random(1))
            store.hearDirect(sos, -70, 0)
            repeat(20) { store.next(1000) } // past the turns for news
            repeat(8) { store.hearRelay(Relay(sos, 1, 1), from(it), 1000) }
            return (0 until 40).count { store.next(1000) != null }
        }
        assertEquals(40, sentInFourPasses { null })
        assertTrue(sentInFourPasses { "phone $it" } < 25) // a crowd on the normal signal does
    }

    // ------------------------------------------------------------ whole networks

    /** Phones that can hear their neighbours, each missing most turns as a real low-power scan does. */
    private class Net(count: Int, val links: (Int, Int) -> Boolean, val hearChance: Double, seed: Int = 1) {
        val random = Random(seed)
        val phones = List(count) { MeshStore(Random(seed + it)) }
        var now = 1_000_000L
        var sosIsOn = true

        fun turn(beacon: Beacon, reach: Set<Int>) {
            val sent = phones.map { it.next(now)?.let { r -> Relay.decode(r.encodeMain(), r.encodeDetails()) } }
            now += MeshStore.TURN_MS
            for (to in phones.indices) {
                if (sosIsOn && to in reach && random.nextDouble() < hearChance) phones[to].hearDirect(beacon, -80, now)
                for (from in phones.indices) {
                    val relay = sent[from] ?: continue
                    if (from != to && links(from, to) && random.nextDouble() < hearChance) phones[to].hearRelay(relay, "$from", now)
                }
            }
        }
        fun run(seconds: Int, beacon: Beacon, reach: Set<Int> = setOf(0)) = repeat((seconds * 1000 / MeshStore.TURN_MS).toInt()) { turn(beacon, reach) }
        fun knows(phone: Int) = phones[phone].all.any { it.beacon.id == -123456789 }
    }

    @Test fun anSosCrossesFortyPhonesInALine() {
        val net = Net(40, { a, b -> kotlin.math.abs(a - b) == 1 }, hearChance = 0.25)
        val start = net.now
        while (!net.knows(39) && net.now - start < 30 * 60_000) net.turn(sos, setOf(0))
        assertTrue(net.knows(39))
        assertTrue("took ${(net.now - start) / 1000} s", net.now - start < 10 * 60_000)
        val far = net.phones[39].all.single()
        assertEquals(39, far.hops)
        assertEquals("Jitu", far.beacon.details!!.name)
        // It has to admit at least how old the news really is.
        assertTrue(far.heardAt <= net.now - 38 * MeshStore.TURN_MS)
        println("40 phones in a line: ${(net.now - start) / 1000} s")
    }

    @Test fun aLostSosNeverLooksFreshAgainEvenInALoop() {
        val net = Net(8, { _, _ -> true }, hearChance = 0.6)
        net.run(120, sos)
        net.sosIsOn = false
        val stopped = net.now
        repeat(12) {
            net.run(3600, sos)
            for (p in net.phones) assertTrue(p.all.single().heardAt <= stopped)
        }
        assertTrue(net.phones.all { it.next(net.now) == null }) // and the airwaves are quiet
    }

    @Test fun aCrowdDoesNotCutOffTheOnlyLinkBeyondIt() {
        // 30 phones all in range of each other; only number 29 also reaches number 30.
        val net = Net(31, { a, b -> (a < 30 && b < 30) || (a + b == 59) }, hearChance = 0.3)
        net.run(180, sos)
        assertTrue(net.knows(30))
    }

    @Test fun aWalkingPhoneCarriesTheSosAcrossAGap() {
        val a = MeshStore(Random(1))
        val b = MeshStore(Random(2))
        a.hearDirect(sos, -80, 0)
        val later = 45 * 60_000L // walks for 45 minutes, meeting nobody
        b.hearRelay(trip(a.next(later)!!), "a", later)
        assertTrue(b.all.single().secondsSince(later) in 2700..2800)
    }

    @Test fun someoneNewDoesNotWaitBehindEveryoneElse() {
        val store = MeshStore(Random(1))
        repeat(50) { store.hearDirect(sos.copy(id = it), -70, 0) }
        repeat(400) { store.next(1000) }
        store.hearRelay(Relay(sos.copy(id = 99), 1, 2), "a", 1000)
        assertTrue((0 until 2).any { store.next(1000)!!.beacon.id == 99 })
    }

    // Android's low-power scan listens for 0.5 s in every 5.1 s, so it overlaps about 39% of the
    // 1.5 s turns. 0.3 leaves room for lost packets.
    @Test fun fiftyPeopleReachTheOtherEndOfTheMesh() {
        val net = Net(10, { a, b -> kotlin.math.abs(a - b) == 1 }, hearChance = 0.3)
        repeat(50) { net.phones[0].hearDirect(sos.copy(id = it + 1), -80, net.now) }
        val start = net.now
        var half = 0L
        while (net.phones[9].all.count { it.beacon.id in 1..50 } < 50 && net.now - start < 3_600_000) {
            net.turn(sos, setOf(0))
            if (half == 0L && net.phones[9].all.size >= 25) half = net.now - start
        }
        assertTrue(net.now - start < 3_600_000)
        println("50 people over 10 phones: half in ${half / 1000} s, all in ${(net.now - start) / 1000} s")
    }
}
