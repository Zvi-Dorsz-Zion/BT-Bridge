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
