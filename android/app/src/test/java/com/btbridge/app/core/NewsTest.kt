package com.btbridge.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NewsTest {
    private val all = News.parse("""{"versions":[{"version":"0.9.0","notes":["א"]},{"version":"0.16.0","notify":true,"notes":["ב","ג"]},
        {"version":"0.15.2"},{"version":"x","notes":["לא"]}]}""")
    private fun List<Release>.names() = map { it.version }

    @Test fun newestFirst() {
        assertEquals("by number, and not by letters", listOf("0.16.0", "0.15.2", "0.9.0"), all.names())
        assertEquals(listOf("ב", "ג"), all[0].notes)
        assertTrue(all[1].notes.isEmpty())
        assertTrue(News.parse("not a list").isEmpty())
    }

    @Test fun afterAnUpdate() {
        assertEquals(listOf("0.16.0", "0.15.2"), News.unseen(all, "0.9.0", "0.16.0").names())
        assertEquals("not known what was seen", listOf("0.16.0"), News.unseen(all, "", "0.16.0").names())
        assertEquals(emptyList<String>(), News.unseen(all, "0.16.0", "0.16.0").names())
        assertEquals("only up to this version", listOf("0.15.2"), News.unseen(all, "0.9.0", "0.15.2").names())
        assertTrue("the computer was updated first", News.unseen(all, "0.16.0", "0.15.2").isEmpty())
    }

    @Test fun theListInTheApp() {
        val own = News.parse(File("src/main/assets/news.json").readText())
        assertTrue(own.size >= 2)
        assertTrue(own.all { r -> r.notes.isNotEmpty() && r.notes.all { it.length <= 300 } })
    }
}
