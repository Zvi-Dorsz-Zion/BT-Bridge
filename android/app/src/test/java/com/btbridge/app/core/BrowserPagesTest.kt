package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bookmarks, history and recent tabs, as the computer sends them (PROTOCOL.md section 7, "pages"). */
class BrowserPagesTest {
    private val answer = JSONObject("""
        {"ok":true,"account":true,"more":false,"items":[
          {"id":"1","title":"סרגל","items":[
            {"id":"5","title":"חדשות היום","url":"https://news.example.com/a"},
            {"id":"6","title":"תיקייה פנימית","items":[{"id":"7","title":"מזג אוויר","url":"https://weather.example.org/"}]},
            {"id":"8","title":"קובץ","url":"file:///C:/x.txt"}]},
          {"id":"2","title":"אחרות","local":true,"items":[{"id":"9","title":"","url":"http://example.net/News"}]}]}""")

    @Test
    fun foldersAndBookmarks() {
        val m = BrowserPages.marks(answer)
        assertTrue(m.account)
        assertEquals(listOf("סרגל", "אחרות"), m.folders.map { it.title })
        assertEquals("only web addresses", listOf("5", "6"), m.folders[0].items.map { it.id })
        assertNull("a folder has no address", m.folders[0].items[1].url)
        assertFalse(m.folders[0].local)
        assertTrue(m.folders[1].local)
    }

    @Test
    fun searchLooksInEveryFolder() {
        val f = BrowserPages.marks(answer).folders
        assertEquals(listOf("5", "9"), BrowserPages.find(f, "news").map { it.id })
        assertEquals(listOf("5"), BrowserPages.find(f, "היום  news").map { it.id })
        assertEquals(listOf("7"), BrowserPages.find(f, "אוויר").map { it.id })
        assertTrue(BrowserPages.find(f, "  ").isEmpty())
    }

    @Test
    fun recentTabs() {
        val r = BrowserPages.recent(JSONObject("""{"closed":[{"url":"https://a.example/","title":"א","at":5}],
            "devices":[{"name":"טלפון","at":7,"tabs":[{"url":"https://b.example/","title":"ב"},{"url":"chrome://settings","title":"ג"}]}]}"""))
        assertEquals("https://a.example/", r.closed.single().url)
        assertEquals("ב", r.devices.single().tabs.single().title)
        assertTrue(BrowserPages.recent(JSONObject("{}")).devices.isEmpty())
    }

    @Test
    fun theLock() {
        val url = "https://a.example/"
        assertEquals(Safety.Secure, PageState(secure = "secure").safety(url))
        assertEquals("an older computer doesn't say", Safety.Secure, PageState().safety(url))
        assertEquals("the browser didn't confirm it", Safety.Unknown, PageState(secure = "neutral").safety(url))
        assertEquals("a bad certificate", Safety.NotSecure, PageState(secure = "insecure-broken").safety(url))
        assertEquals("never a lock without https", Safety.NotSecure, PageState(secure = "secure").safety("http://a.example/"))
        assertEquals(Safety.Unknown, PageState(secure = "secure").safety("about:blank"))
    }

    @Test
    fun newsOfThePage() {
        val p = PageState.of(JSONObject("""{"back":true,"fwd":false,"load":true,"sec":"secure","mobile":true}"""))
        assertEquals(PageState(back = true, forward = false, loading = true, secure = "secure", mobile = true), p)
        assertFalse("a computer that doesn't say", p.away)
        assertTrue(PageState.of(JSONObject("""{"back":true,"away":true}""")).away)
        val f = Found.of(JSONObject("""{"q":"שלום","n":3,"i":2,"more":false}"""))
        assertEquals(listOf("שלום", 3, 2, false), listOf(f.text, f.count, f.at, f.more))
        val c = Choices.of(JSONObject("""{"i":1,"items":[{"t":"א","off":false,"hide":true},{"t":"ב","off":false},{"t":"ג","off":true}]}"""))
        assertEquals(1, c.selected)
        assertEquals("a hidden item keeps its number", listOf("א", "ב", "ג"), c.items.map { it.text })
        assertTrue(c.items[0].hidden)
        assertTrue(c.items[1].enabled)
        assertFalse(c.items[2].enabled)
    }

    @Test
    fun downloadedFile() {
        val d = BrowserPages.download(JSONObject("""{"name":"קובץ.pdf","path":"C:\\x\\קובץ.pdf","url":"","at":7,"state":"done","size":50,"got":50,"m":9}"""))
        assertEquals(RemoteItem("קובץ.pdf", "C:\\x\\קובץ.pdf", false, 50, 9), d.item)
        assertEquals("done", d.state)
    }

    @Test
    fun siteAndTime() {
        assertEquals("example.com", BrowserPages.site("https://www.example.com/a/b?c=d"))
        assertEquals("example.com:8080", BrowserPages.site("http://example.com:8080?x"))
        val now = 1_800_000_000_000L
        assertEquals("", BrowserPages.ago(0, now))
        assertEquals("עכשיו", BrowserPages.ago(now + 5000, now))
        assertEquals("לפני 5 דקות", BrowserPages.ago(now - 5 * 60_000, now))
        assertEquals("לפני שעתיים", BrowserPages.ago(now - 2 * 3_600_000 - 1, now))
        assertEquals("לפני 3 ימים", BrowserPages.ago(now - 3 * 86_400_000L, now))
    }
}
