package com.btbridge.app.core

import org.json.JSONArray
import org.json.JSONObject

/** A bookmark ([url] is set) or a folder of them. [local]: a folder kept only on the computer, not in the account. */
class Mark(val id: String, val title: String, val url: String?, val items: List<Mark>, val local: Boolean)

class Marks(val folders: List<Mark>, val account: Boolean, val more: Boolean)

/** A page of the history, or a closed tab. [at]: milliseconds since 1970, 0 when not known. */
class Visit(val url: String, val title: String, val at: Long)

class Visits(val items: List<Visit>, val more: Boolean)

/** Another device of the account, and the tabs open there. */
class OtherDevice(val name: String, val at: Long, val tabs: List<Visit>)

class RecentTabs(val closed: List<Visit>, val devices: List<OtherDevice>)

/**
 * The bookmarks, history and recent tabs of the computer's separate browser (PROTOCOL.md section 7, "pages").
 * The requests are blocking.
 */
object BrowserPages {
    fun bookmarks(s: Session): Marks = marks(s.request(JSONObject().put("op", "pages").put("what", "bookmarks")))

    fun history(s: Session, q: String, offset: Int): Visits =
        s.request(JSONObject().put("op", "pages").put("what", "history").put("q", q).put("offset", offset))
            .let { Visits(visits(it.optJSONArray("items")), it.optBoolean("more")) }

    fun recent(s: Session): RecentTabs = recent(s.request(JSONObject().put("op", "pages").put("what", "recent")))

    /** Returns false when the page was already in the bookmarks. */
    fun add(s: Session, url: String, title: String): Boolean =
        !s.request(JSONObject().put("op", "bookmark").put("url", url).put("title", title)).optBoolean("had")

    fun remove(s: Session, m: Mark) {
        s.request(JSONObject().put("op", "bookmark").put("remove", m.id).put("url", m.url ?: return))
    }

    fun marks(o: JSONObject) = Marks(markList(o.optJSONArray("items")), o.optBoolean("account"), o.optBoolean("more"))

    fun recent(o: JSONObject) = RecentTabs(
        visits(o.optJSONArray("closed")),
        objects(o.optJSONArray("devices")).map { OtherDevice(it.optString("name"), it.optLong("at"), visits(it.optJSONArray("tabs"))) },
    )

    private fun markList(a: JSONArray?): List<Mark> = objects(a).mapNotNull { o ->
        val url = o.optString("url")
        if (url.isNotEmpty() && !isWeb(url)) null
        else Mark(o.optString("id"), o.optString("title"), url.ifEmpty { null }, markList(o.optJSONArray("items")), o.optBoolean("local"))
    }

    private fun visits(a: JSONArray?) = objects(a).map { Visit(it.optString("url"), it.optString("title"), it.optLong("at")) }.filter { isWeb(it.url) }

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    fun isWeb(url: String) = url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** The bookmarks, in all the folders, that have every word of [q] in their name or address. */
    fun find(folders: List<Mark>, q: String): List<Mark> {
        val words = q.split(' ').filter { it.isNotEmpty() }
        val found = ArrayList<Mark>()
        fun look(list: List<Mark>) {
            for (m in list) {
                if (m.url == null) look(m.items)
                else if (words.all { m.title.contains(it, ignoreCase = true) || m.url.contains(it, ignoreCase = true) }) found.add(m)
            }
        }
        if (words.isNotEmpty()) look(folders)
        return found
    }

    /** How long before [now] it was, or "" when not known. */
    fun ago(at: Long, now: Long): String {
        val min = (now - at) / 60_000
        return when {
            at <= 0 -> ""
            min < 1 -> "עכשיו"
            min < 60 -> if (min == 1L) "לפני דקה" else "לפני $min דקות"
            min < 24 * 60 -> (min / 60).let { if (it == 1L) "לפני שעה" else if (it == 2L) "לפני שעתיים" else "לפני $it שעות" }
            else -> (min / (24 * 60)).let { if (it == 1L) "לפני יום" else if (it == 2L) "לפני יומיים" else "לפני $it ימים" }
        }
    }

    /** What to show under a page's name: the site, without what is the same everywhere. */
    fun site(url: String): String = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@').removePrefix("www.")
}
