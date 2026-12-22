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
