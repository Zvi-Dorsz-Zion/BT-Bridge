package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/** One player on the computer (PROTOCOL.md section 7, "media"). [at] and [length] are in seconds, and 0 when the program doesn't tell. */
data class Player(val id: String, val app: String, val title: String, val artist: String, val state: String, val can: Set<String>, val at: Int, val length: Int) {
    val playing: Boolean get() = state == "play"
}

/** What plays on the computer now. [volume] is from 0 to 100, or null when the computer has no sound. The requests are blocking. */
class MediaNow(val players: List<Player>, val volume: Int?, val mute: Boolean) {
    companion object {
        fun read(s: Session): MediaNow = of(s.request(JSONObject().put("op", "media")))

        /** [what]: play, pause, stop, next, prev, or seek to second [value]. */
        fun act(s: Session, p: Player, what: String, value: Int = 0) { s.request(JSONObject().put("op", "media-do").put("a", what).put("id", p.id).put("v", value)) }
        fun volume(s: Session, level: Int) { s.request(JSONObject().put("op", "media-do").put("a", "vol").put("v", level)) }
        fun mute(s: Session, on: Boolean) { s.request(JSONObject().put("op", "media-do").put("a", "mute").put("v", if (on) 1 else 0)) }

        fun of(o: JSONObject): MediaNow {
            val a = o.optJSONArray("items") ?: JSONArray()
            return MediaNow((0 until a.length()).map { i ->
                val p = a.getJSONObject(i)
                val can = p.optJSONArray("can") ?: JSONArray()
                Player(p.optString("id"), p.optString("app"), p.optString("title"), p.optString("artist"), p.optString("state"),
                    (0 until can.length()).map { can.optString(it) }.toSet(), p.optInt("pos"), p.optInt("len"))
            }, if (o.has("vol")) o.optInt("vol") else null, o.optBoolean("mute"))
        }

        /** 75 is "1:15", and 3675 is "1:01:15". */
        fun clock(seconds: Int): String {
            val s = maxOf(0, seconds)
            val low = (s % 60).toString().padStart(2, '0')
            return if (s < 3600) "${s / 60}:$low" else "${s / 3600}:${(s / 60 % 60).toString().padStart(2, '0')}:$low"
        }
    }
}
