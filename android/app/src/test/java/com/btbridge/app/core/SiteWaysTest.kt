package com.btbridge.app.core

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteWaysTest {
    private fun new(text: String? = null) = SiteWays(text) { }

    @Test fun keepsAndRemoves() {
        var kept = ""
        val w = SiteWays(null) { kept = it }
        assertTrue(w.set("example.com", 100) { it.copy(way = BrowserWay.FAST, own = true) })
        assertFalse("nothing changed", w.set("example.com", 200) { it.copy(way = BrowserWay.FAST, own = true) })
        assertEquals(SiteWay(BrowserWay.FAST, true, null, 100), new(kept).of("example.com"))
        // The clock was moved back: still later than before.
        assertTrue(w.set("example.com", 50) { SiteWay() })
        assertEquals(101L, w.of("example.com")!!.at)
        assertTrue(w.list().isEmpty())
        assertEquals("the removal is kept", 1, w.json().length())
        assertFalse(w.set("", 1) { it.copy(way = BrowserWay.FAST) })
        assertFalse(w.set("a|b", 1) { it.copy(way = BrowserWay.FAST) })
        assertTrue(new("not json").list().isEmpty())
    }

    @Test fun oldListsLoseNothing() {
        val w = new(SiteWays.ofOld(setOf("bank.co.il", "both.com"), mapOf("both.com" to BrowserWay.FAST, "film.com" to BrowserWay.PICTURE)))
        assertEquals(SiteWay(BrowserWay.LIVE, false, null, 1), w.of("bank.co.il"))
        assertEquals(SiteWay(BrowserWay.LIVE, false, BrowserWay.FAST, 1), w.of("both.com"))
        assertEquals(SiteWay(null, false, BrowserWay.PICTURE, 1), w.of("film.com"))
    }

    @Test fun lastChangeWinsOnBothSides() {
        val a = new()
        val b = new()
        a.set("only-a.com", 10) { it.copy(way = BrowserWay.LIVE) }
        a.set("both.com", 10) { it.copy(way = BrowserWay.LIVE) }
        b.set("both.com", 20) { it.copy(way = BrowserWay.PICTURE) }
        b.set("only-b.com", 5) { it.copy(way = BrowserWay.FAST) }
        a.set("gone.com", 10) { it.copy(way = BrowserWay.FAST) }
        a.set("gone.com", 30) { SiteWay() }
        b.set("gone.com", 10) { it.copy(way = BrowserWay.FAST) }
        val needs = a.merge(b.json())
        assertEquals(setOf("only-a.com", "gone.com"), needs)
        assertEquals(BrowserWay.PICTURE, a.of("both.com")!!.way)
        b.merge(a.json(needs))
        assertEquals(a.tag(), b.tag())
        assertTrue(b.of("gone.com")!!.empty)
        // Bad lines are left out.
        assertTrue(new().merge(JSONArray("[{},{\"s\":\"x y\"},5]")).isEmpty())
    }

    @Test fun sameMomentSameWinner() {
        val a = new().apply { set("x.com", 10) { it.copy(way = BrowserWay.LIVE) } }
        val b = new().apply { set("x.com", 10) { it.copy(way = BrowserWay.FAST) } }
        val fromA = a.json()
        a.merge(b.json())
        b.merge(fromA)
        assertEquals(a.tag(), b.tag())
    }

    /** SiteWays.cs has the same one, in its own test. */
    @Test fun tagIsTheSameAsOnTheComputer() {
        val w = new()
        w.set("b.com", 7) { it.copy(way = BrowserWay.PICTURE, own = true) }
        w.set("a.com", 5) { it.copy(film = BrowserWay.FAST) }
        val expected = Crypto.sha256("a.com||0|fast|5\nb.com|picture|1||7\n".toByteArray()).copyOf(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        assertEquals(expected, w.tag())
    }

    @Test fun onlySitesOfTheInternetAreOffered() {
        for (s in listOf("example.com", "news.bank.co.il", "xn--4dbrk0ce.com")) assertTrue(s, SiteWays.isPublic(s))
        for (s in listOf("", "localhost", "server", "192.168.1.5", "10.0.0.1", "::1", "nas.local", "router.lan", "a..com", "app.internal", "a b.com")) assertFalse(s, SiteWays.isPublic(s))
    }

    @Test fun sharedList() {
        val l = SiteWays.shared("""{"a.com":"live","b.com":"fast","c.com":"auto","d.com":"other","a b":"live"}""")
        assertEquals(mapOf("a.com" to BrowserWay.LIVE, "b.com" to BrowserWay.FAST), l)
        assertTrue(SiteWays.shared(null).isEmpty() && SiteWays.shared("[").isEmpty())
    }

    @Test fun rules() {
        val mine = new()
        var general = BrowserWay.AUTO
        val r = SiteRules(mine, { mapOf("listed.com" to BrowserWay.LIVE, "film.com" to BrowserWay.FAST) }, { general })
        assertNull(r.way("https://example.com/"))
        assertTrue(r.fast("https://example.com/", wifi = true, broken = false))
        assertFalse(r.fast("https://example.com/", wifi = false, broken = false))
        // Google's sites of an account, and the list.
        assertFalse(r.fast("https://mail.google.com/", wifi = true, broken = false))
        assertTrue(r.there("https://listed.com/a"))
        assertTrue(r.fast("https://film.com/", wifi = false, broken = false))
        assertFalse("the phone doesn't trust the filter", r.fast("https://film.com/", wifi = true, broken = true))
        // The user comes before the list, also with "automatic".
        mine.set("listed.com") { it.copy(way = BrowserWay.FAST, own = true) }
        assertTrue(r.fast("https://www.listed.com/a", wifi = false, broken = false))
        mine.set("listed.com") { it.copy(way = BrowserWay.AUTO, own = true) }
        assertNull(r.way("https://listed.com/"))
        // One way for all: the list is quiet, and the user's own choices aren't.
        general = BrowserWay.PICTURE
        assertNull(r.way("https://film.com/"))
        assertTrue(r.picture("https://film.com/"))
        mine.set("moved.com") { it.copy(way = BrowserWay.LIVE) }
        assertTrue("it only moved there", r.picture("https://moved.com/"))
        mine.set("moved.com") { it.copy(way = BrowserWay.LIVE, own = true) }
        assertFalse(r.picture("https://moved.com/"))
        general = BrowserWay.LIVE
        assertFalse(r.picture("https://example.com/"))
        mine.set("example.com") { it.copy(way = BrowserWay.PICTURE, own = true) }
        assertTrue(r.picture("https://example.com/") && r.there("https://example.com/") && r.isOwn("https://example.com/"))
    }
}
