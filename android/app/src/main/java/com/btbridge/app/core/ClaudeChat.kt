package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

// The conversation in the Claude program on the computer (PROTOCOL.md section 7, "chat").

/** A part of a line that looks the same all along. [press]: the number of a link that is pressed on the computer ("outline"), or -1. */
data class ChatRun(val text: String, val bold: Boolean, val slanted: Boolean, val code: Boolean, val link: String?, val press: Int = -1) {
    companion object {
        fun list(a: JSONArray?): List<ChatRun> = if (a == null) emptyList() else (0 until a.length()).map { of(a.getJSONObject(it)) }

        private fun of(o: JSONObject) = ChatRun(o.optString("t"), o.optBoolean("b"), o.optBoolean("i"), o.optBoolean("c"),
            o.optString("a").takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }, o.optInt("l", -1))
    }
}

/**
 * One line of the conversation. [mine]: the user wrote it. [first]: a message begins here. [asks]: it is a part of what waits for an answer.
 * [mark] is what stands before a line of a list.
 */
class ChatItem(
    val kind: String, val mine: Boolean, val first: Boolean, val asks: Boolean, val runs: List<ChatRun>, private val said: String, val mark: String?,
    val level: Int, val on: Boolean?, val enabled: Boolean, val value: String,
) {
    val text: String get() = if (runs.isEmpty()) said else runs.joinToString("") { it.text }

    companion object {
        fun of(o: JSONObject) = ChatItem(o.optString("k"), o.optBoolean("me"), o.optBoolean("new"), o.optBoolean("ask"), ChatRun.list(o.optJSONArray("x")),
            o.optString("t"), if (o.has("m")) o.optString("m") else null, o.optInt("in"), if (o.has("on")) o.optBoolean("on") else null, !o.optBoolean("off"), o.optString("v"))
    }
}

/** [chat] tells one conversation from another. [writing]: Claude is answering now. [cut]: its beginning was left out. */
class ClaudeChat(
    val tag: String, val chat: String, val title: String, val items: List<ChatItem>, val writing: Boolean, val cut: Boolean, val readOnly: Boolean, val empty: Boolean,
) {
    /** For the screen: the place in [items] is what the computer knows a line by. The same lines keep their keys when more is written after them, or loaded before. */
    val keys: List<String> by lazy {
        val seen = HashMap<String, Int>()
        val out = arrayOfNulls<String>(items.size)
        for (i in items.indices.reversed()) {
            val k = items[i].kind + " " + items[i].text.let { if (it.length > 40) it.hashCode().toString() + " " + it.length else it }
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            out[i] = "$k #$n"
        }
        out.map { it!! }
    }

    class Entry(val at: Int, val name: String, val head: Boolean)

    companion object {
        /** All of it is blocking. Null: nothing changed since [old]. */
        fun read(s: Session, window: Long, old: ClaudeChat?, first: Boolean): ClaudeChat? {
            val o = JSONObject().put("op", "chat").put("h", window)
            if (old != null) o.put("have", old.tag)
            if (first) o.put("first", true)
            return of(s.request(o), old)
        }

        fun of(o: JSONObject, old: ClaudeChat?): ClaudeChat? {
            if (o.optBoolean("same")) return null
            val a = o.optJSONArray("items") ?: JSONArray()
            val from = o.optInt("from")
            if (from > (old?.items?.size ?: 0)) throw ProtocolException("תשובה לא תקינה")
            val items = old?.items.orEmpty().take(from) + (0 until a.length()).map { ChatItem.of(a.getJSONObject(it)) }
            return ClaudeChat(o.optString("tag"), o.optString("chat"), o.optString("title"), items, o.optBoolean("writing"), o.optBoolean("cut"), o.optBoolean("ro"), o.optBoolean("empty"))
        }

        fun list(s: Session, window: Long): List<Entry> {
            val a = s.request(JSONObject().put("op", "chat-list").put("h", window)).optJSONArray("items") ?: JSONArray()
            return (0 until a.length()).map { i -> a.getJSONObject(i).let { Entry(i, it.optString("t"), it.optBoolean("head")) } }
        }

        private fun act(s: Session, window: Long, what: String, more: JSONObject.() -> Unit) {
            s.request(JSONObject().put("op", "chat-do").put("h", window).put("a", what).apply(more))
        }

        fun send(s: Session, window: Long, chat: String, text: String) = act(s, window, "send") { put("chat", chat).put("s", text) }
        fun stop(s: Session, window: Long, chat: String) = act(s, window, "stop") { put("chat", chat) }
        fun press(s: Session, window: Long, tag: String, at: Int, text: String? = null) = act(s, window, "press") { put("tag", tag).put("i", at); if (text != null) put("s", text) }
        fun open(s: Session, window: Long, e: Entry) = act(s, window, "open") { put("i", e.at).put("s", e.name) }
        fun new(s: Session, window: Long) = act(s, window, "new") {}
    }
}
