package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * One setting, as the device that it belongs to describes it (PROTOCOL.md section 4, "settings"). The other device only draws it, so a
 * setting that is added later shows there too, also in an older version.
 */
data class Setting(
    val id: String,
    val title: String,
    /** [DeviceSettings.SWITCH], [DeviceSettings.CHOICE] (one of [options]), [DeviceSettings.TEXT], or [DeviceSettings.INFO]: only shown. */
    val kind: String,
    /** A Boolean for a switch and for info, and a String for the others. */
    val value: Any,
    val detail: String = "",
    /** The value of each, and its name for the user. */
    val options: List<Pair<String, String>> = emptyList(),
    /** What the user is asked before turning it on, or empty. */
    val ask: String = "",
    /** A text that is written from left to right (a path). */
    val ltr: Boolean = false,
    /** Only on the device itself. Gets a value that was checked. */
    val set: ((Any) -> Unit)? = null,
)

class SettingGroup(val title: String, val items: List<Setting>)

/** The settings of one device on the screen of the other. The same rules are in DeviceSettings.cs. */
object DeviceSettings {
    const val SWITCH = "switch"
    const val CHOICE = "choice"
    const val TEXT = "text"
    const val INFO = "info"
    private const val LONGEST_TEXT = 260

    fun json(groups: List<SettingGroup>): JSONObject = JSONObject().put("ok", true).put("groups", JSONArray().apply {
        for (g in groups) put(JSONObject().put("title", g.title).put("items", JSONArray().apply {
            for (s in g.items) put(JSONObject().put("id", s.id).put("title", s.title).put("kind", s.kind).put("value", s.value).apply {
                if (s.detail.isNotEmpty()) put("detail", s.detail)
                if (s.ask.isNotEmpty()) put("ask", s.ask)
                if (s.ltr) put("ltr", true)
                if (s.kind == CHOICE) put("options", JSONArray().apply { for ((v, t) in s.options) put(JSONObject().put("v", v).put("t", t)) })
            })
        }))
    })

    /** What the other device sent. Whatever this version doesn't know how to draw is left out. */
    fun parse(res: JSONObject): List<SettingGroup> = objects(res.optJSONArray("groups")).mapNotNull { g ->
        val items = objects(g.optJSONArray("items")).mapNotNull(::one)
        if (items.isEmpty()) null else SettingGroup(g.optString("title"), items)
    }

    private fun one(o: JSONObject): Setting? {
        val kind = o.optString("kind")
        val value: Any = when (kind) {
            SWITCH, INFO -> o.opt("value") as? Boolean
            CHOICE, TEXT -> o.opt("value") as? String
            else -> null
        } ?: return null
        val id = o.optString("id")
        if (id.isEmpty() && kind != INFO) return null
        return Setting(id, o.optString("title"), kind, value, o.optString("detail"),
            objects(o.optJSONArray("options")).map { it.optString("v") to it.optString("t") }, o.optString("ask"), o.optBoolean("ltr"))
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    /** Changes one setting of this device. Returns it as it was before, or null when this is already its value. */
    fun change(groups: List<SettingGroup>, id: String, value: Any?): Setting? {
        val s = groups.flatMap { it.items }.firstOrNull { it.id == id && it.set != null }
            ?: throw RemoteException("unsupported", "ההגדרה הזו לא קיימת במכשיר השני, או שאפשר לשנות אותה רק שם")
        val v: Any = when (s.kind) {
            SWITCH -> value as? Boolean
            CHOICE -> (value as? String)?.takeIf { x -> s.options.any { it.first == x } }
            TEXT -> (value as? String)?.filterNot { it.isISOControl() }?.trim()?.also {
                if (it.isEmpty()) throw RemoteException("bad", "אי אפשר להשאיר את השדה הזה ריק")
                if (it.length > LONGEST_TEXT) throw RemoteException("bad", "הטקסט ארוך מדי")
            }
            else -> null
        } ?: throw RemoteException("bad", "הערך הזה לא מתאים להגדרה")
        if (v == s.value) return null
        s.set!!(v)
        return s
    }
}
