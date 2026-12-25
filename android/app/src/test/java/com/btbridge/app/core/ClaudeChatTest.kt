package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeChatTest {
    private fun answer(items: String, from: Int = 0, more: String = "") = JSONObject("""{"ok":true,"tag":"t","chat":"c","title":"x","from":$from,"items":[$items]$more}""")
    private fun p(t: String, more: String = "") = """{"k":"p","x":[{"t":"$t"}]$more}"""

    @Test fun onlyTheEndIsNew() {
        val old = ClaudeChat.of(answer(p("א", ",\"me\":true,\"new\":true") + "," + p("ב") + "," + p("ג")), null)!!
        assertNull(ClaudeChat.of(JSONObject("""{"ok":true,"tag":"t","same":true}"""), old))
        val now = ClaudeChat.of(answer(p("גד") + "," + p("ה"), 2, ",\"writing\":true"), old)!!
        assertEquals(listOf("א", "ב", "גד", "ה"), now.items.map { it.text })
        assertTrue(now.writing && now.items[0].mine && now.items[0].first && !now.items[1].mine)
        // It goes on from something that isn't here.
        assertTrue(runCatching { ClaudeChat.of(answer(p("א"), 4), old) }.isFailure)
        assertTrue(runCatching { ClaudeChat.of(answer(p("א"), 1), null) }.isFailure)
    }

    @Test fun linesKeepTheirKeysWhenOlderOnesCome() {
        val a = ClaudeChat.of(answer(p("א") + "," + p("ב") + "," + p("א")), null)!!
        val b = ClaudeChat.of(answer(p("א") + "," + p("ז") + "," + p("א") + "," + p("ב") + "," + p("א")), null)!!
        assertEquals(3, a.keys.toSet().size)
        assertEquals(5, b.keys.toSet().size)
        assertEquals(a.keys, b.keys.takeLast(3))
    }

    @Test fun whatIsSaid() {
        val i = ClaudeChat.of(answer("""{"k":"li","m":"2.","in":2,"x":[{"t":"a","b":true},{"t":"b","c":true,"a":"javascript:x"},{"t":"c","a":"https://a"}]},{"k":"button","t":"Allow","ask":true,"off":true},{"k":"radio","t":"r","on":false}"""), null)!!.items
        assertEquals("abc", i[0].text)
        assertEquals("2.", i[0].mark)
        assertNull(i[0].runs[1].link)
        assertEquals("https://a", i[0].runs[2].link)
        assertTrue(i[1].asks && !i[1].enabled && i[1].text == "Allow")
        assertNull(i[1].on)
        assertFalse(i[2].on!!)
    }
}
