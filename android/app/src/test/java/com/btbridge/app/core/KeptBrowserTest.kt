package com.btbridge.app.core

import com.btbridge.app.Browsers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The browser's tabs after its screen closed (PROTOCOL.md section 7, "keep"): what stays, and what waits until the computer is back. */
class KeptBrowserTest {
    private fun tab(id: String, active: Boolean = false, fast: Boolean = false) = BrowserTab(id, id, "https://$id.com/", active, fast = fast)

    private fun open(keeps: Boolean) = Browsers(startFast = false).apply {
        computer.tabs = listOf(tab("a", true), tab("b"))
        this.keeps = keeps
        onScreen = true
    }

    @Test
    fun staysAfterLeaving() {
        val b = open(keeps = true)
        assertFalse(b.leavingCloses)
        b.left()
        assertTrue(b.wasLeft && b.computerOpen && !b.phoneShown && !b.onScreen)
        assertEquals(listOf("a", "b"), b.tabs.map { it.id })
    }

    @Test
    fun olderComputerCloses() {
        val b = open(keeps = false)
        assertTrue(b.leavingCloses)
        b.left()
        assertFalse(b.computerOpen)
        assertTrue(b.tabs.isEmpty())
    }

    @Test
    fun thePhonesOwnStayWithoutThem() {
        val b = open(keeps = false)
        b.openFast(null)
        b.phone.tabs = listOf(tab("f", true, fast = true))
        b.pick(b.tabs.first { it.id == "a" })
        assertFalse(b.phoneShown)
        b.left()
        assertTrue(b.phoneShown)
        assertEquals(listOf("f"), b.tabs.map { it.id })
    }

    @Test
    fun whatIsAskedMeanwhileWaits() {
        val b = open(keeps = true)
        b.computer.away()
        b.computer.pick("b")
        assertEquals("b", b.tabs.first { it.active }.id)
        b.computer.close("a")
        b.computer.open("https://c.com/", null)
        assertEquals(listOf("b"), b.tabs.map { it.id })
        val did = mutableListOf<String>()
        b.computer.pick = { did += "pick $it" }
        b.computer.close = { did += "close $it" }
        b.computer.open = { url, _ -> did += "open $url" }
        b.computer.back()
        assertEquals(listOf("pick b", "close a", "open https://c.com/"), did)
        b.computer.back() // once
        assertEquals(3, did.size)
    }

    @Test
    fun awayForTooLong() {
        val b = open(keeps = true)
        b.computerLost()
        assertTrue(b.tabs.isEmpty())
        assertFalse(b.keeps)
        assertFalse(b.endComputer()) // nothing is left to show, so the screen closes
    }

    @Test
    fun foundOnTheComputer() {
        val b = Browsers(startFast = true)
        b.phone.tabs = listOf(tab("f", true, fast = true))
        b.computerWaits()
        // They join the list, and what the user sees stays.
        assertTrue(b.computerOpen && b.phoneShown)
    }
}
