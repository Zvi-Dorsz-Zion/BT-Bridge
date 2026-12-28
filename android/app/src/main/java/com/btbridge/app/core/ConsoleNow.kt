package com.btbridge.app.core

import org.json.JSONObject

/** The end of what is written in a window of commands on the computer (PROTOCOL.md section 7, "console"). [id] tells one tab from another. */
class ConsoleNow(val tag: String, val id: String, val title: String, val lines: List<String>, val admin: Boolean) {
    companion object {
        /** All of it is blocking. Null: nothing changed since [have]. */
        fun read(s: Session, window: Long, have: String?, first: Boolean): ConsoleNow? {
            val o = JSONObject().put("op", "console").put("h", window)
            if (have != null) o.put("have", have)
            if (first) o.put("first", true)
            return of(s.request(o))
        }

        fun of(o: JSONObject): ConsoleNow? =
            if (o.optBoolean("same")) null
            else ConsoleNow(o.optString("tag"), o.optString("id"), o.optString("title"), o.optString("text").let { if (it.isEmpty()) emptyList() else it.split('\n') }, o.optBoolean("admin"))

        /** One line, with Enter after it. */
        fun send(s: Session, window: Long, id: String, line: String) { s.request(JSONObject().put("op", "console-do").put("h", window).put("a", "send").put("id", id).put("s", line)) }
        /** Ctrl+C. */
        fun stop(s: Session, window: Long, id: String) { s.request(JSONObject().put("op", "console-do").put("h", window).put("a", "stop").put("id", id)) }
    }
}
