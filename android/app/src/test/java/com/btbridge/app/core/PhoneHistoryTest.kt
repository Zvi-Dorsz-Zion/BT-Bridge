package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The history of the phone's own browser, and the one list of it and of the computer's. */
class PhoneHistoryTest {
    private val file = File.createTempFile("btb-history", ".txt").apply { delete(); deleteOnExit() }
    private var clock = 1_000_000_000_000L
    private val jobs = mutableListOf<() -> Unit>()
    private fun history() = PhoneHistory(file, { jobs += it }, { clock })
    private fun urls(v: Visits) = v.items.map { it.url }

    @Test
    fun eachPageOnceByItsLastVisit() {
        val h = history()
        for (u in listOf("https://a.co.il/", "https://b.co.il/x", "https://a.co.il/", "about:blank", "data:text/html,x")) { clock += 1000; h.visit(u) }
        h.title("https://a.co.il/", "שלום\tעולם\n")
        h.title("https://nowhere.co.il/", "לא היה")
        assertEquals(listOf("https://a.co.il/", "https://b.co.il/x"), urls(h.find("", 100)))
        assertEquals("שלום עולם", h.find("", 1).items[0].title)
        assertTrue(h.find("", 1).more)
        // Every word, in the name or in the address.
        assertEquals(listOf("https://a.co.il/"), urls(h.find("עולם a.co", 100)))
        assertEquals(emptyList<String>(), urls(h.find("עולם b.co", 100)))
    }

    @Test
    fun itIsThereTheNextTime() {
        val h = history()
        h.visit("https://a.co.il/"); h.title("https://a.co.il/", "א")
        clock += 5000
        h.visit("https://b.co.il/")
        assertEquals("written once for all of it", 1, jobs.size)
        jobs.single()()
        assertTrue(file.length() > 0)
        val again = history()
        assertEquals(listOf("https://b.co.il/" to "", "https://a.co.il/" to "א"), again.find("", 9).items.map { it.url to it.title })
        // Too old.
        clock += PhoneHistory.DAYS * 24 * 3600_000L - 2000
        assertEquals(listOf("https://b.co.il/"), urls(history().find("", 9)))
    }

    @Test
    fun removing() {
        val h = history()
        for (i in 1..4) { clock += 3600_000; h.visit("https://$i.co.il/") }
        h.remove("https://2.co.il/")
        assertEquals(listOf("https://4.co.il/", "https://3.co.il/", "https://1.co.il/"), urls(h.find("", 9)))
        h.clear(clock - 3600_000)
        assertEquals(listOf("https://1.co.il/"), urls(h.find("", 9)))
        h.clear(0)
        assertTrue(h.isEmpty)
    }

    @Test
    fun notMoreThanTheMost() {
        val h = history()
        for (i in 0..PhoneHistory.MOST) h.visit("https://a.co.il/$i")
        assertEquals(PhoneHistory.MOST, h.find("", 99_999).items.size)
        assertFalse(urls(h.find("", 99_999)).contains("https://a.co.il/0"))
    }

    @Test
    fun oneListOfBoth() {
        fun v(u: String, at: Long, t: String = "", pc: Boolean = false) = Visit(u, t, at, pc)
        val phone = Visits(listOf(v("p9", 9), v("both", 7), v("p2", 2)), false)
        val pc = Visits(listOf(v("c8", 8, pc = true), v("both", 5, "שם", true), v("c4", 4, pc = true)), true)
        val m = PhoneHistory.merge(phone, pc)
        // The computer has more from before 4, so p2 waits for them.
        assertEquals(listOf("p9", "c8", "both", "c4"), urls(m))
        assertEquals("שם", m.items[2].title)
        assertTrue(m.more && !m.items[2].pc)
        assertEquals(listOf("p9", "c8", "both", "c4", "p2"), urls(PhoneHistory.merge(phone, Visits(pc.items, false))))
        assertEquals(listOf("p9", "both", "p2"), urls(PhoneHistory.merge(phone, Visits(emptyList(), false))))
    }
}
