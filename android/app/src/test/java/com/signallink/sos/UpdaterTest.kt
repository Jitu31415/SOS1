package com.signallink.sos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    @Test fun versionsAreComparedNumberByNumber() {
        for ((new, old) in listOf("3.1" to "3.0", "3.10" to "3.9", "4" to "3.9", "3.1.1" to "3.1")) {
            assertTrue("$new $old", Updater.isNewer(new, old))
            assertFalse("$old $new", Updater.isNewer(old, new))
        }
        assertFalse(Updater.isNewer("3.1", "3.1"))
        assertFalse(Updater.isNewer("3.1.0", "3.1"))
        assertFalse(Updater.isNewer("newest", "3.1"))
    }

    @Test fun onlyAReleaseOfThisAppIsAccepted() {
        assertEquals("3.1", Updater.versionIn("https://github.com/Jitu31415/SOS1/releases/tag/v3.1"))
        for (address in listOf(
            null, "", "https://github.com/Jitu31415/SOS1/releases", "https://github.com/login",
            "https://example.com/Jitu31415/SOS1/releases/tag/v9.9", "https://github.com/Jitu31415/SOS1/releases/tag/v9/../../x",
        )) assertNull(address, Updater.versionIn(address))
    }
}
