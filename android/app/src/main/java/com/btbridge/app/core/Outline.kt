package com.btbridge.app.core

import org.json.JSONObject

/**
 * One line of a program's window (PROTOCOL.md section 7, "outline"). [at] is its place in the list, for the computer.
 * [on]: chosen, or marked. [open]: null when nothing opens inside of it, otherwise whether it is open now.
 */
class OutlineItem(
    val at: Int, val kind: String, val text: String, val value: String, val id: String, val enabled: Boolean, val on: Boolean?, val open: Boolean?,
    val canOpen: Boolean, val readOnly: Boolean, val lines: Boolean, val secret: Boolean, val up: Boolean, val down: Boolean,
    /** The bar of buttons that it stands in, or 0. */
    val bar: Int = 0,
    /** Of a heading: how many of the next ones belong to it. */
    val under: Int = 0,
    /** Of a line of a page (WrittenLine.kt): its parts, what stands before it in a list, and how deep the list is. */
    val runs: List<ChatRun> = emptyList(), val mark: String? = null, val level: Int = 0,
) {
    /** Small things that stand side by side. */
    val isSmall: Boolean get() = kind == "button" || kind == "tab" || kind == "menu" || kind == "link"

    companion object {
        fun of(at: Int, o: JSONObject): OutlineItem = ChatRun.list(o.optJSONArray("x")).let { runs -> OutlineItem(
            at, o.optString("k"), if (runs.isEmpty()) o.optString("t") else runs.joinToString("") { it.text }, o.optString("v"), o.optString("r"), !o.optBoolean("off"),
            if (o.has("on")) o.optBoolean("on") else if (o.has("check")) o.optBoolean("check") else null,
            // In a line of a page "x" is its parts.
            if (o.has("x") && o.optJSONArray("x") == null) o.optBoolean("x") else null, o.optBoolean("open"), o.optBoolean("ro"), o.optBoolean("ml"), o.optBoolean("secret"),
            o.optBoolean("up"), o.optBoolean("down"), o.optInt("g"), o.optInt("n"),
            runs, if (o.has("m")) o.optString("m") else null, o.optInt("in"),
        ) }
    }
}

/** What is in a program's window. [good]: there is enough in it to work with. [admin]: Windows doesn't let it be controlled. The requests are blocking. */
class Outline(val tag: String, val title: String, val items: List<OutlineItem>, val good: Boolean, val more: Boolean, val admin: Boolean) {
    /** One line of the screen: one thing, or small ones that stand together. [bar]: they are one bar in the program too. */
    class Row(val key: String, val items: List<OutlineItem>) {
        val bar: Boolean get() = items[0].isSmall && items[0].bar > 0
    }

    /** For the screen. The same things keep their keys in the next list, so that the place in it isn't lost. */
    val rows: List<Row> by lazy {
        val out = mutableListOf<MutableList<OutlineItem>>()
        // What is under a heading doesn't stand together with what comes after it.
        val ends = items.filter { it.under > 0 }.map { it.at + it.under + 1 }.toSet()
        for (i in items) {
            val last = out.lastOrNull()
            val most = if (i.bar > 0) 60 else 12
            if (i.isSmall && last != null && last[0].isSmall && last[0].bar == i.bar && last.size < most && i.at !in ends) last += i
            else out += mutableListOf(i)
        }
        val seen = HashMap<String, Int>()
        out.map { r ->
            val k = r[0].kind + " " + r[0].id
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            Row(if (n == 1) k else "$k #$n", r)
        }
    }

    /** Without what is under the headings of [folded], that are given by their keys. */
    fun rows(folded: Set<String>): List<Row> {
        if (folded.isEmpty()) return rows
        var until = -1
        return rows.filter { r ->
            val at = r.items[0].at
            if (at <= until) return@filter false
            if (r.items[0].under > 0 && r.key in folded) until = at + r.items[0].under
            true
        }
    }

    companion object {
        /** Null: nothing changed since [have]. [first]: the window may have to be brought back from the taskbar. */
        fun read(s: Session, window: Long, have: String?, first: Boolean): Outline? {
            val o = JSONObject().put("op", "outline").put("h", window).put("rich", true)
            if (have != null) o.put("have", have)
            if (first) o.put("first", true)
            return of(s.request(o))
        }

        /** [link]: not the line, but a link inside of it. */
        fun act(s: Session, window: Long, tag: String, at: Int, what: String, text: String? = null, link: Int = -1) {
            val o = JSONObject().put("op", "outline-do").put("h", window).put("tag", tag).put("i", at).put("a", what)
            if (text != null) o.put("s", text)
            if (link >= 0) o.put("l", link)
            s.request(o)
        }

        fun of(o: JSONObject): Outline? {
            if (o.optBoolean("same")) return null
            val a = o.optJSONArray("items")
            return Outline(o.optString("tag"), o.optString("title"),
                if (a == null) emptyList() else (0 until a.length()).map { OutlineItem.of(it, a.optJSONObject(it) ?: JSONObject()) }, o.optBoolean("good"), o.optBoolean("more"), o.optBoolean("admin"))
        }
    }
}
