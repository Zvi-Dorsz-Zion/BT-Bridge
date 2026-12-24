package com.btbridge.app.core

import org.json.JSONObject

/** One version, and what is new in it for the user. */
class Release(val version: String, val notes: List<String>)

/** What is new in each version: news.json, that the app and the program on the computer both carry (PROTOCOL.md section 5, "news"). */
object News {
    private val number = Regex("""\d+(\.\d+){1,3}""")

    /** The newest first. Empty when it can't be read. */
    fun parse(text: String): List<Release> = runCatching {
        val all = JSONObject(text).getJSONArray("versions")
        (0 until all.length()).map { all.getJSONObject(it) }.filter { number.matches(it.optString("version")) }.map { o ->
            val notes = o.optJSONArray("notes")
            Release(o.getString("version"), if (notes == null) emptyList() else (0 until notes.length()).map { notes.getString(it) })
        }.sortedWith { a, b -> AppInfo.compare(b.version, a.version) }
    }.getOrElse { Log.w("news: ${it.message}"); emptyList() }

    /** What the user hasn't seen, after an update to version [mine]. [seen] is empty when it isn't known: then only the last one. */
    fun unseen(all: List<Release>, seen: String, mine: String): List<Release> {
        val until = all.filter { AppInfo.compare(it.version, mine) <= 0 }
        return if (seen.isEmpty()) until.take(1) else until.filter { AppInfo.compare(it.version, seen) > 0 }
    }
}
