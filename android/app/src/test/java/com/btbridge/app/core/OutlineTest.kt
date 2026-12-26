package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineTest {
    private fun read(items: String) = Outline.of(JSONObject("""{"ok":true,"tag":"a","title":"x","good":true,"items":[$items]}"""))!!

    @Test fun nothingNew() = assertNull(Outline.of(JSONObject("""{"ok":true,"tag":"a","same":true}""")))

    @Test fun buttonsStandTogetherAndKeysAreSingle() {
        val o = read("""{"k":"text","t":"א","r":"1"},{"k":"button","t":"ב","r":"2"},{"k":"tab","t":"ג","r":"3","on":true},{"k":"item","t":"ד","r":"4"},{"k":"item","t":"ה","r":"4"}""")
        assertEquals(listOf(1, 2, 1, 1), o.rows.map { it.items.size })
        assertEquals(o.rows.size, o.rows.map { it.key }.toSet().size)
        // The computer knows a line by its place, also when it stands beside another one.
        assertEquals(listOf(0, 1, 2, 3, 4), o.rows.flatMap { r -> r.items.map { it.at } })
    }

    @Test fun barsAndHeadings() {
        val o = read("""{"k":"button","t":"א","r":"1","g":1},{"k":"button","t":"ב","r":"2","g":1},{"k":"button","t":"ג","r":"3"},
            {"k":"head","t":"ד","r":"4","n":3},{"k":"head","t":"ה","r":"5","n":1},{"k":"button","t":"ו","r":"6"},{"k":"button","t":"ז","r":"7"},{"k":"button","t":"ח","r":"8"}""")
        assertEquals(listOf(2, 1, 1, 1, 1, 1, 1), o.rows.map { it.items.size })
        assertEquals(listOf(true, false), o.rows.take(2).map { it.bar })
        fun shown(vararg closed: Int) = o.rows(closed.map { o.rows[it].key }.toSet()).flatMap { r -> r.items.map { it.at } }
        assertEquals((0..7).toList(), shown())
        assertEquals(listOf(0, 1, 2, 3, 4, 6, 7), shown(3))
        assertEquals(listOf(0, 1, 2, 3, 7), shown(2))
        assertEquals(listOf(0, 1, 2, 3, 7), shown(2, 3))
    }

    @Test fun linesOfAPage() {
        val o = read("""{"k":"h","r":"1","x":[{"t":"כותרת"}]},{"k":"p","r":"2","x":[{"t":"ראו "},{"t":"כאן","l":3},{"t":" ושם","b":true}]},
            {"k":"li","r":"3","m":"1.","in":2,"x":[{"t":"ראשון"}]},{"k":"row","t":"א | ב","r":"4"},{"k":"button","t":"ג","r":"5","x":true}""").items
        assertEquals("ראו כאן ושם", o[1].text)
        assertEquals(listOf(-1, 3, -1), o[1].runs.map { it.press })
        assertTrue(o[1].runs[2].bold && o[1].open == null && o[1].mark == null)
        assertEquals("1." to 2, o[2].mark to o[2].level)
        assertEquals("א | ב", o[3].text)
        assertTrue(o[3].runs.isEmpty() && o[4].open == true)
    }

    @Test fun aSmallerAnswer() {
        val json = """{"ok":true,"t":"${"שלום ".repeat(3000)}"}"""
        val z = java.util.zip.Deflater(1, true)
        z.setInput(json.toByteArray())
        z.finish()
        val body = ByteArray(100_000)
        val n = z.deflate(body)
        val rec = Rec.make(Rec.RES, 7, byteArrayOf(0) + body.copyOf(n))
        assertEquals(JSONObject(json).getString("t"), Rec.parseAnswer(rec).getString("t"))
        assertTrue(Rec.parseAnswer(Rec.make(Rec.RES, 7, "{}".toByteArray())).length() == 0)
        // Cut in the middle: an error, and not waiting for the rest forever.
        assertTrue(runCatching { Rec.parseAnswer(rec.copyOf(rec.size / 2)) }.isFailure)
    }

    @Test fun whatIsntSaidIsntKnown() {
        val i = read("""{"k":"check","t":"x","on":false},{"k":"field","t":"y","secret":true,"off":true,"x":false}""").items
        assertEquals(false, i[0].on)
        assertNull(i[0].open)
        assertTrue(i[1].secret && !i[1].enabled && i[1].on == null && i[1].open == false && i[1].value.isEmpty())
    }

    @Test fun aProgramThatRunsAsAdministrator() {
        assertTrue(!read("").admin)
        assertTrue(Outline.of(JSONObject("""{"ok":true,"tag":"a","items":[],"admin":true}"""))!!.admin)
    }

    @Test fun everydayTabs() {
        val t = EverydayTabs.of(JSONObject("""{"ready":true,"items":[{"id":"chrome 2","name":"כרום 2","tabs":[{"tab":7,"title":"a","url":"https://b","active":true}]}]}"""))
        assertTrue(t.ready)
        assertEquals("chrome 2", t.browsers[0].id)
        assertEquals(7, t.browsers[0].tabs[0].id)
        assertTrue(t.browsers[0].tabs[0].active)
    }
}
