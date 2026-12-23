package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserWaysTest {
    private fun state(json: String) = CopyState.of(JSONObject(json))

    @Test
    fun whatACopyMisses() {
        assertEquals(null, state("""{"on":true}""").missing)
        assertEquals(null, state("""{"on":true,"video":0.05,"canvas":0.25}""").missing)
        assertEquals(Missing.VIDEO, state("""{"on":true,"video":0.1}""").missing)
        assertEquals(Missing.DRAWING, state("""{"on":true,"canvas":0.3}""").missing)
        assertEquals(Missing.VIDEO, state("""{"on":true,"video":0.4,"canvas":0.9}""").missing)
        // Pictures show everything.
        assertEquals(null, state("""{"on":false,"video":0.9}""").missing)
    }

    @Test
    fun goingBackToACopy() {
        assertTrue(state("""{"on":false}""").possible) // chosen by hand
        assertFalse(state("""{"on":false,"why":"page"}""").possible) // a PDF
    }

    @Test
    fun ways() {
        for (w in BrowserWay.entries) assertEquals(w, BrowserWay.of(w.id))
        // Never chosen, or by a newer version.
        assertEquals(BrowserWay.AUTO, BrowserWay.of(null))
        assertEquals(BrowserWay.AUTO, BrowserWay.of("x"))
    }

    @Test
    fun fastByItself() {
        assertTrue(BrowserWay.AUTO.opensFast(wifi = true, broken = false))
        assertFalse(BrowserWay.AUTO.opensFast(wifi = false, broken = false))
        assertFalse(BrowserWay.AUTO.opensFast(wifi = true, broken = true))
        assertTrue(BrowserWay.FAST.opensFast(wifi = false, broken = false))
        assertFalse(BrowserWay.LIVE.opensFast(wifi = true, broken = false))
        assertTrue(WebAddress.isGoogleAccount("https://mail.google.com/mail/u/0/"))
        assertFalse(WebAddress.isGoogleAccount("https://www.google.com/search?q=x"))
        for (s in listOf("google.com", "google.co.il", "accounts.google.com")) assertTrue(s, WebAddress.isShared(s))
        for (s in listOf("mail.google.com", "mitmachim.top", "google.example.com")) assertFalse(s, WebAddress.isShared(s))
    }

    private fun pc(id: String, active: Boolean = false) = BrowserTab(id, id, "https://example.com/$id#part", active)
    private fun fast(id: String, beside: String? = null, active: Boolean = false) = BrowserTab(id, id, "https://example.com/$id", active, fast = true, beside = beside)

    @Test
    fun oneList() {
        val pc = listOf(pc("a"), pc("b", active = true), pc("c"))
        val fast = listOf(fast("x", "b"), fast("y"), fast("z", "b", active = true), fast("w", "gone"))
        val seen = BrowserTab.join(pc, fast, phoneShown = true)
        assertEquals("a b x z c y w", seen.joinToString(" ") { it.id })
        // Each browser has a tab that it would show. Only one is seen.
        assertEquals(listOf("z"), seen.filter { it.active }.map { it.id })
        assertEquals(listOf("b"), BrowserTab.join(pc, fast, phoneShown = false).filter { it.active }.map { it.id })
        assertEquals(pc, BrowserTab.join(pc, emptyList(), phoneShown = false))
        assertEquals(4, BrowserTab.join(emptyList(), fast, phoneShown = true).size)
        assertEquals("https://example.com/a", pc("a").address)
    }
}
