package com.btbridge.app.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The settings of one device on the screen of the other (PROTOCOL.md section 4). */
class DeviceSettingsTest {
    private val got = mutableListOf<Any>()
    private val mine = listOf(
        SettingGroup("כללי", listOf(
            Setting("name", "שם", DeviceSettings.TEXT, "ישן", ltr = true, set = { got += it }),
            Setting("look", "צבעים", DeviceSettings.CHOICE, "auto", "הסבר", listOf("auto" to "אוטומטי", "dark" to "כהה"), set = { got += it }),
        )),
        SettingGroup("חיבור", listOf(
            Setting("wifi", "וויפי", DeviceSettings.SWITCH, false, ask = "בטוח?", set = { got += it }),
            Setting("", "הרשאה", DeviceSettings.INFO, true),
        )),
    )

    private fun code(work: () -> Unit) = (runCatching(work).exceptionOrNull() as? RemoteException)?.code

    @Test
    fun arrivesAsItWas() {
        val there = DeviceSettings.parse(JSONObject(DeviceSettings.json(mine).toString()))
        assertEquals(mine.map { it.title }, there.map { it.title })
        // Everything but how it is changed, which only the device itself knows.
        assertEquals(mine.flatMap { it.items }.map { it.copy(set = null) }, there.flatMap { it.items })
    }

    @Test
    fun leavesOutWhatItDoesNotKnow() {
        val there = DeviceSettings.parse(JSONObject("""{"groups":[
            {"title":"א","items":[{"id":"a","title":"a","kind":"color","value":"red"},{"id":"b","title":"b","kind":"switch","value":"yes"},
                {"title":"c","kind":"switch","value":true},{"id":"d","title":"d","kind":"switch","value":true}]},
            {"title":"ב","items":[{"id":"e","title":"e","kind":"slider","value":3}]}]}"""))
        assertEquals(listOf("d"), there.flatMap { it.items }.map { it.id })
        assertEquals(1, there.size)
        assertTrue(DeviceSettings.parse(JSONObject()).isEmpty())
    }

    @Test
    fun changesOnlyToWhatFits() {
        assertEquals("wifi", DeviceSettings.change(mine, "wifi", true)?.id)
        assertEquals("look", DeviceSettings.change(mine, "look", "dark")?.id)
        assertEquals("name", DeviceSettings.change(mine, "name", "  חדש\n ")?.id)
        assertEquals(listOf<Any>(true, "dark", "חדש"), got)

        // Already so: nothing happens.
        assertNull(DeviceSettings.change(mine, "wifi", false))
        assertNull(DeviceSettings.change(mine, "name", "ישן"))
        assertEquals("bad", code { DeviceSettings.change(mine, "wifi", "true") })
        assertEquals("bad", code { DeviceSettings.change(mine, "look", "pink") })
        assertEquals("bad", code { DeviceSettings.change(mine, "look", null) })
        assertEquals("bad", code { DeviceSettings.change(mine, "name", " ") })
        assertEquals("bad", code { DeviceSettings.change(mine, "name", "x".repeat(300)) })
        assertEquals("unsupported", code { DeviceSettings.change(mine, "password", "1234") })
        assertEquals("unsupported", code { DeviceSettings.change(mine, "", false) })
        assertEquals(3, got.size)
    }
}
