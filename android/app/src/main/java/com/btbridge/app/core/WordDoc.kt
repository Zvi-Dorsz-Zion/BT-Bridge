package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

// A document that is open in Word on the computer (PROTOCOL.md section 7, "word"). Word does everything there; here are only the
// paragraphs that came, and what to ask for.

/** A part of a paragraph that looks the same all along. [color] and [marker] are RRGGBB, [size] is in points. */
data class WordRun(
    val text: String, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false,
    val color: Int? = null, val marker: Int? = null, val size: Float = 12f, val link: String? = null,
)

/**
 * One paragraph. [mark] is the computer's sign for its text, that goes back with every change. [side] is where it is seen: "r", "l", "c", "j".
 * [list] is what stands before it, [cell] its place in the row of a table. [fixed]: only all of it together can be changed.
 */
class WordPara(
    val mark: String, val side: String, val rtl: Boolean, val kind: String, val list: String?, val level: Int, val cell: Int?, val fixed: Boolean,
    /** The end of a row of a table. */
    val rowEnd: Boolean,
    /** Counted, and not seen. */
    val hidden: Boolean,
    val runs: List<WordRun>,
) {
    val text: String = runs.joinToString("") { it.text }

    companion object {
        fun of(o: JSONObject): WordPara {
            val x = o.optJSONArray("x") ?: JSONArray()
            return WordPara(o.optString("r"), o.optString("al", "r"), o.optBoolean("rtl"), o.optString("st"), if (o.has("li")) o.optString("li") else null,
                o.optInt("in"), if (o.has("c")) o.optInt("c") else null, o.optBoolean("ro"), o.optString("k") == "row", o.optString("k") == "none",
                (0 until x.length()).map { run(x.getJSONObject(it)) })
        }

        private fun run(o: JSONObject) = WordRun(o.optString("t"), o.optBoolean("b"), o.optBoolean("i"), o.optBoolean("u"), o.optBoolean("s"),
            color(o.optString("c")), color(o.optString("m")), o.optDouble("z", 12.0).toFloat(), o.optString("a").ifEmpty { null })

        private fun color(s: String): Int? = if (s.length == 6) s.toIntOrNull(16) else null
    }
}

/** Some paragraphs, from the place [at] in the document. [count]: how many there are in all of it. [why]: why it can only be read. */
class WordPage(val tag: String, val title: String, val at: Int, val count: Int, val saved: Boolean, val why: String?, val paras: List<WordPara>) {
    val end: Int get() = at + paras.size

    /** After [n] paragraphs were added above it. */
    fun movedBy(n: Int) = if (n == 0) this else WordPage(tag, title, at + n, count + n, saved, why, paras)
}

/** A line of the screen: one paragraph, or a row of a table with what is in each of its cells. [paras] go with their places in the document. */
class WordRow(val key: String, val cells: List<List<Pair<Int, WordPara>>>, val table: Boolean, val rtl: Boolean) {
    val first: Int get() = cells.first().first().first
}

/** What was written instead of [len] letters from [from]. */
class WordChange(val from: Int, val len: Int, val text: String)

/** How letters look, when all of them look so. */
class WordLook(val bold: Boolean, val italic: Boolean, val underline: Boolean, val color: Int?, val size: Float?)

object WordDoc {
    /** How many paragraphs to ask for at once. */
    const val PAGE = 40

    private val FILES = setOf("docx", "doc", "docm", "dotx", "dot", "rtf", "odt")

    fun isWordFile(name: String) = name.substringAfterLast('.', "").lowercase() in FILES

    // ---------------------------------------------------------------- asking the computer. All of it is blocking.

    /** Null: nothing changed since [have]. */
    fun read(s: Session, window: Long, at: Int, n: Int = PAGE, have: String? = null, first: Boolean = false): WordPage? {
        val o = JSONObject().put("op", "word").put("h", window).put("at", at).put("n", n)
        if (have != null) o.put("have", have)
        if (first) o.put("first", true)
        return page(s.request(o))
    }

    class Done(val at: Int, val mark: String, val count: Int)

    /** Changes the paragraph [at], whose text has the sign [mark]. */
    fun change(s: Session, window: Long, what: String, at: Int, mark: String, from: Int, len: Int, value: String): Done {
        val r = s.request(JSONObject().put("op", "word-do").put("h", window).put("a", what).put("p", at).put("r", mark).put("from", from).put("len", len).put("v", value))
        return Done(r.optInt("p", at), r.optString("r"), r.optInt("count"))
    }

    /** "undo", "redo" or "save". */
    fun command(s: Session, window: Long, what: String) { s.request(JSONObject().put("op", "word-do").put("h", window).put("a", what)) }

    /** The window that [path] was opened in just now, and its title. */
    fun find(s: Session, path: String): Pair<Long, String> = s.request(JSONObject().put("op", "word-find").put("path", path)).let { it.optLong("h") to it.optString("title") }

    fun page(o: JSONObject): WordPage? {
        if (o.optBoolean("same")) return null
        val a = o.optJSONArray("items") ?: JSONArray()
        return WordPage(o.optString("tag"), o.optString("title"), o.optInt("at"), o.optInt("count"), o.optBoolean("saved"), o.optString("why").ifEmpty { null },
            (0 until a.length()).map { WordPara.of(a.getJSONObject(it)) })
    }

    // ---------------------------------------------------------------- what is on the screen

    /** [pages] follow each other. The same paragraphs keep their keys when something is written above them, so the place on the screen isn't lost. */
    fun rows(pages: List<WordPage>): List<WordRow> {
        val out = mutableListOf<WordRow>()
        val seen = HashMap<String, Int>()
        var cells = mutableListOf<MutableList<Pair<Int, WordPara>>>()
        fun put(kind: String, what: List<List<Pair<Int, WordPara>>>, table: Boolean, rtl: Boolean) {
            val k = kind + what.joinToString("|") { c -> c.joinToString(",") { it.second.mark } }.let { if (it.length > 40) it.hashCode().toString() + it.length else it }
            val n = (seen[k] ?: 0) + 1
            seen[k] = n
            out += WordRow("$k #$n", what, table, rtl)
        }
        for (page in pages) for ((i, p) in page.paras.withIndex()) when {
            p.hidden -> {}
            p.rowEnd -> {
                if (cells.isNotEmpty()) put("t", cells.filter { it.isNotEmpty() }, true, p.rtl)
                cells = mutableListOf()
            }
            p.cell != null -> {
                while (cells.size <= p.cell && cells.size < 64) cells += mutableListOf<Pair<Int, WordPara>>()
                cells.last().add(page.at + i to p)
            }
            else -> put("p", listOf(listOf(page.at + i to p)), false, p.rtl)
        }
        return out
    }

    // ---------------------------------------------------------------- writing

    /** The one place where [new] isn't like [old], as small as it can be: what isn't touched keeps its looks in Word. Null: the same. */
    fun change(old: String, new: String): WordChange? {
        if (old == new) return null
        val most = minOf(old.length, new.length)
        var a = 0
        while (a < most && old[a] == new[a]) a++
        var b = 0
        while (b < most - a && old[old.length - 1 - b] == new[new.length - 1 - b]) b++
        // Not through the middle of a sign that takes two places.
        if (a > 0 && old[a - 1].isHighSurrogate()) a--
        if (b > 0 && old[old.length - b].isLowSurrogate()) b--
        return WordChange(a, old.length - a - b, new.substring(a, new.length - b))
    }

    /** How [runs] look after [c]: what is new looks like what is before it. Until the computer tells how it really is. */
    fun after(runs: List<WordRun>, c: WordChange): List<WordRun> {
        val out = mutableListOf<WordRun>()
        var at = 0
        var put = c.text.isEmpty()
        for ((i, r) in runs.withIndex()) {
            val end = at + r.text.length
            val head = r.text.substring(0, (c.from - at).coerceIn(0, r.text.length))
            val tail = r.text.substring((c.from + c.len - at).coerceIn(0, r.text.length))
            val here = !put && c.from <= end && (c.from > at || i == 0 || c.from < end)
            if (here) put = true
            val text = head + (if (here) c.text else "") + tail
            if (text.isNotEmpty()) out += r.copy(text = text)
            at = end
        }
        if (!put) out += (runs.lastOrNull() ?: WordRun("")).copy(text = c.text)
        return out
    }

    /** How [len] letters from [from] look. All of them, when [len] is 0. */
    fun look(runs: List<WordRun>, from: Int, len: Int): WordLook {
        var at = 0
        val on = runs.filter { r ->
            val a = at
            at += r.text.length
            len == 0 || a < from + len && at > from
        }
        fun <T> one(f: (WordRun) -> T): T? = on.map(f).distinct().singleOrNull()
        return WordLook(on.isNotEmpty() && on.all { it.bold }, on.isNotEmpty() && on.all { it.italic }, on.isNotEmpty() && on.all { it.underline }, one { it.color }, one { it.size })
    }

    /** Signs that a letter font can't show, one for one: a place in the text stays the same place. */
    fun shown(text: String) = text.replace('\uFFFC', '▣').replace('\u000C', '\n')
}
