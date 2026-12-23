package com.btbridge.app.core

import com.btbridge.app.Browsers
import com.btbridge.app.PendingLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Icons of the home screen: which picture they get, and which tab they lead to. */
class HomeSitesTest {
    private val page = "https://www.example.com/a/b.html?x=1"

    private fun urls(html: String) = SiteIcon.links(html, page).map { it.url }

    @Test
    fun picturesOfAPage() {
        val html = """<html><head><LINK REL="shortcut icon" href=/favicon.ico>
            <link href='img/32.png' rel='icon' sizes='16x16 32x32' type="image/png">
            <link rel="icon" sizes="512x512" href="//cdn.example.com/512.png?a=1&amp;b=2">
            <link rel="apple-touch-icon" href="https://cdn.example.com/touch.png" title="a > b">
            <link rel="mask-icon" href="mask.png"><link rel="icon" type="image/svg+xml" href="x.svg" sizes="any">
            <link rel="stylesheet" href="icon.css"><link rel="icon" href="javascript:alert(1)"></head>"""
        // The smallest that is good enough, the larger ones, and then from large to small.
        assertEquals(listOf("https://cdn.example.com/touch.png", "https://cdn.example.com/512.png?a=1&b=2",
            "https://www.example.com/a/img/32.png", "https://www.example.com/favicon.ico"), urls(html))
        assertEquals(emptyList<String>(), urls("<p>בלי כלום</p>"))
    }

    @Test
    fun pictureInsideThePage() {
        assertEquals(listOf("data:image/png;base64,AAAA"), urls("<link rel=icon href='data:image/png;base64,AAAA'>"))
        assertEquals(emptyList<String>(), urls("<link rel=icon href='data:image/svg+xml;base64,AAAA'>"))
    }

    /** Neither a quote that never ends nor a very long one may hang or crash it. */
    @Test(timeout = 5000)
    fun brokenPages() {
        urls("<link rel=icon href=\"" + "x".repeat(300_000))
        urls("<link " + "a='b' ".repeat(50_000))
        urls("<link ".repeat(50_000))
        assertEquals(1, urls("<link rel=icon href='data:image/png;base64," + "A".repeat(200_000) + "'>").size)
    }

    @Test
    fun picturesOfAnApp() {
        assertEquals("https://www.example.com/m.json", SiteIcon.manifest("<link rel=manifest href=/m.json>", page))
        assertNull(SiteIcon.manifest("<link rel=icon href=/m.json>", page))
        val json = "\uFEFF" + """{"icons":[{"src":"96.png","sizes":"96x96"},{"src":"/192.png","sizes":"192x192","purpose":"any maskable"},
            {"src":"mono.png","sizes":"192x192","purpose":"monochrome"},{"src":"v.svg","sizes":"any"},{}]}"""
        assertEquals(listOf("https://www.example.com/192.png", "https://www.example.com/app/96.png"),
            SiteIcon.ofManifest(json, "https://www.example.com/app/m.json").map { it.url })
        assertEquals(emptyList<IconLink>(), SiteIcon.ofManifest("<html>", page))
        assertEquals(listOf("https://www.example.com/apple-touch-icon.png", "https://www.example.com/favicon.ico"), SiteIcon.usual(page).map { it.url })
    }

    @Test
    fun names() {
        assertEquals("מתמחים טופ", SiteIcon.name("  מתמחים \n טופ ", page))
        assertEquals("example.com", SiteIcon.name(" ", page))
        assertEquals("מילה ".repeat(8).trim(), SiteIcon.name("מילה ".repeat(20), page))
        assertEquals("מ", SiteIcon.letter("\"מתמחים\"", page))
        assertEquals("E", SiteIcon.letter("", page))
        assertEquals("?", SiteIcon.letter("", "https://"))
    }

    // ------------------------------------------------------------------ tabs

    private val icon = "https://example.com/start"
    private fun tap(url: String = icon) = PendingLink("fp", url, home = true)
    private fun tab(id: String, url: String, active: Boolean = false, fast: Boolean = false) = BrowserTab(id, id, url, active, fast = fast)

    /** A browser of the phone's own, that already has one tab. */
    private fun open() = Browsers(startFast = true).apply { phone.tabs = listOf(tab("a", "https://other.com/", true, fast = true)) }

    @Test
    fun sameTabAgain() {
        val b = open()
        assertFalse(b.pickHome(tap()))
        b.opening(tap(), b.phone)
        assertTrue(b.bare)
        b.settle(b.phone) // the new tab isn't there yet
        assertFalse(b.pickHome(tap()))
        b.phone.tabs = listOf(tab("a", "https://other.com/", fast = true), tab("b", "https://example.com/deep", true, fast = true))
        b.settle(b.phone)
        var picked = ""
        b.phone.pick = { picked = it }
        assertTrue(b.pickHome(tap()))
        assertEquals("b", picked)
        // Another icon of the same site is another page.
        assertFalse(b.pickHome(tap("https://example.com/second")))
        // An ordinary link is never taken for an icon, and brings the bar.
        assertFalse(b.pickHome(PendingLink("fp", icon)))
        b.opening(PendingLink("fp", icon), b.phone)
        assertFalse(b.bare)
    }

    @Test
    fun tabThatWentElsewhere() {
        val b = open()
        b.opening(tap(), b.phone, fresh = true) // takes the place of the first page
        assertTrue(b.pickHome(tap()))
        b.bare = false // the bar was asked for, and the user typed another address
        assertFalse(b.pickHome(tap()))
        b.phone.tabs = emptyList()
        assertFalse(b.pickHome(tap()))
    }

    @Test
    fun signInOnTheComputer() {
        val b = open()
        b.opening(tap(), b.phone, fresh = true)
        b.openComputer("https://example.com/login")
        b.computer.tabs = listOf(tab("pc", "https://example.com/login", true))
        b.settle(b.computer)
        var picked = ""
        b.computer.pick = { picked = it }
        assertTrue(b.pickHome(tap()))
        assertEquals("pc", picked)
    }

    @Test
    fun startsLikeAnApp() {
        assertTrue(Browsers(startFast = false, firstLink = tap()).bare)
        assertFalse(Browsers(startFast = false, firstLink = PendingLink("fp", icon)).bare)
        assertFalse(Browsers(startFast = false).bare)
    }
}
