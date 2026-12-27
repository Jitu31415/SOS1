package com.signallink.sos

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BanglaTest {
    @After fun english() = Lang.useForTest(false)

    /** A text without a translation would show up in English in the middle of an emergency. */
    @Test fun everyTextHasATranslation() {
        val call = Regex("""\btr\("((?:[^"\\]|\\.)*)"""")
        val used = File("src/main/java/com/signallink/sos").listFiles()!!.flatMap { file ->
            call.findAll(file.readText()).map { it.groupValues[1].replace("\\\"", "\"") }
        } + Band.entries.map { it.english } + Trend.entries.map { it.english } + Flood.entries.map { it.english } + COMPASS
        assertTrue(used.size > 180)
        assertEquals("not translated", emptySet<String>(), used.toSet() - BANGLA.keys)
        assertEquals("no longer used", emptySet<String>(), BANGLA.keys - used.toSet())
        for ((english, bangla) in BANGLA) assertEquals(english, english.split("%s").size, bangla.split("%s").size)
    }

    @Test fun numbersAreInBangla() {
        Lang.useForTest(true)
        assertEquals("১২ মিনিট আগে", tr("%s min ago", 12))
        assertEquals("অবস্থান: 23.81030, 90.41250, ৫ মিটারের মধ্যে", tr("Location: %s, within %s m", "23.81030, 90.41250", 5))
        Lang.useForTest(false)
        assertEquals("12 min ago", tr("%s min ago", 12))
    }

    private fun sent(details: Beacon.Details): Beacon.Details {
        val beacon = Beacon(id = 77, details = details)
        return Beacon.decode(beacon.encodeMain(), Beacon.encodeDetails(details))!!.details!!
    }

    @Test fun floodTravelsWithTheBatteryLevel() {
        for (bits in 0..7) for (percent in listOf(null, 0, 1, 33, 50, 99, 100)) {
            val flood = Flood.of(bits)
            val back = sent(Beacon.Details(batteryPercent = percent, flood = flood))
            assertEquals(flood, back.flood)
            if (percent == null) assertEquals(null, back.batteryPercent)
            else assertTrue("$percent became ${back.batteryPercent}", Math.abs(back.batteryPercent!! - percent) <= if (bits == 0) 0 else 2)
            // What 3.0 and older do with this byte: anything above 100 is unknown.
            val byte = Beacon.encodeDetails(Beacon.Details(batteryPercent = percent, flood = flood))[1].toInt() and 0xFF
            assertTrue(if (bits == 0) byte <= 100 || byte == 255 else byte in 101..254)
        }
    }

    @Test fun floodSurvivesARelayAndAWifiShout() {
        val beacon = Beacon(id = 5, latitude = 23.8, longitude = 90.4, details = Beacon.Details(people = 2, batteryPercent = 40, flood = setOf(Flood.ROOF, Flood.RISING)))
        val relay = Relay(beacon, 1, 10)
        assertEquals(beacon.details!!.flood, Relay.decode(relay.encodeMain(), relay.encodeDetails())!!.beacon.details!!.flood)
        assertEquals(beacon.details!!.flood, Shout.decode(Shout.encode(relay, own = true))!!.beacon.details!!.flood)
    }

    @Test fun banglaNamesFit() {
        for (name in listOf("রিনা", "তারিক", "নূর", "কৃষ্ণা", "রিনা ২", "Rina", "Zoë", "", "Al আলী")) {
            val fitted = Beacon.fitName(name)
            if (name != "Al আলী") assertEquals(name, fitted)
            assertEquals(fitted.trim(), sent(Beacon.Details(name = fitted)).name)
        }
        assertEquals("মোহাম্মদ ", Beacon.fitName("মোহাম্মদ রহমান"))
        val relay = Relay(Beacon(id = 5, details = Beacon.Details(name = "ফাতেমা")), 1, 10)
        assertEquals("ফাতেমা", Relay.decode(relay.encodeMain(), relay.encodeDetails())!!.beacon.details!!.name)
    }
}
