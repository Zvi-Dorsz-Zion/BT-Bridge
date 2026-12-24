package com.btbridge.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PageAsksTest {
    private val now = PageDate(2026, 12, 24, 18, 5)

    @Test fun datesThereAndBack() {
        for ((kind, value) in listOf("date" to "2026-02-03", "time" to "07:09", "datetime-local" to "2026-02-03T07:09", "month" to "2026-02", "week" to "2026-W06"))
            assertEquals(kind, value, PageDate.of(kind, value, now)!!.text(kind))
        assertEquals(PageDate(2026, 12, 24, 7, 9), PageDate.of("time", "07:09:30", now))
        assertEquals(PageDate(2026, 2, 3, 18, 5), PageDate.of("date", "2026-02-03", now))
        for (kind in listOf("date", "time", "datetime-local", "month", "week")) assertNull(kind, PageDate.of(kind, "", now))
        assertNull(PageDate.of("date", "2026-13-03", now))
    }

    /** The first and the last days of a year may belong to a week of the other one. */
    @Test fun weeks() {
        assertEquals("2026-W01", PageDate(2025, 12, 29).text("week"))
        assertEquals("2026-W01", PageDate(2026, 1, 4).text("week"))
        assertEquals("2026-W02", PageDate(2026, 1, 5).text("week"))
        assertEquals("2026-W53", PageDate(2027, 1, 3).text("week"))
        assertEquals(PageDate(2025, 12, 29), PageDate.of("week", "2026-W01", now))
    }

    @Test fun kindsOfFiles() {
        fun ask(accept: String) = FileAsk(1, false, accept, false, "").mimes { if (it == "pdf") "application/pdf" else null }
        assertArrayEquals(arrayOf("*/*"), ask(""))
        assertArrayEquals(arrayOf("image/*", "application/pdf"), ask("image/*, .PDF,application/pdf"))
        assertArrayEquals(arrayOf("*/*"), ask("image/*,.xyz"))
    }

    @Test fun namesForWindows() {
        assertEquals("a_b_c.txt", FileAsk.plainName("a:b/c.txt"))
        assertEquals("שלום.pdf", FileAsk.plainName(" שלום.pdf. "))
        assertEquals("קובץ", FileAsk.plainName(".."))
    }
}
