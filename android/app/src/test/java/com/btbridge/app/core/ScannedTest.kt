package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannedTest {
    @Test fun links() {
        assertEquals(Scanned.Link("https://example.com/a?b=1#c"), Scanned.of(" https://example.com/a?b=1#c\n"))
        assertEquals(Scanned.Link("HTTP://EXAMPLE.COM/A"), Scanned.of("HTTP://EXAMPLE.COM/A"))
        assertEquals(Scanned.Link("https://www.example.co.il/x"), Scanned.of("www.example.co.il/x"))
    }

    @Test fun onlyShown() {
        for (t in listOf("WIFI:S:home;T:WPA;P:12345678;;", "tel:0501234567", "javascript:alert(1)", "file:///sdcard/a", "שלום עולם", "https://a.com and more", "example"))
            assertEquals(Scanned.Words(t), Scanned.of(t))
        assertNull(Scanned.of("  "))
    }

    @Test fun aComputer() {
        val seen = Scanned.of("BTBRIDGE:1:0123456789ABCDEF:28415:192.168.1.5\n")
        assertTrue("$seen", seen is Scanned.Computer && seen.target.fp == "0123456789ABCDEF" && seen.target.port == 28415)
        // Looks like one, and isn't.
        assertTrue(Scanned.of("BTBRIDGE:1:x:28415:192.168.1.5") is Scanned.Words)
    }
}
