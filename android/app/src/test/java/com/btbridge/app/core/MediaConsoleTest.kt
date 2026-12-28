package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaConsoleTest {
    @Test fun players() {
        val m = MediaNow.of(JSONObject("""{"items":[{"id":"Chrome#0","app":"כרום","title":"שיעור","state":"play","can":["pause","seek"],"pos":5,"len":90},{"id":"x#0","app":"x","state":"stop","can":[]}],"vol":40}"""))
        assertEquals(listOf("Chrome#0", "x#0"), m.players.map { it.id })
        assertTrue(m.players[0].playing && "seek" in m.players[0].can && m.players[0].length == 90)
        assertTrue(!m.players[1].playing && m.players[1].title == "" && m.players[1].length == 0)
        assertEquals(40, m.volume)
        // A computer without sound, where nothing plays.
        assertNull(MediaNow.of(JSONObject("{}")).volume)
        assertEquals(listOf("0:00", "1:15", "1:01:15"), listOf(-3, 75, 3675).map { MediaNow.clock(it) })
    }

    @Test fun console() {
        val c = ConsoleNow.of(JSONObject().put("tag", "a").put("id", "1.2").put("text", "row 1\n\nC:\\>"))!!
        assertEquals(listOf("row 1", "", "C:\\>"), c.lines)
        assertNull(ConsoleNow.of(JSONObject().put("tag", "a").put("same", true)))
        assertTrue(ConsoleNow.of(JSONObject().put("text", ""))!!.lines.isEmpty())
    }
}
