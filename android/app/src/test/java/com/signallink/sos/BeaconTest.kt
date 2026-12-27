package com.signallink.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconTest {
    private val details = Beacon.Details(people = 3, batteryPercent = 42, accuracyMeters = 12, fixAgeMinutes = 7, name = "Jitu")

    private fun roundTrip(b: Beacon) = Beacon.decode(b.encodeMain(), b.details?.let(Beacon::encodeDetails))!!

    @Test fun everythingSurvivesTheTrip() {
        val sent = Beacon(-123456789, trapped = true, injured = true, latitude = 23.8103123, longitude = 90.4125456, details = details)
        val got = roundTrip(sent)
        assertEquals(sent.latitude!!, got.latitude!!, 1e-7)
        assertEquals(sent.longitude!!, got.longitude!!, 1e-7)
        assertEquals(sent.copy(latitude = null, longitude = null), got.copy(latitude = null, longitude = null))
    }

    @Test fun bothBlocksFitALegacyAdvertisement() {
        val overhead = 2 + 16
        assertEquals(31, overhead + Beacon(1).encodeMain().size)
        assertEquals(31, overhead + Beacon.encodeDetails(details.copy(name = "A very long name indeed")).size)
    }

    @Test fun extremeCoordinatesDoNotOverflow() {
        for ((lat, lon) in listOf(90.0 to 180.0, -90.0 to -180.0)) {
            val got = roundTrip(Beacon(1, latitude = lat, longitude = lon))
            assertEquals(lat, got.latitude!!, 0.0)
            assertEquals(lon, got.longitude!!, 0.0)
        }
    }

    @Test fun missingLocationIsNotZeroZero() {
        val got = roundTrip(Beacon(1))
        assertFalse(got.hasLocation)
        assertNull(got.latitude)
    }

    @Test fun usableWithoutTheScanResponse() = assertNull(Beacon.decode(Beacon(9).encodeMain(), null)!!.details)

    @Test fun unknownsStayUnknownAndBigValuesAreCapped() {
        assertEquals(Beacon.Details(), roundTrip(Beacon(1, details = Beacon.Details())).details)
        assertEquals(254, roundTrip(Beacon(1, details = Beacon.Details(fixAgeMinutes = 9000))).details!!.fixAgeMinutes)
    }

    @Test fun namesAreCutBetweenCharacters() {
        assertEquals("Alexandri", Beacon.fitName(" Alexandria "))
        assertEquals("জিতু", Beacon.fitName("জিতু"))
        assertEquals("ab\uD83D\uDE00", Beacon.fitName("ab\uD83D\uDE00\uD83D\uDE00"))
    }

    @Test fun rubbishIsRejected() {
        assertNull(Beacon.decode(null, null))
        assertNull(Beacon.decode(ByteArray(5), null))
        assertNull(Beacon.decode(ByteArray(13), null))
        assertNull(Beacon.decode(ByteArray(13) { if (it == 0) 0x24 else 0x7F }, null))
    }

    @Test fun trendFollowsTheSignal() {
        var s = Signal(-90)
        repeat(8) { s = s.plus(-60) }
        assertEquals(Trend.WARMER, s.trend)
        repeat(200) { s = s.plus(-60) }
        assertEquals(Trend.STEADY, s.trend)
        assertEquals(Band.CLOSE, Signal(-70).band)
        repeat(8) { s = s.plus(-95) }
        assertEquals(Trend.COLDER, s.trend)
    }

    @Test fun aGoodFixIsKeptWhenGpsGetsWorse() {
        assertTrue(shouldReplaceFix(null, 500f, 0f))
        assertTrue(shouldReplaceFix(30f, 10f, 5f))
        assertFalse(shouldReplaceFix(10f, 60f, 40f))
        assertTrue(shouldReplaceFix(10f, 60f, 5000f))
    }

    @Test fun compassNames() {
        assertEquals("north", compass(359f))
        assertEquals("west", compass(-90f))
        assertEquals("south-east", compass(135f))
    }
}

class AutomaticTest {
    @org.junit.Test
    fun anUnconfirmedSosSaysSoAllTheWay() {
        for (automatic in listOf(true, false)) {
            val beacon = Beacon(9, trapped = true, automatic = automatic)
            org.junit.Assert.assertEquals(automatic, Beacon.decode(beacon.encodeMain(), null)!!.automatic)
            org.junit.Assert.assertEquals(automatic, Relay.decode(Relay(beacon, 2, 60).encodeMain(), null)!!.beacon.automatic)
        }
    }
}
